package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BiFunction;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AccountService;
import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/** The demo machines are rows in the database, managed on the administration page: settings only fill an empty list, once. */
@SpringBootTest
@AutoConfigureMockMvc
class DemoMachineAdminTests {

    static final String KEY_A = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJYfuFbKb/fGXt9FR8B7iFdZERXKEBt1zXEB38F+wgH7";
    static final String KEY_B = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDpRmRjb1JnDk+/rLQdwISKFnl39yduwB4FETmcCnAcd";
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    static class FakeAccounts implements AccountControl {
        final List<String> commands = new ArrayList<>();
        @Override public synchronized Result run(DemoMachine machine, String command) {
            commands.add(machine.key() + ": " + command);
            return new Result(0, "state=created\n", "");
        }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary FakeAccounts fakeAccounts() { return new FakeAccounts(); }
    }

    @BeforeAll
    static void start() {
        try {
            Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "no usable Docker environment");
        } catch (RuntimeException e) {
            Assumptions.abort("no usable Docker environment: " + e.getMessage());
        }
        POSTGRES.start();
    }

    @AfterAll
    static void stop() { POSTGRES.stop(); }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("shellogue.bootstrap.default-admin", () -> "false");
        r.add("shellogue.demo.enabled", () -> "true");
        r.add("shellogue.demo.machines", () -> "debian13|Debian 13|10.0.0.5|2200|" + KEY_A);
        r.add("shellogue.demo.sweep-interval", () -> "1h");
    }

    @Autowired DemoMachines machines;
    @Autowired SharedMachineService shared;
    @Autowired HostService hosts;
    @Autowired AccountService accounts;
    @Autowired AppUserRepository users;
    @Autowired MockMvc mvc;

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder admin(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b) {
        return b.with(user("boss").roles("ADMIN")).with(csrf());
    }

    private AppUser person() {
        String n = UUID.randomUUID().toString().substring(0, 8);
        return accounts.createUser("p-" + n, "p-" + n + "@example.com", false, true).user();
    }

    private ResultActions add(String key, String label, String host, int port, String hostKey) throws Exception {
        return mvc.perform(admin(post("/admin/demo/machines")).param("key", key).param("label", label).param("host", host).param("port", String.valueOf(port))
                .param("hostKey", hostKey).param("fingerprint", SshConnector.fingerprintOf(hostKey)));
    }

    @Test
    void settingsFillAnEmptyListOnceAndThePageIsWhereItChangesAfterThat() throws Exception {
        assertThat(machines.all()).containsExactly(new DemoMachine("debian13", "Debian 13", "10.0.0.5", 2200, KEY_A));
        add("ubuntu24", "Ubuntu 24.04", "10.0.0.6", 2201, KEY_B).andExpect(redirectedUrl("/admin/demo"));
        assertThat(machines.all()).extracting(DemoMachine::key).containsExactly("debian13", "ubuntu24");

        // Removing the one the settings named does not bring it back: the settings are not read again.
        mvc.perform(admin(post("/admin/demo/machines/debian13/remove"))).andExpect(redirectedUrl("/admin/demo"));
        assertThat(machines.all()).extracting(DemoMachine::key).containsExactly("ubuntu24");
        assertThat(machines.find("debian13")).isEmpty();
        add("debian13", "Debian 13", "10.0.0.5", 2200, KEY_A);
        assertThat(machines.all()).extracting(DemoMachine::key).as("in the order they were added").containsExactly("ubuntu24", "debian13");
    }

    @Test
    void theAdministrationPageListsThemWithTheirPinnedKeys() throws Exception {
        add("fedora", "Fedora 42", "10.0.0.7", 2202, KEY_B);
        mvc.perform(get("/admin/demo").with(user("boss").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Fedora 42")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("10.0.0.7:2202")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString(SshConnector.fingerprintOf(KEY_B))))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Add a machine")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-fedora COCHALL_VM_SSH_PORT=2202 demo-vm/vm.sh authorize-accounts")));
        mvc.perform(admin(post("/admin/demo/machines/fedora/remove")));
    }

    @Test
    void eachMachineGetsTheCommandThatInstallsTheControlKeyOnIt() {
        assertThat(DemoAdminController.authorizeCommand(new DemoMachine("debian13", "Debian 13", "h", 2200, KEY_A), "ssh-ed25519 AAAA"))
                .as("the first machine says its directory and port too").isEqualTo("COCHALL_VM_DIR=~/.local/share/cochall-demo-vm COCHALL_VM_SSH_PORT=2200 demo-vm/vm.sh authorize-accounts 'ssh-ed25519 AAAA'");
        assertThat(DemoAdminController.authorizeCommand(new DemoMachine("ubuntu24", "Ubuntu 24.04", "h", 2201, KEY_A), "ssh-ed25519 AAAA"))
                .isEqualTo("COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-ubuntu24 COCHALL_VM_SSH_PORT=2201 demo-vm/vm.sh authorize-accounts 'ssh-ed25519 AAAA'");
    }

    @Test
    void addingWithTheSameKeyChangesTheMachineWhichIsHowARebuiltOneIsPinnedAgain() throws Exception {
        add("rebuilt", "Rebuilt", "10.0.0.8", 2203, KEY_A);
        add("rebuilt", "Rebuilt 2", "10.0.0.9", 2204, KEY_B);
        assertThat(machines.find("rebuilt").orElseThrow()).isEqualTo(new DemoMachine("rebuilt", "Rebuilt 2", "10.0.0.9", 2204, KEY_B));
        assertThat(machines.all().stream().filter(m -> m.key().equals("rebuilt"))).hasSize(1);
        mvc.perform(admin(post("/admin/demo/machines/rebuilt/remove")));
    }

    @Test
    void aMachineThatCannotWorkIsRefusedWithTheReason() throws Exception {
        String bad = "ssh-ed25519 AAAA";
        for (String[] c : new String[][] { { "Bad Key", "x", "10.0.0.1" }, { "ok", "", "10.0.0.1" }, { "ok", "x", "not a host!" } }) {
            mvc.perform(admin(post("/admin/demo/machines")).param("key", c[0]).param("label", c[1]).param("host", c[2]).param("port", "2200")
                    .param("hostKey", KEY_A).param("fingerprint", SshConnector.fingerprintOf(KEY_A)))
                    .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("alert error")));
        }
        mvc.perform(admin(post("/admin/demo/machines")).param("key", "ok").param("label", "Ok").param("host", "10.0.0.1").param("port", "70000")
                .param("hostKey", KEY_A).param("fingerprint", SshConnector.fingerprintOf(KEY_A))).andExpect(status().isOk());
        // A key that is not the one that was shown (the form was tampered with) is refused.
        mvc.perform(admin(post("/admin/demo/machines")).param("key", "ok").param("label", "Ok").param("host", "10.0.0.1").param("port", "2200")
                .param("hostKey", KEY_A).param("fingerprint", SshConnector.fingerprintOf(KEY_B)))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("not the one that was shown")));
        mvc.perform(admin(post("/admin/demo/machines")).param("key", "ok").param("label", "Ok").param("host", "10.0.0.1").param("port", "2200")
                .param("hostKey", bad).param("fingerprint", "x")).andExpect(status().isOk());
        assertThat(machines.find("ok")).isEmpty();
        assertThatThrownBy(() -> machines.save(new DemoMachine("ok", "Ok", "10.0.0.1", 2200, "ssh-rsa AAAA"))).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void onlyAnAdministratorCanChangeThem() throws Exception {
        mvc.perform(post("/admin/demo/machines").with(user("pat").roles("USER")).with(csrf()).param("key", "x")).andExpect(status().isForbidden());
        mvc.perform(post("/admin/demo/machines/debian13/remove").with(user("pat").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/admin/demo/machines/scan").with(user("pat").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/admin/demo/machines").with(user("boss").roles("ADMIN")).param("key", "x")).andExpect(status().isForbidden()); // no CSRF token
    }

    @Test
    void removingAMachineForgetsPeoplesHostsOnItButLeavesTheirAccountsThere() throws Exception {
        add("gone", "Gone", "10.0.0.10", 2205, KEY_B);
        AppUser a = person();
        String who = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        shared.assign(a, who);
        assertThat(hosts.findByName("shared-" + who + "-gone")).isPresent();

        mvc.perform(admin(post("/admin/demo/machines/gone/remove")));

        assertThat(hosts.findByName("shared-" + who + "-gone")).isEmpty();
        assertThat(hosts.findByName("shared-" + who + "-debian13")).as("the other machine is untouched").isPresent();
        assertThat(shared.accountOf(a.id())).as("the account stays: it is on the machine, and comes back if it is added again").isPresent();
        assertThat(shared.choices(a.id())).extracting(SharedMachineService.Choice::key).doesNotContain("gone");
    }

    @Test
    void theSettingsFormatIsParsedAndRefusedWithTheReason() {
        String k = KEY_A;
        assertThat(DemoMachines.fromSettings("a|A|h1|2200|" + k + ";b|B|h2|2201|" + k, "x", 1, "")).extracting(DemoMachine::key).containsExactly("a", "b");
        assertThat(DemoMachines.fromSettings("", "10.0.0.1", 2200, "")).as("nothing is invented for a machine with no key").isEmpty();
        assertThat(DemoMachines.fromSettings("", "10.0.0.1", 2200, k)).containsExactly(new DemoMachine("debian13", "Debian 13", "10.0.0.1", 2200, k));
        for (String bad : new String[] { "a|A|h|2200", "a|A|h|port|" + k, "Bad|A|h|2200|" + k, "a|A|h|2200|" + k + ";a|B|h|2201|" + k, "a|A|h|2200|nokey" })
            assertThatThrownBy(() -> DemoMachines.fromSettings(bad, "x", 1, "")).as(bad).isInstanceOf(IllegalStateException.class);
    }
}
