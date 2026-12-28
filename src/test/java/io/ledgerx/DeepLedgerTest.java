package io.ledgerx;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DeepLedgerTest {
    private PostgreSQLContainer pg;
    private org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext app;
    private Ledger ledger;
    private RecurringPayments runner;
    private JdbcTemplate db;
    private TransactionTemplate tx;
    private ObjectMapper mapper;
    private int port;

    @BeforeAll void start() {
        String url = System.getenv("LEDGER_TEST_URL");
        String username = System.getenv().getOrDefault("LEDGER_TEST_USER","postgres");
        String password = System.getenv().getOrDefault("LEDGER_TEST_PASSWORD","");
        if (url == null) {
            pg = new PostgreSQLContainer("postgres:16-alpine");
            pg.start();
            url = pg.getJdbcUrl();
            username = pg.getUsername();
            password = pg.getPassword();
        }
        app = (org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext)
                org.springframework.boot.SpringApplication.run(LedgerX.class, "--server.port=0",
                "--management.server.port=0","--ledger.events=false","--ledger.redis=false","--OPENAI_API_KEY=",
                "--spring.profiles.active=test","--spring.datasource.url="+url,
                "--spring.datasource.username="+username,"--spring.datasource.password="+password);
        port = app.getWebServer().getPort();
        ledger = app.getBean(Ledger.class);
        runner = app.getBean(RecurringPayments.class);
        db = app.getBean(JdbcTemplate.class);
        tx = app.getBean(TransactionTemplate.class);
        mapper = app.getBean(ObjectMapper.class);
    }

    @AfterAll void stop() {
        if (app != null) app.close();
        if (pg != null) pg.stop();
    }

    private final HttpClient client = HttpClient.newHttpClient();

    private HttpResponse<String> call(String path, String token, Object body, int expected, String... headers) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/"+path)).timeout(Duration.ofSeconds(20));
        if (token != null) req.header("Authorization","Bearer "+token);
        if (headers.length > 0) req.headers(headers);
        if (body != null) req.header("Content-Type","application/json").POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = client.send(req.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,response.statusCode(),path);
        return response;
    }

    private String cookie(HttpResponse<String> response) {
        String header = response.headers().firstValue("Set-Cookie").orElseThrow();
        assertTrue(header.contains("HttpOnly") && header.contains("SameSite=Strict"));
        return header.split(";")[0];
    }

    private String field(HttpResponse<String> response, String key) {
        return mapper.readTree(response.body()).get(key).asString();
    }

    private String register() throws Exception {
        return field(call("auth/register",null,Map.of("email",UUID.randomUUID()+"@example.org","password","test-password-123"),200),"accessToken");
    }
    private String account(String token) throws Exception { return field(call("accounts",token,Map.of("name","Account"),200),"id"); }
    private HttpResponse<String> pay(String t,String kind,String a,Object amount,String target,int status,String key) throws Exception {
        var b=new HashMap<String,Object>();b.put("kind",kind);b.put("accountId",a);b.put("amount",amount);if(target!=null)b.put("targetId",target);
        return call("payments",t,b,status,"Idempotency-Key",key);
    }
    private HttpResponse<String> pay(String t,String kind,String a,Object amount,String target,int status) throws Exception {
        return pay(t,kind,a,amount,target,status,UUID.randomUUID().toString());
    }
    private BigDecimal balance(String a){return db.queryForObject("select balance from accounts where id=?",BigDecimal.class,UUID.fromString(a));}
    private void invariant(){
        assertEquals(0,ledger.discrepancies());
        assertEquals(0,db.queryForObject("select count(*) from (select payment_id from postings group by payment_id having count(*)<>2 or sum(amount)<>0) q",Integer.class));
        assertEquals(0,db.queryForObject("select count(*) from audit_violations",Integer.class));
    }
    @Test void moneyBranchesAndCompensations() throws Exception {
        String t=register(),a=account(t),b=account(t);
        String beneficiary=field(call("beneficiaries",t,Map.of("name","Recipient","destination","TEST-001"),200),"id");
        call("beneficiaries",t,Map.of("name","Again","destination","TEST-001"),409);
        for(String kind:List.of("DEPOSIT","WITHDRAWAL","TRANSFER","EXTERNAL")){
            pay(t,"DEPOSIT",a,100,null,200);var beforeA=balance(a);var beforeB=balance(b);
            String id=field(pay(t,kind,a,10,kind.equals("TRANSFER")?b:kind.equals("EXTERNAL")?beneficiary:null,200),"id");
            String action=kind.equals("EXTERNAL")||kind.equals("WITHDRAWAL")?"refund":"reverse",key=UUID.randomUUID().toString();
            String undo=field(call("payments/"+id+"/"+action,t,Map.of(),200,"Idempotency-Key",key),"id");
            assertEquals(undo,field(call("payments/"+id+"/"+action,t,Map.of(),200,"Idempotency-Key",key),"id"));
            call("payments/"+id+"/refund",t,Map.of(),409,"Idempotency-Key",UUID.randomUUID().toString());
            call("payments/"+undo+"/reverse",t,Map.of(),400,"Idempotency-Key",UUID.randomUUID().toString());
            if(kind.equals("TRANSFER")) {
                var history=mapper.readTree(call("payments",t,null,200).body());
                boolean found=false;
                for(var entry:history) if(undo.equals(entry.get("id").asString())) {
                    assertEquals(b,entry.get("targetId").asString());
                    assertEquals("TRANSFER",entry.get("originalKind").asString());found=true;
                }
                assertTrue(found);
            }
            assertEquals(beforeA,balance(a));assertEquals(beforeB,balance(b));
        }invariant();
    }
    @Test void amountAndDestinationBoundaries() throws Exception {
        String t=register(),a=account(t),b=account(t);
        for(String value:List.of("0","-1","0.001","100000.01","1000000","1.234","NaN","Infinity"))pay(t,"DEPOSIT",a,value,null,400);
        for(String kind:List.of("DEPOSIT","WITHDRAWAL"))pay(t,kind,a,1,b,400);
        for(String kind:List.of("TRANSFER","EXTERNAL"))pay(t,kind,a,1,null,400);
        pay(t,"TRANSFER",a,1,a,400);pay(t,"EXTERNAL",a,1,UUID.randomUUID().toString(),400);
        assertEquals(0,balance(a).signum());pay(t,"DEPOSIT",a,"100000.00",null,200);pay(t,"WITHDRAWAL",a,"100000.00",null,200);
        pay(t,"WITHDRAWAL",a,"0.01",null,409);assertEquals(0,balance(a).signum());invariant();
    }
    @Test void duplicateConcurrencyAndConflictingKeys() throws Exception {
        String t=register(),a=account(t),key=UUID.randomUUID().toString();var gate=new CyclicBarrier(8);var tasks=new ArrayList<Future<String>>();
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            for(int i=0;i<8;i++)tasks.add(workers.submit(()->{gate.await();return field(pay(t,"DEPOSIT",a,10,null,200,key),"id");}));
            var ids=new HashSet<String>();for(var task:tasks)ids.add(task.get(30,TimeUnit.SECONDS));assertEquals(1,ids.size());
        }
        pay(t,"DEPOSIT",a,11,null,409,key);pay(t,"WITHDRAWAL",a,10,null,409,key);assertEquals(0,BigDecimal.TEN.compareTo(balance(a)));invariant();
    }
    @Test void opposingTransfersAndCompensationRace() throws Exception {
        String t=register(),a=account(t),b=account(t);pay(t,"DEPOSIT",a,100,null,200);pay(t,"DEPOSIT",b,100,null,200);
        var gate=new CyclicBarrier(12);var tasks=new ArrayList<Future<?>>();
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            for(int i=0;i<12;i++){boolean forward=i%2==0;tasks.add(workers.submit(()->{gate.await();pay(t,"TRANSFER",forward?a:b,10,forward?b:a,200);return null;}));}
            for(var task:tasks)task.get(30,TimeUnit.SECONDS);
        }
        assertEquals(0,new BigDecimal("100").compareTo(balance(a)));assertEquals(balance(a),balance(b));
        String id=field(pay(t,"WITHDRAWAL",a,10,null,200),"id");var start=new CyclicBarrier(2);
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var one=workers.submit(()->{start.await();return raw("payments/"+id+"/refund",t,null);});
            var two=workers.submit(()->{start.await();return raw("payments/"+id+"/reverse",t,null);});
            assertEquals(Set.of(200,409),Set.of(one.get(30,TimeUnit.SECONDS).statusCode(),two.get(30,TimeUnit.SECONDS).statusCode()));
        }assertEquals(0,new BigDecimal("100").compareTo(balance(a)));invariant();
    }
    private HttpResponse<String> raw(String path,String token,String cookie)throws Exception{
        var r=HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/"+path)).timeout(Duration.ofSeconds(20));
        if(token!=null)r.header("Authorization","Bearer "+token);if(cookie!=null)r.header("Cookie",cookie);
        r.header("Idempotency-Key",UUID.randomUUID().toString());return client.send(r.POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
    }
    @Test void failedReversalRollsBackEverything()throws Exception{
        String t=register(),a=account(t),id=field(pay(t,"DEPOSIT",a,10,null,200),"id");pay(t,"WITHDRAWAL",a,10,null,200);
        var counts=db.queryForMap("select (select count(*) from audit) a,(select count(*) from payments) p,(select count(*) from notifications) n");
        call("payments/"+id+"/reverse",t,Map.of(),409,"Idempotency-Key",UUID.randomUUID().toString());
        assertEquals("POSTED",db.queryForObject("select status from payments where id=?",String.class,UUID.fromString(id)));
        assertEquals(counts,db.queryForMap("select (select count(*) from audit) a,(select count(*) from payments) p,(select count(*) from notifications) n"));invariant();
    }
    @Test void crossCustomerAndStaffAccess()throws Exception{
        String t=register(),o=register(),a=account(t),b=account(o);
        String beneficiary=field(call("beneficiaries",t,Map.of("name","Private","destination","PRIVATE"),200),"id");
        pay(o,"EXTERNAL",b,1,beneficiary,400);pay(o,"WITHDRAWAL",a,1,null,400);
        String id=field(pay(t,"DEPOSIT",a,20,null,200),"id");call("payments/"+id+"/refund",o,Map.of(),400,"Idempotency-Key",UUID.randomUUID().toString());
        for(String path:List.of("payments","statement","notifications"))assertFalse(call(path,o,null,200).body().contains(id));
        assertFalse(call("beneficiaries",o,null,200).body().contains(beneficiary));
        String transfer=field(pay(t,"TRANSFER",a,5,b,200),"id");assertTrue(call("payments",o,null,200).body().contains(transfer));
        call("payments/"+transfer+"/reverse",t,Map.of(),409,"Idempotency-Key",UUID.randomUUID().toString());call("ops",t,null,403);
        for(String role:List.of("ADMIN","COMPLIANCE")){
            String email=UUID.randomUUID()+"@example.org";var credentials=Map.of("email",email,"password","test-password-123");call("auth/register",null,credentials,200);
            db.update("update users set role=? where email=?",role,email);String staff=field(call("auth/login",null,credentials,200),"accessToken");call("ops",staff,null,200);
            call("ops/analysis",staff,Map.of("question","Summarize transfers"),200);
            for(String path:List.of("accounts","payments","beneficiaries","schedules","statement","notifications"))call(path,staff,null,403);
        }invariant();
    }
    @Test void concurrentRefreshReplayRevokesWinner()throws Exception{
        String original=cookie(call("auth/register",null,Map.of("email",UUID.randomUUID()+"@example.org","password","test-password-123"),200));var gate=new CyclicBarrier(2);
        try(var workers=Executors.newVirtualThreadPerTaskExecutor()){
            var one=workers.submit(()->{gate.await();return raw("auth/refresh",null,original);});var two=workers.submit(()->{gate.await();return raw("auth/refresh",null,original);});
            var responses=List.of(one.get(30,TimeUnit.SECONDS),two.get(30,TimeUnit.SECONDS));assertEquals(Set.of(200,401),new HashSet<>(responses.stream().map(HttpResponse::statusCode).toList()));
            var winner=responses.stream().filter(r->r.statusCode()==200).findFirst().orElseThrow();call("auth/refresh",null,Map.of(),401,"Cookie",cookie(winner));
        }
    }
    @Test void scheduleFailureAndCancellationStates()throws Exception{
        String t=register(),o=register(),a=account(t),b=account(t);
        var plan=Map.of("accountId",a,"targetId",b,"amount",10,"frequency","ONCE","nextRun",java.time.Instant.now().plusSeconds(3600).toString());
        UUID failed=UUID.fromString(field(call("schedules",t,plan,200),"id"));db.update("update schedules set next_run=now() where id=?",failed);runner.runDue();
        assertEquals("FAILED",db.queryForObject("select status from schedules where id=?",String.class,failed));delete(t,failed,409);delete(o,failed,400);
        UUID cancelled=UUID.fromString(field(call("schedules",t,plan,200),"id"));delete(o,cancelled,400);delete(t,cancelled,204);delete(t,cancelled,409);
        pay(t,"DEPOSIT",a,50,null,200);db.update("update schedules set next_run=now() where id in (?,?)",failed,cancelled);runner.runDue();
        assertEquals(0,new BigDecimal("50").compareTo(balance(a)));assertEquals(0,balance(b).signum());invariant();
    }
    @Test void dailyAndWeeklySchedulesAdvanceWithoutCatchupBursts() throws Exception {
        String token=register(), source=account(token), target=account(token);
        pay(token,"DEPOSIT",source,100,null,200);
        for (String frequency : List.of("DAILY","WEEKLY")) {
            long interval=frequency.equals("DAILY")?86400:604800;
            var plan=Map.of("accountId",source,"targetId",target,"amount",10,"frequency",frequency,
                    "nextRun",java.time.Instant.now().plusSeconds(600).toString());
            UUID id=UUID.fromString(field(call("schedules",token,plan,200),"id"));
            var before=java.time.Instant.now();
            tx.executeWithoutResult(status -> {
                db.update("update schedules set next_run=? where id=?",
                        java.sql.Timestamp.from(before.minusSeconds(interval*4+120)),id);
                runner.runDue();
            });
            runner.runDue();
            assertEquals("ACTIVE",db.queryForObject("select status from schedules where id=?",String.class,id));
            var next=db.queryForObject("select next_run from schedules where id=?",java.sql.Timestamp.class,id).toInstant();
            assertTrue(next.isAfter(before));
            assertTrue(next.isBefore(before.plusSeconds(interval)));
            assertEquals(1,db.queryForObject("select count(*) from payments where reference=?",Integer.class,
                    "Scheduled transfer "+id));
            delete(token,id,204);
        }
        assertEquals(0,new BigDecimal("80").compareTo(balance(source)));
        assertEquals(0,new BigDecimal("20").compareTo(balance(target)));
        invariant();
    }

    private void delete(String t,UUID id,int expected)throws Exception{
        var r=client.send(HttpRequest.newBuilder(URI.create("http://localhost:"+port+"/api/schedules/"+id)).header("Authorization","Bearer "+t).DELETE().build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,r.statusCode(),r.body());
    }
}
