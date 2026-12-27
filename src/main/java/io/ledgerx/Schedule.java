package io.ledgerx;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import lombok.*;
import org.springframework.data.jpa.repository.*;

@Entity
@Table(name="schedules")
@Getter
@NoArgsConstructor(access=AccessLevel.PROTECTED)
class Schedule {
    @Id private UUID id;
    @Getter(AccessLevel.NONE) UUID userId;
    private UUID accountId;
    private UUID targetId;
    @Column(precision=19,scale=2) private BigDecimal amount;
    private Instant nextRun;
    @Column(length=10) private String frequency;
    @Column(length=12) private String status;
    @Version @Getter(AccessLevel.NONE) private long version;

    Schedule(UUID user, UUID account, UUID target, BigDecimal amount, Instant next, String frequency) {
        id = UUID.randomUUID();
        userId = user;
        accountId = account;
        targetId = target;
        this.amount = amount;
        nextRun = next;
        this.frequency = frequency;
        status = "ACTIVE";
    }

    void cancel() {
        if (!"ACTIVE".equals(status)) throw new IllegalStateException("Schedule is no longer active");
        status = "CANCELLED";
    }

    void advance() {
        if ("ONCE".equals(frequency)) {
            status = "COMPLETED";
            return;
        }
        // Skip missed intervals after downtime to avoid a burst of catch-up withdrawals.
        long interval = "DAILY".equals(frequency) ? 86400L : 604800L;
        long elapsed = Math.max(0, Instant.now().getEpochSecond() - nextRun.getEpochSecond());
        nextRun = nextRun.plusSeconds((elapsed / interval + 1) * interval);
    }
}

interface Schedules extends JpaRepository<Schedule, UUID> {
    List<Schedule> findByUserIdOrderByNextRun(UUID userId);
    Optional<Schedule> findByIdAndUserId(UUID id, UUID userId);

    @Query(value="""
        select * from schedules where status='ACTIVE' and next_run<=now()
        order by next_run,id limit 1 for update skip locked
        """, nativeQuery=true)
    Optional<Schedule> claim();

    @Modifying
    @Query("update Schedule s set s.status='FAILED', s.version=s.version+1 where s.id=?1 and s.status='ACTIVE' and s.nextRun=?2")
    int fail(UUID id, Instant due);
}
