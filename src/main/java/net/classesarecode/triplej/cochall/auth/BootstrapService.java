package net.classesarecode.triplej.cochall.auth;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * First-run bootstrap. With no accounts, creates the default {@code admin} account with an initial
 * password: read from {@code cochall.bootstrap.admin-password-file} if that is set, otherwise
 * {@code cochall.bootstrap.admin-initial-password}, which is {@code admin} unless overridden. The account
 * has no email address and must set one, and a new password that meets the password policy, at its first
 * login, so the initial password can never be kept. Until then it is re-announced every 30 seconds. It is
 * created only when there are no accounts at all: an existing account, this one included, is never replaced,
 * renewed or reset by a restart (only the explicit {@code reset-admin} recovery setting does that). A well-known initial password makes an exposed deployment open to the first
 * visitor, so this is for development only.
 *
 * <p>TEMPORARY, for development. The plan's rule is that the first admin is created only through a local
 * CLI or a single-use token (docs/adr/0004). Set {@code cochall.bootstrap.default-admin=false} to turn
 * this off; it is to be removed when that mechanism exists.
 */
@Component
public class BootstrapService implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(BootstrapService.class);

    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final PasskeyService passkeys;
    private final RecoveryCodes codes;
    private final String username;
    private final String passwordFile;
    private final String initialPassword;
    private final boolean enabled;
    private final boolean resetAdmin;
    private static final SecureRandom RANDOM = new SecureRandom();
    private volatile String oneTimePassword;

    public BootstrapService(AppUserRepository users, PasswordEncoder encoder, PasskeyService passkeys, RecoveryCodes codes,
                            @Value("${cochall.bootstrap.admin-username:}") String username,
                            @Value("${cochall.bootstrap.admin-password-file:}") String passwordFile,
                            @Value("${cochall.bootstrap.admin-initial-password:}") String initialPassword,
                            @Value("${cochall.bootstrap.default-admin:true}") boolean enabled,
                            @Value("${cochall.bootstrap.reset-admin:false}") boolean resetAdmin) {
        this.users = users;
        this.encoder = encoder;
        this.passkeys = passkeys;
        this.codes = codes;
        this.username = username;
        this.passwordFile = passwordFile;
        this.initialPassword = initialPassword;
        this.enabled = enabled;
        this.resetAdmin = resetAdmin;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!enabled) {
            log.info("Administrator bootstrap is disabled (cochall.bootstrap.default-admin=false).");
            return;
        }
        long count = users.count();
        if (resetAdmin && count > 0) {
            resetAdminAccount();
        } else if (count == 0) {
            create();
        }
        // Otherwise accounts exist: an existing account is never replaced or changed here.
    }

    /** Twenty characters from an alphabet with nothing that reads as something else (no 0 and O, no 1, l and I). */
    private static String random(int length, String alphabet) {
        var out = new StringBuilder();
        for (int i = 0; i < length; i++) out.append(alphabet.charAt(RANDOM.nextInt(alphabet.length())));
        return out.toString();
    }

    private static boolean set(String value) { return value != null && !value.isBlank(); }

    /** The password from the file or the setting when the deployment gives one, and otherwise a random one. */
    private String choosePassword(String name) {
        if (set(passwordFile)) {
            try {
                String p = Files.readString(Path.of(passwordFile)).strip();
                if (AccountService.passwordProblem(p, name) != null) throw new IllegalStateException("admin-password-file: " + AccountService.passwordProblem(p, name));
                return p;
            } catch (IOException e) {
                throw new IllegalStateException("cannot read admin-password-file " + passwordFile, e);
            }
        }
        // A given one is deliberately exempt from the password policy: it must be replaced at first login.
        return set(initialPassword) ? initialPassword : random(20, "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789");
    }

    private String randomName() { return "admin-" + random(6, "abcdefghijkmnpqrstuvwxyz23456789"); }

    private void create() {
        String name = set(username) ? username : randomName();
        String password = choosePassword(name);
        users.save(new AppUser(name, null, encoder.encode(password), true));
        announce("No accounts found: created the first administrator.", name, password);
    }

    /**
     * Recovery for a lost admin password. With {@code cochall.bootstrap.reset-admin} set, the first administrator (the oldest one, or
     * the one {@code admin-username} names) gets a new password, is enabled, and must change it at next login. It is the same account,
     * so its email address, host grants and management keys are kept; its passkeys and recovery code are removed. Turn the setting off
     * again afterwards: while it is on, every restart does this.
     */
    private void resetAdminAccount() {
        AppUser u = (set(username) ? users.findByUsernameIgnoreCase(username) : users.findFirstByAdminTrueOrderByCreatedAtAsc()).orElse(null);
        if (u == null) {
            create();
            return;
        }
        String password = choosePassword(u.username());
        u.restoreAdmin(encoder.encode(password));
        u.unlockRecovery();
        passkeys.removeAll(u.username()); // while it has passkeys its password is refused, so they would leave it locked out
        users.save(u);
        codes.remove(u.id()); // a printed code from before the reset must not sign in
        announce("RESET: the administrator's password was reset. Remove COCHALL_RESET_ADMIN now, or every restart will reset it again.",
                u.username(), password);
    }

    /** Writes how to sign in to the log, once. A password the deployment supplied is not repeated there. */
    private void announce(String what, String name, String password) {
        oneTimePassword = password;
        String shown = set(passwordFile) ? "the password in " + passwordFile
                : set(initialPassword) ? "the password set in COCHALL_ADMIN_INITIAL_PASSWORD" : "password '" + password + "'";
        log.warn("{} COCHALL SETUP: sign in as '{}' with {}, then set your email address and a new password. This is not logged again.", what, name, shown);
    }

    /** For tests. */
    String oneTimePassword() { return oneTimePassword; }
}
