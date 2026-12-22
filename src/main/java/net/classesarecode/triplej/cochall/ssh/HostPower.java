package net.classesarecode.triplej.cochall.ssh;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumSet;
import java.util.UUID;

import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.springframework.stereotype.Service;

/**
 * Powers a host off, and wakes one with Wake-on-LAN. Both go through a management account. The wake packet is a
 * broadcast on the sleeping host's network, which Cochall itself is usually not on, so another host there sends it.
 */
@Service
public class HostPower {

    static final String HELPER = "/usr/local/sbin/cochall-poweroff";
    private static final Duration TIMEOUT = Duration.ofSeconds(30);
    /** The address of the card the host's default route uses. */
    private static final String READ_MAC = "i=$(ip -o route show default | sed -n 's/.* dev \\([^ ]*\\).*/\\1/p' | head -n 1); "
            + "[ -n \"$i\" ] && cat \"/sys/class/net/$i/address\"";

    private final SshConnector connector;
    private final HostService hosts;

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
     * pings, and an image without the ping program). One that does neither is taken to be off or asleep.
     */
    public boolean reachable(Host host) {
        return pings(host.hostname()) || accepts(host);
    }

    /** {@code hostname} was validated when the host was added, and starts with a letter or digit, so it is no option. */
    private static boolean pings(String hostname) {
        try {
            var ping = new ProcessBuilder("ping", "-c", "1", "-W", "2", hostname)
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (ping.waitFor(3, java.util.concurrent.TimeUnit.SECONDS)) return ping.exitValue() == 0;
            ping.destroyForcibly();
        } catch (IOException e) {
            // no ping here: the SSH port says
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    private boolean accepts(Host host) {
        try (var socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host.hostname(), host.port()), 2000);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    public void powerOff(Host host, UUID adminId) {
        if (!host.powerOff()) throw new IllegalArgumentException("Power off is not enabled for this host.");
        run(host, adminId, "sudo -n " + HELPER);
    }

    public void wake(Host host, UUID adminId) {
        String mac = HostService.macAddress(host.macAddress());
        Host relay = host.wakeVia() == null ? null : hosts.find(host.wakeVia()).orElse(null);
        if (mac == null || relay == null) throw new IllegalArgumentException("Set the MAC address and the host that sends the wake packet first.");
        run(relay, adminId, wakeCommand(mac));
    }

    public String readMacAddress(Host host, UUID adminId) {
        String mac = HostService.macAddress(run(host, adminId, READ_MAC));
        if (mac == null) throw new IllegalArgumentException("The host did not say which network card it uses.");
        return mac;
    }

    /**
     * Sends the packet to the limited broadcast address and to the broadcast address of each subnet the sending host is on:
     * 255.255.255.255 alone leaves by one interface only, which need not be the sleeping host's.
     * {@code mac} has been through {@link HostService#macAddress}, so it holds only hex digits and colons.
     */
    static String wakeCommand(String mac) {
        return "to=\"255.255.255.255 $(ip -o -4 addr show up 2>/dev/null | sed -n 's/.* brd \\([0-9.]*\\).*/\\1/p')\"; "
                + "if command -v wakeonlan >/dev/null 2>&1; then sent=; for b in $to; do wakeonlan -i \"$b\" " + mac + " >/dev/null && sent=1; done; [ -n \"$sent\" ]; "
                + "elif command -v python3 >/dev/null 2>&1; then python3 -c 'import socket, sys\n"
                + "s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)\n"
                + "s.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)\n"
                + "packet = bytes([255]) * 6 + bytes.fromhex(\"" + mac.replace(":", "") + "\") * 16\n"
                + "sent = 0\n"
                + "for to in sys.argv[1:]:\n"
                + "    try:\n"
                + "        s.sendto(packet, (to, 9))\n"
                + "        sent += 1\n"
                + "    except OSError as e:\n"
                + "        print(to, e, file=sys.stderr)\n"
                + "sys.exit(0 if sent else 1)' $to; "
                + "else echo 'install wakeonlan or python3 on this host' >&2; exit 127; fi";
    }

    /** Runs one command as the host's management account and returns what it printed. */
    private String run(Host host, UUID adminId, String command) {
        if (host.managementAccount() == null) throw new IllegalArgumentException(host.name() + " has no management account.");
        try (var session = connector.connectManagement(host, adminId); ChannelExec ch = session.createExecChannel(command)) {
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
        } catch (SshFailure e) {
            throw new IllegalArgumentException(e.getMessage());
        } catch (IOException e) {
            throw new IllegalArgumentException("The management connection failed: " + SshConnector.rootMessage(e));
        }
    }
}
