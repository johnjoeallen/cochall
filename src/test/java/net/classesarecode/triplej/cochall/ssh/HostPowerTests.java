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
        assertThat(HostPower.wakeCommand("3c:52:82:0a:1b:2c")).contains("wakeonlan 3c:52:82:0a:1b:2c").contains("3c52820a1b2c");
    }
}
