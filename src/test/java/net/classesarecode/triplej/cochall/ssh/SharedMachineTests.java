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
    @Autowired DemoAccountSweeper sweeper;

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
        assertThatThrownBy(() -> shared.assign(person(), first)).hasMessageContaining("already someone's account");
        assertThatThrownBy(() -> shared.assign(a, name())).hasMessageContaining("already has");
        assertThat(control.starting("create")).hasSize(2);
    }

    @Test
    void badNamesAreNeverSentToTheMachine() {
        for (String bad : new String[] {"ab", "Alice", "1abc", "a b c", "a;b;c", "$(id)", "../x", "-rf", "a".repeat(40), "", "root", "admin", "sandbox", "cochall-admin"})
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
    void theActivatePageForASharedAccountDoesNotPromiseADay() throws Exception {
        String token = link(name(), 5);
        String page = mvc.perform(get("/demo/activate").param("token", token)).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("your own account on the shared demo machine", "for as long as this link is good");
        assertThat(page).doesNotContain("24</strong> hours").doesNotContain("Each demo lasts");

        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("days", "5")).andExpect(status().is3xxRedirection());
        String plain = mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString();
        Matcher m = LINK.matcher(plain);
        String other = null;
        while (m.find()) if (!m.group(1).equals(token)) { other = m.group(1); break; }
        assertThat(mvc.perform(get("/demo/activate").param("token", other)).andReturn().getResponse().getContentAsString()).as("a link without a name is still a timed demo").contains("Each demo lasts");
    }

    @Test
    void everyAdminPageCanHideItsLinksOutWhenTheAppShowsItBesideItsSidebar() throws Exception {
        for (String path : new String[] { "/admin/users", "/admin/hosts", "/admin/demo", "/admin/audit", "/admin/terminal-programs" }) {
            mvc.perform(get(path).with(user("boss").roles("ADMIN"))).andExpect(status().isOk())
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("class=\"admin-nav\"")))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("/js/embedded.js")));
        }
    }

    @Test
    void aPersonWithASharedAccountIsOfferedThatAccountAndOpeningItGivesBackTheirOwnName() throws Exception {
        AppUser a = person();
        a.setChosenPassword("{noop}x", null); // a new account must change its password before the API answers
        users.save(a);
        String who = name();
        shared.assign(a, who);
        mvc.perform(get("/api/demo").with(user(a.username()))).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.images.length()").value(1))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.images[0].key").value("shared"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.images[0].host").value("shared-" + who));
        // Whatever image is asked for, there is no container: the account on the shared machine is made if needed and opened by its own name.
        for (String path : new String[] { "/api/demo/shared/start", "/api/demo/debian/start", "/api/demo/debian/reset" }) {
            mvc.perform(post(path).with(user(a.username())).with(csrf())).andExpect(status().isOk())
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.host").value("shared-" + who))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.account").value(who));
        }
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

        UUID owner = jdbc.queryForObject("select user_id from shared_account where username = ?", UUID.class, who);
        AppUser u = users.findById(owner).orElseThrow();
        assertThat(u.demo()).isTrue();
        assertThat(u.username()).as("the Cochall username is generated: the chosen name is only the Linux account").startsWith("demo-");
        assertThat(u.expiresAt()).as("lasts as long as the link, not a day").isAfter(Instant.now().plusSeconds(9 * 24 * 3600));
        assertThat(shared.accountOf(u.id())).isPresent();
        assertThat(control.starting("create").get(0)).startsWith("create " + who + " ");
    }

    private String link(String username, int days) throws Exception {
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf())
                .param("note", "n").param("days", String.valueOf(days)).param("username", username)).andExpect(status().is3xxRedirection());
        String page = mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString();
        Matcher m = LINK.matcher(page);
        assertThat(m.find()).as(page).isTrue();
        return m.group(1);
    }

    private String refused(String username) throws Exception {
        return mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("days", "5").param("username", username))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    @Test
    void anInviteRefusesAUsernameThatIsBadReservedOrTakenAndSaysWhy() throws Exception {
        AppUser a = person();
        String taken = name();
        shared.assign(a, taken);
        assertThat(refused(taken)).contains("already someone&#39;s account on the shared machine", "End that demo first");
        assertThat(refused("Bad Name")).contains("lower case letters");
        assertThat(refused("ab")).contains("3 to 31 characters");
        assertThat(refused("root")).contains("a name the machine uses itself");
        String again = name();
        link(again, 5);
        assertThat(refused(again)).as("one waiting link per name").contains("already waiting to be used");
    }

    @Test
    void aCochallUserWithTheSameNameIsNoObstacleBecauseTheNameIsOnlyTheLinuxAccount() throws Exception {
        String who = name();
        accounts.createUser(who, who + "@example.com", false); // a real, non-demo user with that name
        String token = link(who, 5);

        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().is3xxRedirection());

        assertThat(jdbc.queryForObject("select count(*) from shared_account where username = ?", Integer.class, who)).isEqualTo(1);
        assertThat(users.findByUsernameIgnoreCase(who).orElseThrow().demo()).as("the real user is untouched").isFalse();
        assertThat(control.starting("create").get(0)).startsWith("create " + who + " ");
    }

    @Test
    void revokingALinkEndsTheAccountItMadeAndFreesTheName() throws Exception {
        String who = name();
        String token = link(who, 5);
        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().is3xxRedirection());
        UUID owner = jdbc.queryForObject("select user_id from shared_account where username = ?", UUID.class, who);
        UUID invite = jdbc.queryForObject("select id from demo_request where shared_username = ?", UUID.class, who);
        assertThat(refused(who)).as("while the demo runs the name is held").contains("already someone");

        mvc.perform(post("/admin/users/demo-links/" + invite + "/revoke").with(user("boss").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(users.findById(owner).orElseThrow().expired()).as("it can no longer sign in").isTrue();

        sweeper.sweep();

        assertThat(control.commands).contains("delete " + who);
        assertThat(users.findById(owner)).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from shared_account where username = ?", Integer.class, who)).isZero();
        link(who, 5); // free again
    }

    @Test
    void endDemoOnTheUsersPageEndsAnyDemoAccountAndOnlyDemoAccounts() throws Exception {
        String who = name();
        AppUser d = person(); // a demo user
        shared.assign(d, who);
        AppUser real = accounts.createUser("real-" + who, "real-" + who + "@example.com", false).user();

        mvc.perform(post("/admin/users/" + real.id() + "/end-demo").with(user("boss").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(users.findById(real.id()).orElseThrow().expired()).as("a real user is never ended").isFalse();

        mvc.perform(post("/admin/users/" + d.id() + "/end-demo").with(user("boss").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(users.findById(d.id()).orElseThrow().expired()).isTrue();
        sweeper.sweep();
        assertThat(users.findById(d.id())).isEmpty();
        assertThat(shared.accountOf(d.id())).isEmpty();
    }

    @Test
    void aMachineThatIsDownKeepsTheAccountUntilItsLinuxAccountCanBeRemoved() throws Exception {
        String who = name();
        AppUser d = person();
        shared.assign(d, who);
        accounts.endDemo(d.id());
        control.script = c -> { throw new SshFailure(SshFailure.Kind.UNREACHABLE, "down"); };

        sweeper.sweep();
        assertThat(users.findById(d.id())).as("kept, so the Linux account and its files are not forgotten").isPresent();
        assertThat(shared.accountOf(d.id())).isPresent();

        control.script = c -> new SandboxControl.Result(0, "ok\n", "");
        sweeper.sweep();
        assertThat(users.findById(d.id())).isEmpty();
        assertThat(control.commands).contains("delete " + who);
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
