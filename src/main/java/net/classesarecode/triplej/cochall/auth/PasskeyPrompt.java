package net.classesarecode.triplej.cochall.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The offer to set up a passkey after signing in with a password or an emailed link. It is a mark on the session, set when that
 * sign-in happens and cleared when the person answers it either way, so it is made once per sign-in, never by a passkey sign-in,
 * and a new sign-in asks again. Nothing is stored on the server beyond the session.
 */
final class PasskeyPrompt {

    private static final String ATTR = "cochall.passkeyPrompt";

    private PasskeyPrompt() { }

    static void arm(HttpServletRequest req) { req.getSession().setAttribute(ATTR, Boolean.TRUE); }

    static boolean armed(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        return s != null && s.getAttribute(ATTR) != null;
    }

    static void clear(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) s.removeAttribute(ATTR);
    }
}
