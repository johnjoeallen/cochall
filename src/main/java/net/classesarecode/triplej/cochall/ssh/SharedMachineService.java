package net.classesarecode.triplej.cochall.ssh;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.AuditService;
import net.classesarecode.triplej.cochall.auth.SharedAccountAssigner;

/**
 * The shared demo machines: each person has a named Linux account, with a home directory on a disk of its own, on every machine
 * (one per distribution), and chooses a distribution by choosing a machine. Cochall asks each machine's account helper
 * (demo-vm/cochall-accounts) to create and remove accounts; the helper decides everything that matters and refuses anything it did
 * not make. Cochall's job is to remember who has which name and uid, so that after a VM is rebuilt every account comes back with the
 * same uid and therefore the same files. A person has the same name and uid everywhere.
 *
 * <p>The account is an ordinary SSH target reached through the normal host, key and session code: the host is a DEMO host and its
 * single allowed account is the person's own name.
 */
@Service
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
public class SharedMachineService implements SharedAccountAssigner, DemoHostEnsurer {

    /** Host names of shared accounts start with this; it is how the sandbox service knows to hand them to us. */
    static final String HOST_PREFIX = "shared-";
    /** The same pattern the helper enforces, so a bad name is refused here with a clear message and never sent. */
    public static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_-]{2,30}$");
    /** Names the machine itself uses, which the helper also refuses (demo-vm/cochall-accounts, RESERVED): turned away here first, so a link is never made that cannot work. */
    static final java.util.Set<String> RESERVED = java.util.Set.of("root", "daemon", "bin", "sys", "sync", "games", "man", "lp", "mail", "news", "uucp",
            "proxy", "www-data", "backup", "list", "irc", "nobody", "sshd", "sandbox", "cochall-admin", "admin", "administrator", "demo", "user", "guest", "operator");

    private final AccountControl control;
    private final DemoMachines machines;
    private final HostService hosts;
    private final SshConnector connector;
    private final AppUserRepository users;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final int uidMin;
    private final int uidMax;

    SharedMachineService(AccountControl control, DemoMachines machines, HostService hosts, SshConnector connector, AppUserRepository users,
                         JdbcTemplate jdbc, AuditService audit,
                         @Value("${shellogue.demo.shared.uid-min}") int uidMin,
                         @Value("${shellogue.demo.shared.uid-max}") int uidMax) {
        this.control = control;
        this.machines = machines;
        this.hosts = hosts;
        this.connector = connector;
        this.users = users;
        this.jdbc = jdbc;
        this.audit = audit;
        this.uidMin = uidMin;
        this.uidMax = uidMax;
        if (uidMin < 1000 || uidMin > uidMax) throw new IllegalStateException("bad shared uid range " + uidMin + "-" + uidMax);
    }

    /** One person's place on the shared machine. */
    public record Account(UUID userId, String username, int uid) { }

    /** The host a person's account on one machine is reached as. */
    static String hostName(String username, String machineKey) { return HOST_PREFIX + username + "-" + machineKey; }

    public Optional<Account> accountOf(UUID userId) {
        return jdbc.query("select user_id, username, uid from shared_account where user_id = ?",
                (rs, i) -> new Account((UUID) rs.getObject(1), rs.getString(2), rs.getInt(3)), userId).stream().findFirst();
    }

    public List<Account> accounts() {
        return jdbc.query("select user_id, username, uid from shared_account order by username",
                (rs, i) -> new Account((UUID) rs.getObject(1), rs.getString(2), rs.getInt(3)));
    }

    @Override
    public String problemWith(String username) {
        if (username == null || !NAME.matcher(username).matches())
            return "A username has 3 to 31 characters: lower case letters, digits, - and _, starting with a letter.";
        if (RESERVED.contains(username)) return username + " is a name the machine uses itself: choose another.";
        Integer n = jdbc.queryForObject("select count(*) from shared_account where lower(username) = lower(?)", Integer.class, username);
        if (n != null && n > 0) return username + " is already someone's account on the shared machine. End that demo first, or choose another name.";
        return null;
    }

    /** Records the person's name and uid, then makes their account on every machine. If a machine is down the record stays, and {@link #restoreAll} makes it later. */
    @Override
    public synchronized void assign(AppUser user, String username) {
        String problem = problemWith(username);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (accountOf(user.id()).isPresent()) throw new IllegalArgumentException("This person already has a shared account.");
        Integer top = jdbc.queryForObject("select coalesce(max(uid), ?) from shared_account", Integer.class, uidMin - 1);
        int uid = (top == null ? uidMin - 1 : top) + 1;
        if (uid > uidMax) throw new IllegalArgumentException("The shared machines have no free accounts left.");
        jdbc.update("insert into shared_account (user_id, username, uid) values (?, ?, ?)", user.id(), username, uid);
        audit.record(user.username(), "demo.shared.assign", username, "uid " + uid);
        provisionAll(user);
    }

    /** Makes sure the person's account exists on every machine, trying all of them, and throws the first failure afterwards. */
    public synchronized void provisionAll(AppUser user) {
        RuntimeException first = null;
        for (DemoMachine m : machines.all()) {
            try {
                provision(user, m);
            } catch (RuntimeException e) {
                if (first == null) first = e;
            }
        }
        if (first != null) throw first;
    }

    /** Makes sure the person's account exists on one machine with their current key, and returns their host there. Safe to repeat. */
    public synchronized Host provision(AppUser user, DemoMachine machine) {
        Account a = accountOf(user.id()).orElseThrow(() -> new IllegalArgumentException("This person has no account on the shared machines."));
        if (!user.enabled()) throw new IllegalArgumentException("This account cannot use the demo machines.");
        removeLegacyHost(user, a);
        Host host = hosts.demoHost(hostName(a.username(), machine.key()), machine.host());
        String publicKey = connector.publicKeyFor(host, user.id());
        String encoded = Base64.getEncoder().encodeToString(publicKey.getBytes(StandardCharsets.UTF_8));
        AccountControl.Result r = control.run(machine, "create " + a.username() + " " + a.uid() + " " + encoded);
        if (!r.ok()) throw new Unavailable(friendly(r));
        hosts.relocateDemo(host.id(), machine.host(), machine.port(), machine.hostKey(), SshConnector.fingerprintOf(machine.hostKey()));
        hosts.grantDemo(host.id(), user.id(), a.username());
        return hosts.find(host.id()).orElseThrow();
    }

    /**
     * Before there was one machine per distribution a person's host was just {@code shared-<name>}. Forget it once they have the new ones,
     * but only if it really is theirs: another person's host on a machine whose key ends a name can look just like it.
     */
    private void removeLegacyHost(AppUser user, Account a) {
        hosts.findByName(HOST_PREFIX + a.username()).filter(h -> hosts.canUse(user.id(), h.id(), a.username())).ifPresent(h -> hosts.deleteDemo(h.id()));
    }

    /** What a person is offered: one machine per distribution, with their host there once it exists. */
    public record Choice(String key, String label, String host) { }

    public List<Choice> choices(UUID userId) {
        Optional<Account> a = accountOf(userId);
        return machines.all().stream()
                .map(m -> new Choice(m.key(), m.label(), a.flatMap(x -> hosts.findByName(hostName(x.username(), m.key()))).map(Host::name).orElse("")))
                .toList();
    }

    public boolean hasAccount(UUID userId) { return accountOf(userId).isPresent(); }

    /** The host and account to open for this machine, making the account there first if it is not (after a rebuild, or if the machine was down). */
    public Opened open(AppUser user, String machineKey) {
        DemoMachine m = machines.find(machineKey).orElseThrow(() -> new IllegalArgumentException("Unknown machine."));
        String account = accountOf(user.id()).orElseThrow(() -> new IllegalArgumentException("This person has no account on the shared machines.")).username();
        return new Opened(provision(user, m), account);
    }

    /** A machine ready to open: the host, and the account on it. */
    public record Opened(Host host, String account) { }

    /** Called before a shell opens on one of these hosts, so a rebuilt machine gets the person's account back without anyone doing anything. */
    @Override
    public void ensure(Host host, UUID userId) {
        if (!host.isDemo() || !host.name().startsWith(HOST_PREFIX)) return;
        AppUser user = users.findById(userId).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "Your account is not available."));
        Account a = accountOf(userId).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "This machine is no longer available."));
        DemoMachine m = machines.all().stream().filter(x -> hostName(a.username(), x.key()).equals(host.name())).findFirst().orElse(null);
        if (m == null && host.name().equals(HOST_PREFIX + a.username()) && hosts.canUse(userId, host.id(), a.username())) {
            // An old one-machine host still in someone's sidebar: replace it with the new ones and say where they went.
            try {
                provisionAll(user);
            } catch (Unavailable e) {
                throw new SshFailure(SshFailure.Kind.UNREACHABLE, e.getMessage(), e);
            }
            hosts.deleteDemo(host.id());
            throw new SshFailure(SshFailure.Kind.NO_ACCESS, "Your demo machine is now one per distribution. Choose one under Demo machines in the sidebar.");
        }
        if (m == null) throw new SshFailure(SshFailure.Kind.NO_ACCESS, "This machine is not yours.");
        try {
            provision(user, m);
        } catch (Unavailable e) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE, e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new SshFailure(SshFailure.Kind.NO_ACCESS, e.getMessage(), e);
        }
    }

    /** Makes every account again on every machine, after a VM has been rebuilt. Returns the ones that could not be made, with why. */
    public List<String> restoreAll() {
        List<String> failed = new ArrayList<>();
        for (Account a : accounts()) {
            AppUser user;
            try {
                user = users.findById(a.userId()).orElseThrow(() -> new IllegalArgumentException("the user is gone"));
            } catch (RuntimeException e) {
                failed.add(a.username() + ": " + e.getMessage());
                continue;
            }
            for (DemoMachine m : machines.all()) {
                try {
                    provision(user, m);
                } catch (RuntimeException e) {
                    failed.add(a.username() + " on " + m.label() + ": " + e.getMessage());
                }
            }
        }
        audit.recordQuietly("system", "demo.shared.restore", "", failed.isEmpty() ? "all accounts" : failed.size() + " failed", null);
        return failed;
    }

    /**
     * Removes the person's account from every machine (wiping its home) and forgets it. If a machine cannot be reached the record stays, so nothing
     * is lost silently and the next attempt removes the rest.
     */
    @Override
    public synchronized void release(AppUser user) {
        Optional<Account> found = accountOf(user.id());
        if (found.isEmpty()) return;
        Account a = found.get();
        RuntimeException failure = null;
        for (DemoMachine m : machines.all()) {
            try {
                AccountControl.Result r = control.run(m, "delete " + a.username());
                // "not a demo account" (exit 3) means it is already gone from the machine, which is the state we want.
                if (!r.ok() && r.exit() != 3) throw new Unavailable(m.label() + ": " + friendly(r));
            } catch (RuntimeException e) {
                if (failure == null) failure = e;
            }
        }
        if (failure != null) throw new Unavailable("The shared-machine account of " + user.username() + " could not be removed yet: " + failure.getMessage());
        for (DemoMachine m : machines.all()) hosts.findByName(hostName(a.username(), m.key())).ifPresent(h -> hosts.deleteDemo(h.id()));
        jdbc.update("delete from shared_account where user_id = ?", user.id());
        audit.record(user.username(), "demo.shared.release", a.username(), "account and home removed");
    }

    /**
     * Stops offering a machine: people's hosts on it are forgotten (so nobody is offered or can open it), and its accounts are left on the
     * machine itself, which is how it comes back if the machine is added again and "Restore all accounts" is pressed. False if there was none.
     */
    public synchronized boolean removeMachine(String key) {
        if (machines.find(key).isEmpty()) return false;
        for (Account a : accounts()) hosts.findByName(hostName(a.username(), key)).ifPresent(h -> hosts.deleteDemo(h.id()));
        return machines.remove(key);
    }

    /** Null if the machine's helper answers; otherwise why not (for the administrator, not for visitors). */
    public String connectionProblem(DemoMachine m) {
        try {
            AccountControl.Result r = control.run(m, "list");
            return r.ok() ? null : "The machine refused the command: " + friendly(r);
        } catch (SshFailure e) {
            return e.getMessage();
        } catch (RuntimeException e) {
            return e.toString();
        }
    }

    /** The machine's helper refused or failed; the message is fit to show the visitor. */
    public static class Unavailable extends RuntimeException {
        public Unavailable(String message) { super(message); }
    }

    private static String friendly(AccountControl.Result r) {
        String e = r.err() == null ? "" : r.err().strip();
        if (e.startsWith("error: ")) e = e.substring(7);
        if (e.isEmpty()) e = "The demo machine could not do that.";
        return e.length() > 200 ? e.substring(0, 200) : e;
    }
}
