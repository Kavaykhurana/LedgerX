package io.ledgerx;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

@Service
public class Ledger {
    private final JdbcTemplate db;
    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    @Value("${ledger.events:false}") private boolean events;
    @Value("${ledger.redis:false}") private boolean cache;

    public Ledger(JdbcTemplate db, StringRedisTemplate redis, ObjectMapper json) {
        this.db = db;
        this.redis = redis;
        this.json = json;
    }

    private static final String PAYMENT = """
        select id,kind,account_id as "accountId",target_id as "targetId",amount,
               created_at as "createdAt",status,reference,original_id as "originalId"
        from payments where user_id=? and
        """;

    @Transactional
    public Map<String,Object> post(UUID user, UUID key, String kind, UUID accountId, UUID targetId,
                                   BigDecimal amount, String reference, UUID originalId) {
        if (user == null || key == null || kind == null) throw new IllegalArgumentException("Missing payment details");
        boolean undo = Set.of("REVERSE","REFUND").contains(kind);
        if (undo != (originalId != null)) throw new IllegalArgumentException("Invalid original payment");
        if (reference != null) reference = reference.strip();
        if (reference != null && reference.length() > 140) throw new IllegalArgumentException("Reference too long");
        if (!undo) {
            if (!Set.of("DEPOSIT","WITHDRAWAL","TRANSFER","EXTERNAL").contains(kind) || accountId == null ||
                Set.of("TRANSFER","EXTERNAL").contains(kind) != (targetId != null) || accountId.equals(targetId))
                throw new IllegalArgumentException("Invalid payment accounts or kind");
            if (amount == null || amount.signum() <= 0 || amount.scale() > 2 || amount.compareTo(BigDecimal.valueOf(100000)) > 0)
                throw new IllegalArgumentException("Enter ₹0.01 to ₹100,000 with up to two decimal places");
        }
        // READ COMMITTED sees the winner's payment after a concurrent retry waits here.
        db.queryForObject("select pg_advisory_xact_lock(1,?)", Object.class, Objects.hash(user,key));
        var prior = db.queryForList(PAYMENT + "idempotency_key=?",user,key);
        if (!prior.isEmpty()) {
            var p = prior.getFirst();
            if (!kind.equals(p.get("kind")) || !Objects.equals(originalId,p.get("originalId")) ||
                (!undo && (!accountId.equals(p.get("accountId")) || !Objects.equals(targetId,p.get("targetId")) ||
                amount.compareTo((BigDecimal)p.get("amount")) != 0 || !Objects.equals(reference,p.get("reference")))))
                throw new IllegalStateException("Key already used for another payment");
            return p;
        }
        UUID debit, credit;
        if (undo) {
            var originals = db.queryForList(PAYMENT + "id=? and original_id is null for update",user,originalId);
            if (originals.isEmpty()) throw new IllegalArgumentException("Original payment unavailable");
            var p = originals.getFirst();
            if (!"POSTED".equals(p.get("status"))) throw new IllegalStateException("Already compensated");
            accountId = (UUID)p.get("accountId");
            targetId = null;
            amount = (BigDecimal)p.get("amount");
            reference = kind + " " + originalId;
            debit = db.queryForObject("select account_id from postings where payment_id=? and amount>0",UUID.class,originalId);
            credit = db.queryForObject("select account_id from postings where payment_id=? and amount<0",UUID.class,originalId);
            db.update("update payments set status=? where id=?",kind.equals("REFUND")?"REFUNDED":"REVERSED",originalId);
        } else {
            debit = kind.equals("DEPOSIT") ? null : accountId;
            credit = kind.equals("DEPOSIT") ? accountId : kind.equals("TRANSFER") ? targetId : null;
        }
        var owners = new HashMap<UUID,UUID>();
        db.query("select id,user_id from accounts where id in (?,?) order by id for no key update",
            rs -> { owners.put(rs.getObject(1,UUID.class),rs.getObject(2,UUID.class)); }, debit,credit);
        if (!user.equals(owners.get(accountId)) || (credit != null && !owners.containsKey(credit)))
            throw new IllegalArgumentException("Account unavailable");
        if (undo && debit != null && !user.equals(owners.get(debit)))
            throw new IllegalStateException("Transfers to another customer cannot be recalled");
        if (debit != null && db.update("update accounts set balance=balance-?,version=version+1 where id=? and balance>=?",
                amount,debit,amount) != 1) throw new IllegalStateException("Insufficient funds");
        if (credit != null) db.update("update accounts set balance=balance+?,version=version+1 where id=?",amount,credit);

        UUID id = UUID.randomUUID();
        db.update("""
            insert into payments(id,user_id,idempotency_key,kind,account_id,target_id,amount,reference,original_id)
            values(?,?,?,?,?,?,?,?,?)
            """,id,user,key,kind,accountId,targetId,amount,reference,originalId);
        db.update("insert into postings(payment_id,account_id,amount) values(?,?,?),(?,?,?)",
            id,debit,amount.negate(),id,credit,amount);
        if (events) db.update("insert into outbox(payment_id) values(?)",id);
        else consume(id.toString());
        audit(user,kind+" "+id);
        return db.queryForMap(PAYMENT+"id=?",user,id);
    }

    @Transactional
    public void audit(UUID user, String action) {
        // One serialized tail per chain. Acquire last, immediately before commit.
        db.queryForObject("select pg_advisory_xact_lock(2,0)",Object.class);
        db.update("""
            insert into audit(user_id,action,created_at,digest)
            select ?,?,stamp,audit_hash((select digest from audit order by id desc limit 1),?,?,stamp)
            from (select clock_timestamp() stamp) t
            """,user,action,user,action);
    }

    public long discrepancies() {
        return db.queryForObject("""
            select count(*) from accounts a left join
              (select account_id,sum(amount) total from postings group by account_id) p on p.account_id=a.id
            where a.balance<>coalesce(p.total,0)
            """,Long.class);
    }

    @Transactional
    public void consume(String paymentId) {
        UUID id = UUID.fromString(paymentId);
        String kind = db.queryForObject("select kind from payments where id=?",String.class,id);
        db.update("""
            insert into notifications(user_id,payment_id,message)
            select a.user_id,p.payment_id,? || case when sum(p.amount)>0 then ' credited ₹'
                when sum(p.amount)<0 then ' debited ₹' else ' between your accounts ₹' end || max(abs(p.amount))::text
            from postings p join accounts a on a.id=p.account_id where payment_id=?
            group by a.user_id,p.payment_id on conflict(payment_id,user_id) do nothing
            """,kind,id);
    }

    public List<Map<String,Object>> notifications(UUID user) {
        String key = "ledger:notifications:"+user;
        if (cache) {
            try {
                String hit = redis.opsForValue().get(key);
                if (hit != null) return json.readValue(hit,new TypeReference<List<Map<String,Object>>>() {});
            } catch (RuntimeException ex) {
                LoggerFactory.getLogger(Ledger.class).warn("Notification cache unavailable");
            }
        }
        var rows = db.queryForList("""
            select id,message,created_at as "createdAt" from notifications
            where user_id=? order by created_at desc limit 50
            """,user);
        if (cache) {
            try {
                redis.opsForValue().set(key,json.writeValueAsString(rows),Duration.ofSeconds(3));
            } catch (RuntimeException ex) {
                LoggerFactory.getLogger(Ledger.class).warn("Notification cache write failed");
            }
        }
        return rows;
    }
}
