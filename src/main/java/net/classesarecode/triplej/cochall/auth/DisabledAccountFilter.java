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

/** Ends the session of an account that is disabled or has ended, or that began before the account was last disabled. */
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

    private boolean over(HttpServletRequest req, String username) {
        HttpSession s = req.getSession(false);
        return users.findByUsernameIgnoreCase(username).map(u -> !u.enabled()
                || u.sessionsEndedAt() != null && s != null && s.getCreationTime() < u.sessionsEndedAt().toEpochMilli()).orElse(false);
    }
}
