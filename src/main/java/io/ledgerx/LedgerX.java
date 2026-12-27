package io.ledgerx;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.*;
import org.slf4j.*;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.*;

@EnableScheduling
@SpringBootApplication
public class LedgerX {
    public static void main(String[] args) {
        SpringApplication.run(LedgerX.class,args);
    }
}

@Component
@Order(Integer.MIN_VALUE + 10)
class RequestLog extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(RequestLog.class);
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String id = UUID.randomUUID().toString();
        res.setHeader("X-Correlation-ID",id);
        try (var ignored = MDC.putCloseable("correlationId",id)) {
            chain.doFilter(req,res);
            if (req.getRequestURI().startsWith("/api/"))
                log.info("{} {} {}",req.getMethod(),req.getAttribute(
                    org.springframework.web.servlet.HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE),res.getStatus());
        }
    }
}

@RestControllerAdvice
class ApiErrors {
    @ExceptionHandler({IllegalArgumentException.class,IllegalStateException.class})
    ResponseEntity<?> invalid(RuntimeException ex) {
        return ResponseEntity.status(ex instanceof IllegalArgumentException ? 400 : 409)
                .body(Map.of("message",Objects.toString(ex.getMessage(),"Invalid request")));
    }
    @ExceptionHandler({DataIntegrityViolationException.class,ConcurrencyFailureException.class})
    ResponseEntity<?> conflict() {
        return ResponseEntity.status(409).body(Map.of("message","Conflicting update. Check the latest state."));
    }
    @ExceptionHandler({org.springframework.web.bind.MethodArgumentNotValidException.class,
      org.springframework.http.converter.HttpMessageNotReadableException.class,
      org.springframework.web.bind.MissingRequestHeaderException.class,
      org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class})
    ResponseEntity<?> malformed() {
        return ResponseEntity.badRequest().body(Map.of("message","Check the required fields and their format."));
    }
}
