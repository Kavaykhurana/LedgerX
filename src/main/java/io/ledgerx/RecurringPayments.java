package io.ledgerx;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@RequiredArgsConstructor
class RecurringPayments {
    private final Schedules schedules;
    private final Ledger ledger;
    private final TransactionTemplate tx;

    @Scheduled(fixedDelay=5000)
    void runDue() {
        for (int i=0; i<50; i++) {
            try {
                boolean processed = Boolean.TRUE.equals(tx.execute(transaction -> {
                    var due = schedules.claim();
                    if (due.isEmpty()) return false;
                    Schedule s = due.get();
                    String occurrence = s.getId() + "/" + s.getNextRun();
                    UUID key = UUID.nameUUIDFromBytes(occurrence.getBytes(StandardCharsets.UTF_8));
                    try {
                        ledger.post(s.userId, key, "TRANSFER", s.getAccountId(), s.getTargetId(),
                                s.getAmount(), "Scheduled transfer " + s.getId(), null);
                        s.advance();
                    } catch (IllegalStateException | IllegalArgumentException rejected) {
                        transaction.setRollbackOnly();
                        throw new Rejected(s, rejected);
                    }
                    return true;
                }));
                if (!processed) break;
            } catch (Rejected rejected) {
                Schedule s = rejected.schedule;
                tx.executeWithoutResult(transaction -> {
                    if (schedules.fail(s.getId(), s.getNextRun()) == 1)
                        ledger.audit(s.userId, "SCHEDULE_FAILED " + s.getId());
                });
            }
        }
    }

    private static class Rejected extends RuntimeException {
        final Schedule schedule;
        Rejected(Schedule schedule, RuntimeException cause) {
            super(cause);
            this.schedule = schedule;
        }
    }
}
