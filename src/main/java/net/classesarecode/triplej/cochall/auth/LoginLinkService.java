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
 * "I forgot my password": emails a single-use link that either signs the person in or lets them choose a new password.
 * <ul>
 *   <li>Only a hash of the token is stored; it expires (15 minutes by default) and works once.</li>
 *   <li>The answer to a request is always the same, whether or not the account exists, so the form cannot be used to
 *       find out who has an account. Mail is sent in the background so timing does not give it away either.</li>
 *   <li>Requests are rate limited per address and per account.</li>
 *   <li>The link's host comes from the browser's Origin only if it is on the configured allow-list, otherwise from
 *       {@code shellogue.public-url}, so a forged Host or Origin cannot point a mailed link at another site.</li>
 *   <li>Opening a link only checks it; it is used up by a deliberate button press, so mail scanners that fetch
 *       links do not burn it.</li>
 * </ul>
 */
@Service
public class LoginLinkService {

    public enum Purpose { LOGIN, RESET }

    private static final Logger log = LoggerFactory.getLogger(LoginLinkService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final Mailer mailer;
    private final AuditService audit;
    private final int minutes;
    private final int adminMinutes;
    private final PasskeyService passkeys;
    private final String publicUrl;
    private final CorsConfiguration originPolicy = new CorsConfiguration();
    private final RateLimiter perAddress;
    private final RateLimiter perAccount = new RateLimiter(3, Duration.ofHours(1));
    private final ExecutorService mailQueue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "mail");
        t.setDaemon(true);
        return t;
    });

    public LoginLinkService(JdbcTemplate jdbc, AppUserRepository users, Mailer mailer, AuditService audit, PasskeyService passkeys,
                            @Value("${shellogue.mail.link-minutes:15}") int minutes,
                            @Value("${shellogue.mail.admin-link-minutes:5}") int adminMinutes,
                            @Value("${shellogue.mail.max-requests-per-ip:5}") int maxPerAddress,
                            @Value("${shellogue.public-url:http://localhost:8080}") String publicUrl,
                            @Value("${shellogue.allowed-origins:}") String[] allowedOrigins) {
        this.jdbc = jdbc;
        this.users = users;
        this.mailer = mailer;
        this.audit = audit;
        this.minutes = minutes;
        this.adminMinutes = Math.min(minutes, adminMinutes);
        this.passkeys = passkeys;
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
                    + "Set SHELLOGUE_PUBLIC_URL to this site's address, and list it in SHELLOGUE_ALLOWED_ORIGINS.", publicUrl, req.getHeader("Origin"));
        }
        return publicUrl;
    }

    /** The origin without a trailing slash if it is on the allow-list, else null. */
    private String allowed(String origin) {
        if (origin == null || origin.isBlank() || originPolicy.checkOrigin(origin) == null) return null;
        return origin.endsWith("/") ? origin.substring(0, origin.length() - 1) : origin;
    }

    /** Handles a request for a link. Never reveals whether the account exists. */
    public void request(String identifier, Purpose asked, String baseUrl, String ip) {
        Purpose purpose = asked;
        String typed = identifier == null ? "" : identifier.strip();
        String who = typed.isEmpty() ? "anonymous" : typed.length() > 100 ? typed.substring(0, 100) : typed;
        String kind = purpose == Purpose.LOGIN ? "link.sign-in" : "link.reset";
        if (!mailer.enabled()) { audit.recordQuietly(who, kind + ".refused", "", "email is not configured", ip); return; }
        if (!perAddress.tryAcquire("ip:" + ip)) { audit.recordQuietly(who, kind + ".refused", "", "too many requests from this address", ip); return; }
        AppUser u = users.findByUsernameIgnoreCase(typed).or(() -> users.findByEmailIgnoreCase(typed)).orElse(null);
        if (u == null) { audit.recordQuietly(who, kind + ".refused", "", "no such account", ip); return; }
        if (!perAccount.tryAcquire("u:" + u.username())) { audit.recordQuietly(u.username(), kind + ".refused", "", "too many requests for this account", ip); return; }
        if (!u.enabled()) { audit.recordQuietly(u.username(), kind + ".refused", "", "account disabled", ip); return; }
        if (u.email() == null) { audit.recordQuietly(u.username(), kind + ".refused", "", "no email address on the account", ip); return; }

        // An account that signs in with passkeys cannot use a password, so choosing a new one would be pointless: it is sent the
        // sign-in link either way. That link is how a lost passkey is recovered, so an administrator's lives only a few minutes.
        boolean recovery = passkeys.passwordRefused(u);
        final Purpose sent = recovery ? Purpose.LOGIN : purpose;
        final int minutes = recovery && u.admin() ? adminMinutes : this.minutes;
        kind = sent == Purpose.LOGIN ? "link.sign-in" : "link.reset";

        String token = newToken();
        jdbc.update("delete from login_token where user_id = ? and purpose = ? and used_at is null", u.id(), sent.name());
        jdbc.update("insert into login_token (id, user_id, purpose, token_hash, expires_at) values (?,?,?,?, now() + (? * interval '1 minute'))",
                UUID.randomUUID(), u.id(), sent.name(), hash(token), minutes);
        audit.recordQuietly(u.username(), kind + ".sent", "", "valid " + minutes + " minutes" + (recovery ? ", passkey account" : ""), ip);

        String link = baseUrl + (sent == Purpose.LOGIN ? "/login/link?token=" : "/password/reset?token=") + token;
        String subject = sent == Purpose.LOGIN ? "Your Cochall sign-in link" : "Reset your Cochall password";
        String body = (recovery
                ? "Someone asked for a link to sign in to Cochall as %s. This account signs in with a passkey; if you have lost it, open the link to sign in once, then add a new passkey and remove the lost one on your account page:\n\n%s\n"
                : sent == Purpose.LOGIN
                ? "Someone asked for a link to sign in to Cochall as %s. Open it to sign in:\n\n%s\n"
                : "Someone asked to reset the Cochall password for %s. Open the link to choose a new one:\n\n%s\n")
                .formatted(u.username(), link)
                + "\nThe link works once and expires in " + minutes + " minutes. If this wasn't you, ignore this email: nothing changes unless the link is used.\n";
        String to = u.email();
        mailQueue.submit(() -> {
            try {
                mailer.send(to, subject, body);
            } catch (RuntimeException e) {
                log.warn("could not send the {} email for {}: {}", sent, u.username(), e.toString());
            }
        });
    }

    /** Tells the owner of a passkey account that it was just signed in with an emailed link instead, so a stranger using one is noticed. */
    public void notifyRecovery(AppUser u) {
        if (u.email() == null || !mailer.enabled()) return;
        String to = u.email();
        String body = "Your Cochall account %s was just signed in with an emailed recovery link instead of a passkey.\n\nIf that was you, add a new passkey and remove the lost one on your account page. If it was not, sign in with your passkey and remove every passkey you do not recognise, or ask an administrator to.\n".formatted(u.username());
        mailQueue.submit(() -> {
            try {
                mailer.send(to, "Your Cochall account was signed in with a recovery link", body);
            } catch (RuntimeException e) {
                log.warn("could not send the recovery notice for {}: {}", u.username(), e.toString());
            }
        });
    }

    /** The account a valid, unused, unexpired link belongs to. Does not use the link up. */
    public Optional<AppUser> peek(String token, Purpose purpose) {
        if (token == null || token.isBlank()) return Optional.empty();
        List<UUID> ids = jdbc.queryForList("select user_id from login_token where token_hash = ? and purpose = ? and used_at is null and expires_at > now()",
                UUID.class, hash(token), purpose.name());
        return ids.isEmpty() ? Optional.empty() : users.findById(ids.get(0));
    }

    /** Uses the link up. Exactly one caller can succeed for a given link. */
    public Optional<AppUser> consume(String token, Purpose purpose) {
        if (token == null || token.isBlank()) return Optional.empty();
        List<UUID> ids = jdbc.queryForList("update login_token set used_at = now() where token_hash = ? and purpose = ? and used_at is null and expires_at > now() returning user_id",
                UUID.class, hash(token), purpose.name());
        return ids.isEmpty() ? Optional.empty() : users.findById(ids.get(0));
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
