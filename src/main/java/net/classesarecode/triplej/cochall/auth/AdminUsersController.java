package net.classesarecode.triplej.cochall.auth;

import java.util.List;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** Minimal user administration (admins only): list accounts and create one with a one-time password. */
@Controller
public class AdminUsersController {

    private final PasskeyService passkeys;
    private final AppUserRepository users;
    private final AccountService accounts;
    private final AuditService audit;
    private final org.springframework.beans.factory.ObjectProvider<DemoSignupService> demos;
    private final org.springframework.beans.factory.ObjectProvider<SharedAccountAssigner> shared;
    private final LoginLinkService links;
    private final UserHostAccess hostAccess;
    private final RecoveryCodes codes;

    private final OtherSessions others;

    public AdminUsersController(AppUserRepository users, AccountService accounts, AuditService audit,
                                org.springframework.beans.factory.ObjectProvider<DemoSignupService> demos, LoginLinkService links,
                                org.springframework.beans.factory.ObjectProvider<SharedAccountAssigner> shared, PasskeyService passkeys,
                                UserHostAccess hostAccess, RecoveryCodes codes, OtherSessions others) {
        this.others = others;
        this.hostAccess = hostAccess;
        this.codes = codes;
        this.shared = shared;
        this.passkeys = passkeys;
        this.users = users;
        this.accounts = accounts;
        this.audit = audit;
        this.demos = demos;
        this.links = links;
    }

    /** A link to send to anyone: whoever opens it gets a demo of their own, and can return to it with the same link until it ends. */
    @PostMapping("/admin/users/demo-links")
    String createDemoLink(Model m, java.security.Principal p, jakarta.servlet.http.HttpServletRequest req,
                          @RequestParam(defaultValue = "") String note, @RequestParam(defaultValue = "7") int days,
                          @RequestParam(defaultValue = "") String username,
                          org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        DemoSignupService demo = demos.getIfAvailable();
        if (demo == null) {
            m.addAttribute("error", "Demos are not switched on for this server.");
            return demoPage(m, req);
        }
        try {
            demo.createInvite(p.getName(), note, days, links.baseUrl(req), ClientIp.of(req), username);
        } catch (IllegalArgumentException e) {
            m.addAttribute("error", e.getMessage());
            return demoPage(m, req);
        }
        flash.addFlashAttribute("openLinks", true); // the panel stays open, so the link is there to copy
        return "redirect:/admin/demo/users"; // the new link is the first row of the list, with a Copy button
    }

    /** Ends a demo account now: it cannot sign in any more, and within a minute its machines (and, on the shared machine, its account and files) are removed. */
    @PostMapping("/admin/users/{id}/end-demo")
    String endDemo(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id) {
        if (accounts.endDemo(id)) audit.record(p.getName(), "demo.account.end", id.toString(), "ended by an administrator", ClientIp.of(req));
        return "redirect:/admin/demo/users";
    }

    /** Removes every passkey of an account, so it signs in with its password again (for someone who has lost their devices and their mailbox). */
    @PostMapping("/admin/users/{id}/clear-passkeys")
    String clearPasskeys(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id) {
        users.findById(id).ifPresent(u -> {
            int n = passkeys.removeAll(u.username());
            if (n > 0) others.end(u.username(), u.username().equalsIgnoreCase(p.getName()) ? req : null);
            audit.record(p.getName(), "passkey.cleared", u.username(), n + " removed by an administrator", ClientIp.of(req));
        });
        return "redirect:/admin/users";
    }

    /** Lets an account whose recovery was locked by wrong PINs ask for a link again. */
    /** Sends a new setup link to an account that has not chosen its password yet, for a link that was lost or has expired. */
    @PostMapping("/admin/users/{id}/invite")
    String invite(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                  org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        AppUser u = users.findById(id).orElse(null);
        if (u != null && !u.demo() && links.invite(u, links.baseUrl(req), ClientIp.of(req))) flash.addFlashAttribute("done", "A setup link is being emailed to " + u.username() + ".");
        else flash.addFlashAttribute("error", "No setup link was sent. It needs email to be configured, and an enabled account that has not yet chosen a password.");
        return "redirect:/admin/users";
    }

