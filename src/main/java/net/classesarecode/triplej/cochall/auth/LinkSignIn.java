package net.classesarecode.triplej.cochall.auth;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

/**
 * A mark on a session that was signed in by an emailed link. Such a person has proved control of the account's mailbox and may
 * not know any password, so they are not asked for the current one: they add a passkey, or choose a new password. The mark names
 * the account, so it never applies to someone else who later signs in on the same session, and it goes once a password is chosen.
 */
final class LinkSignIn {

    private static final String ATTR = "cochall.linkSignIn";

    private LinkSignIn() { }

    static void mark(HttpServletRequest req, String username) { req.getSession().setAttribute(ATTR, username); }

    static boolean marked(HttpServletRequest req, String username) {
        HttpSession s = req.getSession(false);
        return s != null && s.getAttribute(ATTR) instanceof String name && name.equalsIgnoreCase(username);
    }

    static void clear(HttpServletRequest req) {
        HttpSession s = req.getSession(false);
        if (s != null) s.removeAttribute(ATTR);
    }
}
