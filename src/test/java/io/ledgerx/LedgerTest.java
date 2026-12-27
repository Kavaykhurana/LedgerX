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
class LedgerTest {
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

    @Test void demoSessionsHaveIndependentBalancedLedgers() throws Exception {
        String first = field(call("auth/demo", null, Map.of(), 200), "accessToken");
        String second = field(call("auth/demo", null, Map.of(), 200), "accessToken");
        var accounts = mapper.readTree(call("accounts", first, null, 200).body());
        assertEquals(3, accounts.size());
        String account = accounts.get(0).get("id").asString();
        assertFalse(call("accounts", second, null, 200).body().contains(account));
        call("payments", second, Map.of("kind","WITHDRAWAL","accountId",account,"amount",10),
                400,"Idempotency-Key",UUID.randomUUID().toString());
        assertEquals(16, mapper.readTree(call("payments",first,null,200).body()).size());
        assertEquals(0,ledger.discrepancies());
    }

    @Test void rotationRevokesDescendantsAndRejectsCrossOrigin() throws Exception {
        var credentials = Map.of("email",UUID.randomUUID()+"@example.org","password",UUID.randomUUID().toString());
        var initial = call("auth/register",null,credentials,200);
        String first = cookie(initial);
        call("auth/refresh",null,Map.of(),403,"Cookie",first,"Origin","https://unrelated.example");
        String next = cookie(call("auth/refresh",null,Map.of(),200,"Cookie",first));
        assertNotEquals(first,next);
        call("auth/refresh",null,Map.of(),401,"Cookie",first);
        call("auth/refresh",null,Map.of(),401,"Cookie",next);
        String latest = cookie(call("auth/login",null,credentials,200));
        call("auth/logout",null,Map.of(),204,"Cookie",latest);
        call("auth/refresh",null,Map.of(),401,"Cookie",latest);
    }

    @Test void roleAndResourceAuthorization() throws Exception {
        call("accounts",null,null,401);
        call("accounts","invalid",null,401);
        var credentials = Map.of("email",UUID.randomUUID()+"@example.org","password",UUID.randomUUID().toString());
        String owner = field(call("auth/register",null,credentials,200),"accessToken");
        call("ops",owner,null,403);
        String account = field(call("accounts",owner,Map.of("name","Checking"),200),"id");
        var other = Map.of("email",UUID.randomUUID()+"@example.org","password",UUID.randomUUID().toString());
        String outsider = field(call("auth/register",null,other,200),"accessToken");
        assertEquals("[]",call("accounts",outsider,null,200).body());
        var deposit = Map.of("accountId",account,"kind","DEPOSIT","amount",55);
        String key = UUID.randomUUID().toString();
        call("payments",outsider,deposit,400,"Idempotency-Key",key);
        String id = field(call("payments",owner,deposit,200,"Idempotency-Key",key),"id");
        assertEquals(id,field(call("payments",owner,deposit,200,"Idempotency-Key",key),"id"));
        call("payments/"+id+"/reverse",outsider,Map.of(),400,"Idempotency-Key",UUID.randomUUID().toString());
        String target = field(call("accounts",outsider,Map.of("name","Recipient"),200),"id");
        var transfer = Map.of("accountId",account,"kind","TRANSFER","amount",10,"targetId",target);
        String payment = field(call("payments",owner,transfer,200,"Idempotency-Key",UUID.randomUUID().toString()),"id");
        for (String action : List.of("reverse","refund"))
            call("payments/"+payment+"/"+action,owner,Map.of(),409,"Idempotency-Key",UUID.randomUUID().toString());
        assertEquals("POSTED",db.queryForObject("select status from payments where id=?",String.class,UUID.fromString(payment)));
        assertEquals(10,db.queryForObject("select balance from accounts where id=?",Integer.class,UUID.fromString(target)));
        call("statement",owner,null,200);
        var question = Map.of("question","Summarize deposits");
        call("ops/analysis",owner,question,403);
        for (String role : List.of("ADMIN","COMPLIANCE")) {
            db.update("update users set role=? where email=?",role,other.get("email"));
            String staff = field(call("auth/login",null,other,200),"accessToken");
            call("ops",staff,null,200);
            assertEquals("Local rules",field(call("ops/analysis",staff,question,200),"source"));
            call("accounts",staff,null,403);
        }
    }

