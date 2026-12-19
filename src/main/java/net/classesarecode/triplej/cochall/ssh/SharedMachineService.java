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
 * The shared demo machine: each person has a named Linux account on one VM, with a home directory on a disk of its own,
 * instead of a container to themselves. Cochall asks the VM's account helper (demo-vm/cochall-accounts) to create and
 * remove accounts; the helper decides everything that matters and refuses anything it did not make. Cochall's job is to
 * remember who has which name and uid, so that after the VM is rebuilt every account comes back with the same uid and
 * therefore the same files.
 *
 * <p>The account is an ordinary SSH target reached through the normal host, key and session code, like a sandbox: the
 * host is a DEMO host and its single allowed account is the person's own name.
 */
@Service
@ConditionalOnProperty(name = "shellogue.demo.shared.enabled", havingValue = "true")
public class SharedMachineService implements SharedAccountAssigner {

    /** Host names of shared accounts start with this; it is how the sandbox service knows to hand them to us. */
    static final String HOST_PREFIX = "shared-";
    /** The same pattern the helper enforces, so a bad name is refused here with a clear message and never sent. */
    public static final Pattern NAME = Pattern.compile("^[a-z][a-z0-9_-]{2,30}$");
    /** Names the machine itself uses, which the helper also refuses (demo-vm/cochall-accounts, RESERVED): turned away here first, so a link is never made that cannot work. */
    static final java.util.Set<String> RESERVED = java.util.Set.of("root", "daemon", "bin", "sys", "sync", "games", "man", "lp", "mail", "news", "uucp",
            "proxy", "www-data", "backup", "list", "irc", "nobody", "sshd", "sandbox", "cochall-admin", "admin", "administrator", "demo", "user", "guest", "operator");

    private final AccountControl control;
    private final HostService hosts;
    private final SshConnector connector;
    private final AppUserRepository users;
    private final JdbcTemplate jdbc;
    private final AuditService audit;
    private final String vmHost;
    private final int vmPort;
    private final String vmHostKey;
    private final int uidMin;
    private final int uidMax;

    SharedMachineService(AccountControl control, HostService hosts, SshConnector connector, AppUserRepository users,
                         JdbcTemplate jdbc, AuditService audit,
                         @Value("${shellogue.demo.sandbox-host}") String vmHost,
                         @Value("${shellogue.demo.shared.port}") int vmPort,
                         @Value("${shellogue.demo.control-host-key:}") String vmHostKey,
                         @Value("${shellogue.demo.shared.uid-min}") int uidMin,
                         @Value("${shellogue.demo.shared.uid-max}") int uidMax) {
        this.control = control;
        this.hosts = hosts;
        this.connector = connector;
        this.users = users;
        this.jdbc = jdbc;
        this.audit = audit;
        this.vmHost = vmHost;
        this.vmPort = vmPort;
        this.vmHostKey = vmHostKey == null ? "" : vmHostKey.strip();
        this.uidMin = uidMin;
        this.uidMax = uidMax;
        if (uidMin < 1000 || uidMin > uidMax) throw new IllegalStateException("bad shared uid range " + uidMin + "-" + uidMax);
    }

    /** One person's place on the shared machine. */
    public record Account(UUID userId, String username, int uid) { }

    static String hostName(String username) { return HOST_PREFIX + username; }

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

    /** Records the person's name and uid, then makes their account. If the machine is down the record stays, and {@link #restoreAll} makes it later. */
    @Override
    public synchronized void assign(AppUser user, String username) {
        String problem = problemWith(username);
        if (problem != null) throw new IllegalArgumentException(problem);
        if (accountOf(user.id()).isPresent()) throw new IllegalArgumentException("This person already has a shared account.");
        Integer top = jdbc.queryForObject("select coalesce(max(uid), ?) from shared_account", Integer.class, uidMin - 1);
        int uid = (top == null ? uidMin - 1 : top) + 1;
        if (uid > uidMax) throw new IllegalArgumentException("The shared machine has no free accounts left.");
        jdbc.update("insert into shared_account (user_id, username, uid) values (?, ?, ?)", user.id(), username, uid);
        audit.record(user.username(), "demo.shared.assign", hostName(username), "uid " + uid);
        provision(user);
    }

