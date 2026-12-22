package net.classesarecode.triplej.cochall.ssh;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * Short-lived links that let a host fetch its setup script with curl, where there is no signed-in browser. A link is
 * for one host and carries one administrator's public key. The script holds no secrets. Links are kept in memory, so
 * a restart voids them; the host page makes a new one each time it is shown.
 */
@Component
public class SetupScriptLinks {

    static final Duration LIFETIME = Duration.ofMinutes(15);
    private static final SecureRandom RANDOM = new SecureRandom();

    public record Link(UUID hostId, UUID adminId, Instant expiresAt) { }

    private final Map<String, Link> links = new ConcurrentHashMap<>();
    private final Clock clock;

    public SetupScriptLinks() { this(Clock.systemUTC()); }

    SetupScriptLinks(Clock clock) { this.clock = clock; }

    public String create(UUID hostId, UUID adminId) {
        Instant now = clock.instant();
        links.values().removeIf(l -> !l.expiresAt().isAfter(now));
        byte[] b = new byte[24];
        RANDOM.nextBytes(b);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
        links.put(token, new Link(hostId, adminId, now.plus(LIFETIME)));
        return token;
    }

    public Optional<Link> find(String token) {
        return Optional.ofNullable(links.get(token)).filter(l -> l.expiresAt().isAfter(clock.instant()));
    }
}
