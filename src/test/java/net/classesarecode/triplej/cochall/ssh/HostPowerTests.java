package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

class HostPowerTests {

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void whyAHostIsOfflineIsLoggedOnceAndSoIsItsReturn(CapturedOutput log) throws Exception {
        var power = new HostPower(null, null);
        // A name reserved never to resolve.
        var host = new Host("web1", "web1.invalid", 22, null, "key", "fingerprint");
        assertThat(power.reachable(host)).isFalse();
        assertThat(power.reachable(host)).isFalse();
        assertThat(log.getOut().lines().filter(l -> l.contains("WARN") && l.contains("is shown as offline")))
                .singleElement().asString().contains("web1.invalid", "the name does not resolve", "ping: ", "port 22: ");

        try (var ssh = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            host.relocate("127.0.0.1", ssh.getLocalPort(), "key", "fingerprint");
            assertThat(power.reachable(host)).isTrue();
        }
        assertThat(log.getOut()).contains("Host web1 (127.0.0.1) is answering again");
    }

    @Test
    void aMacAddressIsKeptInOneFormAndNothingElseReachesTheShell() {
        assertThat(HostService.macAddress(" 3C-52-82-0A-1B-2C ")).isEqualTo("3c:52:82:0a:1b:2c");
        assertThat(HostService.macAddress("  ")).isNull();
        for (String bad : new String[] { "3c:52:82:0a:1b", "3c:52:82:0a:1b:2c; reboot", "$(id)", "zz:52:82:0a:1b:2c" }) {
            assertThatThrownBy(() -> HostService.macAddress(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void theWakePacketGoesToEverySubnetOfTheSendingHost(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        // Stand-ins for the two programs, so the command is run as written and nothing is sent.
        stub(dir, "ip", "echo '2: eth0    inet 192.168.1.5/24 brd 192.168.1.255 scope global eth0'; echo '3: eth1    inet 10.0.0.5/24 brd 10.0.0.255 scope global eth1'");
        stub(dir, "wakeonlan", "echo \"$@\" >> " + dir.resolve("sent"));
        assertThat(wake(dir, "3c:52:82:0a:1b:2c")).isZero();
        assertThat(java.nio.file.Files.readAllLines(dir.resolve("sent"))).containsExactly(
                "-i 255.255.255.255 3c:52:82:0a:1b:2c", "-i 192.168.1.255 3c:52:82:0a:1b:2c", "-i 10.0.0.255 3c:52:82:0a:1b:2c");
    }

    @Test
    void theWakeProgramAcceptsNothingButAMacAddress(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        stub(dir, "wakeonlan", "echo \"$@\" >> " + dir.resolve("sent"));
        for (String bad : new String[] { "", "id", "3c:52:82:0a:1b:2c; id", "3c:52:82:0a:1b:2c extra", "-h", "3C:52:82:0A:1B:2C" }) {
            assertThat(wake(dir, bad)).as(bad).isEqualTo(2);
        }
        assertThat(dir.resolve("sent")).doesNotExist();
    }

    /** Runs the program as sshd would for the wake key: what was asked for is only in the environment. */
    private static int wake(java.nio.file.Path stubs, String asked) throws Exception {
        var sh = new ProcessBuilder("/bin/sh", "src/main/resources/provisioner/cochall-wake");
        sh.environment().put("PATH", stubs + ":" + System.getenv("PATH"));
        sh.environment().put("SSH_ORIGINAL_COMMAND", asked);
        return sh.start().waitFor();
    }

    private static void stub(java.nio.file.Path dir, String name, String body) throws java.io.IOException {
        var file = java.nio.file.Files.writeString(dir.resolve(name), "#!/bin/sh\n" + body + "\n");
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
