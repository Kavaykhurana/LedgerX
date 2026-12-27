package io.ledgerx;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class Demo {
    private final JdbcTemplate db;
    private final Ledger ledger;

    public Demo(JdbcTemplate db, Ledger ledger) {
        this.db = db;
        this.ledger = ledger;
    }

    // Auth creates the customer and session in the same transaction.
    public UUID create() {
        UUID user = UUID.randomUUID();
        db.update("insert into users(id,email) values(?,?)", user, "demo+" + user + "@example.invalid");
        UUID daily = account(user, "Everyday");
        UUID reserve = account(user, "Emergency Fund");
        UUID travel = account(user, "Travel Savings");
        UUID rent = beneficiary(user, "Maple Court Homes", "maplecourt@demo");
        UUID market = beneficiary(user, "Orchard Grocers", "orchard@demo");
        UUID utility = beneficiary(user, "Riverbend Power", "riverbend@demo");
        UUID friend = beneficiary(user, "Ira Sen", "ira.sen@demo");

        post(user, 27, "DEPOSIT", daily, null, "86500", "Salary · Blue Fern Studio");
        post(user, 26, "TRANSFER", daily, reserve, "15000", "Monthly safety cushion");
        post(user, 25, "EXTERNAL", daily, rent, "18500", "Maple Court · Monthly rent");
        post(user, 23, "EXTERNAL", daily, market, "1824.50", "Orchard · Weekly groceries");
        post(user, 21, "WITHDRAWAL", daily, null, "2000", "ATM · Central Market");
        post(user, 19, "TRANSFER", daily, travel, "8000", "Goa trip fund");
        post(user, 17, "EXTERNAL", daily, utility, "1642.75", "Riverbend · Electricity bill");
        post(user, 15, "EXTERNAL", daily, friend, "875", "Ira · Dinner split");
        post(user, 13, "DEPOSIT", daily, null, "4250", "Work travel reimbursement");
        post(user, 11, "EXTERNAL", daily, market, "976.25", "Orchard · Pantry supplies");
        post(user, 9, "TRANSFER", daily, reserve, "2500", "Extra savings");
        post(user, 7, "EXTERNAL", travel, friend, "3250", "Ira · Goa hotel advance");
        post(user, 5, "WITHDRAWAL", daily, null, "1500", "ATM · Station Road");
        post(user, 3, "DEPOSIT", daily, null, "6800", "Freelance illustration fee");
        post(user, 1, "TRANSFER", daily, travel, "3000", "Train ticket savings");
        post(user, 0, "EXTERNAL", daily, market, "643.80", "Orchard · Fresh produce");

        db.update("""
            insert into schedules(id,user_id,account_id,target_id,amount,next_run,frequency,status)
            values (gen_random_uuid(),?,?,?,2500,now()+interval '3 days','ONCE','ACTIVE'),
                   (gen_random_uuid(),?,?,?,5000,now()+interval '8 days','ONCE','ACTIVE')
            """, user, daily, travel, user, daily, reserve);
        return user;
    }

    private UUID account(UUID user, String name) {
        UUID id = UUID.randomUUID();
        db.update("insert into accounts(id,user_id,name) values(?,?,?)", id, user, name);
        return id;
    }

    private UUID beneficiary(UUID user, String name, String destination) {
        UUID id = UUID.randomUUID();
        db.update("insert into beneficiaries(id,user_id,name,destination) values(?,?,?,?)", id, user, name, destination);
        return id;
    }

    private void post(UUID user, int daysAgo, String kind, UUID account, UUID target, String amount, String reference) {
        var payment = ledger.post(user, UUID.randomUUID(), kind, account, target, new BigDecimal(amount), reference, null);
        db.update("update payments set created_at=now()-? * interval '1 day' where id=? and user_id=?",
                daysAgo, payment.get("id"), user);
    }
}
