package net.classesarecode.triplej.cochall.auth;

import java.io.IOException;
import java.util.Set;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * A signed-in user whose password must be changed can reach only the account page, sign-out and static
 * assets until they have changed it. Not a bean: it is added to the security filter chain only.
 */
public class ForcePasswordChangeFilter extends OncePerRequestFilter {

    private static final Set<String> ALLOWED = Set.of("/account", "/logout", "/error", "/api/version", "/favicon.ico", "/favicon.svg",
            "/apple-touch-icon.png", "/icon-192.png", "/icon-512.png", "/logo.svg", "/site.webmanifest");

    /** Also reachable after signing in by an emailed link, to add a passkey in place of choosing a password. */
    private static final Set<String> PASSKEY_SETUP = Set.of("/webauthn/register/options", "/webauthn/register", "/js/passkeys.js");

    private final AppUserRepository users;

    public ForcePasswordChangeFilter(AppUserRepository users) { this.users = users; }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        String path = req.getRequestURI().substring(req.getContextPath().length());
        if (a != null && a.isAuthenticated() && !(a instanceof AnonymousAuthenticationToken)
                && !ALLOWED.contains(path) && !path.startsWith("/css/") && !path.startsWith("/fonts/") && !path.equals("/js/theme-init.js")
                && !(PASSKEY_SETUP.contains(path) && LinkSignIn.marked(req, a.getName()))
                && users.findByUsernameIgnoreCase(a.getName()).map(AppUser::mustChangePassword).orElse(false)) {
            if (path.startsWith("/api/")) res.sendError(HttpServletResponse.SC_FORBIDDEN, "password change required");
            else res.sendRedirect(req.getContextPath() + "/account");
            return;
        }
        chain.doFilter(req, res);
    }
}
