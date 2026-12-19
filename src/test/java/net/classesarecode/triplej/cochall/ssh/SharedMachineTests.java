package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AccountService;
import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.DemoSignupService;

/** The shared demo machine against a scripted account helper: who gets which name and uid, and that a rebuild brings everyone back. */
@SpringBootTest
@AutoConfigureMockMvc
class SharedMachineTests {

    static final String VM_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJYfuFbKb/fGXt9FR8B7iFdZERXKEBt1zXEB38F+wgH7";
    static final Pattern LINK = Pattern.compile("/demo/activate\\?token=([A-Za-z0-9_-]+)");
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    /** Stands in for the VM's account helper: records every command and answers from a script. */
    static class FakeAccounts implements AccountControl {
        final List<String> commands = new ArrayList<>();
        Function<String, SandboxControl.Result> script = c -> new SandboxControl.Result(0, "state=created\n", "");
        @Override public synchronized SandboxControl.Result run(String command) { commands.add(command); return script.apply(command); }
        List<String> starting(String verb) { return commands.stream().filter(c -> c.startsWith(verb + " ")).toList(); }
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
        r.add("shellogue.demo.shared.enabled", () -> "true");
        r.add("shellogue.demo.control-host-key", () -> VM_KEY);
        r.add("shellogue.demo.signup", () -> "false");
        r.add("shellogue.demo.reap-interval", () -> "1h");
        r.add("shellogue.demo.sweep-interval", () -> "1h");
        r.add("shellogue.public-url", () -> "https://public.example.test");
    }

    @Autowired SharedMachineService shared;
    @Autowired DemoSandboxService demo;
    @Autowired FakeAccounts control;
    @Autowired HostService hosts;
    @Autowired SshConnector connector;
    @Autowired AccountService accounts;
    @Autowired AppUserRepository users;
    @Autowired DemoSignupService signup;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    @BeforeEach
    void reset() {
        control.commands.clear();
        control.script = c -> new SandboxControl.Result(0, "state=created\n", "");
        jdbc.update("delete from shared_account");
    }

    private AppUser person() {
        String n = UUID.randomUUID().toString().substring(0, 8);
        return accounts.createUser("p-" + n, "p-" + n + "@example.com", false, true).user();
    }

