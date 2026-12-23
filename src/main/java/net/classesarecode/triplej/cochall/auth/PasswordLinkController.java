package net.classesarecode.triplej.cochall.auth;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/** Account recovery: ask for an emailed link, then sign in with it and the recovery PIN. */
@Controller
public class PasswordLinkController {

    private final LoginLinkService links;
    private final AppUserRepository users;
    private final ShelloguUserDetailsService details;
    private final LoginThrottle throttle;
    private final AuditService audit;
    private final PasskeyService passkeys;
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

    public PasswordLinkController(LoginLinkService links, AppUserRepository users, ShelloguUserDetailsService details,
                                  LoginThrottle throttle, AuditService audit, PasskeyService passkeys) {
        this.passkeys = passkeys;
        this.links = links;
        this.users = users;
        this.details = details;
        this.throttle = throttle;
        this.audit = audit;
    }

    @GetMapping("/forgot")
    String forgot(Model m) {
        m.addAttribute("mailEnabled", links.mailEnabled());
        m.addAttribute("minutes", links.minutes());
        return "forgot";
    }

    /** The same answer every time, whatever the account. */
    /** The same answer every time, whatever the account. */
    @PostMapping("/forgot")
    String request(@RequestParam(defaultValue = "") String identifier, HttpServletRequest req) {
        links.request(identifier, links.baseUrl(req), ClientIp.of(req));
        return "redirect:/forgot?sent";
    }

    @GetMapping("/recover")
    String recoverPage(@RequestParam(defaultValue = "") String token, Model m) {
        return form(token, links.peek(token).orElse(null), null, m);
    }

    @PostMapping("/recover")
    String recover(@RequestParam(defaultValue = "") String token, @RequestParam(defaultValue = "") String pin,
                   HttpServletRequest req, HttpServletResponse res, Model m) {
        String ip = ClientIp.of(req);
        var attempt = links.attempt(token, pin.strip(), ip);
        if (attempt.user().isEmpty()) {
            if (!attempt.linkValid()) return form(token, null, null, m);
            return form(token, links.peek(token).orElse(null),
                    "That PIN is not right. " + attempt.triesLeft() + (attempt.triesLeft() == 1 ? " try left." : " tries left."), m);
        }
        AppUser u = attempt.user().get();
        UserDetails ud = details.loadUserByUsername(u.username());
        if (req.getSession(false) != null) req.changeSessionId(); // a fresh session id on sign-in
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(ud, null, ud.getAuthorities()));
        SecurityContextHolder.setContext(ctx);
        contexts.saveContext(ctx, req, res);
        throttle.reset(u.username());
        LinkSignIn.mark(req, u.username()); // no current password is asked of this session
        PinPrompt.arm(req);
        audit.recordQuietly(u.username(), "login.success", "", "by account recovery", ip);
        links.notifyRecovery(u);
        if (passkeys.count(u.username()) == 0) PasskeyPrompt.arm(req); // the app offers a passkey if there is none
        return "redirect:/account?recovered"; // to choose a new password or add a passkey
    }

    private String form(String token, AppUser u, String error, Model m) {
        m.addAttribute("token", token);
        m.addAttribute("username", u == null ? null : u.username());
        m.addAttribute("error", error);
        return "recover";
    }
}
