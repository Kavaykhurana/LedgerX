package io.ledgerx;

import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.time.*;
import java.util.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/auth")
@Transactional
class Auth {
    record Credentials(@NotBlank @Email @Size(max=254) String email,
                       @NotBlank @Size(min=8,max=72) String password) {
        String normalized() { return email.toLowerCase(Locale.ROOT); }
    }
    record Session(String accessToken, String email, String role) {}
    private final JdbcTemplate db;
    private final JwtEncoder encoder;
    private final Demo demo;
    private final boolean secure;
    private final boolean google;
    private final BCryptPasswordEncoder bcrypt = new BCryptPasswordEncoder(12);
    private final String dummy = bcrypt.encode(UUID.randomUUID().toString());
    private final SecureRandom random = new SecureRandom();

    Auth(JdbcTemplate db, Demo demo, JwtEncoder encoder, @Value("${ledger.secure-cookie:false}") boolean secure,
         ObjectProvider<ClientRegistrationRepository> clients) {
        this.db = db;
        this.demo = demo;
        this.encoder = encoder;
        this.secure = secure;
        this.google = clients.getIfAvailable() != null && clients.getObject().findByRegistrationId("google") != null;
    }

    @PostMapping(value="/demo", consumes="application/json")
    Session demo(HttpServletResponse response) {
        return issue(demo.create(), UUID.randomUUID(), Instant.now().plus(Duration.ofHours(2)), response);
    }

    @GetMapping("/options")
    Map<String, Boolean> options() { return Map.of("oauth", google); }

    @PostMapping(value={"/register","/login"}, consumes="application/json")
    ResponseEntity<?> signIn(@Valid @RequestBody Credentials input, jakarta.servlet.http.HttpServletRequest request,
                             HttpServletResponse response) {
        if (input.password().getBytes(StandardCharsets.UTF_8).length > 72)
            throw new IllegalArgumentException("Password exceeds 72 bytes");
        String email = input.normalized();
        if (request.getRequestURI().endsWith("/register")) {
            if (db.update("insert into users(id,email,password_hash) values (?,?,?) on conflict do nothing",
                    UUID.randomUUID(), email, bcrypt.encode(input.password())) == 0)
                return ResponseEntity.status(409).body(Map.of("message","Registration unavailable"));
        } else {
            String hash = db.query("select password_hash from users where email=?",
                    rs -> { return rs.next() ? rs.getString(1) : null; }, email);
            if (!bcrypt.matches(input.password(), hash == null ? dummy : hash) || hash == null)
                return unauthorized();
        }
        UUID id = db.queryForObject("select id from users where email=?", UUID.class, email);
        return ResponseEntity.ok(issue(id, UUID.randomUUID(), Instant.now().plus(Duration.ofDays(7)), response));
    }

    public boolean googleLogin(OidcUser user, HttpServletResponse response) {
        if (!Boolean.TRUE.equals(user.getEmailVerified()) || user.getEmail() == null) return false;
        db.update("insert into users(id,email,google_subject) values (?,?,?) on conflict do nothing",
                UUID.randomUUID(), user.getEmail().toLowerCase(Locale.ROOT), user.getSubject());
        UUID id = db.query("select id from users where google_subject=?",
                rs -> { return rs.next() ? rs.getObject(1,UUID.class) : null; }, user.getSubject());
        if (id == null) return false; // Never link an existing password account by email alone.
        issue(id, UUID.randomUUID(), Instant.now().plus(Duration.ofDays(7)), response);
        return true;
    }

    @PostMapping("/refresh")
    ResponseEntity<?> refresh(@CookieValue(value="refresh", defaultValue="") String token, HttpServletResponse response) {
        UUID family = lockFamily(token);
        if (family == null) return unauthorized();
        var rows = db.queryForList("select * from refresh_sessions where token_hash=? and expires_at>now()", hash(token));
        if (rows.isEmpty()) return unauthorized();
        var row = rows.getFirst();
        if ((boolean)row.get("spent")) {
            revoke(family, response);
            return unauthorized(); // Commit revocation on replay.
        }
        db.update("update refresh_sessions set spent=true where token_hash=?", hash(token));
        return ResponseEntity.ok(issue((UUID)row.get("user_id"), family,
                ((java.sql.Timestamp)row.get("expires_at")).toInstant(), response));
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void logout(@CookieValue(value="refresh", defaultValue="") String token, HttpServletResponse response) {
        revoke(lockFamily(token), response);
    }

    // Serialize replay, logout and rotation even when they present different family members.
    private UUID lockFamily(String token) {
        UUID family = db.query("select family from refresh_sessions where token_hash=?",
                rs -> { return rs.next() ? rs.getObject(1,UUID.class) : null; }, hash(token));
        if (family != null) db.queryForObject("select pg_advisory_xact_lock(3,?)",Object.class,family.hashCode());
        return family;
    }

    @org.springframework.scheduling.annotation.Scheduled(fixedDelay = 3600000)
    public void purgeExpired() {
        db.update("delete from refresh_sessions where expires_at < now()");
    }

    private void revoke(UUID family, HttpServletResponse response) {
        db.update("delete from refresh_sessions where family=?", family);
        cookie(response, "", Duration.ZERO);
    }

    private Session issue(UUID id, UUID family, Instant expiry, HttpServletResponse response) {
        var user = db.queryForMap("select email,role from users where id=?", id);
        String role = (String)user.get("role");
        Instant now = Instant.now();
        var claims = JwtClaimsSet.builder().issuer("ledgerx").subject(id.toString()).id(UUID.randomUUID().toString())
                .issuedAt(now).expiresAt(now.plusSeconds(300)).claim("role",role).build();
        String access = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims)).getTokenValue();
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        db.update("insert into refresh_sessions(token_hash,family,user_id,expires_at) values (?,?,?,?)",
                hash(token),family,id,java.sql.Timestamp.from(expiry));
        cookie(response, token, Duration.between(now, expiry));
        return new Session(access,(String)user.get("email"),role);
    }

    private void cookie(HttpServletResponse response, String value, Duration age) {
        response.addHeader("Set-Cookie",ResponseCookie.from("refresh",value).httpOnly(true).secure(secure)
                .sameSite("Strict").path("/api/auth").maxAge(age).build().toString());
    }

    private static byte[] hash(String value) {
        try { return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static ResponseEntity<?> unauthorized() {
        return ResponseEntity.status(401).body(Map.of("message","Invalid credentials or session"));
    }
}
