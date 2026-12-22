package net.classesarecode.triplej.cochall.ssh;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.UUID;

import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.springframework.stereotype.Service;

import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/**
 * Installs users' public keys into the allowed accounts of a host. It connects as the host's management
 * account with the administrator's key and runs one fixed command through sudo; no general root access.
 */
@Service
public class AccessProvisioner {

    public static final String HELPER = "/usr/local/sbin/cochall-authkeys";
    /** What hosts set up before the rename still have; used when {@link #HELPER} is not there. It only accepts the older key tag. */
    static final String LEGACY_HELPER = "/usr/local/sbin/shellogue-authkeys";
    private static final String TAG = "cochall";
    private static final String LEGACY_TAG = "shellogue";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);

    public record Result(String account, boolean ok, String message) { }

    private final SshConnector connector;
    private final HostService hosts;
    private final AppUserRepository users;

    AccessProvisioner(SshConnector connector, HostService hosts, AppUserRepository users) {
        this.connector = connector;
        this.hosts = hosts;
        this.users = users;
    }

    /** Makes each allowed account's Cochall-managed keys match the current grants. */
    public List<Result> apply(Host host, UUID adminId) {
        if (host.managementAccount() == null) throw new IllegalArgumentException("This host has no management account, so keys must be installed by hand.");
        var grants = hosts.grants(host.id());
        List<Result> results = new ArrayList<>();
        try (ClientSession session = connector.connectManagement(host, adminId)) {
            for (String account : hosts.accounts(host.id())) {
                List<String[]> keys = new ArrayList<>();
                for (var g : grants) {
                    if (!g.account().equals(account)) continue;
                    users.findById(g.userId()).filter(u -> u.enabled()).ifPresent(u ->
                            keys.add(new String[] { connector.publicKeyFor(host, u.id()), u.username() }));
                }
                results.add(install(session, account, keys));
            }
        } catch (SshFailure e) {
            throw new IllegalArgumentException(e.getMessage());
        } catch (IOException e) {
            throw new IllegalArgumentException("The management connection failed: " + SshConnector.rootMessage(e));
        }
        return results;
    }

    /** Tries the current helper; if the host does not have it (or will not let us run it), tries the older one. */
    private Result install(ClientSession session, String account, List<String[]> keys) {
        Run run = run(session, HELPER, account, lines(keys, TAG));
        if (run.ok() || run.status() == null || HELPER_REFUSED.contains(run.status())) return run.result(account);
        Run legacy = run(session, LEGACY_HELPER, account, lines(keys, LEGACY_TAG));
        if (legacy.ok()) return legacy.result(account);
        return new Result(account, false, run.message() + " (the older helper did not work either: " + legacy.message() + ")");
    }

    /** Exit codes cochall-authkeys itself returns for a bad account or key line: the helper ran, so there is no older one to try. */
    private static final java.util.Set<Integer> HELPER_REFUSED = java.util.Set.of(2, 3, 4);

    private static String lines(List<String[]> keys, String tag) {
        StringBuilder out = new StringBuilder();
        for (String[] k : keys) out.append(k[0]).append(' ').append(tag).append(':').append(k[1]).append('\n');
        return out.toString();
    }

    private record Run(boolean ok, Integer status, String message) {
        Result result(String account) { return new Result(account, ok, message); }
    }

    private Run run(ClientSession session, String helper, String account, String keys) {
        try (ChannelExec ch = session.createExecChannel("sudo -n " + helper + " " + account)) {
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            ch.setIn(new ByteArrayInputStream(keys.getBytes(StandardCharsets.UTF_8)));
            ch.setOut(new ByteArrayOutputStream());
            ch.setErr(err);
            ch.open().verify(TIMEOUT);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), TIMEOUT);
            Integer status = ch.getExitStatus();
            if (status != null && status == 0) return new Run(true, 0, "Keys installed.");
            String why = err.toString(StandardCharsets.UTF_8).strip();
            if (why.length() > 300) why = why.substring(0, 300);
            return new Run(false, status, status == null ? "No result from the host." : "Exit " + status + (why.isEmpty() ? "" : ": " + why));
        } catch (IOException e) {
            return new Run(false, null, SshConnector.rootMessage(e));
        }
    }
}
