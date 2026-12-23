package net.classesarecode.triplej.cochall.auth;

import java.security.SecureRandom;
import java.util.Base64;
import java.util.regex.Pattern;

import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AccountService {

    public static final int MIN_PASSWORD = 12;
    public static final int MAX_PASSWORD = 72; // bcrypt ignores or rejects anything longer
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final Pattern USERNAME = Pattern.compile("^[a-z0-9][a-z0-9._-]{1,31}$");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final AppUserRepository users;
    private final PasswordEncoder encoder;
    private final RecoveryPins pins;

    public AccountService(AppUserRepository users, PasswordEncoder encoder, RecoveryPins pins) {
        this.users = users;
        this.encoder = encoder;
        this.pins = pins;
    }

    /** Stops an account signing in and ends its sessions. Returns why not, or null when done. */
    public String disable(String actor, java.util.UUID id) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null) return "No such account.";
        if (u.demo()) return "Demo accounts are ended from the Demo users page.";
        if (u.username().equalsIgnoreCase(actor)) return "You cannot disable your own account.";
        if (u.admin() && u.enabled() && users.countByAdminTrueAndEnabledTrue() <= 1) return "The last administrator cannot be disabled.";
        u.disable();
        users.save(u);
        return null;
    }

    /** Lets a disabled account sign in again. Sessions from before stay finished. */
    public boolean enable(java.util.UUID id) {
        return users.findById(id).filter(u -> !u.demo()).map(u -> { u.enable(); users.save(u); return true; }).orElse(false);
    }

    /** Gives an account another username. Everything else about it stays. Returns why not, or null when done. */
    @Transactional
    public String rename(java.util.UUID id, String username) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null) return "No such account.";
        if (u.demo()) return "Demo accounts cannot be renamed.";
        String name = username == null ? "" : username.strip().toLowerCase();
        if (!USERNAME.matcher(name).matches()) return "Username: 2 to 32 characters, lowercase letters, digits, dot, dash, underscore.";
        if (name.equalsIgnoreCase(u.username())) return "That is already the username.";
        if (users.existsByUsernameIgnoreCase(name)) return "That username is taken.";
        u.rename(name);
        users.save(u);
        return null;
    }

    /** Sets an account's email address. Returns why not, or null when done. */
    @Transactional
    public String changeEmail(java.util.UUID id, String email) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null) return "No such account.";
        if (u.demo()) return "Demo accounts have no email address to change.";
        String mail = normaliseEmail(email);
        if (!validEmail(mail)) return "Enter a valid email address.";
        u.changeEmail(mail);
        users.save(u);
        return null;
    }

    /** Removes a disabled account and everything it owns. The audit log keeps what it did. Returns why not, or null when done. */
    @Transactional
    public String delete(java.util.UUID id) {
        AppUser u = users.findById(id).orElse(null);
        if (u == null) return "No such account.";
        if (u.demo()) return "Demo accounts are ended from the Demo users page.";
        if (u.enabled()) return "Disable the account first.";
        users.delete(u); // the database removes its chats, grants, keys and codes with it
        return null;
    }

    public static String randomPassword() {
        byte[] b = new byte[18];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    public static String normaliseEmail(String email) {
        return email == null ? "" : email.strip().toLowerCase();
    }

    /** Returns a problem description, or null when the password is acceptable. */
    public static String passwordProblem(String password, String username) {
        if (password == null || password.length() < MIN_PASSWORD) return "Use at least " + MIN_PASSWORD + " characters.";
        if (password.length() > MAX_PASSWORD) return "Use at most " + MAX_PASSWORD + " characters.";
        if (password.equalsIgnoreCase(username)) return "The password must not be your username.";
        return null;
    }

    public static boolean validEmail(String email) {
        return email != null && email.length() <= 254 && EMAIL.matcher(email).matches();
    }

    /**
     * Completes the forced first login or an ordinary password change. The account must give its current
     * password; an account with no email must also supply one. Returns an error message, or null on success.
     */
    @Transactional
    public String changeCredentials(String username, String current, String email, String next, String confirm) {
        AppUser u = users.findByUsernameIgnoreCase(username).orElseThrow();
        if (current == null || !encoder.matches(current, u.passwordHash())) return "The current password is not correct.";
        return choose(u, email, next, confirm);
    }

    /** The same for someone signed in by an emailed link, who is not asked for the current password. */
    @Transactional
    public String chooseCredentials(String username, String email, String next, String confirm) {
        return choose(users.findByUsernameIgnoreCase(username).orElseThrow(), email, next, confirm);
    }

    /** Replaces a one-time password with one nobody knows, for an account that will sign in with a passkey instead. */
    @Transactional
    public AppUser retireTemporaryPassword(String username) {
        AppUser u = users.findByUsernameIgnoreCase(username).orElseThrow();
        u.setChosenPassword(encoder.encode(randomPassword()), null);
        return users.save(u);
    }

    private String choose(AppUser u, String email, String next, String confirm) {
        String newEmail = null;
        if (u.email() == null) {
            newEmail = normaliseEmail(email);
            if (!validEmail(newEmail)) return "Enter a valid email address.";
        }
        String problem = passwordProblem(next, u.username());
        if (problem != null) return problem;
        if (!next.equals(confirm)) return "The two new passwords do not match.";
        if (encoder.matches(next, u.passwordHash())) return "Choose a password different from the current one.";
        u.setChosenPassword(encoder.encode(next), newEmail);
        users.save(u);
        return null;
    }

    /** Six digits, and not the ones anybody would try first. */
    static String pinProblem(String pin) {
        if (pin == null || !pin.matches("[0-9]{6}")) return "The PIN must be exactly 6 digits.";
        if (pin.chars().distinct().count() == 1 || "0123456789".contains(pin) || "9876543210".contains(pin)) return "Choose a PIN that is harder to guess.";
        return null;
    }

    /** Sets the account's recovery PIN, which also unlocks recovery. The caller has already checked who is asking. */
    @Transactional
    public String chooseRecoveryPin(String username, String pin, String confirm) {
        AppUser u = users.findByUsernameIgnoreCase(username).orElseThrow();
        String problem = pinProblem(pin);
        if (problem != null) return problem;
        if (!pin.equals(confirm)) return "The two PINs do not match.";
        u.chooseRecoveryPin(pins.hash(pin));
        users.save(u);
        return null;
    }

    /** True when this is the account's password. */
    public boolean passwordMatches(AppUser u, String password) { return password != null && !password.isEmpty() && encoder.matches(password, u.passwordHash()); }

    /** An administrator lets a locked account recover again. */
    @Transactional
    public boolean unlockRecovery(java.util.UUID id) {
        return users.findById(id).map(u -> { u.unlockRecovery(); users.save(u); return true; }).orElse(false);
    }

    public record Created(AppUser user, String temporaryPassword) { }

    /** A demo account for someone who opened a link an administrator made: there is no email address, so it gets a placeholder that can never receive mail. */
    @Transactional
    public AppUser createInviteDemo(java.time.Instant expiresAt) { return newDemo(null, expiresAt); }

    /**
     * Ends a demo account now. It can no longer sign in, and the sweeper removes it, its machines and (on the shared demo machine) its
     * account and files within a minute, which frees its name. False if there is no such demo account.
     */
    @Transactional
    public boolean endDemo(java.util.UUID id) {
        return users.findById(id).filter(AppUser::demo).map(u -> { u.expireAt(java.time.Instant.now()); users.save(u); return true; }).orElse(false);
    }

    private AppUser newDemo(String mail, java.time.Instant expiresAt) {
        String name;
        do {
            name = "demo-" + java.util.HexFormat.of().formatHex(randomBytes(4));
        } while (users.existsByUsernameIgnoreCase(name));
        if (mail == null) mail = name + "@invite.invalid";
        AppUser u = new AppUser(name, mail, encoder.encode(randomPassword()), false);
        u.makeDemo();
        u.setChosenPassword(u.passwordHash(), null); // not a temporary password: nobody is asked to change it
        u.expireAt(expiresAt);
        return users.save(u);
    }

    private static byte[] randomBytes(int n) {
        byte[] b = new byte[n];
        new java.security.SecureRandom().nextBytes(b);
        return b;
    }

    /** Creates an account with a generated one-time password that must be changed at first login. */
    @Transactional
    public Created createUser(String username, String email, boolean admin) { return createUser(username, email, admin, false); }

    /** A demo user may only use demo sandboxes and cannot be an administrator. */
    @Transactional
    public Created createUser(String username, String email, boolean admin, boolean demo) {
        if (admin && demo) throw new IllegalArgumentException("A demo user cannot be an administrator.");
        String name = username == null ? "" : username.strip().toLowerCase();
        if (!USERNAME.matcher(name).matches()) throw new IllegalArgumentException("Username: 2 to 32 characters, lowercase letters, digits, dot, dash, underscore.");
        String mail = normaliseEmail(email);
        if (!validEmail(mail)) throw new IllegalArgumentException("Enter a valid email address.");
        if (users.existsByUsernameIgnoreCase(name)) throw new IllegalArgumentException("That username is taken.");
        String temp = randomPassword();
        AppUser u = new AppUser(name, mail, encoder.encode(temp), admin);
        if (demo) u.makeDemo();
        u = users.save(u);
        return new Created(u, temp);
    }
}
