# HTTP contract

Same-origin JSON. IDs are UUIDs, timestamps are UTC and amounts are decimal INR. Use a customer bearer token for banking and a staff token for operations.

```text
POST /api/auth/register,login {email,password}, refresh,logout via HttpOnly cookie. First three return {accessToken,email,role}. GET /api/auth/options {oauth:boolean}, OAuth /oauth2/authorization/google -> / then refresh.

GET /api/accounts array {id,name,balance}, POST {name}

GET /api/payments array {id,kind,accountId,targetId,amount,createdAt,status,reference}, POST {kind:DEPOSIT|WITHDRAWAL|TRANSFER|EXTERNAL,accountId,targetId?,amount,reference?} targetId beneficiary UUID for EXTERNAL. POST /api/payments/{id}/reverse or /refund. All payment mutations Idempotency-Key UUID. GET /api/statement CSV

GET POST /api/beneficiaries {id,name,destination} omit id on POST

GET POST /api/schedules {id,accountId,targetId,amount,nextRun,frequency:ONCE|DAILY|WEEKLY,status} omit id,status on POST internal transfer. DELETE /api/schedules/{id}

GET /api/notifications [{id,message,createdAt}] poll

GET /api/ops for both staff {users,accounts,payments,discrepancies,alerts:[payment],audit:[{action,createdAt}]}; POST /api/ops/analysis {question} -> {summary,indicators:string[],recommendation,source}
```

Invalid input returns 400, missing authentication 401, denied roles 403, conflicts 409 and throttling 429.
