package net.classesarecode.triplej.cochall.auth;

import java.io.IOException;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Around Spring Security's passkey registration endpoints (not a bean): a demo account may not register a passkey (it signs in
 * by its demo link, and its name is reused later), and a passkey that was added is recorded in the audit log.
 */
public class PasskeyAuditFilter extends OncePerRequestFilter {

    private final AuditService audit;
    private final AppUserRepository users;

    public PasskeyAuditFilter(AuditService audit, AppUserRepository users) {
        this.audit = audit;
        this.users = users;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        return !req.getRequestURI().substring(req.getContextPath().length()).startsWith("/webauthn/register");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        boolean signedIn = a != null && a.isAuthenticated() && !(a instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
        if (signedIn && users.findByUsernameIgnoreCase(a.getName()).map(AppUser::demo).orElse(false)) {
            res.sendError(HttpServletResponse.SC_FORBIDDEN, "demo accounts do not use passkeys");
            return;
        }
        chain.doFilter(req, res);
        boolean added = "POST".equals(req.getMethod()) && req.getRequestURI().substring(req.getContextPath().length()).equals("/webauthn/register");
        if (added && signedIn && res.getStatus() == HttpServletResponse.SC_OK) {
            audit.recordQuietly(a.getName(), "passkey.added", "", "", ClientIp.of(req));
        }
    }
}
