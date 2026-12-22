package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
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

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.DemoSignupService;

/** Demo links an administrator makes, each for a named person on the shared demo machine: they go back to a running demo, and start a new one when it has ended. There is no public signup. */
@SpringBootTest
@AutoConfigureMockMvc
class DemoInviteTests {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    static final String VM_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIJYfuFbKb/fGXt9FR8B7iFdZERXKEBt1zXEB38F+wgH7";
    static final Pattern LINK = Pattern.compile("/demo/activate\\?token=([A-Za-z0-9_-]+)");

    /** Stands in for the VM's account helper: every command works. */
    static class FakeAccounts implements AccountControl {
        @Override public synchronized AccountControl.Result run(DemoMachine machine, String command) { return new AccountControl.Result(0, "state=created\n", ""); }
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
        r.add("shellogue.demo.control-host-key", () -> VM_KEY);
        r.add("shellogue.demo.sweep-interval", () -> "1h");
        r.add("shellogue.public-url", () -> "https://public.example.test");
    }

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired DemoSignupService signup;
    @Autowired JdbcTemplate jdbc;

    /** Makes a link as an administrator and reads it back the way the Copy button does: from the list, newest first. */
    private String makeLink(int days) throws Exception {
        String who = "u" + UUID.randomUUID().toString().replace("-", "").substring(0, 8);
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("note", "Dana from Acme").param("days", String.valueOf(days)).param("username", who))
                .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/admin/demo/users"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.flash().attribute("openLinks", true));
        String page = mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        Matcher m = LINK.matcher(page);
        assertThat(m.find()).as(page).isTrue();
        assertThat(page).contains("data-link=\"https://public.example.test/demo/activate?token=" + m.group(1));
        return m.group(1);
    }

    private AppUser press(String token) throws Exception {
        long before = users.count();
        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().is3xxRedirection()).andExpect(redirectedUrl("/"));
        assertThat(users.count()).isBetween(before, before + 1);
        return users.findByUsernameIgnoreCase(jdbc.queryForObject(
                "select u.username from demo_request r join app_user u on u.id = r.user_id where r.token_hash = encode(sha256(?::bytea), 'hex')", String.class, token.getBytes(java.nio.charset.StandardCharsets.UTF_8))).orElseThrow();
    }

    private int demoAccounts() { return jdbc.queryForObject("select count(*) from app_user where email like '%@invite.invalid'", Integer.class); }

    @Test
    void anAdministratorLinkStartsOneDemoAndGoesBackToItWhileItRuns() throws Exception {
        String token = makeLink(7);
        mvc.perform(get("/demo/activate").param("token", token)).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Start my demo")));
        int before = demoAccounts();
        AppUser first = press(token);
        assertThat(first.demo()).isTrue();
        assertThat(first.email()).endsWith("@invite.invalid");
        assertThat(first.expiresAt()).as("the account lasts as long as the link").isAfter(java.time.Instant.now().plusSeconds(6 * 86400));
        assertThat(demoAccounts()).isEqualTo(before + 1);

        mvc.perform(get("/demo/activate").param("token", token)).andExpect(content().string(org.hamcrest.Matchers.containsString("Back to my demo")));
        AppUser again = press(token);
        assertThat(again.id()).isEqualTo(first.id());
        assertThat(demoAccounts()).as("going back does not make a second account").isEqualTo(before + 1);
        assertThat(again.expiresAt()).as("going back does not extend the demo").isEqualTo(first.expiresAt());
    }

    @Test
    void thePageSeparatesHowLongTheLinkWorksFromHowLongADemoLasts() throws Exception {
        String token = makeLink(30);
        String page = mvc.perform(get("/demo/activate").param("token", token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String ends = java.time.format.DateTimeFormatter.ofPattern("d MMMM yyyy", java.util.Locale.ENGLISH).withZone(java.time.ZoneOffset.UTC)
                .format(java.time.Instant.now().plus(java.time.Duration.ofDays(30)));
        assertThat(page).contains("shared demo machine").contains("kept for as long as this link is good").contains(ends).doesNotContain("Each demo lasts");
        // Starting a demo does not shorten the link: the page still says when it ends.
        press(token);
        String after = mvc.perform(get("/demo/activate").param("token", token)).andReturn().getResponse().getContentAsString();
        assertThat(after).contains(ends);
    }

    @Test
    void whenTheDemoHasEndedButTheLinkIsStillGoodItStartsANewOne() throws Exception {
        String token = makeLink(7);
        AppUser first = press(token);
        jdbc.update("update app_user set expires_at = now() - interval '1 minute' where id = ?", first.id());
        jdbc.update("delete from shared_account where user_id = ?", first.id()); // the sweeper has removed the account, which frees its name
        mvc.perform(get("/demo/activate").param("token", token)).andExpect(content().string(org.hamcrest.Matchers.containsString("Start my demo")));
        AppUser second = press(token);
        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.expiresAt()).isAfter(java.time.Instant.now().plusSeconds(6 * 86400));
        assertThat(press(token).id()).as("and that one is then returned to").isEqualTo(second.id());

        // The same when the ended demo has already been swept away.
        jdbc.update("delete from shared_account where user_id = ?", second.id());
        users.deleteById(second.id());
        AppUser third = press(token);
        assertThat(third.id()).isNotIn(first.id(), second.id());
    }

    @Test
    void aLinkPastItsOwnEndDateDoesNothingAndOffersNoEmail() throws Exception {
        String token = makeLink(7);
        AppUser first = press(token);
        jdbc.update("update demo_request set expires_at = now() - interval '1 minute' where invite and user_id = ?", first.id());
        String page = mvc.perform(get("/demo/activate").param("token", token)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Ask whoever sent you this link for a new one").doesNotContain("Send me a new link").doesNotContain("Email me");
        int before = demoAccounts();
        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().isOk());
        assertThat(demoAccounts()).isEqualTo(before);
    }

    @Test
    void revokingStopsTheLinkButNotADemoItAlreadyStarted() throws Exception {
        String token = makeLink(7);
        AppUser first = press(token);
        UUID id = signup.invites().stream().filter(i -> token.equals(i.token())).findFirst().orElseThrow().id();
        mvc.perform(post("/admin/users/demo-links/" + id + "/revoke").with(user("boss").roles("ADMIN")).with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(users.findById(first.id())).as("the running demo is left alone").isPresent();
        int before = demoAccounts();
        mvc.perform(post("/demo/activate").param("token", token).with(csrf())).andExpect(status().isOk());
        assertThat(demoAccounts()).isEqualTo(before);
        assertThat(signup.invites().stream().filter(i -> i.id().equals(id)).findFirst().orElseThrow().status()).isEqualTo("Revoked");

        String unused = makeLink(7);
        UUID unusedId = signup.invites().stream().filter(i -> i.status().equals("Waiting to be used")).findFirst().orElseThrow().id();
        mvc.perform(post("/admin/users/demo-links/" + unusedId + "/revoke").with(user("boss").roles("ADMIN")).with(csrf()));
        mvc.perform(post("/demo/activate").param("token", unused).with(csrf())).andExpect(status().isOk());
    }

    @Test
    void onlyAnAdministratorCanMakeOrRevokeALink() throws Exception {
        mvc.perform(post("/admin/users/demo-links").with(user("pat").roles("USER")).with(csrf()).param("note", "x")).andExpect(status().isForbidden());
        mvc.perform(post("/admin/users/demo-links").with(csrf()).param("note", "x")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/admin/users/demo-links/" + UUID.randomUUID() + "/revoke").with(user("pat").roles("USER")).with(csrf())).andExpect(status().isForbidden());
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).param("note", "x")).andExpect(status().isForbidden()); // no CSRF token
    }

    @Test
    void thereIsNoPublicWayToAskForADemo() throws Exception {
        mvc.perform(get("/login")).andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("Try a demo"))));
        mvc.perform(get("/demo")).andExpect(status().is3xxRedirection()); // not a public page: sign-in is asked for
        mvc.perform(post("/demo").param("email", "someone@example.com").with(csrf())).andExpect(status().is3xxRedirection());
        mvc.perform(post("/demo/resend").param("token", "x").with(csrf())).andExpect(status().is3xxRedirection());
        assertThat(jdbc.queryForObject("select count(*) from demo_request where not invite", Integer.class)).isZero();
    }

    @Test
    void aLinkNeedsAUsername() throws Exception {
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("note", "x").param("days", "7"))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Give the username")));
        mvc.perform(post("/admin/users/demo-links").with(user("boss").roles("ADMIN")).with(csrf()).param("note", "x").param("days", "7").param("username", "  "))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Give the username")));
    }

    @Test
    void theCopyButtonIsThereWhileTheLinkWorksAndTheLinkIsForgottenWhenItIsRevokedOrRunsOut() throws Exception {
        String token = makeLink(7);
        String hash = "encode(sha256(?::bytea), 'hex')";
        byte[] bytes = token.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(jdbc.queryForObject("select link_token from demo_request where token_hash = " + hash, String.class, bytes)).isEqualTo(token);
        String page = mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("title=\"Copy link\"", "/js/copy-link.js").doesNotContain("Link made (shown once");

        // Using the link does not hide it: it can be copied again while the link works.
        press(token);
        assertThat(mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString()).contains("data-link=\"https://public.example.test/demo/activate?token=" + token);

        // Revoking forgets it, and the button goes.
        UUID id = signup.invites().stream().filter(i -> token.equals(i.token())).findFirst().orElseThrow().id();
        mvc.perform(post("/admin/users/demo-links/" + id + "/revoke").with(user("boss").roles("ADMIN")).with(csrf()));
        assertThat(jdbc.queryForObject("select link_token from demo_request where id = ?", String.class, id)).isNull();
        assertThat(mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString()).doesNotContain(token);

        // A link that has run out shows no token even before the hourly clean-up forgets it.
        String second = makeLink(7);
        jdbc.update("update demo_request set expires_at = now() - interval '1 minute' where link_token = ?", second);
        assertThat(mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andReturn().getResponse().getContentAsString()).doesNotContain(second);
    }

    @Test
    void emailedLinksNeverKeepTheirToken() throws Exception {
        assertThat(jdbc.queryForObject("select count(*) from demo_request where not invite and link_token is not null", Integer.class)).isZero();
    }

    @Test
    void theLinkIsNeverAuditedAndItsHashIsWhatIsLookedUpAndTheDaysAreClamped() throws Exception {
        String token = makeLink(999);
        assertThat(jdbc.queryForObject("select count(*) from demo_request where token_hash = ?", Integer.class, token)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from demo_request where invite and token_hash = encode(sha256(?::bytea), 'hex')", Integer.class, token.getBytes(java.nio.charset.StandardCharsets.UTF_8))).isEqualTo(1);
        long days = jdbc.queryForObject("select round(extract(epoch from (expires_at - created_at)) / 86400) from demo_request where invite and token_hash = encode(sha256(?::bytea), 'hex')", Long.class, token.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(days).isEqualTo(30);
        List<String> audit = jdbc.queryForList("select detail || ' ' || target from audit_event where action = 'demo.invite.create'", String.class);
        assertThat(audit).isNotEmpty();
        assertThat(String.join("\n", audit)).doesNotContain(token).doesNotContain("Dana");
        makeLink(0);
        assertThat(signup.invites()).anyMatch(i -> i.status().equals("Waiting to be used"));
    }

    @Test
    void theUsersPageListsTheLinksWithTheirState() throws Exception {
        makeLink(7);
        String page = mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("Demo links", "Dana from Acme", "Waiting to be used", "title=\"Copy link\"", "title=\"Revoke link\"", "<svg");
    }
}
