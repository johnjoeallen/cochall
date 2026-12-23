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
    private final CochallUserDetailsService details;
    private final LoginThrottle throttle;
    private final AuditService audit;
    private final PasskeyService passkeys;
    private final RecoveryCodes codes;
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

    private final OtherSessions others;
    private final AccountService accounts;

    public PasswordLinkController(LoginLinkService links, AppUserRepository users, CochallUserDetailsService details,
                                  LoginThrottle throttle, AuditService audit, PasskeyService passkeys, RecoveryCodes codes, OtherSessions others,
                                  AccountService accounts) {
        this.accounts = accounts;
        this.others = others;
        this.codes = codes;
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
        signIn(attempt.user().get(), "by account recovery", req, res);
        return "redirect:/account?recovered"; // to choose a new password or add a passkey
    }

    /** Where the QR code leads. The secret is after the # in its address, so it reaches no server log; a script puts it in the form. */
    @GetMapping("/recover-code")
    String codePage(Model m) {
        return codeForm("", false, null, m);
    }

    @PostMapping("/recover-code")
    String recoverByCode(@RequestParam(defaultValue = "") String token, @RequestParam(defaultValue = "") String pin,
                         HttpServletRequest req, HttpServletResponse res, Model m) {
        var attempt = codes.attempt(token, pin.strip(), ClientIp.of(req));
        if (attempt.user().isEmpty()) {
            if (!attempt.codeValid()) return codeForm("", true, null, m);
            return codeForm(token, false, "That PIN is not right. " + attempt.triesLeft() + (attempt.triesLeft() == 1 ? " try left." : " tries left."), m);
        }
        AppUser u = attempt.user().get();
        signIn(u, "by recovery code", req, res);
        // The code is used up, so the next one is made and shown now.
        String url = links.baseUrl(req) + "/recover-code#" + codes.create(u.id());
        audit.recordQuietly(u.username(), "recovery.code.created", "", "replaces the one just used", ClientIp.of(req));
        links.notifyCodeCreated(u);
        RecoveryCodePage.fill(m, u.username(), url, true);
        return "recovery-code";
    }

    private String codeForm(String token, boolean dead, String error, Model m) {
        m.addAttribute("token", token);
        m.addAttribute("dead", dead);
        m.addAttribute("error", error);
        return "recover-code";
    }

    /** Where the link sent to a new account leads. Opening it changes nothing; choosing a password uses it up. */
    @GetMapping("/invite")
    String invitePage(@RequestParam(defaultValue = "") String token, Model m) {
        return inviteForm(token, links.invited(token).orElse(null), null, m);
    }

    @PostMapping("/invite")
    synchronized String invite(@RequestParam(defaultValue = "") String token, @RequestParam(defaultValue = "") String next,
                               @RequestParam(defaultValue = "") String confirm, HttpServletRequest req, HttpServletResponse res, Model m) {
        AppUser u = links.invited(token).orElse(null);
        if (u == null) return inviteForm(token, null, null, m);
        String error = accounts.chooseCredentials(u.username(), null, next, confirm);
        if (error != null) return inviteForm(token, u, error, m);
        links.useInvite(token);
        session(u.username(), req, res);
        audit.recordQuietly(u.username(), "login.success", "", "by setup link", ClientIp.of(req));
        PinPrompt.arm(req);
        PasskeyPrompt.arm(req);
        return "redirect:/";
    }

    private String inviteForm(String token, AppUser u, String error, Model m) {
        m.addAttribute("token", token);
        m.addAttribute("username", u == null ? null : u.username());
        m.addAttribute("error", error);
        return "invite";
    }

    private void session(String username, HttpServletRequest req, HttpServletResponse res) {
        UserDetails ud = details.loadUserByUsername(username);
        if (req.getSession(false) != null) req.changeSessionId(); // a fresh session id on sign-in
        SecurityContext ctx = SecurityContextHolder.createEmptyContext();
        ctx.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(ud, null, ud.getAuthorities()));
        SecurityContextHolder.setContext(ctx);
        contexts.saveContext(ctx, req, res);
    }

    private void signIn(AppUser u, String how, HttpServletRequest req, HttpServletResponse res) {
        session(u.username(), req, res);
        throttle.reset(u.username());
        LinkSignIn.mark(req, u.username()); // no current password is asked of this session
        others.end(u.username(), req); // recovering is what someone does when another may be in their account
        PinPrompt.arm(req);
        audit.recordQuietly(u.username(), "login.success", "", how, ClientIp.of(req));
        links.notifyRecovery(u);
        if (passkeys.count(u.username()) == 0) PasskeyPrompt.arm(req); // the app offers a passkey if there is none

    }

    private String form(String token, AppUser u, String error, Model m) {
        m.addAttribute("token", token);
        m.addAttribute("username", u == null ? null : u.username());
        m.addAttribute("error", error);
        return "recover";
    }
}
