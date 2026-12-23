package net.classesarecode.triplej.cochall.auth;

import java.io.IOException;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Ends the session of an account that is disabled or has ended, that began before the account was last disabled or renamed, or whose
 * name has since passed to nobody or to another account.
 */
public class DisabledAccountFilter extends OncePerRequestFilter {

    private final AppUserRepository users;

    public DisabledAccountFilter(AppUserRepository users) { this.users = users; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a != null && a.isAuthenticated() && !(a instanceof AnonymousAuthenticationToken) && over(req, a.getName())) {
            HttpSession s = req.getSession(false);
            if (s != null) s.invalidate();
            SecurityContextHolder.clearContext();
            if (req.getRequestURI().substring(req.getContextPath().length()).startsWith("/api/")) res.sendError(HttpServletResponse.SC_UNAUTHORIZED);
            else res.sendRedirect(req.getContextPath() + "/login");
            return;
        }
        chain.doFilter(req, res);
    }

    private static final String WHO = "cochall.sessionAccount";

    /** Which account a session belongs to: its name is not enough, because a renamed account frees its old one. */
    private record Who(String name, java.util.UUID id) implements java.io.Serializable { }

    private boolean over(HttpServletRequest req, String username) {
        HttpSession s = req.getSession(false);
        Who known = s != null && s.getAttribute(WHO) instanceof Who w && w.name().equalsIgnoreCase(username) ? w : null;
        AppUser u = users.findByUsernameIgnoreCase(username).orElse(null);
        if (u == null) return known != null;
        if (!u.enabled() || known != null && !known.id().equals(u.id())) return true;
        if (s == null) return false;
        if (u.sessionsEndedAt() != null) {
            long ended = u.sessionsEndedAt().toEpochMilli();
            boolean kept = Long.valueOf(ended).equals(s.getAttribute(OtherSessions.KEPT));
            if (s.getCreationTime() < ended && !kept) return true;
        }
        if (known == null) s.setAttribute(WHO, new Who(u.username(), u.id()));
        return false;
    }
}