    @PostMapping("/admin/users/{id}/unlock-recovery")
    String unlockRecovery(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id) {
        if (accounts.unlockRecovery(id)) audit.record(p.getName(), "recovery.unlocked", id.toString(), "by an administrator", ClientIp.of(req));
        return "redirect:/admin/users";
    }

    /** Stops an account signing in, ends its sessions and shells, and takes its keys off the hosts. */
    @PostMapping("/admin/users/{id}/disable")
    String disable(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                   org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        String error = accounts.disable(p.getName(), id);
        if (error != null) {
            flash.addFlashAttribute("error", error);
            return "redirect:/admin/users";
        }
        links.voidAll(id); // a recovery link or code from before must not work when the account is enabled again
        codes.remove(id);
        AppUser u = users.findById(id).orElseThrow();
        List<String> problems = hostAccess.apply(id, users.findByUsernameIgnoreCase(p.getName()).orElseThrow().id());
        audit.record(p.getName(), "user.disable", u.username(), problems.isEmpty() ? "" : "keys not removed: " + String.join("; ", problems), ClientIp.of(req));
        flash.addFlashAttribute("done", u.username() + " is disabled.");
        flash.addFlashAttribute("problems", problems);
        return "redirect:/admin/users";
    }

    @PostMapping("/admin/users/{id}/enable")
    String enable(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                  org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        if (accounts.enable(id)) {
            AppUser u = users.findById(id).orElseThrow();
            List<String> problems = hostAccess.apply(id, users.findByUsernameIgnoreCase(p.getName()).orElseThrow().id());
            audit.record(p.getName(), "user.enable", u.username(), problems.isEmpty() ? "" : "keys not installed: " + String.join("; ", problems), ClientIp.of(req));
            flash.addFlashAttribute("done", u.username() + " is enabled.");
            flash.addFlashAttribute("problems", problems);
        }
        return "redirect:/admin/users";
    }

    /** Renames an account. Its sessions and shells end, and the keys on hosts are written again with the new name. */
    @PostMapping("/admin/users/{id}/rename")
    String rename(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                  @RequestParam(defaultValue = "") String username, org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        AppUser admin = users.findByUsernameIgnoreCase(p.getName()).orElseThrow();
        String old = users.findById(id).map(AppUser::username).orElse("");
        String error = accounts.rename(id, username);
        if (error != null) {
            flash.addFlashAttribute("error", error);
            return "redirect:/admin/users";
        }
        String now = users.findById(id).orElseThrow().username();
        passkeys.rename(old, now);
        hostAccess.endShells(id);
        List<String> problems = hostAccess.apply(id, admin.id());
        audit.record(p.getName(), "user.rename", now, "was " + old, ClientIp.of(req));
        flash.addFlashAttribute("done", old + " is now " + now + ".");
        flash.addFlashAttribute("problems", problems);
        return "redirect:/admin/users"; // an administrator who renamed themselves is sent to sign in again
    }

    @PostMapping("/admin/users/{id}/email")
    String email(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                 @RequestParam(defaultValue = "") String email, org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        String old = users.findById(id).map(AppUser::email).orElse(null);
        String error = accounts.changeEmail(id, email);
        if (error != null) {
            flash.addFlashAttribute("error", error);
            return "redirect:/admin/users";
        }
        AppUser u = users.findById(id).orElseThrow();
        links.voidAll(id); // a link sent to the old address must not work
        if (!u.email().equalsIgnoreCase(old)) links.notifyEmailChanged(u, old);
        audit.record(p.getName(), "user.email", u.username(), "changed by an administrator", ClientIp.of(req));
        flash.addFlashAttribute("done", "Email address of " + u.username() + " saved.");
        return "redirect:/admin/users";
    }

