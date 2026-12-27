package io.ledgerx;

import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.*;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
class Security {
    @Bean
    SecretKey signingKey(@Value("${ledger.secret:}") String secret, org.springframework.core.env.Environment env) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (secret.isBlank() && !env.matchesProfiles("prod","production")) {
            bytes = new byte[32];
            new java.security.SecureRandom().nextBytes(bytes);
        } else if (secret.isBlank() || bytes.length < 32) {
            throw new IllegalArgumentException("Set a random LEDGER_SECRET of at least 32 bytes");
        }
        return new SecretKeySpec(bytes,"HmacSHA256");
    }

    @Bean
    JwtEncoder encoder(SecretKey key) {
        return new NimbusJwtEncoder(new com.nimbusds.jose.jwk.source.ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder decoder(SecretKey key) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).build();
        decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer("ledgerx"));
        return decoder;
    }

    @Bean @Order(1)
    SecurityFilterChain oauth(HttpSecurity http, ObjectProvider<ClientRegistrationRepository> clients, Auth auth) throws Exception {
        http.securityMatcher("/oauth2/**","/login/**").authorizeHttpRequests(a -> a.anyRequest().denyAll());
        if (clients.getIfAvailable() != null) {
            http.oauth2Login(o -> o.successHandler((req,res,authentication) -> {
                req.getSession().invalidate();
                boolean ok = authentication.getPrincipal() instanceof OidcUser user && auth.googleLogin(user,res);
                res.sendRedirect(ok ? "/" : "/?oauth=failed");
            }).failureUrl("/?oauth=failed"));
        }
        return http.build();
    }

    @Bean
    SecurityFilterChain api(HttpSecurity http, @Value("${ledger.redis:false}") boolean distributed,
                            ObjectProvider<StringRedisTemplate> redis) throws Exception {
        // Same-origin only, including cookie rotation. No servlet session authenticates the API.
        return http.sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .csrf(c -> c.disable()).logout(l -> l.disable())
                .cors(c -> c.configurationSource(req -> new CorsConfiguration()))
                .addFilterBefore(new Limits(distributed ? redis.getObject() : null), UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(a -> a
                        .requestMatchers("/api/auth/**","/actuator/health","/actuator/prometheus","/error",
                                "/","/index.html","/assets/**","/*.svg","/favicon.ico","/swagger-ui/**",
                                "/swagger-ui.html","/v3/api-docs/**").permitAll()
                        .requestMatchers("/api/ops/**").hasAnyRole("ADMIN","COMPLIANCE")
                        .requestMatchers("/api/accounts/**","/api/payments/**","/api/beneficiaries/**",
                                "/api/schedules/**","/api/statement","/api/notifications").hasRole("CUSTOMER")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(jwt ->
                        new JwtAuthenticationToken(jwt,List.of(new SimpleGrantedAuthority("ROLE_"+jwt.getClaimAsString("role")))))))
                .exceptionHandling(e -> e.authenticationEntryPoint((req,res,ex) -> error(res,401,"Sign in required"))
                        .accessDeniedHandler((req,res,ex) -> error(res,403,"Access denied")))
                .build();
    }

    static void error(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"message\":\""+message+"\"}");
    }

    static class Limits extends OncePerRequestFilter {
        private static final DefaultRedisScript<Long> COUNT = new DefaultRedisScript<>(
                "local n=redis.call('INCR',KEYS[1]) if n==1 then redis.call('EXPIRE',KEYS[1],65) end return n",Long.class);
        private final StringRedisTemplate redis;
        private final Map<String,Integer> counts = new HashMap<>();
        private long minute;
        Limits(StringRedisTemplate redis) { this.redis = redis; }

        private synchronized long local(String key, long now) {
            if (now != minute) { counts.clear(); minute = now; }
            return counts.merge(key,1,Integer::sum);
        }

        @Override protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String path = req.getServletPath();
            if (path.startsWith("/api/")) {
                boolean login = path.equals("/api/auth/demo") || path.equals("/api/auth/login") || path.equals("/api/auth/register");
                long now = System.currentTimeMillis()/60000;
                String key = "ledgerx:limit:"+now+":"+login+":"+req.getRemoteAddr();
                long count;
                try { count = redis == null ? local(key,now) : redis.execute(COUNT,List.of(key)); }
                catch (org.springframework.dao.DataAccessException ex) {
                    error(res,503,"Rate limiter unavailable");
                    return;
                }
                if (count > (login ? 30 : 600)) {
                    res.setHeader("Retry-After",Long.toString(60-System.currentTimeMillis()/1000%60));
                    error(res,429,"Too many requests");
                    return;
                }
            }
            chain.doFilter(req,res);
        }
    }
}