    private static String name() { return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8); }

    @Test
    void assigningMakesTheAccountWithItsOwnKeyAndGrantsOnlyThatAccount() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);

        Host h = hosts.findByName("shared-" + who).orElseThrow();
        assertThat(h.kind()).isEqualTo(Host.Kind.DEMO);
        assertThat(h.hostKey()).isEqualTo(VM_KEY);
        assertThat(hosts.canUse(a.id(), h.id(), who)).isTrue();
        assertThat(hosts.canUse(a.id(), h.id(), "demo")).isFalse();

        String[] parts = control.starting("create").get(0).split(" ");
        assertThat(parts).hasSize(4);
        assertThat(parts[1]).isEqualTo(who);
        assertThat(Integer.parseInt(parts[2])).isBetween(20000, 29999);
        assertThat(new String(Base64.getDecoder().decode(parts[3]), StandardCharsets.UTF_8)).isEqualTo(connector.publicKeyFor(h, a.id()));
    }

    @Test
    void everyoneGetsTheirOwnUidAndNamesAreUnique() {
        AppUser a = person(), b = person();
        String first = name(), second = name();
        shared.assign(a, first);
        shared.assign(b, second);
        int ua = shared.accountOf(a.id()).orElseThrow().uid(), ub = shared.accountOf(b.id()).orElseThrow().uid();
        assertThat(ub).isEqualTo(ua + 1);

        assertThatThrownBy(() -> shared.assign(person(), first.toUpperCase())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> shared.assign(person(), first)).hasMessageContaining("already in use");
        assertThatThrownBy(() -> shared.assign(a, name())).hasMessageContaining("already has");
        assertThat(control.starting("create")).hasSize(2);
    }

    @Test
    void badNamesAreNeverSentToTheMachine() {
        for (String bad : new String[] {"ab", "Alice", "1abc", "a b c", "a;b;c", "$(id)", "../x", "-rf", "a".repeat(40), ""})
            assertThatThrownBy(() -> shared.assign(person(), bad)).as(bad).isInstanceOf(IllegalArgumentException.class);
        assertThat(control.commands).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from shared_account", Integer.class)).isZero();
    }

    @Test
    void aMachineThatIsDownKeepsTheRecordSoTheAccountIsMadeLater() {
        AppUser a = person();
        String who = name();
        control.script = c -> { throw new SshFailure(SshFailure.Kind.UNREACHABLE, "down"); };
        assertThatThrownBy(() -> shared.assign(a, who)).isInstanceOf(SshFailure.class);
        assertThat(shared.accountOf(a.id())).isPresent();

        control.script = c -> new SandboxControl.Result(0, "state=created\n", "");
        shared.provision(a);
        assertThat(control.starting("create").get(0)).startsWith("create " + who + " ");
    }

    @Test
    void aRebuiltMachineGetsEveryoneBackWithTheSameUids() {
        AppUser a = person(), b = person();
        String x = name(), y = name();
        shared.assign(a, x);
        shared.assign(b, y);
        int ux = shared.accountOf(a.id()).orElseThrow().uid(), uy = shared.accountOf(b.id()).orElseThrow().uid();
        control.commands.clear();

        List<String> failed = shared.restoreAll();

        assertThat(failed).isEmpty();
        assertThat(control.starting("create")).extracting(c -> c.split(" ")[1] + ":" + c.split(" ")[2])
                .containsExactlyInAnyOrder(x + ":" + ux, y + ":" + uy);
    }

    @Test
    void restoringReportsWhoCouldNotBeMadeAndStillDoesTheRest() {
        AppUser a = person(), b = person();
        String x = name(), y = name();
        shared.assign(a, x);
        shared.assign(b, y);
        control.script = c -> c.startsWith("create " + x + " ") ? new SandboxControl.Result(3, "", "error: uid taken") : new SandboxControl.Result(0, "state=created\n", "");

        List<String> failed = shared.restoreAll();

        assertThat(failed).hasSize(1);
        assertThat(failed.get(0)).startsWith(x + ":");
        assertThat(control.starting("create")).hasSize(2 + 2);
    }

    @Test
    void connectingMakesSureTheAccountExists() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        Host h = hosts.findByName("shared-" + who).orElseThrow();
        control.commands.clear();

        demo.ensure(h, a.id());

        assertThat(control.starting("create")).hasSize(1);
        assertThatThrownBy(() -> demo.ensure(h, person().id())).isInstanceOf(SshFailure.class);
    }

    @Test
    void releasingRemovesTheAccountTheHostAndTheRecord() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);

        shared.release(a);

        assertThat(control.commands).contains("delete " + who);
        assertThat(shared.accountOf(a.id())).isEmpty();
        assertThat(hosts.findByName("shared-" + who)).isEmpty();
        shared.assign(person(), who); // the name is free again
    }

    @Test
    void aMachineThatCannotBeReachedKeepsTheRecordWhenReleasing() {
        AppUser a = person();
        shared.assign(a, name());
        control.script = c -> new SandboxControl.Result(255, "", "");
        assertThatThrownBy(() -> shared.release(a)).isInstanceOf(DemoSandboxService.SandboxUnavailable.class);
        assertThat(shared.accountOf(a.id())).isPresent();
    }

    @Test
    void retiringAUserRemovesTheirSharedAccountToo() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        demo.retire(a);
        assertThat(control.commands).contains("delete " + who);
        assertThat(shared.accountOf(a.id())).isEmpty();
    }

    @Test
    void theDemoLinkFormAsksForTheUsername() throws Exception {
        mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Username on the shared demo machine")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"username\"")));
    }

    @Test
    void anInviteWithAUsernameGivesThatPersonTheAccountForAsLongAsTheLinkIsGood() throws Exception {
        String who = name();
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf())
                .param("note", "Dana").param("days", "10").param("username", who)).andExpect(status().is3xxRedirection());
        String page = mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString();
        Matcher m = LINK.matcher(page);
        assertThat(m.find()).as(page).isTrue();
        String token = m.group(1);

        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().is3xxRedirection());

        AppUser u = users.findByUsernameIgnoreCase(who).orElseThrow();
        assertThat(u.demo()).isTrue();
        assertThat(u.expiresAt()).as("lasts as long as the link, not a day").isAfter(Instant.now().plusSeconds(9 * 24 * 3600));
        assertThat(shared.accountOf(u.id())).isPresent();
        assertThat(control.starting("create").get(0)).startsWith("create " + who + " ");
    }

    @Test
    void anInviteRefusesAUsernameThatIsBadOrTaken() throws Exception {
        AppUser a = person();
        String taken = name();
        shared.assign(a, taken);
        for (String bad : new String[] {taken, a.username(), "Bad Name", "ab"}) {
            mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf())
                    .param("days", "5").param("username", bad)).andExpect(status().isOk());
        }
        String page = mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("shared machine account");
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("days", "5").param("username", "Bad Name"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("lower case letters")));
    }

    @Test
    void theDemoPageUsesTheNewNamesAndExplainsBothKeys() throws Exception {
        String page = mvc.perform(get("/admin/demo").with(user("boss").roles("ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("SHELLOGUE_").contains("COCHALL_DEMO_HOST", "vm.sh authorize-control", "vm.sh authorize-accounts", "Restore all accounts");
    }

    @Test
    void theAdministratorCanRestoreEveryAccountFromThePage() throws Exception {
        AppUser a = person();
        shared.assign(a, name());
        control.commands.clear();
        mvc.perform(post("/admin/demo/shared/restore").with(user("boss").roles("ADMIN")).with(csrf())).andExpect(status().isOk());
        assertThat(control.starting("create")).hasSize(shared.accounts().size());
    }
}