    /** Makes sure the person's account exists on the machine with their current key, and returns their host. Safe to repeat. */
    public synchronized Host provision(AppUser user) {
        Account a = accountOf(user.id()).orElseThrow(() -> new IllegalArgumentException("This person has no account on the shared machine."));
        if (!user.enabled()) throw new IllegalArgumentException("This account cannot use the demo machine.");
        Host host = hosts.demoHost(hostName(a.username()), vmHost);
        String publicKey = connector.publicKeyFor(host, user.id());
        String encoded = Base64.getEncoder().encodeToString(publicKey.getBytes(StandardCharsets.UTF_8));
        SandboxControl.Result r = control.run("create " + a.username() + " " + a.uid() + " " + encoded);
        if (!r.ok()) throw new DemoSandboxService.SandboxUnavailable(friendly(r));
        hosts.relocateDemo(host.id(), vmHost, vmPort, vmHostKey, SshConnector.fingerprintOf(vmHostKey));
        hosts.grantDemo(host.id(), user.id(), a.username());
        return hosts.find(host.id()).orElseThrow();
    }

    /** Called before a shell opens on one of these hosts, so a rebuilt machine gets the person's account back without anyone doing anything. */
    void ensure(Host host, UUID userId) {
        AppUser user = users.findById(userId).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "Your account is not available."));
        Account a = accountOf(userId).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "This machine is no longer available."));
        if (!hostName(a.username()).equals(host.name())) throw new SshFailure(SshFailure.Kind.NO_ACCESS, "This machine is not yours.");
        try {
            provision(user);
        } catch (DemoSandboxService.SandboxUnavailable e) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE, e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new SshFailure(SshFailure.Kind.NO_ACCESS, e.getMessage(), e);
        }
    }

    /** Makes every account again, after the VM has been rebuilt. Returns the names that could not be made, with why. */
    public List<String> restoreAll() {
        List<String> failed = new ArrayList<>();
        for (Account a : accounts()) {
            try {
                AppUser user = users.findById(a.userId()).orElseThrow(() -> new IllegalArgumentException("the user is gone"));
                provision(user);
            } catch (RuntimeException e) {
                failed.add(a.username() + ": " + e.getMessage());
            }
        }
        audit.recordQuietly("system", "demo.shared.restore", "", failed.isEmpty() ? "all accounts" : failed.size() + " failed", null);
        return failed;
    }

    /** Removes the account from the machine (wiping its home) and forgets it. If the machine cannot be reached, the record stays so nothing is lost silently. */
    @Override
    public synchronized void release(AppUser user) {
        Optional<Account> found = accountOf(user.id());
        if (found.isEmpty()) return;
        Account a = found.get();
        SandboxControl.Result r = control.run("delete " + a.username());
        // "not a demo account" (exit 3) means it is already gone from the machine, which is the state we want.
        if (!r.ok() && r.exit() != 3) throw new DemoSandboxService.SandboxUnavailable(friendly(r));
        hosts.findByName(hostName(a.username())).ifPresent(h -> hosts.deleteDemo(h.id()));
        jdbc.update("delete from shared_account where user_id = ?", user.id());
        audit.record(user.username(), "demo.shared.release", hostName(a.username()), "account and home removed");
    }

    private static String friendly(SandboxControl.Result r) {
        String e = r.err() == null ? "" : r.err().strip();
        if (e.startsWith("error: ")) e = e.substring(7);
        if (e.isEmpty()) e = "The demo machine could not do that.";
        return e.length() > 200 ? e.substring(0, 200) : e;
    }
}
