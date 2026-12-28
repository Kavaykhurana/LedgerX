package io.ledgerx;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.security.Principal;
import java.time.Instant;
import java.util.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class BankApi {
    private final JdbcTemplate db;
    private final Ledger ledger;
    private final Schedules schedules;
    private final Compliance compliance;

    private static UUID user(Principal p) {
        return UUID.fromString(p.getName());
    }

    record Account(@NotBlank @Size(max=80) String name) {}
    record Beneficiary(@NotBlank @Size(max=80) String name, @NotBlank @Size(max=120) String destination) {}
    record Payment(@NotNull @Pattern(regexp="DEPOSIT|WITHDRAWAL|TRANSFER|EXTERNAL") String kind,
                   @NotNull UUID accountId, UUID targetId,
                   @NotNull @DecimalMin("0.01") @DecimalMax("100000") @Digits(integer=6,fraction=2) BigDecimal amount,
                   @Size(max=140) String reference) {}
    record Plan(@NotNull UUID accountId, @NotNull UUID targetId,
                @NotNull @DecimalMin("0.01") @DecimalMax("100000") @Digits(integer=6,fraction=2) BigDecimal amount,
                @NotNull @Future Instant nextRun, @NotNull @Pattern(regexp="ONCE|DAILY|WEEKLY") String frequency) {}
    record Question(@NotBlank @Size(max=500) String question) {}

    @GetMapping("/accounts")
    public List<Map<String,Object>> accounts(Principal p) {
        return db.queryForList("select id,name,balance from accounts where user_id=? order by name,id", user(p));
    }

    @PostMapping("/accounts")
    @Transactional
    public Map<String,Object> open(Principal p, @Valid @RequestBody Account request) {
        UUID id = UUID.randomUUID();
        var result = db.queryForMap("insert into accounts(id,user_id,name) values(?,?,?) returning id,name,balance",
                id, user(p), request.name.strip());
        ledger.audit(user(p), "ACCOUNT_OPENED " + id);
        return result;
    }

    @GetMapping("/beneficiaries")
    public List<Map<String,Object>> beneficiaries(Principal p) {
        return db.queryForList("select id,name,destination from beneficiaries where user_id=? order by name,id", user(p));
    }

    @PostMapping("/beneficiaries")
    @Transactional
    public Map<String,Object> add(Principal p, @Valid @RequestBody Beneficiary b) {
        UUID id = UUID.randomUUID();
        int added = db.update("insert into beneficiaries values(?,?,?,?) on conflict do nothing",
                id, user(p), b.name.strip(), b.destination.strip());
        if (added == 0) throw new IllegalStateException("Destination already saved");
        ledger.audit(user(p), "BENEFICIARY_ADDED " + id);
        return Map.of("id",id,"name",b.name.strip(),"destination",b.destination.strip());
    }

    @PostMapping("/payments")
    public Map<String,Object> post(Principal p, @RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Payment r) {
        boolean targeted = r.kind.equals("TRANSFER") || r.kind.equals("EXTERNAL");
        if (targeted != (r.targetId != null)) throw new IllegalArgumentException("Invalid payment destination");
        if (r.kind.equals("EXTERNAL") && !db.queryForObject(
                "select exists(select from beneficiaries where id=? and user_id=?)", Boolean.class, r.targetId,user(p)))
            throw new IllegalArgumentException("Unknown beneficiary");
        return ledger.post(user(p),key,r.kind,r.accountId,r.targetId,r.amount,r.reference,null);
    }

    @PostMapping("/payments/{id}/{action:reverse|refund}")
    public Map<String,Object> compensate(Principal p, @RequestHeader("Idempotency-Key") UUID key,
                                          @PathVariable UUID id, @PathVariable String action) {
        return ledger.post(user(p),key,action.toUpperCase(Locale.ROOT),null,null,null,null,id);
    }

    private static final String HISTORY = """
        select p.id,p.kind,p.account_id as "accountId",coalesce(p.target_id,(select original.target_id from payments original where original.id=p.original_id)) as "targetId",
               (select original.kind from payments original where original.id=p.original_id) as "originalKind",p.amount,
               p.created_at as "createdAt",p.status,p.reference from payments p
        """;

    @GetMapping("/payments")
    public List<Map<String,Object>> history(Principal p) {
        return db.queryForList(HISTORY + """
            where p.user_id=? or (p.kind='TRANSFER' and p.target_id in (select id from accounts where user_id=?))
            order by p.created_at desc,p.id desc
            """, user(p),user(p));
    }

    @GetMapping(value="/statement", produces="text/csv")
    public ResponseEntity<String> statement(Principal p) {
        var csv = new StringBuilder("Timestamp,Payment,Account,Kind,Amount (INR),Status\r\n");
        db.query("""
            select p.created_at,p.id,l.account_id,p.kind,l.amount,p.status
            from accounts a join postings l on l.account_id=a.id join payments p on p.id=l.payment_id
            where a.user_id=? order by p.created_at,p.id,l.account_id
            """, (org.springframework.jdbc.core.RowCallbackHandler) row -> {
            csv.append(row.getTimestamp(1).toInstant());
            for (int i=2;i<=6;i++) csv.append(',').append(row.getString(i));
            csv.append("\r\n");
        }, user(p));
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=ledgerx.csv").body(csv.toString());
    }

    @GetMapping("/notifications")
    public List<Map<String,Object>> notifications(Principal p) {
        return ledger.notifications(user(p));
    }

    @GetMapping("/schedules")
    public List<Schedule> schedules(Principal p) {
        return schedules.findByUserIdOrderByNextRun(user(p));
    }

    @Transactional
    @PostMapping("/schedules")
    public Schedule create(Principal p, @Valid @RequestBody Plan plan) {
        if (plan.accountId.equals(plan.targetId) || !db.queryForObject("""
                select exists(select from accounts where id=? and user_id=?)
                   and exists(select from accounts where id=?)
                """, Boolean.class,plan.accountId,user(p),plan.targetId))
            throw new IllegalArgumentException("Invalid transfer accounts");
        Schedule s = schedules.save(new Schedule(user(p),plan.accountId,plan.targetId,plan.amount,plan.nextRun,plan.frequency));
        ledger.audit(user(p),"SCHEDULE_CREATED " + s.getId());
        return s;
    }

    @Transactional
    @DeleteMapping("/schedules/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(Principal p, @PathVariable UUID id) {
        schedules.findByIdAndUserId(id,user(p)).orElseThrow(() -> new IllegalArgumentException("Unknown schedule")).cancel();
        schedules.flush();
        ledger.audit(user(p),"SCHEDULE_CANCELLED " + id);
    }

    private List<Map<String,Object>> alerts() {
        return db.queryForList(HISTORY + "where amount>=50000 order by created_at desc limit 50");
    }

    @GetMapping("/ops")
    public Map<String,Object> overview() {
        var stats = db.queryForMap("""
            select (select count(*) from users) as users,(select count(*) from accounts) as accounts,
                   (select count(*) from payments) as payments
            """);
        stats.put("alerts", alerts());
        stats.put("discrepancies", ledger.discrepancies());
        stats.put("audit", db.queryForList("""
            select action, created_at as "createdAt" from audit order by id desc limit 50
            """));
        return stats;
    }

    @PostMapping("/ops/analysis")
    public Map<String,Object> analysis(Principal p, @Valid @RequestBody Question q) {
        ledger.audit(user(p),"COMPLIANCE_ANALYSIS");
        return compliance.analyze(q.question,alerts());
    }
}
