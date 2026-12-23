package net.classesarecode.triplej.cochall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The recovery code a person keeps: a secret in a QR code that signs them in once, together with their recovery PIN. It does not
 * expire and needs no email. {@value #PIN_TRIES} wrong PINs cancel it. Only a hash of the secret is stored, so it is shown once.
 */
@Component
public class RecoveryCodes {

    static final int PIN_TRIES = 3;
    private static final SecureRandom RANDOM = new SecureRandom();

    /** {@code user} is set when the code and PIN were right; the code is then used up. */
    public record Attempt(Optional<AppUser> user, boolean codeValid, int triesLeft) { }

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final RecoveryPins pins;
    private final AuditService audit;
    private final LoginLinkService mail;

    RecoveryCodes(JdbcTemplate jdbc, AppUserRepository users, RecoveryPins pins, AuditService audit, LoginLinkService mail) {
        this.jdbc = jdbc;
        this.users = users;
        this.pins = pins;
        this.audit = audit;
        this.mail = mail;
    }

    /** A new secret for this account, replacing any it had. */
    public String create(UUID userId) {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        jdbc.update("insert into recovery_code (user_id, token_hash) values (?,?) on conflict (user_id) "
                + "do update set token_hash = excluded.token_hash, pin_attempts = 0, created_at = now()", userId, hash(token));
        return token;
    }

    public boolean remove(UUID userId) { return jdbc.update("delete from recovery_code where user_id = ?", userId) > 0; }

    public Optional<Instant> createdAt(UUID userId) {
        return jdbc.queryForList("select created_at from recovery_code where user_id = ?", Timestamp.class, userId)
                .stream().findFirst().map(Timestamp::toInstant);
    }

    public Attempt attempt(String token, String pin, String ip) {
        Attempt dead = new Attempt(Optional.empty(), false, 0);
        if (token == null || token.isBlank()) return dead;
        String hash = hash(token);
        List<UUID> owner = jdbc.queryForList("select user_id from recovery_code where token_hash = ?", UUID.class, hash);
        AppUser u = owner.isEmpty() ? null : users.findById(owner.get(0))
                .filter(x -> x.enabled() && !x.demo() && x.hasRecoveryPin()).orElse(null);
        if (u == null) return dead;
        // Counted before the PIN is checked, in one statement, so guesses sent together cannot get more than the limit.
        List<Integer> tries = jdbc.queryForList("update recovery_code set pin_attempts = pin_attempts + 1 where token_hash = ? "
                + "and pin_attempts < ? returning pin_attempts", Integer.class, hash, PIN_TRIES);
        if (tries.isEmpty()) return dead;
        int left = PIN_TRIES - tries.get(0);
        if (pins.matches(pin, u.recoveryPinHash())) {
            if (jdbc.update("delete from recovery_code where token_hash = ?", hash) != 1) return dead; // used by another request
            u.unlockRecovery();
            return new Attempt(Optional.of(users.save(u)), false, 0);
        }
        audit.recordQuietly(u.username(), "recovery.pin.failed", "", "recovery code, " + left + " tries left", ip);
        if (left > 0) return new Attempt(Optional.empty(), true, left);
        jdbc.update("delete from recovery_code where token_hash = ?", hash);
        audit.recordQuietly(u.username(), "recovery.code.cancelled", "", "wrong PIN " + PIN_TRIES + " times", ip);
        mail.notifyCodeCancelled(u);
        return dead;
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
