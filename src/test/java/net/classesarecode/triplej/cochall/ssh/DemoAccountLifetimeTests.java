package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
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
import java.util.concurrent.CopyOnWriteArrayList;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AccountService;
import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.DemoSignupService;
import net.classesarecode.triplej.cochall.auth.Mailer;

/** Demo accounts end: an expired one is unusable at once, and the sweeper removes it and its sandbox, even when the VM is down. */
@SpringBootTest
@AutoConfigureMockMvc
class DemoAccountLifetimeTests {

    static final String KEY_A = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJYfuFbKb/fGXt9FR8B7iFdZERXKEBt1zXEB38F+wgH7";
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    static class FakeControl implements SandboxControl {
        final List<String> commands = new CopyOnWriteArrayList<>();
        Function<String, Result> script = c -> c.startsWith("create ")
                ? new Result(0, "state=created\nport=22007\nhostkey=" + KEY_A + "\n", "") : new Result(0, "ok\n", "");
        @Override public Result run(String command) { commands.add(command); return script.apply(command); }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary FakeControl fakeControl() { return new FakeControl(); }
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
        r.add("shellogue.demo.reap-interval", () -> "1h");
        r.add("shellogue.demo.sweep-interval", () -> "1h");
        r.add("shellogue.public-url", () -> "https://public.example.test");
    }

    @Autowired MockMvc mvc;
    @Autowired FakeControl control;
    @Autowired AppUserRepository users;
    @Autowired AccountService accounts;
    @Autowired DemoSignupService signup;
    @Autowired DemoSandboxService sandboxes;
    @Autowired DemoAccountSweeper sweeper;
    @Autowired HostService hosts;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() { control.commands.clear(); }

    private AppUser activate() {
        return accounts.createInviteDemo(java.time.Instant.now().plus(java.time.Duration.ofDays(1)));
    }

    @Test
    void anAccountPastItsTimeIsUnusableAtOnceAndTheSweeperRemovesItAndItsSandbox() throws Exception {
        AppUser expiring = activate();
        AppUser live = activate();
        Host mine = sandboxes.provision(expiring, "debian13");
        Host theirs = sandboxes.provision(live, "debian13");

        jdbc.update("update app_user set expires_at = now() - interval '1 minute' where id = ?", expiring.id());
        assertThat(users.findById(expiring.id()).orElseThrow().enabled()).as("unusable the moment it expires").isFalse();
        assertThat(hosts.canUse(expiring.id(), mine.id(), "demo")).isTrue(); // the grant still exists until the sweep...
        control.commands.clear();

        sweeper.sweep();

        assertThat(users.findById(expiring.id())).isEmpty();
        assertThat(hosts.find(mine.id())).isEmpty();
        assertThat(control.commands).containsExactly("destroy " + expiring.id() + " debian13");
        assertThat(users.findById(live.id())).isPresent();
        assertThat(hosts.find(theirs.id())).isPresent();
    }

    @Test
    void theSweeperStillEndsTheAccountWhenTheVmIsDown() throws Exception {
        AppUser u = activate();
        sandboxes.provision(u, "debian13");
        jdbc.update("update app_user set expires_at = now() - interval '1 minute' where id = ?", u.id());
        control.script = c -> { throw new SshFailure(SshFailure.Kind.UNREACHABLE, "down"); };
        try {
            sweeper.sweep();
        } finally {
            control.script = c -> new SandboxControl.Result(0, "ok\n", "");
        }
        assertThat(users.findById(u.id())).isEmpty();
    }

    @Test
    void thereIsNoCapByDefault() {
        assertThat(signup.full()).as("no cap by default: as many demo accounts as you like").isFalse();
    }
}
