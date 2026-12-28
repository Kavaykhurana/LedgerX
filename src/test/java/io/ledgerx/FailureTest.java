package io.ledgerx;

import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.mock.web.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class FailureTest {
    @Test void localComplianceFiltersAndSumsAlerts() {
        var result = new Compliance("").analyze("Summarize transfers",List.of(
                Map.of("kind","DEPOSIT","amount",50000,"status","POSTED"),
                Map.of("kind","TRANSFER","amount",70000,"status","POSTED")));
        assertEquals("Local rules",result.get("source"));
        assertTrue(result.get("summary").toString().contains("70000"));
        assertEquals(1,((List<?>)result.get("indicators")).size());
    }

    @Test void localComplianceHandlesAllPaymentAndStatusCategories() {
        List<Map<String,Object>> alerts = new ArrayList<>();
        for (String kind : List.of("DEPOSIT","WITHDRAWAL","TRANSFER","EXTERNAL"))
            for (String status : List.of("POSTED","REFUNDED","REVERSED"))
                alerts.add(Map.of("kind",kind,"status",status,"amount",50000));
        var result = new Compliance("").analyze("Review all activity", alerts);
        assertTrue(result.get("summary").toString().startsWith("12 matching"));
        assertEquals(10, ((List<?>)result.get("indicators")).size());
        assertTrue(result.get("indicators").toString().contains("additional categories"));
    }

    @Test void consumerPropagatesDatabaseFailureForRetry() {
        var ledger = mock(Ledger.class);
        var listener = new PaymentEvents(null,null,ledger);
        String id = UUID.randomUUID().toString();
        doThrow(new DataAccessResourceFailureException("offline")).doNothing().when(ledger).consume(id);
        assertThrows(DataAccessResourceFailureException.class,() -> listener.receive(id));
        listener.receive(id);
        verify(ledger,times(2)).consume(id);
    }

    @Test @SuppressWarnings("unchecked")
    void brokerFailureLeavesOutboxPending() {
        var db = mock(JdbcTemplate.class);
        KafkaTemplate<String,String> kafka = mock(KafkaTemplate.class);
        UUID id = UUID.randomUUID();
        when(db.queryForList(anyString(),eq(UUID.class))).thenReturn(List.of(id));
        when(kafka.send(PaymentEvents.TOPIC,id.toString(),id.toString()))
                .thenReturn(CompletableFuture.failedFuture(new TimeoutException()));
        assertThrows(ExecutionException.class,() -> new PaymentEvents(db,kafka,null).relay());
        verify(db).queryForList(anyString(),eq(UUID.class));
        verifyNoMoreInteractions(db);
    }

    @Test void loginThrottleSeparatesAddresses() throws Exception {
        var limits = new Security.Limits(null);
        var request = new MockHttpServletRequest();
        request.setServletPath("/api/auth/login");
        var response = new MockHttpServletResponse();
        for (int i=0;i<61 && response.getStatus()==200;i++)
            limits.doFilterInternal(request,response,new MockFilterChain());
        assertEquals(429,response.getStatus());
        request.setRemoteAddr("192.0.2.10");
        var fresh = new MockHttpServletResponse();
        limits.doFilterInternal(request,fresh,new MockFilterChain());
        assertEquals(200,fresh.getStatus());
    }
}
