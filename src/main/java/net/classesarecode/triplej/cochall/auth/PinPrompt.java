package net.classesarecode.triplej.cochall.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * The request to set a recovery PIN, made after a sign-in of any kind to someone who has none or has had theirs for more than
 * 12 months. A mark on the session, cleared when answered, so it is made once per sign-in.
 */
final class PinPrompt {

    private static final String ATTR = "cochall.pinPrompt";

    private PinPrompt() { }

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
