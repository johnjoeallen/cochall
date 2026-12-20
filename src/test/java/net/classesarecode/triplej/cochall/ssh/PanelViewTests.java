package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import net.classesarecode.triplej.cochall.auth.AccountService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * A panel comes back from a reload or a new sign-in the way it was left (raw, table, chart ...), not always as raw text.
 * What is kept is only the name of the view, with the output the chat already keeps.
 */
@SpringBootTest
@AutoConfigureMockMvc
class PanelViewTests {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");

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
    }

    @Autowired MockMvc mvc;
    @Autowired AccountService accounts;
    @Autowired HostService hosts;
    @Autowired Transcript transcript;

    private record Who(String name, UUID id, MockHttpSession session) { }

    private Who signedIn() throws Exception {
        String name = "view-" + UUID.randomUUID().toString().substring(0, 8);
        var created = accounts.createUser(name, name + "@example.com", false);
        assertThat(accounts.changeCredentials(name, created.temporaryPassword(), "", "a long view passphrase", "a long view passphrase")).isNull();
        var result = mvc.perform(post("/login").with(csrf()).param("username", name).param("password", "a long view passphrase")).andReturn();
        return new Who(name, created.user().id(), (MockHttpSession) result.getRequest().getSession());
    }

    private String chatFor(Who who) throws Exception {
        String host = "view-" + UUID.randomUUID().toString().substring(0, 8);
        Host h = hosts.add(host, "view-host.example", 22, null, "ssh-ed25519 AAAA", "SHA256:x");
        hosts.addAccount(h.id(), "tester");
        hosts.grant(h.id(), who.id(), "tester");
        var r = mvc.perform(post("/api/conversations").session(who.session()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"host\":\"" + host + "\",\"account\":\"tester\"}")).andExpect(status().isOk()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    private void putView(Who who, String chat, long entry, String view, int expected) throws Exception {
        mvc.perform(put("/api/conversations/" + chat + "/transcript/" + entry + "/view").session(who.session()).with(csrf())
                .contentType(MediaType.APPLICATION_JSON).content("{\"view\":\"" + view + "\"}")).andExpect(status().is(expected));
    }

    @Test
    void recordingACommandGivesItsIdSoThePageCanSaveItsView() throws Exception {
        var me = signedIn();
        UUID chat = UUID.fromString(chatFor(me));
        Long first = transcript.recordCommand(chat, "df -h", "Filesystem Size\n/dev/sda1 20G\n", 0, "/", 5);
        Long second = transcript.recordCommand(chat, "free -m", "total used\nMem: 100 50\n", 0, "/", 5);
        assertThat(first).isNotNull();
        assertThat(second).isGreaterThan(first);
    }

    @Test
    void aPanelComesBackInTheViewItWasLeftIn() throws Exception {
        var me = signedIn();
        String chat = chatFor(me);
        long table = transcript.recordCommand(UUID.fromString(chat), "df -h", "Filesystem Size\n/dev/sda1 20G\n", 0, "/", 5);
        long raw = transcript.recordCommand(UUID.fromString(chat), "free -m", "total used\nMem: 100 50\n", 0, "/", 5);
        long untouched = transcript.recordCommand(UUID.fromString(chat), "ls", "a\n", 0, "/", 5);

        putView(me, chat, table, "chart", 204);
        putView(me, chat, raw, "raw", 204);
        putView(me, chat, table, "table", 204); // the latest choice wins

        mvc.perform(get("/api/conversations/" + chat + "/transcript").session(me.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[?(@.id==" + table + ")].view").value("table"))
                .andExpect(jsonPath("$.entries[?(@.id==" + raw + ")].view").value("raw"))
                .andExpect(jsonPath("$.entries[?(@.id==" + untouched + ")].view").isEmpty());
    }

    @Test
    void aClosedPanelDoesNotComeBackBecauseItsKeptCommandIsForgotten() throws Exception {
        var me = signedIn();
        var other = signedIn();
        String chat = chatFor(me);
        UUID id = UUID.fromString(chat);
        long closed = transcript.recordCommand(id, "df -h", "Filesystem Size\n", 0, "/", 5);
        long kept = transcript.recordCommand(id, "free -m", "total used\n", 0, "/", 5);
        transcript.recordAi("x", id, "q", "a", java.util.List.of()); // an AI entry is not a command panel

        mvc.perform(delete("/api/conversations/" + chat + "/transcript/" + closed).session(other.session()).with(csrf())).andExpect(status().isNotFound());
        mvc.perform(delete("/api/conversations/" + chat + "/transcript/" + closed).session(me.session())).andExpect(status().isForbidden()); // no CSRF token
        mvc.perform(delete("/api/conversations/" + chat + "/transcript/" + closed).session(me.session()).with(csrf())).andExpect(status().isNoContent());
        mvc.perform(delete("/api/conversations/" + chat + "/transcript/" + closed).session(me.session()).with(csrf())).andExpect(status().isNotFound()); // already gone
        mvc.perform(delete("/api/conversations/" + chat + "/transcript/" + (kept + 1000)).session(me.session()).with(csrf())).andExpect(status().isNotFound());

        mvc.perform(get("/api/conversations/" + chat + "/transcript").session(me.session())).andExpect(status().isOk())
                .andExpect(jsonPath("$.entries[?(@.id==" + closed + ")]").isEmpty())
                .andExpect(jsonPath("$.entries[?(@.id==" + kept + ")]").isNotEmpty());
    }

    @Test
    void onlyAKnownViewOfYourOwnChatCanBeSaved() throws Exception {
        var me = signedIn();
        var other = signedIn();
        String chat = chatFor(me);
        long entry = transcript.recordCommand(UUID.fromString(chat), "df -h", "Filesystem Size\n", 0, "/", 5);

        for (String bad : new String[] {"", "<script>", "TABLE", "table;drop", "x".repeat(200)}) putView(me, chat, entry, bad, 400);
        putView(me, chat, entry + 1000, "table", 404);                    // not an entry of this chat
        putView(other, chat, entry, "table", 404);                         // not their chat
        mvc.perform(put("/api/conversations/" + chat + "/transcript/" + entry + "/view").session(me.session())
                .contentType(MediaType.APPLICATION_JSON).content("{\"view\":\"table\"}")).andExpect(status().isForbidden()); // no CSRF token
        mvc.perform(get("/api/conversations/" + chat + "/transcript").session(me.session()))
                .andExpect(jsonPath("$.entries[?(@.id==" + entry + ")].view").isEmpty());
    }
}
