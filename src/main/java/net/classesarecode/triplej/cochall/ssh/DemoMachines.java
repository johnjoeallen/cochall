package net.classesarecode.triplej.cochall.ssh;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The shared demo machines this server offers, in the order they were added. They live in the database and are managed on the demo
 * administration page.
 *
 * <p>An empty list is filled once, from settings, so a deployment that named its machines there keeps them:
 * {@code COCHALL_DEMO_MACHINES}, machines separated by {@code ;}, each {@code key|Label|host|port|ssh-ed25519 host key}; or else the single
 * machine of {@code COCHALL_DEMO_HOST}, {@code COCHALL_DEMO_CONTROL_PORT} and {@code COCHALL_DEMO_CONTROL_HOST_KEY}, offered as Debian 13.
 * After that the settings are not read again: the page is the one place to change them.
 */
@Component
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
public class DemoMachines {

    private static final Pattern KEY = Pattern.compile("^[a-z0-9]{1,20}$");
    private static final Pattern HOST_KEY = Pattern.compile("^ssh-ed25519 [A-Za-z0-9+/=]{1,200}$");

    private final JdbcTemplate jdbc;
    private final String configured;
    private final String host;
    private final int port;
    private final String hostKey;
    private volatile boolean seeded;

    DemoMachines(JdbcTemplate jdbc,
                 @Value("${shellogue.demo.machines:}") String configured,
                 @Value("${shellogue.demo.sandbox-host}") String host,
                 @Value("${shellogue.demo.control-port}") int port,
                 @Value("${shellogue.demo.control-host-key:}") String hostKey) {
        this.jdbc = jdbc;
        this.configured = configured;
        this.host = host;
        this.port = port;
        this.hostKey = hostKey == null ? "" : hostKey.strip();
    }

    /** What the settings name: nothing at all, or the machines in {@code configured}, or the one machine of the older settings. */
    static List<DemoMachine> fromSettings(String configured, String host, int port, String hostKey) {
        List<DemoMachine> found = new ArrayList<>();
        if (configured == null || configured.isBlank()) {
            if (hostKey != null && !hostKey.isBlank()) {
                DemoMachine only = new DemoMachine("debian13", "Debian 13", host, port, hostKey.strip());
                try {
                    check(only);
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("bad COCHALL_DEMO_HOST, COCHALL_DEMO_CONTROL_PORT or COCHALL_DEMO_CONTROL_HOST_KEY: " + e.getMessage());
                }
                found.add(only);
            }
            return found;
        }
        for (String entry : configured.split(";")) {
            if (entry.isBlank()) continue;
            String[] f = entry.split("\\|", -1);
            if (f.length != 5) throw new IllegalStateException("bad demo machine (want key|Label|host|port|host key): " + entry);
            int p;
            try {
                p = Integer.parseInt(f[3].strip());
            } catch (NumberFormatException e) {
                throw new IllegalStateException("bad port for demo machine " + f[0] + ": " + f[3]);
            }
            DemoMachine m = new DemoMachine(f[0].strip(), f[1].strip(), f[2].strip(), p, f[4].strip());
            try {
                check(m);
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("bad demo machine " + f[0] + ": " + e.getMessage());
            }
            if (found.stream().anyMatch(x -> x.key().equals(m.key()))) throw new IllegalStateException("demo machine key used twice: " + m.key());
            found.add(m);
        }
        return found;
    }

    /** The parts that can be checked before connecting to fetch the host key. */
    static void checkAddress(String key, String label, String host, int port) {
        if (!KEY.matcher(key).matches()) throw new IllegalArgumentException("The key is 1 to 20 lower case letters and digits, for example debian13.");
        if (label.isBlank() || label.length() > 40) throw new IllegalArgumentException("Give it a label of up to 40 characters, for example Debian 13.");
        HostService.validate(key, host, port, null);
    }

    /** Throws IllegalArgumentException, in words for an administrator, if the machine cannot be used. */
    static void check(DemoMachine m) {
        checkAddress(m.key(), m.label(), m.host(), m.port());
        if (!HOST_KEY.matcher(m.hostKey()).matches()) throw new IllegalArgumentException("The host key must be one ssh-ed25519 public key.");
        try {
            SshConnector.fingerprintOf(m.hostKey());
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("That is not a valid ssh-ed25519 public key.");
        }
    }

    private synchronized void seed() {
        if (seeded) return;
        Integer n = jdbc.queryForObject("select count(*) from demo_machine", Integer.class);
        if (n != null && n == 0) for (DemoMachine m : fromSettings(configured, host, port, hostKey)) insert(m);
        seeded = true;
    }

    private void insert(DemoMachine m) {
        jdbc.update("insert into demo_machine (key, label, host, port, host_key) values (?,?,?,?,?)", m.key(), m.label(), m.host(), m.port(), m.hostKey());
    }

    public List<DemoMachine> all() {
        seed();
        return jdbc.query("select key, label, host, port, host_key from demo_machine order by seq",
                (rs, i) -> new DemoMachine(rs.getString(1), rs.getString(2), rs.getString(3), rs.getInt(4), rs.getString(5)));
    }

    public Optional<DemoMachine> find(String key) { return all().stream().filter(m -> m.key().equals(key)).findFirst(); }

    /** Adds the machine, or, if there is one with that key, changes it: how a machine that was rebuilt with a new host key is pinned again. Returns true if it was new. */
    public synchronized boolean save(DemoMachine m) {
        check(m);
        seed();
        int changed = jdbc.update("update demo_machine set label = ?, host = ?, port = ?, host_key = ? where key = ?", m.label(), m.host(), m.port(), m.hostKey(), m.key());
        if (changed > 0) return false;
        insert(m);
        return true;
    }

    /** Forgets the machine. False if there was none with that key. */
    public synchronized boolean remove(String key) {
        seed();
        return jdbc.update("delete from demo_machine where key = ?", key) > 0;
    }
}