    @Test void scheduledTransferRunsOnlyOnce() throws Exception {
        String jwt = field(call("auth/register",null,Map.of("email",UUID.randomUUID()+"@example.org",
                "password",UUID.randomUUID().toString()),200),"accessToken");
        String from = field(call("accounts",jwt,Map.of("name","Source"),200),"id");
        String to = field(call("accounts",jwt,Map.of("name","Target"),200),"id");
        call("payments",jwt,Map.of("accountId",from,"kind","DEPOSIT","amount",100),200,
                "Idempotency-Key",UUID.randomUUID().toString());
        var plan = Map.of("accountId",from,"targetId",to,"amount",15,"frequency","ONCE",
                "nextRun",java.time.Instant.now().plusSeconds(600).toString());
        UUID id = UUID.fromString(field(call("schedules",jwt,plan,200),"id"));
        tx.executeWithoutResult(status -> {
            db.update("update schedules set next_run=now() where id=?",id);
            runner.runDue();
        });
        runner.runDue();
        assertEquals("COMPLETED",db.queryForObject("select status from schedules where id=?",String.class,id));
        assertEquals(15,db.queryForObject("select balance from accounts where id=?",Integer.class,UUID.fromString(to)));
        assertEquals(85,db.queryForObject("select balance from accounts where id=?",Integer.class,UUID.fromString(from)));
    }

    @Test void simultaneousTransfersPreserveMoneyAndReplayIsHarmless() throws Exception {
        UUID user = UUID.randomUUID(), from = UUID.randomUUID(), to = UUID.randomUUID();
        db.update("insert into users(id,email) values(?,?)",user,user+"@example.org");
        db.update("insert into accounts(id,user_id,name) values (?,?,'A'),(?,?,'B')",from,user,to,user);
        var seed = ledger.post(user,UUID.randomUUID(),"DEPOSIT",from,null,BigDecimal.TEN,null,null);
        ledger.consume(seed.get("id").toString());
        assertEquals(1,db.queryForObject("select count(*) from notifications where payment_id=?",Integer.class,seed.get("id")));
        var gate = new CyclicBarrier(12);
        var tasks = new ArrayList<Future<Boolean>>();
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i=0;i<12;i++) tasks.add(workers.submit(() -> {
                gate.await(10,TimeUnit.SECONDS);
                try {
                    ledger.post(user,UUID.randomUUID(),"TRANSFER",from,to,BigDecimal.ONE,null,null);
                    return true;
                } catch (IllegalStateException e) {
                    assertEquals("Insufficient funds",e.getMessage());
                    return false;
                }
            }));
            int succeeded = 0;
            for (var task : tasks) if (task.get(30,TimeUnit.SECONDS)) succeeded++;
            assertEquals(10,succeeded);
        }
        assertEquals(0,db.queryForObject("select balance from accounts where id=?",Integer.class,from));
        assertEquals(10,db.queryForObject("select balance from accounts where id=?",Integer.class,to));
        assertEquals(0,db.queryForObject("select count(*) from (select payment_id from postings group by payment_id having sum(amount)<>0 or count(*)<>2) s",Integer.class));
        assertEquals(0,ledger.discrepancies());
        assertThrows(DataAccessException.class,() -> tx.executeWithoutResult(status -> {
            db.update("update accounts set balance=1 where id=?",from);
            assertEquals(1,ledger.discrepancies());
            db.update("delete from postings where payment_id=?",seed.get("id"));
        }));
        assertEquals(0,ledger.discrepancies());
        assertEquals(0,db.queryForObject("select count(*) from audit_violations",Integer.class));
    }
}
