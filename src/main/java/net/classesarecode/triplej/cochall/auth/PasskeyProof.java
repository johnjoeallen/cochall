package net.classesarecode.triplej.cochall.auth;

import java.time.Duration;
import java.time.Instant;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/** A mark on a session saying whose passkey was used on it, and when: what a person without a password shows to change their recovery PIN. */
final class PasskeyProof {

    static final String ATTR = "cochall.passkeyProof";
    private static final Duration FRESH = Duration.ofMinutes(5);

    record Proof(String username, Instant at) implements java.io.Serializable { }

    private PasskeyProof() { }

    static void mark(HttpServletRequest req, String username) { req.getSession().setAttribute(ATTR, new Proof(username, Instant.now())); }

    static boolean fresh(HttpServletRequest req, String username) {
        HttpSession s = req.getSession(false);
        return s != null && s.getAttribute(ATTR) instanceof Proof p && p.username().equalsIgnoreCase(username)
                && p.at().isAfter(Instant.now().minus(FRESH));
    }
}
