package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.regex.Pattern;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

@SpringBootTest
@AutoConfigureMockMvc
class SetupScriptDownloadTests {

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
    }

    @Autowired MockMvc mvc;
    @Autowired AppUserRepository users;
    @Autowired HostService hosts;

    @Test
    void theHostPageGivesACurlCommandWhoseLinkWorksWithoutSigningIn() throws Exception {
        var admin = new AppUser("setup-admin", "setup-admin@example.test", "x", true);
        admin.setChosenPassword("x", null);
        admin = users.save(admin);
        Host h = hosts.add("setup-host", "setup-host.example", 22, "fleet-ops", "ssh-ed25519 AAAA", "SHA256:x");
        hosts.addAccount(h.id(), "tester");
        hosts.grant(h.id(), admin.id(), "tester");

        String page = mvc.perform(get("/admin/hosts/" + h.id()).with(user("setup-admin").roles("USER", "ADMIN")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var m = Pattern.compile("curl -fsSL -o cochall-enable-management-setup-host\\.sh &#39;http://localhost(/setup/[A-Za-z0-9_-]+)&#39;").matcher(page);
        assertThat(m.find()).as("the page shows the curl command").isTrue();

        assertThat(page).contains("data-link=\"less cochall-enable-management-setup-host.sh\"")
                .contains("data-link=\"sudo sh cochall-enable-management-setup-host.sh\"").contains("/js/copy-link.js");
        assertThat(page).as("the line to allow each grant's key").containsPattern("sudo cochall-allow add tester &#39;ssh-ed25519 [A-Za-z0-9+/=]+ cochall:setup-admin&#39;");

        String script = mvc.perform(get(m.group(1))).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(script).contains("cochall-admin:setup-admin").contains("ACCOUNT='fleet-ops'");
        mvc.perform(get("/setup/not-a-token")).andExpect(status().isNotFound());

        hosts.setManagementAccount(h.id(), "");
        mvc.perform(get(m.group(1))).andExpect(status().isNotFound());
    }
}
