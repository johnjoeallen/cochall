package net.classesarecode.triplej.cochall.auth;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseBody;

@Controller
public class AccountController {

    private final AppUserRepository users;
    private final AccountService accounts;
    private final AuditService audit;
    private final PasskeyService passkeys;
    private final boolean imageProxy;
    private final RecoveryCodes codes;
    private final LoginLinkService links;

    private final OtherSessions others;

    public AccountController(AppUserRepository users, AccountService accounts, AuditService audit, PasskeyService passkeys,
                             RecoveryCodes codes, LoginLinkService links, OtherSessions others,
                             @org.springframework.beans.factory.annotation.Value("${cochall.images.proxy:false}") boolean imageProxy) {
        this.imageProxy = imageProxy;
        this.users = users;
        this.accounts = accounts;
        this.audit = audit;
        this.passkeys = passkeys;
        this.codes = codes;
        this.links = links;
        this.others = others;
    }

    @GetMapping("/login")
    String login(Model m) {
        return "login";
    }

    @GetMapping("/account")
    String account(Principal p, Model m, HttpServletRequest req) {
        return form(p, m, req, null);
    }

    /** Removes one of the signed-in user's own passkeys. An account left without enough of them signs in with its password again. */
    @PostMapping("/account/passkeys/remove")
    String removePasskey(Principal p, HttpServletRequest req, @RequestParam(defaultValue = "") String id) {
        if (passkeys.remove(p.getName(), id)) {
            audit.recordQuietly(p.getName(), "passkey.removed", "", "", ClientIp.of(req));
            others.end(p.getName(), req);
        }
        return "redirect:/account?removed";
    }

    @PostMapping("/account")
    String change(Principal p, Model m, HttpServletRequest req,
                  @RequestParam(defaultValue = "") String email,
                  @RequestParam(defaultValue = "") String current,
                  @RequestParam(defaultValue = "") String next,
                  @RequestParam(defaultValue = "") String confirm) {
        String error = LinkSignIn.marked(req, p.getName())
                ? accounts.chooseCredentials(p.getName(), email, next, confirm)
                : accounts.changeCredentials(p.getName(), current, email, next, confirm);
        if (error != null) {
            audit.recordQuietly(p.getName(), "password.change.failed", "", error, ClientIp.of(req));
            return form(p, m, req, error);
        }
        audit.recordQuietly(p.getName(), "password.change", "", "", ClientIp.of(req));
        LinkSignIn.clear(req);
        others.end(p.getName(), req);
        req.changeSessionId(); // new credentials: do not keep the old session id
        return "redirect:/";
    }

