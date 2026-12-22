package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The users page: demo users are listed apart from ordinary ones, with who each is for, and cannot be made from the create form. */
@SpringBootTest
@AutoConfigureMockMvc
class AdminUsersPageTests {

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

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("shellogue.bootstrap.default-admin", () -> "false");
        r.add("shellogue.demo.enabled", () -> "true");
        r.add("shellogue.demo.sweep-interval", () -> "1h");
    }

    @Autowired MockMvc mvc;
    @Autowired AccountService accounts;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    private String page() throws Exception {
        return mvc.perform(get("/admin/users").with(user("boss").roles("ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    /** A demo account, as a demo link makes one, with the note typed when the link was made ("": none, as the link form stores it). */
    private AppUser demoFor(String note) {
        String n = UUID.randomUUID().toString().substring(0, 8);
        AppUser u = accounts.createUser("demo-" + n, "demo-" + n + "@example.test", false, true).user();
        jdbc.update("insert into demo_request (id, email, token_hash, expires_at, invite, note, created_by, user_id) values (?, '', ?, now() + interval '7 day', true, ?, 'boss', ?)",
                UUID.randomUUID(), "hash-" + n, note, u.id());
        return u;
    }

    @Test
    void demoUsersAreListedApartFromOrdinaryOnesAndShowWhoTheyAreFor() throws Exception {
        var ordinary = accounts.createUser("ordinary-one", "ordinary-one@example.test", false).user();
        var named = demoFor("Sam from Acme");
        var unnamed = demoFor("");
        String ordinaryPage = page();
        String demoPage = mvc.perform(get("/admin/demo/users").with(user("boss").roles("ADMIN"))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(ordinaryPage).contains(ordinary.username()).doesNotContain(named.username()).doesNotContain(unnamed.username()).doesNotContain("<h2>Demo");
        assertThat(demoPage).doesNotContain(ordinary.username()).contains("<h2>Demo users</h2>")
                .contains(named.username()).contains("Sam from Acme").contains(unnamed.username()).contains("(no note)")
                .as("the demo table is the one with the For column").contains("<th>For</th><th>Account</th>");
    }

    @Test
    void aDemoAccountCannotBeMadeFromTheCreateForm() throws Exception {
        assertThat(page()).as("no Demo user checkbox").doesNotContain("name=\"demo\"");
        mvc.perform(post("/admin/users").with(user("boss").roles("ADMIN")).with(csrf())
                .param("username", "sneaky-demo").param("email", "sneaky@example.test").param("demo", "true")).andExpect(status().isOk());
        assertThat(users.findByUsernameIgnoreCase("sneaky-demo").orElseThrow().demo()).as("an ordinary account, whatever the request says").isFalse();
    }
}
