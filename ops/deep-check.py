#!/usr/bin/env python3
"""Local compose integration checks; --outages requires an exclusive outage window."""
import argparse, datetime, json, subprocess, time, urllib.request, urllib.error, uuid

BASE='http://127.0.0.1:18080'
def http(path, data=None, token=None, port=None):
    headers={'Content-Type':'application/json'}
    if token: headers['Authorization']='Bearer '+token
    if path=='/api/payments': headers['Idempotency-Key']=str(uuid.uuid4())
    req=urllib.request.Request((f'http://127.0.0.1:{port}' if port else BASE)+path, data=None if data is None else json.dumps(data).encode(),headers=headers)
    try:
        with urllib.request.urlopen(req,timeout=15) as r: return r.status,r.read().decode()
    except urllib.error.HTTPError as e: return e.code,e.read().decode()
def api(path,data=None,token=None):
    status,body=http('/api/'+path,data,token)
    assert status==200,(path,status,body[:200])
    return json.loads(body)
def compose(*args,input=None):
    return subprocess.run(['docker','compose',*args],input=input,text=True,capture_output=True,check=True).stdout.strip()
def sql(query):
    return compose('exec','-T','postgres','psql','-U','ledgerx','-d','ledgerx','-At','-v','ON_ERROR_STOP=1','-c',query)
def wait(check,seconds=35):
    end=time.monotonic()+seconds
    while time.monotonic()<end:
        if check(): return
        time.sleep(1)
    raise AssertionError('Timed out waiting for asynchronous effect')
def produce(message):
    compose('exec','-T','kafka','/opt/kafka/bin/kafka-console-producer.sh','--bootstrap-server','kafka:9092','--topic','ledger.payments',input=message+'\n')
def main():
    args=argparse.ArgumentParser(); args.add_argument('--outages',action='store_true'); opt=args.parse_args()
    for path,port in [('/actuator/health',19091),('/actuator/prometheus',19091),('/api/health',13000),('/api/v1/targets',19090),('/swagger-ui/index.html',18080),('/v3/api-docs',18080)]:
        status,body=http(path,port=port); assert status==200,(path,status); print('PASS',port,path)
        if port==19090: assert any(t['health']=='up' for t in json.loads(body)['data']['activeTargets'])
    status,body=http('/api/dashboards/uid/ledgerx',port=13000); assert status==200 and json.loads(body)['dashboard']['panels']
    status,body=http('/api/v1/query?query=up',port=19090); assert status==200 and json.loads(body)['data']['result']
    assert sql('select count(*) from audit_violations')=='0'
    assert http('/api/ops')[0]==401
    token=api('auth/register',{'email':f'ops-{uuid.uuid4()}@example.invalid','password':str(uuid.uuid4())})['accessToken']
    assert http('/api/ops',token=token)[0]==403
    assert http('/api/ops/analysis',{'question':'test'},token)[0]==403
    a=api('accounts',{'name':'Ops source'},token)['id']; b=api('accounts',{'name':'Ops target'},token)['id']
    payment=api('payments',{'kind':'DEPOSIT','accountId':a,'amount':'60000'},token)['id']
    wait(lambda:sql(f"select count(*) from notifications where payment_id='{payment}'")=='1')
    produce(payment); produce(payment)
    time.sleep(4)
    assert sql(f"select count(*) from notifications where payment_id='{payment}'")=='1'
    print('PASS Kafka notification replay deduplicates')
    poison='audit-invalid-'+str(uuid.uuid4()); produce(poison)
    dlt=subprocess.run(['docker','compose','exec','-T','kafka','/opt/kafka/bin/kafka-console-consumer.sh','--bootstrap-server','kafka:9092','--topic','ledger.payments.DLT','--from-beginning','--timeout-ms','10000'],capture_output=True,text=True).stdout
    assert poison in dlt
    print('PASS malformed Kafka payload routed to DLT')
    due=(datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(seconds=8)).isoformat()
    schedule=api('schedules',{'accountId':a,'targetId':b,'amount':'12.34','nextRun':due,'frequency':'ONCE'},token)['id']
    wait(lambda:sql(f"select status from schedules where id='{schedule}'")=='COMPLETED')
    assert sql(f"select balance from accounts where id='{b}'")=='12.34'
    assert sql(f"select count(*) from payments where reference='Scheduled transfer {schedule}'")=='1'
    print('PASS actual scheduler execution and exactly one payment')
    due=(datetime.datetime.now(datetime.timezone.utc)+datetime.timedelta(seconds=8)).isoformat()
    failed=api('schedules',{'accountId':b,'targetId':a,'amount':'1000','nextRun':due,'frequency':'ONCE'},token)['id']
    wait(lambda:sql(f"select status from schedules where id='{failed}'")=='FAILED')
    assert sql(f"select balance from accounts where id='{b}'")=='12.34'
    print('PASS insufficient-funds scheduled execution fails without balance changes')
    if opt.outages:
        redis_error=None
        compose('pause','redis')
        try:
            started=time.monotonic()
            status,body=http('/api/accounts',token=token)
            elapsed=time.monotonic()-started
            assert status==503,(status,body)
            assert elapsed<10,elapsed
            print(f'PASS Redis fail-closed 503 in {elapsed:.2f}s')
            assert 'Rate limiter unavailable' in body
        except Exception as error:
            redis_error=error
            print('FAIL Redis outage response:',type(error).__name__,str(error))
        finally: compose('unpause','redis')
        wait(lambda:http('/api/accounts',token=token)[0]==200)
        assert len(api('accounts',token=token))==2
        print('PASS Redis recovery' if redis_error else 'PASS Redis outage fails closed and recovers')
        compose('pause','kafka')
        try:
            pending=api('payments',{'kind':'DEPOSIT','accountId':a,'amount':'1'},token)['id']
            assert sql(f"select sent_at is null from outbox where payment_id='{pending}'")=='t'
        finally: compose('unpause','kafka')
        wait(lambda:sql(f"select count(*) from notifications where payment_id='{pending}'")=='1',60)
        print('PASS Kafka outage persists payment and resumes outbox delivery')
        if redis_error: raise redis_error
    print('PASS all operational checks')
if __name__=='__main__': main()
