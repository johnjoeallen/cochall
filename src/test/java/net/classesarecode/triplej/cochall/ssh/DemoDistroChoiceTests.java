package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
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
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AccountService;
import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/** One shared demo machine per distribution: a person has an account on each, chooses a distribution by choosing a machine, and loses them all together. */
@SpringBootTest
@AutoConfigureMockMvc
class DemoDistroChoiceTests {

    static final String KEY_A = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJYfuFbKb/fGXt9FR8B7iFdZERXKEBt1zXEB38F+wgH7";
    static final String KEY_B = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIDpRmRjb1JnDk+/rLQdwISKFnl39yduwB4FETmcCnAcd";
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    /** Stands in for the machines' account helpers: records which machine got which command. */
    static class FakeAccounts implements AccountControl {
        final List<String> commands = new ArrayList<>();
        BiFunction<String, String, Result> script = (machine, c) -> new Result(0, "state=created\n", "");
        @Override public synchronized Result run(DemoMachine machine, String command) {
            commands.add(machine.key() + ": " + command);
            return script.apply(machine.key(), command);
        }
        List<String> starting(String machine, String verb) { return commands.stream().filter(c -> c.startsWith(machine + ": " + verb + " ")).toList(); }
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
        r.add("shellogue.demo.machines", () -> "debian13|Debian 13|10.0.0.5|2200|" + KEY_A + ";ubuntu24|Ubuntu 24.04|10.0.0.6|2201|" + KEY_B);
        r.add("shellogue.demo.sweep-interval", () -> "1h");
        r.add("shellogue.public-url", () -> "https://public.example.test");
    }

    @Autowired SharedMachineService shared;
    @Autowired DemoMachines machines;
    @Autowired FakeAccounts control;
    @Autowired HostService hosts;
    @Autowired AccountService accounts;
    @Autowired AppUserRepository users;
    @Autowired DemoAccountSweeper sweeper;
    @Autowired JdbcTemplate jdbc;
    @Autowired MockMvc mvc;

    @BeforeEach
    void reset() {
        control.commands.clear();
        control.script = (m, c) -> new AccountControl.Result(0, "state=created\n", "");
        jdbc.update("delete from shared_account");
    }

    private AppUser person() {
        String n = UUID.randomUUID().toString().substring(0, 8);
        AppUser a = accounts.createUser("p-" + n, "p-" + n + "@example.com", false, true).user();
        a.setChosenPassword("{noop}x", null); // a new account must change its password before the API answers
        return users.save(a);
    }

    private static String name() { return "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8); }

    @Test
    void theMachinesComeFromTheConfiguration() {
        assertThat(machines.all()).extracting(DemoMachine::key).containsExactly("debian13", "ubuntu24");
        assertThat(machines.find("ubuntu24").orElseThrow()).isEqualTo(new DemoMachine("ubuntu24", "Ubuntu 24.04", "10.0.0.6", 2201, KEY_B));
    }

    @Test
    void aPersonGetsTheSameNameAndUidOnEveryMachineAndAHostOnEach() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);

