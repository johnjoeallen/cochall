package net.classesarecode.triplej.cochall.auth;

import java.io.IOException;

import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Audits a sign-in with a passkey and answers the page's script in JSON (it signs in with {@code fetch}, so there is no
 * redirect to follow). A passkey cannot be guessed, so a failure is recorded but does not count towards locking an account.
 */
@Component
public class PasskeyLoginEvents implements AuthenticationSuccessHandler, AuthenticationFailureHandler {

    private final AuditService audit;
    private final LoginThrottle throttle;
    private final AppUserRepository users;

    public PasskeyLoginEvents(AuditService audit, LoginThrottle throttle, AppUserRepository users) {
        this.users = users;
        this.audit = audit;
        this.throttle = throttle;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth) throws IOException {
        // Spring Security's passkey sign-in does not ask whether the account is disabled, so it is asked here.
        if (!users.findByUsernameIgnoreCase(auth.getName()).map(AppUser::enabled).orElse(false)) {
            var session = req.getSession(false);
            if (session != null) session.invalidate();
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
            audit.recordQuietly(auth.getName(), "login.failure", "", "by passkey: account disabled", ClientIp.of(req));
            json(res, HttpServletResponse.SC_UNAUTHORIZED, "{\"authenticated\":false}");
            return;
        }
        throttle.reset(auth.getName());
        PasskeyProof.mark(req, auth.getName());
        PinPrompt.arm(req);
        audit.recordQuietly(auth.getName(), "login.success", "", "by passkey", ClientIp.of(req));
        json(res, HttpServletResponse.SC_OK, "{\"authenticated\":true,\"redirectUrl\":\"" + req.getContextPath() + "/\"}");
    }

    @Override
    public void onAuthenticationFailure(HttpServletRequest req, HttpServletResponse res, AuthenticationException e) throws IOException {
        audit.recordQuietly("anonymous", "login.failure", "", "by passkey", ClientIp.of(req));
        json(res, HttpServletResponse.SC_UNAUTHORIZED, "{\"authenticated\":false}");
    }

    private static void json(HttpServletResponse res, int status, String body) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.setCharacterEncoding("UTF-8");
        res.getWriter().write(body);
    }
}