    /**
     * Deletes a disabled account. Its keys are taken off the hosts first, and if that fails on any host nothing is deleted, unless
     * {@code anyway}: once the account is gone, so is the record of which hosts to go back to.
     */
    @PostMapping("/admin/users/{id}/delete")
    String delete(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                  @RequestParam(defaultValue = "false") boolean anyway, org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null || u.demo() || u.enabled()) {
            flash.addFlashAttribute("error", "Only a disabled account can be deleted.");
            return "redirect:/admin/users";
        }
        List<String> problems = hostAccess.apply(id, users.findByUsernameIgnoreCase(p.getName()).orElseThrow().id());
        if (!problems.isEmpty() && !anyway) {
            flash.addFlashAttribute("error", u.username() + " was not deleted: its keys could not be removed from every host. "
                    + "Try again when they can be reached, or tick \"even if keys remain\".");
            flash.addFlashAttribute("problems", problems);
            return "redirect:/admin/users";
        }
        passkeys.forget(u.username());
        String error = accounts.delete(id);
        if (error != null) {
            flash.addFlashAttribute("error", error);
            return "redirect:/admin/users";
        }
        audit.record(p.getName(), "user.delete", u.username(), problems.isEmpty() ? "" : "keys may remain: " + String.join("; ", problems), ClientIp.of(req));
        flash.addFlashAttribute("done", u.username() + " is deleted.");
        flash.addFlashAttribute("problems", problems);
        return "redirect:/admin/users";
    }

    @PostMapping("/admin/users/demo-links/{id}/revoke")
    String revokeDemoLink(java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @org.springframework.web.bind.annotation.PathVariable java.util.UUID id,
                          org.springframework.web.servlet.mvc.support.RedirectAttributes flash) {
        DemoSignupService demo = demos.getIfAvailable();
        if (demo != null) demo.revokeInvite(id, p.getName(), ClientIp.of(req));
        flash.addFlashAttribute("openLinks", true); // the panel stays open, so the link is there to copy
        return "redirect:/admin/demo/users";
    }

    @GetMapping("/admin/users")
    String list(Model m, java.security.Principal p, jakarta.servlet.http.HttpServletRequest req) {
        m.addAttribute("me", p.getName());
        return page(m, req);
    }

    @PostMapping("/admin/users")
    String create(Model m, java.security.Principal p, jakarta.servlet.http.HttpServletRequest req, @RequestParam String username, @RequestParam String email,
                  @RequestParam(defaultValue = "false") boolean admin) {
        m.addAttribute("me", p.getName());
        try {
            // Never a demo account: the only way to have one is a demo link, which also names who it is for and sets when it ends.
            var created = accounts.createUser(username, email, admin, false);
            audit.record(p.getName(), "user.create", created.user().username(), admin ? "administrator" : "user");
            m.addAttribute("createdName", created.user().username());
            m.addAttribute("createdPassword", created.temporaryPassword());
            m.addAttribute("invited", links.invite(created.user(), links.baseUrl(req), ClientIp.of(req)));
        } catch (IllegalArgumentException e) {
            m.addAttribute("error", e.getMessage());
        }
        return page(m, req); // rendered directly, never redirected, so the one-time password is not stored in a session
    }

    @GetMapping("/admin/demo/users")
    String demoUsers(Model m, jakarta.servlet.http.HttpServletRequest req) {
        return demoPage(m, req);
    }

    private String demoPage(Model m, jakarta.servlet.http.HttpServletRequest req) {
        m.addAttribute("baseUrl", links.baseUrl(req));
        m.addAttribute("demoAccounts", users.findAllByOrderByUsernameAsc().stream().filter(AppUser::demo).toList());
        DemoSignupService demo = demos.getIfAvailable();
        m.addAttribute("demoLinks", demo != null);
        m.addAttribute("sharedMachine", shared.getIfAvailable() != null);
        m.addAttribute("invites", demo == null ? java.util.List.of() : demo.invites());
        m.addAttribute("demoNotes", demo == null ? java.util.Map.of() : demo.notesByAccount());
        return "demo-users";
    }

    private String page(Model m, jakarta.servlet.http.HttpServletRequest req) {
        m.addAttribute("baseUrl", links.baseUrl(req));
        var everyone = users.findAllByOrderByUsernameAsc();
        m.addAttribute("accounts", everyone.stream().filter(a -> !a.demo()).toList());
        m.addAttribute("mail", links.mailEnabled());
        m.addAttribute("passkeyCounts", passkeys.counts());
        m.addAttribute("admins", users.countByAdminTrueAndEnabledTrue());
        return "users";
    }
}
