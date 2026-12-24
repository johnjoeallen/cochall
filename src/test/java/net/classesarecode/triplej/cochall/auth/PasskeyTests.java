package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Passkeys: an account that has them cannot sign in with its password, a lost one is recovered through the emailed link, and
 * the sign-in endpoints are public while registration is not. A real WebAuthn ceremony needs a browser, so these tests put the
 * credential rows in the database directly; the ceremony itself was driven in a browser with a virtual authenticator.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PasskeyTests {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

    @BeforeAll
    static void startPostgres() {
        try {
            Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "no usable Docker environment");
        } catch (RuntimeException e) {
            Assumptions.abort("no usable Docker environment: " + e.getMessage());
        }
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("cochall.allowed-origins", () -> "https://*.apps.example.test");
    }

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired PasswordEncoder encoder;
    @Autowired JdbcTemplate jdbc;
    @Autowired PasskeyService passkeys;
    @Autowired RecoveryCodes recoveryCodes;

    private static final String PASSWORD = "A-long-enough-passw0rd";

    private AppUser account(String name, String email, boolean admin) {
        var u = new AppUser(name, email, encoder.encode(PASSWORD), admin);
        u.setChosenPassword(encoder.encode(PASSWORD), email); // chosen by its owner: no forced change
        return users.save(u);
    }

    /** A passkey row as the registration endpoint would have written it (the key itself is never used here). */
    private void addPasskey(String username, String label) {
        String entity = jdbc.queryForList("select id from user_entities where lower(name) = lower(?)", String.class, username).stream().findFirst().orElse(null);
        if (entity == null) {
            entity = UUID.randomUUID().toString().replace("-", "");
            jdbc.update("insert into user_entities (id, name, display_name) values (?,?,?)", entity, username, username);
        }
        jdbc.update("""
                insert into user_credentials (credential_id, user_entity_user_id, public_key, signature_count, uv_initialized, backup_eligible,
                    public_key_credential_type, backup_state, created, label) values (?,?,?,?,?,?,?,?, now(), ?)""",
                UUID.randomUUID().toString().replace("-", ""), entity, new byte[] {1, 2, 3}, 0, true, false, "public-key", false, label);
    }

    private boolean passwordWorks(String username) throws Exception {
        var result = mvc.perform(post("/login").with(csrf()).param("username", username).param("password", PASSWORD)).andReturn();
        return !"/login?error".equals(result.getResponse().getRedirectedUrl());
    }

    private MockHttpSession signIn(String username) throws Exception {
        var result = mvc.perform(post("/login").with(csrf()).param("username", username).param("password", PASSWORD)).andReturn();
        assertThat(result.getResponse().getRedirectedUrl()).isNotEqualTo("/login?error");
        return (MockHttpSession) result.getRequest().getSession();
    }

    private String mintLink(AppUser u) {
        String token = "test-token-" + UUID.randomUUID();
        try {
            String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
            jdbc.update("insert into login_token (id, user_id, purpose, token_hash, expires_at) values (?,?,?,?, now() + interval '10 minute')",
                    UUID.randomUUID(), u.id(), "RECOVER", hash);
            jdbc.update("update app_user set recovery_pin_hash = ? where id = ?", encoder.encode("482915"), u.id());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        return token;
    }

    @Test
    void theRuleForWhoMustUseAPasskey() {
        var user = new AppUser("rule-user", "rule@example.test", "x", false);
        var admin = new AppUser("rule-admin", "admin@example.test", "x", true);
        var noMail = new AppUser("rule-nomail", null, "x", false);
        assertThat(PasskeyService.passwordRefused(user, 0)).isFalse();
        assertThat(PasskeyService.passwordRefused(user, 1)).isTrue();
        assertThat(PasskeyService.passwordRefused(admin, 1)).as("an administrator needs two").isFalse();
        assertThat(PasskeyService.passwordRefused(admin, 2)).isTrue();
        assertThat(PasskeyService.passwordRefused(noMail, 3)).as("without an email address there is no way back in").isFalse();
    }

    @Test
    void anAccountWithAPasskeyCannotSignInWithItsPassword() throws Exception {
        account("pk-user", "pk-user@example.test", false);
        assertThat(passwordWorks("pk-user")).isTrue();
        addPasskey("pk-user", "Laptop");
        assertThat(passwordWorks("pk-user")).as("password refused once there is a passkey").isFalse();
        assertThat(passwordWorks("pk-user@example.test")).as("by email address too").isFalse();
        // Another account is untouched.
        account("pk-other", "pk-other@example.test", false);
        assertThat(passwordWorks("pk-other")).isTrue();
    }

    @Test
    void anAdministratorNeedsTwoPasskeysBeforeThePasswordIsRefused() throws Exception {
        account("pk-admin", "pk-admin@example.test", true);
        addPasskey("pk-admin", "First");
        assertThat(passwordWorks("pk-admin")).isTrue();
        addPasskey("pk-admin", "Second");
        assertThat(passwordWorks("pk-admin")).isFalse();
    }

    @Test
    void anAccountWithNoEmailAddressKeepsItsPassword() throws Exception {
        account("pk-nomail", null, false);
        addPasskey("pk-nomail", "Laptop");
        assertThat(passwordWorks("pk-nomail")).isTrue();
    }

    @Test
    void aLostPasskeyIsRecoveredThroughTheEmailedLink() throws Exception {
        var u = account("pk-lost", "pk-lost@example.test", false);
        addPasskey("pk-lost", "Phone");
        // Opening the link only checks it; pressing the button signs in, and sends the person to add a new passkey.
        String token = mintLink(u);
        mvc.perform(get("/recover").param("token", token)).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("pk-lost")));
        var r = mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", token)).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).isEqualTo("/account?recovered");
        // The link works once.
        var again = mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", token)).andReturn();
        assertThat(again.getResponse().getRedirectedUrl()).isNull();
        // An account without passkeys goes to the same place, to choose a new password.
        var plain = account("pk-plain", "pk-plain@example.test", false);
        var p = mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(plain))).andReturn();
        assertThat(p.getResponse().getRedirectedUrl()).isEqualTo("/account?recovered");
        // The recovery is in the audit log.
        assertThat(jdbc.queryForObject("select count(*) from audit_event where actor = 'pk-lost' and action = 'login.success' and detail like '%recovery%'", Integer.class)).isEqualTo(1);
    }

    @Test
    void theAccountPageListsAndRemovesPasskeys() throws Exception {
        account("pk-page", "pk-page@example.test", false);
        addPasskey("pk-page", "Work laptop");
        // Signed in by link, since the password no longer works.
        var u = users.findByUsernameIgnoreCase("pk-page").orElseThrow();
        var session = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(u))).andReturn().getRequest().getSession();
        mvc.perform(get("/account").session(session)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Work laptop")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Password sign-in is off")));
        String id = passkeys.list("pk-page").get(0).id();
        // Someone else cannot remove it.
        account("pk-thief", "pk-thief@example.test", false);
        var thief = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(users.findByUsernameIgnoreCase("pk-thief").orElseThrow()))).andReturn().getRequest().getSession();
        mvc.perform(post("/account/passkeys/remove").with(csrf()).session(thief).param("id", id)).andExpect(status().is3xxRedirection());
        assertThat(passkeys.count("pk-page")).isEqualTo(1);
        // The owner can, and the password works again.
        mvc.perform(post("/account/passkeys/remove").with(csrf()).session(session).param("id", id)).andExpect(status().is3xxRedirection());
        assertThat(passkeys.count("pk-page")).isZero();
        assertThat(passwordWorks("pk-page")).isTrue();
    }

    @Test
    void anAdministratorCanClearAnotherAccountsPasskeys() throws Exception {
        var admin = account("pk-boss", "pk-boss@example.test", true);
        var target = account("pk-target", "pk-target@example.test", false);
        addPasskey("pk-target", "Lost phone");
        assertThat(passwordWorks("pk-target")).isFalse();
        var session = signIn("pk-boss");
        mvc.perform(get("/admin/users").session(session)).andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Clear passkeys")));
        mvc.perform(post("/admin/users/{id}/clear-passkeys", target.id()).with(csrf()).session(session)).andExpect(status().is3xxRedirection());
        assertThat(passkeys.count("pk-target")).isZero();
        assertThat(passwordWorks("pk-target")).isTrue();
        assertThat(admin.admin()).isTrue();
    }

    @Test
    void theSiteIsTheBrowsersOwnOriginWhenItIsAllowedAndNeverAnythingElse() throws Exception {
        // Behind the proxy the app cannot see its public host, so a request from an allowed origin is for that origin.
        mvc.perform(post("/webauthn/authenticate/options").header("Origin", "https://cochall.apps.example.test").with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rpId").value("cochall.apps.example.test"));
        // An origin that is not on the list is not believed: the id stays the public URL's, which the browser will refuse.
        mvc.perform(post("/webauthn/authenticate/options").header("Origin", "https://evil.example.org").with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rpId").value("localhost"));
    }

    @Test
    void theSignInEndpointsArePublicAndRegistrationIsNot() throws Exception {
        mvc.perform(get("/js/passkeys.js")).andExpect(status().isOk());
        // Anyone may ask for a sign-in challenge; it names this site as the relying party.
        mvc.perform(post("/webauthn/authenticate/options").with(csrf())).andExpect(status().isOk())
                .andExpect(jsonPath("$.challenge").isNotEmpty()).andExpect(jsonPath("$.rpId").value("localhost"))
                .andExpect(jsonPath("$.userVerification").value("required"));
        // Registering needs a signed-in user.
        var anonymous = mvc.perform(post("/webauthn/register/options").with(csrf())).andReturn().getResponse();
        assertThat(anonymous.getStatus()).as("refused, not answered").isIn(302, 400, 401, 403);
        assertThat(anonymous.getContentAsString()).doesNotContain("challenge");
        // A signed-in user gets creation options for their own name.
        account("pk-register", "pk-register@example.test", false);
        mvc.perform(post("/webauthn/register/options").with(csrf()).session(signIn("pk-register"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.user.name").value("pk-register")).andExpect(jsonPath("$.rp.id").value("localhost"))
                .andExpect(jsonPath("$.authenticatorSelection.userVerification").value("required"))
                .andExpect(jsonPath("$.authenticatorSelection.residentKey").value("required"));
    }

    @Test
    void aDemoAccountMayNotRegisterAPasskey() throws Exception {
        var u = new AppUser("pk-demo", "pk-demo@example.test", encoder.encode(PASSWORD), false);
        u.setChosenPassword(encoder.encode(PASSWORD), "pk-demo@example.test");
        jdbc.update("insert into app_user (id, username, email, password_hash, is_admin, enabled, must_change_password, demo, created_at) values (?,?,?,?,false,true,false,true,now())",
                UUID.randomUUID(), "pk-demo2", "pk-demo2@example.test", encoder.encode(PASSWORD));
        mvc.perform(post("/webauthn/register/options").with(csrf()).session(signIn("pk-demo2"))).andExpect(status().isForbidden());
    }

    private boolean prompted(MockHttpSession session) throws Exception {
        String json = mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.contains("\"passkeyPrompt\":true");
    }

    @Test
    void aPasswordSignInOffersAPasskeyOnceAndAnsweringStopsTheOffer() throws Exception {
        account("pk-offer", "pk-offer@example.test", false);
        var session = signIn("pk-offer");
        assertThat(prompted(session)).as("offered after a password sign-in").isTrue();
        assertThat(prompted(session)).as("and again on a reload, until it is answered").isTrue();
        mvc.perform(post("/api/me/passkey-prompt/dismiss").with(csrf()).session(session)).andExpect(status().isNoContent());
        assertThat(prompted(session)).as("answered: not made again in this sign-in").isFalse();
        assertThat(prompted(signIn("pk-offer"))).as("the next sign-in asks again").isTrue();
    }

    @Test
    void anEmailedLinkSignInOffersAPasskeyToo() throws Exception {
        var u = account("pk-offer-link", "pk-offer-link@example.test", false);
        var session = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(u))).andReturn().getRequest().getSession();
        assertThat(prompted(session)).isTrue();
    }

    @Test
    void noOfferToSomeoneWhoHasAPasskeyOrIsADemoOrDidNotJustSignIn() throws Exception {
        account("pk-offer-has", "pk-offer-has@example.test", false);
        addPasskey("pk-offer-has", "Laptop");
        // A passkey account's password is refused, so it can only be signed in here by the link, which is a recovery: no offer either.
        assertThat(prompted(signInByLink("pk-offer-has"))).as("it already has one").isFalse();

        jdbc.update("insert into app_user (id, username, email, password_hash, is_admin, enabled, must_change_password, demo, created_at) values (?,?,?,?,false,true,false,true,now())",
                UUID.randomUUID(), "pk-offer-demo", "pk-offer-demo@example.test", encoder.encode(PASSWORD));
        assertThat(prompted(signIn("pk-offer-demo"))).as("demo accounts do not use passkeys").isFalse();

        account("pk-offer-nosignin", "pk-offer-nosignin@example.test", false);
        var noSignIn = (MockHttpSession) mvc.perform(get("/api/me").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("pk-offer-nosignin").roles("USER")))
                .andReturn().getRequest().getSession(true);
        assertThat(prompted(noSignIn)).as("no password or link sign-in happened in this session").isFalse();
    }

    @Test
    void anEmailedLinkNeverAsksForTheCurrentPasswordAndAOneTimeAccountCanAddAPasskey() throws Exception {
        var u = users.save(new AppUser("pk-first", "pk-first@example.test", encoder.encode(PASSWORD), false));
        var r = mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(u))).andReturn();
        assertThat(r.getResponse().getRedirectedUrl()).isEqualTo("/account?recovered");
        var session = (MockHttpSession) r.getRequest().getSession();
        mvc.perform(get("/account").session(session)).andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("data-passkey-add")))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("name=\"current\""))));
        mvc.perform(post("/webauthn/register/options").with(csrf()).session(session)).andExpect(status().isOk());
        // Once there is a passkey the account is set up and the one-time password no longer works.
        addPasskey("pk-first", "Laptop");
        mvc.perform(get("/account").session(session)).andExpect(status().isOk());
        var after = users.findByUsernameIgnoreCase("pk-first").orElseThrow();
        assertThat(after.mustChangePassword()).isFalse();
        assertThat(encoder.matches(PASSWORD, after.passwordHash())).isFalse();
    }

    @Test
    void anEmailedLinkSessionMayChooseAPasswordWithoutTheOldOne() throws Exception {
        var u = users.save(new AppUser("pk-choose", "pk-choose@example.test", encoder.encode("forgotten-one-time-pw"), false));
        var session = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(u))).andReturn().getRequest().getSession();
        mvc.perform(post("/account").session(session).with(csrf()).param("next", PASSWORD).param("confirm", PASSWORD))
                .andExpect(status().is3xxRedirection());
        assertThat(passwordWorks("pk-choose")).isTrue();
        // The allowance is spent: a further change needs the current password again.
        mvc.perform(get("/account").session(session)).andExpect(content().string(org.hamcrest.Matchers.containsString("name=\"current\"")));
    }

    @Test
    void aPasswordSignInOnAOneTimePasswordCannotAddAPasskeyYet() throws Exception {
        users.save(new AppUser("pk-forced", "pk-forced@example.test", encoder.encode(PASSWORD), false));
        var session = signIn("pk-forced");
        mvc.perform(post("/webauthn/register/options").with(csrf()).session(session)).andExpect(status().is3xxRedirection());
    }

    @Test
    void anAccountWithoutAPasswordNeedsAFreshPasskeyToChangeItsPin() throws Exception {
        account("pk-pin", "pk-pin@example.test", false);
        addPasskey("pk-pin", "Laptop");
        var session = signInByLink("pk-pin");
        // Being signed in, even knowing the old password, is not enough.
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("current", PASSWORD).param("pin", "730164").param("confirmPin", "730164"))
                .andExpect(status().isOk()).andExpect(content().string(org.hamcrest.Matchers.containsString("Confirm with your passkey first")));
        PasskeyProof.mark(requestOn(session), "someone-else");
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("pin", "730164").param("confirmPin", "730164")).andExpect(status().isOk());
        PasskeyProof.mark(requestOn(session), "pk-pin");
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("pin", "730164").param("confirmPin", "730164"))
                .andExpect(status().is3xxRedirection());
        assertThat(encoder.matches("730164", users.findByUsernameIgnoreCase("pk-pin").orElseThrow().recoveryPinHash())).isTrue();
    }

    @Test
    void resettingALostAdminAccountAlsoRemovesItsPasskeys() throws Exception {
        account("pk-reset", "pk-reset@example.test", true);
        addPasskey("pk-reset", "First");
        addPasskey("pk-reset", "Second");
        assertThat(passwordWorks("pk-reset")).isFalse();
        new BootstrapService(users, encoder, passkeys, recoveryCodes, "pk-reset", "", PASSWORD, true, true).run(null);
        assertThat(passkeys.count("pk-reset")).isZero();
        assertThat(passwordWorks("pk-reset")).isTrue();
    }

    @Test
    void aSignInAsksForARecoveryPinWhenThereIsNoneOrItIsOverAYearOld() throws Exception {
        account("pk-ask", "pk-ask@example.test", false);
        var session = signIn("pk-ask");
        assertThat(pinPrompt(session)).isEqualTo("missing");
        mvc.perform(post("/account/pin").session(session).with(csrf()).param("current", PASSWORD).param("pin", "730164").param("confirmPin", "730164"))
                .andExpect(status().is3xxRedirection());
        assertThat(pinPrompt(signIn("pk-ask"))).isNull();

        jdbc.update("update app_user set recovery_pin_set_at = now() - interval '13 months' where username = 'pk-ask'");
        var later = signIn("pk-ask");
        assertThat(pinPrompt(later)).isEqualTo("old");
        mvc.perform(get("/account").session(later)).andExpect(content().string(org.hamcrest.Matchers.containsString("more than 12 months old")));
        mvc.perform(post("/api/me/pin-prompt/dismiss").session(later).with(csrf())).andExpect(status().isNoContent());
        assertThat(pinPrompt(later)).as("answered").isNull();

        // A recovery sign-in asks too.
        jdbc.update("update app_user set recovery_pin_set_at = now() - interval '13 months' where username = 'pk-ask'");
        var u = users.findByUsernameIgnoreCase("pk-ask").orElseThrow();
        String token = mintLink(u); // sets the PIN's hash, not its date
        var recovered = (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("token", token).param("pin", "482915")).andReturn().getRequest().getSession();
        assertThat(pinPrompt(recovered)).isEqualTo("old");
    }

    private String pinPrompt(MockHttpSession session) throws Exception {
        String body = mvc.perform(get("/api/me").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var m = java.util.regex.Pattern.compile("\"pinPrompt\":\"(\\w+)\"").matcher(body);
        return m.find() ? m.group(1) : null;
    }

    private static org.springframework.mock.web.MockHttpServletRequest requestOn(MockHttpSession session) {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.setSession(session);
        return request;
    }

    private MockHttpSession signInByLink(String username) throws Exception {
        var u = users.findByUsernameIgnoreCase(username).orElseThrow();
        return (MockHttpSession) mvc.perform(post("/recover").with(csrf()).param("pin", "482915").param("token", mintLink(u))).andReturn().getRequest().getSession();
    }
}
