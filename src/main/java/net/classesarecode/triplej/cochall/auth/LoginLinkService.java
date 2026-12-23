package net.classesarecode.triplej.cochall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.cors.CorsConfiguration;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Account recovery: emails a single-use link which, with the account's recovery PIN, signs the person in so they can choose a new
 * password or add a passkey. The mailbox alone is not enough.
 * <ul>
 *   <li>Only a hash of the token is stored; it expires (15 minutes by default) and works once.</li>
 *   <li>An account with no PIN cannot be recovered this way.</li>
 *   <li>The answer to a request is always the same, whether or not the account exists, so the form cannot be used to
 *       find out who has an account. Mail is sent in the background so timing does not give it away either.</li>
 *   <li>One link an hour per account, and requests are rate limited per address.</li>
 *   <li>{@value #PIN_TRIES} wrong PINs cancel a link; {@value AppUser#MAX_CANCELLED_LINKS} cancelled links in a row lock recovery
 *       until an administrator unlocks it. The owner is emailed each time.</li>
 *   <li>The link's host comes from the browser's Origin only if it is on the configured allow-list, otherwise from
 *       {@code cochall.public-url}, so a forged Host or Origin cannot point a mailed link at another site.</li>
 *   <li>Opening a link only checks it, so mail scanners that fetch links do not burn it.</li>
 * </ul>
 */
@Service
public class LoginLinkService {

    static final int PIN_TRIES = 3;
    private static final String PURPOSE = "RECOVER";
    private static final String INVITE = "INVITE";
    static final int INVITE_HOURS = 72;

    /** What entering a PIN led to: the account on success, else whether the link still works and how many tries are left. */
    public record Attempt(Optional<AppUser> user, boolean linkValid, int triesLeft) { }

    private static final Logger log = LoggerFactory.getLogger(LoginLinkService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final Mailer mailer;
    private final AuditService audit;
    private final int minutes;
    private final int adminMinutes;
    private final PasskeyService passkeys;
    private final RecoveryPins pins;
    private final String publicUrl;
    private final CorsConfiguration originPolicy = new CorsConfiguration();
    private final RateLimiter perAddress;
    private final ExecutorService mailQueue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mail");
        t.setDaemon(true);
        return t;
    });

    public LoginLinkService(JdbcTemplate jdbc, AppUserRepository users, Mailer mailer, AuditService audit, PasskeyService passkeys, RecoveryPins pins,
                            @Value("${cochall.mail.link-minutes:15}") int minutes,
                            @Value("${cochall.mail.admin-link-minutes:5}") int adminMinutes,
                            @Value("${cochall.mail.max-requests-per-ip:5}") int maxPerAddress,
                            @Value("${cochall.public-url:http://localhost:8080}") String publicUrl,
                            @Value("${cochall.allowed-origins:}") String[] allowedOrigins) {
        this.jdbc = jdbc;
        this.users = users;
        this.mailer = mailer;
        this.audit = audit;
        this.minutes = minutes;
        this.adminMinutes = Math.min(minutes, adminMinutes);
        this.passkeys = passkeys;
        this.pins = pins;
        this.perAddress = new RateLimiter(maxPerAddress, Duration.ofHours(1));
        this.publicUrl = publicUrl.endsWith("/") ? publicUrl.substring(0, publicUrl.length() - 1) : publicUrl;
        var patterns = java.util.Arrays.stream(allowedOrigins == null ? new String[0] : allowedOrigins).map(String::strip).filter(s -> !s.isEmpty()).toList();
        if (!patterns.isEmpty()) originPolicy.setAllowedOriginPatterns(patterns);
    }

    public boolean mailEnabled() { return mailer.enabled(); }

    public int minutes() { return minutes; }

    /** Where emailed links point: the browser's own origin when it is allowed, else the configured public URL. */
    public String baseUrl(HttpServletRequest req) {
        String origin = allowed(req.getHeader("Origin"));
        if (origin != null) return origin;
        // Some browsers send "Origin: null" for a form post; the page it came from says where the user really is.
        String referer = req.getHeader("Referer");
        if (referer != null) {
            try {
                var u = java.net.URI.create(referer);
                if (u.getScheme() != null && u.getHost() != null) {
                    origin = allowed(u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : ""));
                    if (origin != null) return origin;
                }
            } catch (IllegalArgumentException e) {
                // an unparseable Referer is simply not used
            }
        }
        if (publicUrl.startsWith("http://localhost")) {
            log.warn("The link in this email will point at {} because the request carried no allowed Origin or Referer (Origin={}). "
                    + "Set COCHALL_PUBLIC_URL to this site's address, and list it in COCHALL_ALLOWED_ORIGINS.", publicUrl, req.getHeader("Origin"));
        }
        return publicUrl;
    }

    /** The origin without a trailing slash if it is on the allow-list, else null. */
    private String allowed(String origin) {
        if (origin == null || origin.isBlank() || originPolicy.checkOrigin(origin) == null) return null;
        return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
    }

    /** Handles a request for a link. Never reveals whether the account exists. */
    public synchronized void request(String identifier, String baseUrl, String ip) {
        String typed = identifier == null ? "" : identifier.strip();
        String who = typed.isEmpty() ? "anonymous" : typed.length() > 100 ? typed.substring(0, 100) : typed;
        if (!mailer.enabled()) { refused(who, "email is not configured", ip); return; }
        if (!perAddress.tryAcquire("ip:" + ip)) { refused(who, "too many requests from this address", ip); return; }
        // A username names one account. An address may be shared, and then each account that gives it gets its own link.
        var matches = users.findByUsernameIgnoreCase(typed).map(java.util.List::of).orElseGet(() -> users.findAllByEmailIgnoreCase(typed));
        if (matches.isEmpty()) { refused(who, "no such account", ip); return; }
        for (AppUser u : matches) sendLink(u, baseUrl, ip);
    }

    private void sendLink(AppUser u, String baseUrl, String ip) {
        if (!u.enabled()) { refused(u.username(), "account disabled", ip); return; }
        if (u.email() == null) { refused(u.username(), "no email address on the account", ip); return; }
        if (!u.hasRecoveryPin()) { refused(u.username(), "no recovery PIN on the account", ip); return; }
        if (u.recoveryLocked()) { refused(u.username(), "recovery is locked", ip); return; }
        Integer recent = jdbc.queryForObject("select count(*) from login_token where user_id = ? and purpose = ? and created_at > now() - interval '1 hour'",
                Integer.class, u.id(), PURPOSE);
        if (recent != null && recent > 0) { refused(u.username(), "a link was already sent in the last hour", ip); return; }

        final int minutes = passkeys.passwordRefused(u) && u.admin() ? adminMinutes : this.minutes;
        String token = newToken();
        jdbc.update("delete from login_token where user_id = ? and purpose = ?", u.id(), PURPOSE);
        jdbc.update("insert into login_token (id, user_id, purpose, token_hash, expires_at) values (?,?,?,?, now() + (? * interval '1 minute'))",
                UUID.randomUUID(), u.id(), PURPOSE, hash(token), minutes);
        audit.recordQuietly(u.username(), "recovery.sent", "", "valid " + minutes + " minutes", ip);
        send(u, "Cochall account recovery", ("Someone asked to recover the Cochall account %s. Open the link and enter your recovery PIN:\n\n%s\n"
                + "\nThe link works once and expires in %d minutes. If this wasn't you, ignore this email: the link does nothing without your PIN.\n")
                .formatted(u.username(), baseUrl + "/recover?token=" + token, minutes));
    }

    private void refused(String who, String why, String ip) { audit.recordQuietly(who, "recovery.refused", "", why, ip); }

    private void send(AppUser u, String subject, String body) {
        String to = u.email();
        if (to == null || !mailer.enabled()) return;
        mailQueue.submit(() -> {
            try {
                mailer.send(to, subject, body);
            } catch (RuntimeException e) {
                log.warn("could not send the '{}' email for {}: {}", subject, u.username(), e.toString());
            }
        });
    }

    /** Tells the owner that the account was just recovered, so a stranger doing it is noticed. */
    /** Said every time, so that a code someone else made for the account does not go unnoticed. */
    void notifyCodeCreated(AppUser u) {
        send(u, "A Cochall recovery code was created", ("A new recovery code was created for the Cochall account %s. Any earlier code no longer works.\n\n"
                + "If this wasn't you, someone can sign in to your account: remove the code on your account page, then change your password "
                + "or passkeys and your recovery PIN.\n").formatted(u.username()));
    }

    void notifyCodeCancelled(AppUser u) {
        send(u, "Your Cochall recovery code was cancelled", ("A wrong recovery PIN was entered %d times with the recovery code of the Cochall account %s, "
                + "so the code no longer works. Sign in another way to make a new one.\n\nIf this wasn't you, someone has your recovery code: "
                + "choose a new recovery PIN too.\n").formatted(RecoveryCodes.PIN_TRIES, u.username()));
    }

    /** Told to the old address, so that a change nobody asked for does not go unnoticed. */
    void notifyEmailChanged(AppUser u, String oldAddress) {
        if (oldAddress == null || !mailer.enabled()) return;
        mailQueue.submit(() -> {
            try {
                mailer.send(oldAddress, "Your Cochall email address was changed", ("The email address of the Cochall account %s was changed, so account "
                        + "recovery mail no longer comes here. If this wasn't expected, ask an administrator.\n").formatted(u.username()));
            } catch (RuntimeException e) {
                log.warn("could not send the address-change email for {}: {}", u.username(), e.toString());
            }
        });
    }

    public void notifyRecovery(AppUser u) {
        send(u, "Your Cochall account was recovered", ("Your Cochall account %s was just signed in with a recovery link or recovery code, and your PIN.\n\n"
                + "If that was you, choose a new password or add a passkey, and remove any passkey you have lost. If it was not, ask an administrator to disable the account.\n")
                .formatted(u.username()));
    }

    /** The account a usable link belongs to. Does not use the link up. */
    public Optional<AppUser> peek(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        List<UUID> ids = jdbc.queryForList("select user_id from login_token where token_hash = ? and purpose = ? and used_at is null and expires_at > now()",
                UUID.class, hash(token), PURPOSE);
        return ids.isEmpty() ? Optional.empty() : users.findById(ids.get(0)).filter(u -> u.enabled() && u.hasRecoveryPin() && !u.recoveryLocked());
    }

    /** Tries a PIN against a link. The try is counted before the PIN is looked at, so requests sent together get no extra guesses. */
    public Attempt attempt(String token, String pin, String ip) {
        Attempt dead = new Attempt(Optional.empty(), false, 0);
        AppUser u = peek(token).orElse(null);
        if (u == null) return dead;
        List<Integer> tries = jdbc.queryForList("update login_token set pin_attempts = pin_attempts + 1 where token_hash = ? and purpose = ? "
                + "and used_at is null and expires_at > now() and pin_attempts < ? returning pin_attempts", Integer.class, hash(token), PURPOSE, PIN_TRIES);
        if (tries.isEmpty()) return dead;
        int left = PIN_TRIES - tries.get(0);
        if (pins.matches(pin, u.recoveryPinHash())) {
            if (!use(token)) return dead;
            u.unlockRecovery();
            return new Attempt(Optional.of(users.save(u)), false, 0);
        }
        audit.recordQuietly(u.username(), "recovery.pin.failed", "", left + " tries left", ip);
        if (left > 0) return new Attempt(Optional.empty(), true, left);
        use(token);
        u.cancelledRecoveryLink();
        users.save(u);
        boolean locked = u.recoveryLocked();
        audit.recordQuietly(u.username(), locked ? "recovery.locked" : "recovery.cancelled", "", "wrong PIN " + PIN_TRIES + " times", ip);
        send(u, locked ? "Cochall account recovery is locked" : "A Cochall recovery link was cancelled",
                ("A wrong recovery PIN was entered %d times for the Cochall account %s, so the link was cancelled.\n\n".formatted(PIN_TRIES, u.username()))
                + (locked ? "Recovery is now locked. An administrator can unlock it.\n" : "")
                + "If this wasn't you, someone can read this mailbox: change its password.\n");
        return dead;
    }

    /**
     * Emails a new account, or one still on its one-time password, a link to choose its password. Unlike recovery it needs no PIN:
     * there is none yet. It replaces any earlier such link. Returns false if there is nothing to send it to or with.
     */
    public boolean invite(AppUser u, String baseUrl, String ip) {
        if (!mailer.enabled() || u.email() == null || !u.enabled() || !u.mustChangePassword()) return false;
        String token = newToken();
        jdbc.update("delete from login_token where user_id = ? and purpose = ?", u.id(), INVITE);
        jdbc.update("insert into login_token (id, user_id, purpose, token_hash, expires_at) values (?,?,?,?, now() + (? * interval '1 hour'))",
                UUID.randomUUID(), u.id(), INVITE, hash(token), INVITE_HOURS);
        audit.recordQuietly(u.username(), "invite.sent", "", "valid " + INVITE_HOURS + " hours", ip);
        send(u, "Your Cochall account", ("A Cochall account has been made for you. Your username is %s.\n\nOpen this link to choose your password:\n\n%s\n"
                + "\nThe link works once and expires in %d hours. After that, ask an administrator to send another.\n")
                .formatted(u.username(), baseUrl + "/invite?token=" + token, INVITE_HOURS));
        return true;
    }

    /** The account a usable setup link belongs to: one that has not chosen a password yet. Does not use the link up. */
    public Optional<AppUser> invited(String token) {
        if (token == null || token.isBlank()) return Optional.empty();
        List<UUID> ids = jdbc.queryForList("select user_id from login_token where token_hash = ? and purpose = ? and used_at is null and expires_at > now()",
                UUID.class, hash(token), INVITE);
        return ids.isEmpty() ? Optional.empty() : users.findById(ids.get(0)).filter(u -> u.enabled() && u.mustChangePassword());
    }

    /** Uses a setup link up; false if something else got there first. */
    public boolean useInvite(String token) {
        return jdbc.update("update login_token set used_at = now() where token_hash = ? and purpose = ? and used_at is null", hash(token), INVITE) == 1;
    }

    /** Uses the link up. Exactly one caller can succeed for a given link. */
    private boolean use(String token) {
        return jdbc.update("update login_token set used_at = now() where token_hash = ? and purpose = ? and used_at is null", hash(token), PURPOSE) == 1;
    }

    /** After a password change every other outstanding link for the account is void. */
    public void voidAll(UUID userId) { jdbc.update("update login_token set used_at = now() where user_id = ? and used_at is null", userId); }

    private static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
