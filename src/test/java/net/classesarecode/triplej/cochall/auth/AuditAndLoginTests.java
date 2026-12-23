package net.classesarecode.triplej.cochall.auth;

import static org.hamcrest.Matchers.containsString;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The audit log, sign-in throttling and emailed links, against a real PostgreSQL with a recording mailer. */
@SpringBootTest
@AutoConfigureMockMvc
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AuditAndLoginTests {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    record Sent(String to, String subject, String body) { }

    static class RecordingMailer implements Mailer {
        final List<Sent> sent = new CopyOnWriteArrayList<>();
        @Override public boolean enabled() { return true; }
        @Override public void send(String to, String subject, String body) { sent.add(new Sent(to, subject, body)); }
    }

    @TestConfiguration
    static class Config {
        @Bean @Primary RecordingMailer recordingMailer() { return new RecordingMailer(); }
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

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("cochall.bootstrap.default-admin", () -> "false");
        r.add("cochall.login.max-failures", () -> "3");
        r.add("cochall.login.max-failures-per-ip", () -> "1000");
        r.add("cochall.mail.max-requests-per-ip", () -> "1000");
        r.add("cochall.allowed-origins", () -> "https://*.zone.test");
        r.add("cochall.public-url", () -> "https://public.example.test");
    }

    @Autowired MockMvc mvc;
    @Autowired AuditService audit;
    @Autowired AccountService accounts;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;
    @Autowired RecordingMailer mailer;

    private static final Pattern LINK = Pattern.compile("(https?://\\S+?)(/recover\\?token=[A-Za-z0-9_-]+)");

    private AppUser user(String name, String email, String password, boolean admin) {
        var created = accounts.createUser(name, email, admin);
        assertThat(accounts.changeCredentials(name, created.temporaryPassword(), "", password, password)).isNull();
        return users.findByUsernameIgnoreCase(name).orElseThrow();
    }

    private String lastLink(int expectedMails) throws Exception {
        for (int i = 0; i < 100 && mailer.sent.size() < expectedMails; i++) Thread.sleep(50);
        assertThat(mailer.sent).hasSize(expectedMails);
        Matcher m = LINK.matcher(mailer.sent.get(expectedMails - 1).body());
        assertThat(m.find()).as(mailer.sent.get(expectedMails - 1).body()).isTrue();
        return m.group(1) + m.group(2);
    }

    private static final String PIN = "482915";

    private static String tokenOf(String link) { return link.substring(link.indexOf("token=") + 6); }

    private void setPin(String name) { assertThat(accounts.chooseRecoveryPin(name, PIN, PIN)).isNull(); }

    /** Lets the hourly limit pass. */
    private void anHourLater() { jdbc.update("update login_token set created_at = created_at - interval '61 minute'"); }

    private void forgot(String identifier) throws Exception {
        mvc.perform(post("/forgot").with(csrf()).param("identifier", identifier)).andExpect(redirectedUrl("/forgot?sent"));
    }

    private static String pathOf(String link) { return link.substring(link.indexOf('/', 8)); }

    private MockHttpSession signIn(String name, String password) throws Exception {
        var result = mvc.perform(post("/login").with(csrf()).param("username", name).param("password", password)).andReturn();
        assertThat(result.getResponse().getRedirectedUrl()).isEqualTo("/");
        return (MockHttpSession) result.getRequest().getSession();
    }

    @Test
    @Order(1)
    void theChainVerifiesAndTheDatabaseRefusesEditsAndDeletes() {
        audit.record("tester", "test.one", "target", "first", "192.0.2.1");
        audit.record("tester", "test.two", "target", "second\nline", "192.0.2.1");
        var v = audit.verify();
        assertThat(v.ok()).isTrue();
        assertThat(v.events()).isGreaterThanOrEqualTo(2);

        assertThatThrownBy(() -> jdbc.update("update audit_event set actor = 'someone else'")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from audit_event")).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.execute("truncate audit_event")).hasMessageContaining("append-only");
        assertThat(audit.verify().ok()).isTrue();
    }

    @Test
    @Order(2)
    void aTamperedRowIsDetectedEvenWhenSomeoneGetsAroundTheTriggers() {
        audit.record("tester", "test.three", "target", "original detail", "192.0.2.1");
        long seq = audit.recent(1, null).get(0).seq();
        jdbc.execute("alter table audit_event disable trigger audit_event_no_change");
        try {
            jdbc.update("update audit_event set detail = 'forged' where seq = ?", seq);
            var v = audit.verify();
            assertThat(v.ok()).isFalse();
            assertThat(v.brokenAt()).isEqualTo(seq);
            jdbc.update("update audit_event set detail = 'original detail' where seq = ?", seq);
        } finally {
            jdbc.execute("alter table audit_event enable trigger audit_event_no_change");
        }
        assertThat(audit.verify().ok()).as("restored").isTrue();
    }

    @Test
    @Order(3)
    void failedSignInsAreAuditedAndLockTheAccountEvenAgainstTheRightPassword() throws Exception {
        user("erin", "erin@example.com", "erin has a long passphrase", false);
        for (int i = 0; i < 3; i++) {
            mvc.perform(post("/login").with(csrf()).param("username", "erin").param("password", "wrong")).andExpect(redirectedUrl("/login?error"));
        }
        // Locked: even the correct password is refused until the failures age out.
        mvc.perform(post("/login").with(csrf()).param("username", "erin").param("password", "erin has a long passphrase")).andExpect(redirectedUrl("/login?locked"));
        // The email address counts toward the same account, so it is no way round the limit.
        mvc.perform(post("/login").with(csrf()).param("username", "erin@example.com").param("password", "erin has a long passphrase")).andExpect(redirectedUrl("/login?locked"));
        // An unknown name is limited the same way, so the response does not reveal which names exist.
        for (int i = 0; i < 3; i++) mvc.perform(post("/login").with(csrf()).param("username", "nobody-here").param("password", "x")).andExpect(redirectedUrl("/login?error"));
        mvc.perform(post("/login").with(csrf()).param("username", "nobody-here").param("password", "x")).andExpect(redirectedUrl("/login?locked"));

        var actions = audit.recent(60, null).stream().filter(e -> e.actor().equals("erin")).map(AuditService.Event::action).toList();
        assertThat(actions).containsExactlyInAnyOrder("login.failure", "login.failure", "login.failure", "login.lockout");
    }

    @Test
    @Order(4)
    void aRecoveryLinkWithThePinSignsYouInOnceEvenWhileLockedOut() throws Exception {
        setPin("erin");
        mvc.perform(get("/forgot")).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Email me a recovery link")));
        // A forged origin is ignored; an allowed one is used for the link's host.
        mvc.perform(post("/forgot").with(csrf()).header("Origin", "https://evil.example").param("identifier", "erin"))
                .andExpect(redirectedUrl("/forgot?sent"));
        String link = lastLink(1);
        assertThat(link).startsWith("https://public.example.test/recover?token=");

        // Merely opening it (as a mail scanner would) does not use it up.
        mvc.perform(get(pathOf(link))).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Enter the recovery PIN")));
        mvc.perform(get(pathOf(link))).andExpect(content().string(org.hamcrest.Matchers.containsString("Enter the recovery PIN")));

        String token = tokenOf(link);
        mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", "000001")).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("2 tries left")));
        var signedIn = mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", PIN))
                .andExpect(redirectedUrl("/account?recovered")).andReturn();
        var session = (MockHttpSession) signedIn.getRequest().getSession();
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("erin"));
        // No current password is asked for of someone who has just recovered.
        mvc.perform(post("/account").session(session).with(csrf()).param("next", "a brand new passphrase").param("confirm", "a brand new passphrase"))
                .andExpect(redirectedUrl("/"));

        // Used: a second try fails, and the lock-out was cleared.
        mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", PIN)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("not valid")));
        signIn("erin", "a brand new passphrase");

        anHourLater();
        mvc.perform(post("/forgot").with(csrf()).header("Origin", "https://app.zone.test").param("identifier", "erin")).andReturn();
        assertThat(lastLink(3)).startsWith("https://app.zone.test/recover?token="); // mail 2 told the owner of the recovery
    }

    @Test
    @Order(5)
    void wrongPinsCancelTheLinkAndThreeCancelledLinksLockRecovery() throws Exception {
        user("frank", "frank@example.com", "frank has a long passphrase", false);
        setPin("frank");
        var id = users.findByUsernameIgnoreCase("frank").orElseThrow().id();
        for (int round = 1; round <= 3; round++) {
            anHourLater();
            int before = mailer.sent.size();
            forgot("FRANK@example.com");
            String token = tokenOf(lastLink(before + 1));
            for (int i = 0; i < 3; i++) mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", "111112")).andExpect(status().isOk());
            // The right PIN is no use on a cancelled link.
            mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", PIN))
                    .andExpect(content().string(org.hamcrest.Matchers.containsString("not valid")));
            for (int i = 0; i < 100 && mailer.sent.size() < before + 2; i++) Thread.sleep(50);
            assertThat(mailer.sent).as("the owner is told").hasSize(before + 2);
        }
        assertThat(users.findById(id).orElseThrow().recoveryLocked()).isTrue();
        anHourLater();
        int before = mailer.sent.size();
        forgot("frank");
        Thread.sleep(300);
        assertThat(mailer.sent).as("nothing while locked").hasSize(before);

        assertThat(accounts.unlockRecovery(id)).isTrue();
        forgot("frank");
        lastLink(before + 1);
    }

    @Test
    @Order(6)
    void oneLinkAnHourOnlyWithAPinAndTheFormNeverSaysWhichAccountsExist() throws Exception {
        int before = mailer.sent.size();
        forgot("no-such-person");
        forgot("");
        user("gina", "gina@example.com", "gina has a long passphrase", false);
        forgot("gina"); // no PIN yet
        Thread.sleep(300);
        assertThat(mailer.sent).as("nothing sent for an unknown account or one with no PIN").hasSize(before);

        setPin("gina");
        for (int i = 0; i < 3; i++) forgot("gina");
        lastLink(before + 1);
        Thread.sleep(300);
        assertThat(mailer.sent.size() - before).as("one link an hour per account").isEqualTo(1);
        assertThat(audit.recent(60, null).stream().anyMatch(e -> e.actor().equals("gina") && e.action().equals("recovery.refused"))).isTrue();
    }

    @Test
    @Order(8)
    void settingThePinTakesThePasswordAndASensiblePin() throws Exception {
        user("jo", "jo@example.com", "jo has a long passphrase", false);
        var session = signIn("jo", "jo has a long passphrase");
        mvc.perform(get("/account").session(session)).andExpect(content().string(org.hamcrest.Matchers.containsString("You have no recovery PIN")));
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("current", "wrong").param("pin", PIN).param("confirmPin", PIN))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("current password is not correct")));
        for (String bad : new String[] {"12345", "1234567", "abcdef", "111111", "123456"}) {
            mvc.perform(post("/account/pin").session(session).with(csrf()).param("current", "jo has a long passphrase").param("pin", bad).param("confirmPin", bad))
                    .andExpect(status().isOk());
        }
        assertThat(users.findByUsernameIgnoreCase("jo").orElseThrow().hasRecoveryPin()).isFalse();
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("current", "jo has a long passphrase").param("pin", PIN).param("confirmPin", PIN))
                .andExpect(redirectedUrl("/account?pinSaved"));
        var saved = users.findByUsernameIgnoreCase("jo").orElseThrow();
        assertThat(saved.recoveryPinHash()).isNotNull().doesNotContain(PIN);
    }

    @Test
    @Order(7)
    void theAuditPageIsForAdministratorsOnlyAndShowsTheChainStatus() throws Exception {
        user("harry", "harry@example.com", "harry has a long passphrase", false);
        user("ivy", "ivy@example.com", "ivy has a long passphrase", true);
        mvc.perform(get("/admin/audit")).andExpect(status().is3xxRedirection());
        mvc.perform(get("/admin/audit").session(signIn("harry", "harry has a long passphrase"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/audit").session(signIn("ivy", "ivy has a long passphrase"))).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Chain verified")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("login.success")));
    }

    @Test
    @org.junit.jupiter.api.Order(50)
    void aBrowserThatSendsOriginNullStillGetsALinkToTheRightSite() throws Exception {
        user("ref-gina", "ref-gina@example.com", "gina has a long passphrase", false);
        setPin("ref-gina");
        int before = mailer.sent.size();
        // With a no-referrer policy browsers send "Origin: null" on a form post: the page it came from says where we are.
        mvc.perform(post("/forgot").with(csrf()).header("Origin", "null").header("Referer", "https://app.zone.test/forgot")
                .param("identifier", "ref-gina")).andReturn();
        assertThat(lastLink(before + 1)).startsWith("https://app.zone.test/recover?token=");

        // A Referer from a site that is not on the allow-list is not trusted: the configured public address is used.
        user("ref-hank", "ref-hank@example.com", "hank has a long passphrase", false);
        setPin("ref-hank");
        before = mailer.sent.size();
        mvc.perform(post("/forgot").with(csrf()).header("Origin", "null").header("Referer", "https://evil.example/forgot")
                .param("identifier", "ref-hank")).andReturn();
        assertThat(lastLink(before + 1)).startsWith("https://public.example.test/recover?token=");
    }

    @Test
    @org.junit.jupiter.api.Order(51)
    void theReferrerPolicyKeepsOriginOnFormPostsButSendsNothingToOtherSites() throws Exception {
        mvc.perform(get("/login")).andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header().string("Referrer-Policy", "same-origin"));
    }

    private static final Pattern CODE = Pattern.compile("id=\"codeUrl\">https://public\\.example\\.test/recover-code#([A-Za-z0-9_-]+)<");

    private static String codeIn(String page) {
        Matcher m = CODE.matcher(page);
        assertThat(m.find()).as(page).isTrue();
        return m.group(1);
    }

    private String makeCode(String name, String password) throws Exception {
        var session = signIn(name, password);
        return codeIn(mvc.perform(post("/account/recovery-code").session(session).with(csrf()).param("current", password))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
    }

    private String useCode(String token, String pin) throws Exception {
        return mvc.perform(post("/recover-code").with(csrf()).param("token", token).param("pin", pin)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void aRecoveryCodeWithThePinSignsInOnceAndIsReplacedByANewOne() throws Exception {
        user("coder", "coder@example.test", "correct horse battery", false);
        setPin("coder");
        String first = makeCode("coder", "correct horse battery");
        assertThat(jdbc.queryForObject("select count(*) from recovery_code where token_hash = ?", Integer.class, first)).isZero();

        mvc.perform(get("/recover-code")).andExpect(status().isOk());
        var used = mvc.perform(post("/recover-code").with(csrf()).param("token", first).param("pin", PIN)).andExpect(status().isOk()).andReturn();
        String page = used.getResponse().getContentAsString();
        assertThat(page).contains("data:image/svg+xml;base64,");
        String second = codeIn(page);
        assertThat(second).isNotEqualTo(first);
        mvc.perform(get("/account").session((MockHttpSession) used.getRequest().getSession(false)))
                .andExpect(content().string(containsString("Back to Cochall")));
        mvc.perform(get("/api/me").session((MockHttpSession) used.getRequest().getSession(false))).andExpect(status().isOk());

        assertThat(useCode(first, PIN)).contains("not valid");
        assertThat(useCode(second, PIN)).contains("Your recovery code");
    }

    @Test
    void theOwnerIsEmailedWhenARecoveryCodeIsCreatedAndTheMailDoesNotCarryIt() throws Exception {
        user("told", "told@example.test", "correct horse battery", false);
        setPin("told");
        String first = makeCode("told", "correct horse battery");
        String second = codeIn(useCode(first, PIN));

        for (int i = 0; i < 100 && createdMails("told@example.test").size() < 2; i++) Thread.sleep(50);
        assertThat(createdMails("told@example.test")).hasSize(2) // made on the account page, and again when used
                .allSatisfy(m -> assertThat(m.body()).contains("account told").doesNotContain(first, second));
    }

    private java.util.List<Sent> createdMails(String to) {
        return mailer.sent.stream().filter(m -> m.to().equals(to) && m.subject().equals("A Cochall recovery code was created")).toList();
    }

    @Test
    void threeWrongPinsCancelARecoveryCode() throws Exception {
        user("guessed", "guessed@example.test", "correct horse battery", false);
        setPin("guessed");
        String token = makeCode("guessed", "correct horse battery");
        assertThat(useCode(token, "111112")).contains("2 tries left");
        assertThat(useCode(token, "111112")).contains("1 try left");
        assertThat(useCode(token, "111112")).contains("not valid");
        assertThat(useCode(token, PIN)).contains("not valid");
    }

    @Test
    void makingARecoveryCodeTakesThePasswordAndAPin() throws Exception {
        user("careful", "careful@example.test", "correct horse battery", false);
        var session = signIn("careful", "correct horse battery");
        mvc.perform(post("/account/recovery-code").session(session).with(csrf()).param("current", "correct horse battery"))
                .andExpect(content().string(containsString("Set a recovery PIN first.")));
        setPin("careful");
        mvc.perform(post("/account/recovery-code").session(session).with(csrf()).param("current", "wrong"))
                .andExpect(content().string(containsString("The current password is not correct.")));
        assertThat(jdbc.queryForObject("select count(*) from recovery_code c join app_user u on u.id = c.user_id where u.username = 'careful'", Integer.class)).isZero();
    }

    @Test
    void aDisabledAccountIsSignedOutAndCannotGetBackInAndItsOldSessionStaysDead() throws Exception {
        user("warden", "warden@example.test", "correct horse battery", true);
        var target = user("leaver", "leaver@example.test", "correct horse battery", false);
        setPin("leaver");
        String code = makeCode("leaver", "correct horse battery");
        var before = signIn("leaver", "correct horse battery");
        var idle = signIn("leaver", "correct horse battery"); // makes no request while the account is disabled
        var admin = signIn("warden", "correct horse battery");
        Thread.sleep(5);

        mvc.perform(post("/admin/users/" + target.id() + "/disable").session(admin).with(csrf())).andExpect(redirectedUrl("/admin/users"));

        mvc.perform(get("/api/me").session(before)).andExpect(status().isUnauthorized());
        mvc.perform(post("/login").with(csrf()).param("username", "leaver").param("password", "correct horse battery"))
                .andExpect(redirectedUrl("/login?error"));
        assertThat(useCode(code, PIN)).contains("not valid");

        mvc.perform(post("/admin/users/" + target.id() + "/enable").session(admin).with(csrf())).andExpect(redirectedUrl("/admin/users"));

        mvc.perform(get("/api/me").session(idle)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").session(signIn("leaver", "correct horse battery"))).andExpect(status().isOk());
    }

    @Test
    void anAdministratorCannotDisableTheirOwnAccount() {
        var me = user("myself", "myself@example.test", "correct horse battery", true);
        assertThat(accounts.disable("myself", me.id())).contains("your own account");
        assertThat(users.findById(me.id()).orElseThrow().enabled()).isTrue();
    }

    @Test
    void aRenameEndsTheSessionAndANewHolderOfTheOldNameIsNotReachedByIt() throws Exception {
        user("renamer", "renamer@example.test", "correct horse battery", true);
        var target = user("oldname", "oldname@example.test", "correct horse battery", false);
        var session = signIn("oldname", "correct horse battery");
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk());
        var admin = signIn("renamer", "correct horse battery");

        mvc.perform(post("/admin/users/" + target.id() + "/rename").session(admin).with(csrf()).param("username", "newname"))
                .andExpect(redirectedUrl("/admin/users"));
        user("oldname", "someoneelse@example.test", "correct horse battery", false);

        mvc.perform(get("/api/me").session(session)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/me").session(signIn("newname", "correct horse battery"))).andExpect(status().isOk());
        assertThat(accounts.rename(target.id(), "renamer")).isEqualTo("That username is taken.");
    }

    @Test
    void aSharedAddressDoesNotSignInButUsernamesDoAndRecoveryMailsEachAccount() throws Exception {
        user("twin-a", "twins@example.test", "correct horse battery", false);
        user("twin-b", "twins@example.test", "correct horse battery", false);
        setPin("twin-a");
        setPin("twin-b");
        mvc.perform(post("/login").with(csrf()).param("username", "twins@example.test").param("password", "correct horse battery"))
                .andExpect(redirectedUrl("/login?error"));
        signIn("twin-a", "correct horse battery");

        forgot("twins@example.test");
        for (int i = 0; i < 100 && toTwins().size() < 2; i++) Thread.sleep(50);
        assertThat(toTwins()).hasSize(2);
        assertThat(toTwins()).anyMatch(m -> m.body().contains("account twin-a")).anyMatch(m -> m.body().contains("account twin-b"));
    }

    private java.util.List<Sent> toTwins() { return mailer.sent.stream().filter(m -> m.to().equals("twins@example.test")).toList(); }

    @Test
    void changingTheEmailAddressTakesThePasswordAndTellsTheOldOne() throws Exception {
        var u = user("mover", "old@example.test", "correct horse battery", false);
        var session = signIn("mover", "correct horse battery");
        mvc.perform(post("/account/email").session(session).with(csrf()).param("email", "new@example.test").param("current", "wrong"))
                .andExpect(content().string(containsString("The current password is not correct.")));
        mvc.perform(post("/account/email").session(session).with(csrf()).param("email", "new@example.test").param("current", "correct horse battery"))
                .andExpect(redirectedUrl("/account?emailSaved"));
        assertThat(users.findById(u.id()).orElseThrow().email()).isEqualTo("new@example.test");
        for (int i = 0; i < 100 && mailer.sent.stream().noneMatch(m -> m.to().equals("old@example.test")); i++) Thread.sleep(50);
        assertThat(mailer.sent).anyMatch(m -> m.to().equals("old@example.test") && m.subject().contains("email address was changed"));
    }

    @Test
    void onlyADisabledAccountCanBeDeletedAndItsNameAndAuditHistoryRemainUsable() throws Exception {
        user("remover", "remover@example.test", "correct horse battery", true);
        var target = user("goner", "goner@example.test", "correct horse battery", false);
        setPin("goner");
        makeCode("goner", "correct horse battery");
        var admin = signIn("remover", "correct horse battery");

        mvc.perform(post("/admin/users/" + target.id() + "/delete").session(admin).with(csrf())).andExpect(redirectedUrl("/admin/users"));
        assertThat(users.findById(target.id())).as("still enabled, so kept").isPresent();

        mvc.perform(post("/admin/users/" + target.id() + "/disable").session(admin).with(csrf()));
        mvc.perform(get("/admin/users").session(admin)).andExpect(content().string(containsString("Delete for good")));
        mvc.perform(post("/admin/users/" + target.id() + "/delete").session(admin).with(csrf())).andExpect(redirectedUrl("/admin/users"));

        assertThat(users.findById(target.id())).isEmpty();
        assertThat(jdbc.queryForObject("select count(*) from recovery_code where user_id = ?", Integer.class, target.id())).isZero();
        assertThat(jdbc.queryForObject("select count(*) from audit_event where action = 'login.success' and actor = 'goner'", Integer.class)).isPositive();
        user("goner", "goner@example.test", "correct horse battery", false);
    }

    @Test
    void aNewPasswordOrARecoverySignsTheAccountOutEverywhereElse() throws Exception {
        user("twice", "twice@example.test", "correct horse battery", false);
        var elsewhere = signIn("twice", "correct horse battery");
        var here = signIn("twice", "correct horse battery");
        mvc.perform(get("/api/me").session(elsewhere)).andExpect(status().isOk());
        Thread.sleep(5);

        mvc.perform(post("/account").session(here).with(csrf()).param("current", "correct horse battery")
                .param("next", "a brand new passphrase").param("confirm", "a brand new passphrase")).andExpect(redirectedUrl("/"));
        mvc.perform(get("/api/me").session(here)).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(elsewhere)).andExpect(status().isUnauthorized());

        setPin("twice");
        int before = mailer.sent.size();
        anHourLater();
        forgot("twice@example.test");
        String token = tokenOf(lastLink(before + 1));
        Thread.sleep(5);
        var recovered = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", PIN))
                .andExpect(redirectedUrl("/account?recovered")).andReturn().getRequest().getSession();
        mvc.perform(get("/api/me").session(recovered)).andExpect(status().isOk());
        mvc.perform(get("/api/me").session(here)).andExpect(status().isUnauthorized());
    }

    @Test
    void aNewAccountIsEmailedALinkThatSetsItsPasswordOnce() throws Exception {
        user("inviter", "inviter@example.test", "correct horse battery", true);
        var admin = signIn("inviter", "correct horse battery");
        int before = mailer.sent.size();
        mvc.perform(post("/admin/users").session(admin).with(csrf()).param("username", "newcomer").param("email", "newcomer@example.test"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("is also being emailed")));
        for (int i = 0; i < 100 && mailer.sent.size() < before + 1; i++) Thread.sleep(50);
        Matcher m = Pattern.compile("/invite\\?token=([A-Za-z0-9_-]+)").matcher(mailer.sent.get(before).body());
        assertThat(m.find()).isTrue();
        String token = m.group(1);

        mvc.perform(get("/invite").param("token", token)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("newcomer")));
        mvc.perform(post("/invite").with(csrf()).param("token", token).param("next", "a brand new passphrase").param("confirm", "something else"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("do not match")));
        var session = (MockHttpSession) mvc.perform(post("/invite").with(csrf()).param("token", token)
                .param("next", "a brand new passphrase").param("confirm", "a brand new passphrase"))
                .andExpect(redirectedUrl("/")).andReturn().getRequest().getSession();
        mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.username").value("newcomer"));

        mvc.perform(post("/invite").with(csrf()).param("token", token).param("next", "yet another passphrase").param("confirm", "yet another passphrase"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("not valid")));
        signIn("newcomer", "a brand new passphrase");
    }
}
