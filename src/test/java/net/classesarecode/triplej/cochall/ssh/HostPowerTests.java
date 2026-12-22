package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class HostPowerTests {

    @Test
    void aMacAddressIsKeptInOneFormAndNothingElseReachesTheShell() {
        assertThat(HostService.macAddress(" 3C-52-82-0A-1B-2C ")).isEqualTo("3c:52:82:0a:1b:2c");
        assertThat(HostService.macAddress("  ")).isNull();
        for (String bad : new String[] { "3c:52:82:0a:1b", "3c:52:82:0a:1b:2c; reboot", "$(id)", "zz:52:82:0a:1b:2c" }) {
            assertThatThrownBy(() -> HostService.macAddress(bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(HostPower.wakeCommand("3c:52:82:0a:1b:2c")).contains("wakeonlan -i \"$b\" 3c:52:82:0a:1b:2c").contains("3c52820a1b2c");
    }

    @Test
    void theWakePacketGoesToEverySubnetOfTheSendingHost(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        // Stand-ins for the two programs, so the command is run as written and nothing is sent.
        stub(dir, "ip", "echo '2: eth0    inet 192.168.1.5/24 brd 192.168.1.255 scope global eth0'; echo '3: eth1    inet 10.0.0.5/24 brd 10.0.0.255 scope global eth1'");
        stub(dir, "wakeonlan", "echo \"$@\" >> " + dir.resolve("sent"));
        var sh = new ProcessBuilder("/bin/sh", "-c", HostPower.wakeCommand("3c:52:82:0a:1b:2c"));
        sh.environment().put("PATH", dir + ":" + System.getenv("PATH"));
        assertThat(sh.start().waitFor()).isZero();
        assertThat(java.nio.file.Files.readAllLines(dir.resolve("sent"))).containsExactly(
                "-i 255.255.255.255 3c:52:82:0a:1b:2c", "-i 192.168.1.255 3c:52:82:0a:1b:2c", "-i 10.0.0.255 3c:52:82:0a:1b:2c");
    }

    private static void stub(java.nio.file.Path dir, String name, String body) throws java.io.IOException {
        var file = java.nio.file.Files.writeString(dir.resolve(name), "#!/bin/sh\n" + body + "\n");
        assertThat(file.toFile().setExecutable(true)).isTrue();
    }
}
