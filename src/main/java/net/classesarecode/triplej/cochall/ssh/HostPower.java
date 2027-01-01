package net.classesarecode.triplej.cochall.ssh;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumSet;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Powers a host off, and wakes one with Wake-on-LAN. Both go through a management account. The wake packet is a
 * broadcast on the sleeping host's network, which Cochall itself is usually not on, so another host there sends it.
 * Anyone granted a host may wake it, so that uses Cochall's own wake key, which can only run {@code cochall-wake}; the
 * rest is done with the administrator's own key.
 */
@Service
public class HostPower {

    static final String HELPER = "/usr/local/sbin/cochall-poweroff";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** The address of the card the host's default route uses. */
    private static final String READ_MAC = "i=$(ip -o route show default | sed -n 's/.* dev \\([^ ]*\\).*/\\1/p' | head -n 1); "
            + "[ -n \"$i\" ] && cat \"/sys/class/net/$i/address\"";

    private static final Logger log = LoggerFactory.getLogger(HostPower.class);

    private final SshConnector connector;
    private final HostService hosts;
    /** Why each host now taken to be off failed its check, so that the log says it once and not at every check. */
    private final Map<UUID, String> failures = new ConcurrentHashMap<>();

    HostPower(SshConnector connector, HostService hosts) {
        this.connector = connector;
        this.hosts = hosts;
    }

    /** Whether everything needed to wake the host has been set. */
    static boolean wakeable(Host host) {
        return !host.isDemo() && host.macAddress() != null && host.wakeVia() != null;
    }

    /**
     * Whether the host answers a ping, or else accepts a connection on its SSH port (for a host or network that drops
     * pings, and an image without the ping program). One that does neither is taken to be off or asleep, and the log says
     * why: once when that starts or the reason changes, and once when the host answers again.
     */
    public boolean reachable(Host host) {
        long start = System.nanoTime();
        String ping = ping(host.hostname());
        long pinged = System.nanoTime();
        String ssh = ping == null ? null : connect(host);
        long pingMillis = TimeUnit.NANOSECONDS.toMillis(pinged - start);
        long sshMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - pinged);

        if (ping == null || ssh == null) {
            if (ping != null) log.debug("Host {} ({}): ping failed after {} ms ({}), but port {} accepted a connection",
                    host.name(), host.hostname(), pingMillis, ping, host.port());
            if (failures.remove(host.id()) != null) log.info("Host {} ({}) is answering again", host.name(), host.hostname());
            return true;
        }
        String why = resolved(host.hostname()) + "; ping: " + ping + "; port " + host.port() + ": " + ssh;
        log.debug("Host {} ({}) did not answer: {}; ping took {} ms, port {} ms", host.name(), host.hostname(), why, pingMillis, sshMillis);
        if (!why.equals(failures.put(host.id(), why))) {
            log.warn("Host {} ({}) is shown as offline: {}; ping took {} ms, port {} ms", host.name(), host.hostname(), why, pingMillis, sshMillis);
        }
        return false;
    }

    /**
     * Null if the host answered, and otherwise why not. {@code hostname} was validated when the host was added, and starts
     * with a letter or digit, so it is no option.
     */
    private static String ping(String hostname) {
        try {
            var ping = new ProcessBuilder("ping", "-c", "1", "-W", "2", hostname)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            if (!ping.waitFor(3, TimeUnit.SECONDS)) {
                ping.destroyForcibly();
                return "no result within 3 s";
            }
            if (ping.exitValue() == 0) return null;
            String error = new String(ping.getErrorStream().readNBytes(300), StandardCharsets.UTF_8).strip();
            return "exit " + ping.exitValue() + (error.isEmpty() ? " (no reply)" : ", " + error);
        } catch (IOException e) {
            return "could not run ping, " + e.getMessage();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "interrupted";
        }
    }

    /** Null if the SSH port accepted a connection, and otherwise why not. */
    private static String connect(Host host) {
        try (var socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host.hostname(), host.port()), 2000);
            return null;
        } catch (IOException e) {
            return e.getClass().getSimpleName() + ", " + e.getMessage();
        }
    }

    /** What the name stands for here, which need not be what it stands for on another machine. */
    private static String resolved(String hostname) {
        try {
            return "resolves to " + java.net.InetAddress.getByName(hostname).getHostAddress();
        } catch (java.net.UnknownHostException e) {
            return "the name does not resolve";
        }
    }

    public void powerOff(Host host, UUID adminId) {
        if (!host.powerOff()) throw new IllegalArgumentException("Power off is not enabled for this host.");
        run(host, adminId, "sudo -n " + HELPER);
    }

    public void wake(Host host) {
        String mac = HostService.macAddress(host.macAddress());
        Host relay = host.wakeVia() == null ? null : hosts.find(host.wakeVia()).orElse(null);
        if (mac == null || relay == null) throw new IllegalArgumentException("Set the MAC address and the host that sends the wake packet first.");
        try {
            run(relay, () -> connector.connectWake(relay), mac);
        } catch (SshFailure e) {
            if (e.kind() != SshFailure.Kind.AUTH_FAILED) throw new IllegalArgumentException(e.getMessage());
            throw new IllegalArgumentException(relay.name() + " does not have Cochall's wake key yet: an administrator has to run its setup script again.");
        }
    }

    public String readMacAddress(Host host, UUID adminId) {
        String mac = HostService.macAddress(run(host, adminId, READ_MAC));
        if (mac == null) throw new IllegalArgumentException("The host did not say which network card it uses.");
        return mac;
    }

    /** Runs one command as the host's management account and returns what it printed. */
    private String run(Host host, UUID adminId, String command) {
        try {
            return run(host, () -> connector.connectManagement(host, adminId), command);
        } catch (SshFailure e) {
            throw new IllegalArgumentException(e.getMessage());
        }
    }

    private String run(Host host, java.util.function.Supplier<org.apache.sshd.client.session.ClientSession> connect, String command) {
        if (host.managementAccount() == null) throw new IllegalArgumentException(host.name() + " has no management account.");
        try (var session = connect.get(); ChannelExec ch = session.createExecChannel(command)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            ch.setOut(out);
            ch.setErr(err);
            ch.open().verify(TIMEOUT);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), TIMEOUT);
            Integer status = ch.getExitStatus();
            if (status == null || status != 0) {
                String why = err.toString(StandardCharsets.UTF_8).strip();
                if (why.length() > 300) why = why.substring(0, 300);
                throw new IllegalArgumentException(host.name() + ": " + (status == null ? "no result" : "exit " + status) + (why.isEmpty() ? "" : ", " + why));
            }
            return out.toString(StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new IllegalArgumentException("The management connection failed: " + SshConnector.rootMessage(e));
        }
    }
}