    /** Changes the email address. It is where recovery links go, so it takes the same proof as the recovery PIN. */
    @PostMapping("/account/email")
    String email(Principal p, Model m, HttpServletRequest req,
                 @RequestParam(defaultValue = "") String current, @RequestParam(defaultValue = "") String email) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        boolean proved = PasskeyProof.fresh(req, u.username()) || (!passkeys.passwordRefused(u) && accounts.passwordMatches(u, current));
        String old = u.email();
        String error = !proved ? (passkeys.passwordRefused(u) ? "Confirm with your passkey first." : "The current password is not correct.")
                : accounts.changeEmail(u.id(), email);
        if (error != null) {
            audit.recordQuietly(p.getName(), "user.email.failed", "", error, ClientIp.of(req));
            return form(p, m, req, error);
        }
        AppUser now = users.findById(u.id()).orElseThrow();
        links.voidAll(u.id());
        if (!now.email().equalsIgnoreCase(old)) links.notifyEmailChanged(now, old);
        audit.recordQuietly(p.getName(), "user.email", "", "changed", ClientIp.of(req));
        return "redirect:/account?emailSaved";
    }

    /** Sets or replaces the recovery PIN. An open session is not enough: it takes the password, or a passkey used moments ago. */
    @PostMapping("/account/pin")
    String pin(Principal p, Model m, HttpServletRequest req,
               @RequestParam(defaultValue = "") String current,
               @RequestParam(defaultValue = "") String pin,
               @RequestParam(defaultValue = "") String confirmPin) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        boolean proved = PasskeyProof.fresh(req, u.username()) || (!passkeys.passwordRefused(u) && accounts.passwordMatches(u, current));
        String error = u.demo() ? "Demo accounts have no recovery PIN."
                : !proved ? (passkeys.passwordRefused(u) ? "Confirm with your passkey first." : "The current password is not correct.")
                : accounts.chooseRecoveryPin(u.username(), pin, confirmPin);
        if (error != null) {
            audit.recordQuietly(p.getName(), "recovery.pin.set.failed", "", error, ClientIp.of(req));
            return form(p, m, req, error);
        }
        audit.recordQuietly(p.getName(), "recovery.pin.set", "", "", ClientIp.of(req));
        PinPrompt.clear(req);
        return "redirect:/account?pinSaved";
    }

    /** Makes a recovery code and shows it, once. It is a way in, so it takes the same proof as choosing the PIN. */
    @PostMapping("/account/recovery-code")
    String recoveryCode(Principal p, Model m, HttpServletRequest req, @RequestParam(defaultValue = "") String current) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        boolean proved = PasskeyProof.fresh(req, u.username()) || (!passkeys.passwordRefused(u) && accounts.passwordMatches(u, current));
        String error = u.demo() ? "Demo accounts have no recovery code."
                : !proved ? (passkeys.passwordRefused(u) ? "Confirm with your passkey first." : "The current password is not correct.")
                : !u.hasRecoveryPin() ? "Set a recovery PIN first." : null;
        if (error != null) {
            audit.recordQuietly(p.getName(), "recovery.code.create.failed", "", error, ClientIp.of(req));
            return form(p, m, req, error);
        }
        String url = links.baseUrl(req) + "/recover-code#" + codes.create(u.id());
        audit.recordQuietly(p.getName(), "recovery.code.created", "", "", ClientIp.of(req));
        links.notifyCodeCreated(u);
        RecoveryCodePage.fill(m, u.username(), url, false);
        return "recovery-code";
    }

    @PostMapping("/account/recovery-code/remove")
    String removeRecoveryCode(Principal p, HttpServletRequest req) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        if (codes.remove(u.id())) audit.recordQuietly(p.getName(), "recovery.code.removed", "", "", ClientIp.of(req));
        return "redirect:/account?codeRemoved";
    }

    private String form(Principal p, Model m, HttpServletRequest req, String error) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        boolean byLink = LinkSignIn.marked(req, u.username());
        // Signed in by link and now holding a passkey: that is the account set up, so the one-time password is retired.
        if (byLink && u.mustChangePassword() && !u.demo() && passkeys.count(u.username()) > 0) u = accounts.retireTemporaryPassword(u.username());
        m.addAttribute("byLink", byLink);
        m.addAttribute("username", u.username());
        m.addAttribute("needsEmail", u.email() == null);
        m.addAttribute("forced", u.mustChangePassword());
        m.addAttribute("minPassword", AccountService.MIN_PASSWORD);
        m.addAttribute("error", error);
        boolean passkeyPage = (byLink || !u.mustChangePassword()) && !u.demo();
        var mine = passkeyPage ? passkeys.list(u.username()) : List.<PasskeyService.Passkey>of();
        m.addAttribute("passkeyPage", passkeyPage);
        m.addAttribute("passkeys", mine);
        m.addAttribute("passwordOff", passkeys.passwordRefused(u));
        m.addAttribute("adminMinimum", PasskeyService.ADMIN_MINIMUM);
        m.addAttribute("isAdmin", u.admin());
        m.addAttribute("hasEmail", u.email() != null);
        m.addAttribute("email", u.email());
        m.addAttribute("sharedEmail", u.email() != null && users.findAllByEmailIgnoreCase(u.email()).size() > 1);
        m.addAttribute("pinSection", !u.demo() && !u.mustChangePassword());
        m.addAttribute("hasPin", u.hasRecoveryPin());
        m.addAttribute("pinOld", u.recoveryPinOld());
        m.addAttribute("pinSetAt", u.recoveryPinSetAt() == null ? null : u.recoveryPinSetAt().atZone(java.time.ZoneOffset.UTC).toLocalDate().toString());
        m.addAttribute("recoveryLocked", u.recoveryLocked());
        m.addAttribute("codeSetAt", codes.createdAt(u.id()).map(i -> i.atZone(java.time.ZoneOffset.UTC).toLocalDate().toString()).orElse(null));
        m.addAttribute("passkeyProved", PasskeyProof.fresh(req, u.username()));
        return "account";
    }

    /** The person answered the passkey offer, either way: it is not made again until the next sign-in. */
    @org.springframework.web.bind.annotation.PostMapping("/api/me/passkey-prompt/dismiss")
    @ResponseBody
    org.springframework.http.ResponseEntity<Void> dismissPasskeyPrompt(jakarta.servlet.http.HttpServletRequest req) {
        PasskeyPrompt.clear(req);
        return org.springframework.http.ResponseEntity.noContent().build();
    }

    /** The person answered the request for a recovery PIN, either way: it is not made again until the next sign-in. */
    @PostMapping("/api/me/pin-prompt/dismiss")
    @ResponseBody
    org.springframework.http.ResponseEntity<Void> dismissPinPrompt(HttpServletRequest req) {
        PinPrompt.clear(req);
        return org.springframework.http.ResponseEntity.noContent().build();
    }

    /** What the single-page UI needs to know about the signed-in user, plus a CSRF token for its POSTs. */
    @GetMapping("/api/me")
    @ResponseBody
    Map<String, Object> me(Principal p, CsrfToken csrf, jakarta.servlet.http.HttpServletRequest req) {
        AppUser u = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        List<String> warnings = u.admin() && users.countByAdminTrueAndEnabledTrue() < 2 ? List.of("single-admin") : List.of();
        Map<String, Object> me = new java.util.LinkedHashMap<>();
        me.put("username", u.username());
        me.put("admin", u.admin());
        me.put("demo", u.demo());
        me.put("passkeys", u.demo() ? 0 : passkeys.count(u.username()));
        me.put("warnings", warnings);
        // Offered once per password or link sign-in, to a person with no passkey. Demo accounts do not use them.
        me.put("passkeyPrompt", !u.demo() && PasskeyPrompt.armed(req) && passkeys.count(u.username()) == 0);
        // Asked after a sign-in of any kind: "missing" or "old". Not while the account is still being set up.
        if (!u.demo() && !u.mustChangePassword() && PinPrompt.armed(req) && (!u.hasRecoveryPin() || u.recoveryPinOld())) {
            me.put("pinPrompt", u.hasRecoveryPin() ? "old" : "missing");
        }
        me.put("remoteImages", imageProxy); // the server will fetch remote images for markdown documents when asked
        if (u.expiresAt() != null) me.put("expiresAt", u.expiresAt().toString()); // a self-service demo account ends then
        me.put("csrf", Map.of("header", csrf.getHeaderName(), "token", csrf.getToken()));
        return me;
    }
}
