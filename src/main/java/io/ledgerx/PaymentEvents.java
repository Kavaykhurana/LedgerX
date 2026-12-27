package io.ledgerx;

import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name="ledger.events", havingValue="true")
public class PaymentEvents {
    static final String TOPIC = "ledger.payments";
    private final JdbcTemplate db;
    private final KafkaTemplate<String,String> kafka;
    private final Ledger ledger;

    public PaymentEvents(JdbcTemplate db, KafkaTemplate<String,String> kafka, Ledger ledger) {
        this.db = db;
        this.kafka = kafka;
        this.ledger = ledger;
    }

    @Bean NewTopic paymentsTopic() { return TopicBuilder.name(TOPIC).partitions(3).replicas(1).build(); }
    @Bean NewTopic deadLetters() { return TopicBuilder.name(TOPIC+".DLT").partitions(3).replicas(1).build(); }

    @Bean
    DefaultErrorHandler paymentErrorHandler() {
        var recoverer = new DeadLetterPublishingRecoverer(kafka,
            (record, error) -> new TopicPartition(TOPIC+".DLT",record.partition()));
        recoverer.setFailIfSendResultIsError(true);
        return new DefaultErrorHandler(recoverer,new FixedBackOff(1000,3));
    }

    @Scheduled(fixedDelay=500)
    @Transactional(rollbackFor=Exception.class)
    public void relay() throws Exception {
        var ids = db.queryForList("""
            select payment_id from outbox where sent_at is null
            order by created_at limit 100 for update skip locked
            """,UUID.class);
        // A crash between broker acknowledgement and commit replays the same payment ID.
        var sends = ids.stream().map(id -> kafka.send(TOPIC,id.toString(),id.toString())).toList();
        for (var send : sends) send.get(10,TimeUnit.SECONDS);
        if (!ids.isEmpty()) db.batchUpdate("update outbox set sent_at=clock_timestamp() where payment_id=?",
            ids,100,(ps,id) -> ps.setObject(1,id));
    }

    @KafkaListener(topics=TOPIC,groupId="ledger-notifications",properties="auto.offset.reset=earliest")
    public void receive(String paymentId) {
        ledger.consume(paymentId);
    }
}