        int uid = shared.accountOf(a.id()).orElseThrow().uid();
        for (String key : List.of("debian13", "ubuntu24")) {
            assertThat(control.starting(key, "create")).as(key).hasSize(1);
            assertThat(control.starting(key, "create").get(0)).startsWith("%s: create %s %d ".formatted(key, who, uid));
            Host h = hosts.findByName("shared-" + who + "-" + key).orElseThrow();
            assertThat(hosts.canUse(a.id(), h.id(), who)).isTrue();
        }
        // Each host is the machine it names: its own address, port and pinned key.
        Host ubuntu = hosts.findByName("shared-" + who + "-ubuntu24").orElseThrow();
        assertThat(ubuntu.hostname()).isEqualTo("10.0.0.6");
        assertThat(ubuntu.port()).isEqualTo(2201);
        assertThat(ubuntu.hostKey()).isEqualTo(KEY_B);
    }

    @Test
    void theApiOffersOneButtonPerDistroAndOpensTheOneChosen() throws Exception {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        mvc.perform(get("/api/demo").with(user(a.username()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.images.length()").value(2))
                .andExpect(jsonPath("$.images[0].key").value("debian13")).andExpect(jsonPath("$.images[0].label").value("Debian 13"))
                .andExpect(jsonPath("$.images[1].key").value("ubuntu24")).andExpect(jsonPath("$.images[1].label").value("Ubuntu 24.04"))
                .andExpect(jsonPath("$.images[1].host").value("shared-" + who + "-ubuntu24"));

        control.commands.clear();
        mvc.perform(post("/api/demo/ubuntu24/start").with(user(a.username())).with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.host").value("shared-" + who + "-ubuntu24")).andExpect(jsonPath("$.account").value(who));
        assertThat(control.starting("ubuntu24", "create")).hasSize(1);
        assertThat(control.starting("debian13", "create")).as("only the machine they chose is touched").isEmpty();

        mvc.perform(post("/api/demo/fedora/start").with(user(a.username())).with(csrf())).andExpect(status().isBadRequest());
    }

    @Test
    void someoneWithNoAccountIsOfferedNothing() throws Exception {
        AppUser a = person();
        mvc.perform(get("/api/demo").with(user(a.username()))).andExpect(status().isOk()).andExpect(jsonPath("$.images.length()").value(0));
        mvc.perform(post("/api/demo/debian13/start").with(user(a.username())).with(csrf())).andExpect(status().isBadRequest());
    }

    @Test
    void connectingToAHostMakesTheAccountOnThatMachineOnly() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        Host ubuntu = hosts.findByName("shared-" + who + "-ubuntu24").orElseThrow();
        control.commands.clear();

        shared.ensure(ubuntu, a.id());

        assertThat(control.starting("ubuntu24", "create")).hasSize(1);
        assertThat(control.commands).hasSize(1);
        assertThatThrownBy(() -> shared.ensure(ubuntu, person().id())).isInstanceOf(SshFailure.class);
    }

    @Test
    void aMachineThatIsDownDoesNotStopTheOtherAndIsMadeLater() {
        AppUser a = person();
        String who = name();
        control.script = (m, c) -> { if (m.equals("ubuntu24")) throw new SshFailure(SshFailure.Kind.UNREACHABLE, "down"); return new AccountControl.Result(0, "state=created\n", ""); };
        assertThatThrownBy(() -> shared.assign(a, who)).isInstanceOf(SshFailure.class);
        assertThat(control.starting("debian13", "create")).as("the machine that is up still gets the account").hasSize(1);
        assertThat(shared.accountOf(a.id())).isPresent();

        control.script = (m, c) -> new AccountControl.Result(0, "state=created\n", "");
        control.commands.clear();
        assertThat(shared.restoreAll()).isEmpty();
        assertThat(control.starting("ubuntu24", "create")).hasSize(1);
    }

    @Test
    void anAccountPastItsTimeIsUnusableAtOnceAndTheSweeperRemovesItFromEveryMachine() {
        AppUser expiring = person(), live = person();
        String gone = name(), kept = name();
        shared.assign(expiring, gone);
        shared.assign(live, kept);
        jdbc.update("update app_user set demo = true, expires_at = now() - interval '1 minute' where id = ?", expiring.id());
        jdbc.update("update app_user set demo = true, expires_at = ? where id = ?", java.sql.Timestamp.from(Instant.now().plus(Duration.ofDays(1))), live.id());
        assertThat(users.findById(expiring.id()).orElseThrow().enabled()).as("unusable the moment it expires").isFalse();
        control.commands.clear();

        sweeper.sweep();

        assertThat(users.findById(expiring.id())).isEmpty();
        assertThat(control.commands).containsExactlyInAnyOrder("debian13: delete " + gone, "ubuntu24: delete " + gone);
        assertThat(hosts.findByName("shared-" + gone + "-debian13")).isEmpty();
        assertThat(hosts.findByName("shared-" + gone + "-ubuntu24")).isEmpty();
        assertThat(users.findById(live.id())).isPresent();
        assertThat(shared.accountOf(live.id())).isPresent();
    }

    @Test
    void ifOneMachineIsDownWhenTheDemoEndsTheAccountIsKeptAndTriedAgain() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        jdbc.update("update app_user set demo = true, expires_at = now() - interval '1 minute' where id = ?", a.id());
        control.script = (m, c) -> m.equals("ubuntu24") ? new AccountControl.Result(255, "", "") : new AccountControl.Result(0, "ok\n", "");

        sweeper.sweep();
        assertThat(users.findById(a.id())).as("kept, so the files on the machine that was down are not forgotten").isPresent();
        assertThat(shared.accountOf(a.id())).isPresent();

        control.script = (m, c) -> new AccountControl.Result(m.equals("debian13") ? 3 : 0, "", ""); // already gone from one: that is fine
        sweeper.sweep();
        assertThat(users.findById(a.id())).isEmpty();
    }

    @Test
    void anOldOneMachineHostIsReplacedByTheNewOnesAndExplainsWhy() {
        AppUser a = person();
        String who = name();
        shared.assign(a, who);
        Host old = hosts.demoHost("shared-" + who, "10.0.0.5");
        hosts.grantDemo(old.id(), a.id(), who);

        assertThatThrownBy(() -> shared.ensure(old, a.id())).isInstanceOf(SshFailure.class).hasMessageContaining("one per distribution");
        assertThat(hosts.findByName("shared-" + who)).as("the old host is gone").isEmpty();
        assertThat(hosts.findByName("shared-" + who + "-debian13")).isPresent();

        // Opening a machine also clears one that is still there, and never touches a host that is not theirs.
        Host again = hosts.demoHost("shared-" + who, "10.0.0.5");
        hosts.grantDemo(again.id(), a.id(), who);
        shared.provision(a, machines.all().get(0));
        assertThat(hosts.findByName("shared-" + who)).isEmpty();
        AppUser other = person();
        shared.assign(other, name());
        Host notTheirs = hosts.demoHost("shared-" + who, "10.0.0.5");
        assertThatThrownBy(() -> shared.ensure(notTheirs, other.id())).isInstanceOf(SshFailure.class).hasMessageContaining("not yours");
        assertThat(hosts.findByName("shared-" + who)).isPresent();
    }
}
