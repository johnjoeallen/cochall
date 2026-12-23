package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;

/** The origins the deployment allows (.env): any of them can open a shell as a signed-in user, so they are Cochall's own only. */
class DeployedOriginsTests {

    private static List<String> deployed() throws IOException {
        String key = "SHELLOGUE_ALLOWED_ORIGINS=";
        String line = Files.readAllLines(Path.of(".env")).stream().filter(l -> l.startsWith(key)).findFirst().orElseThrow();
        return Arrays.stream(line.substring(key.length()).split(",")).map(String::strip).toList();
    }

    @Test
    void noOriginIsAWildcard() throws IOException {
        assertThat(deployed()).isNotEmpty().allSatisfy(o -> assertThat(o).startsWith("https://cochall.").doesNotContain("*"));
    }

    @Test
    void anotherAppOnTheSameDomainIsRefused() throws IOException {
        var policy = new CorsConfiguration();
        policy.setAllowedOriginPatterns(deployed());
        assertThat(policy.checkOrigin("https://cochall.apps.triplej.ignition.classesarecode.net")).isNotNull();
        assertThat(policy.checkOrigin("https://other.apps.triplej.ignition.classesarecode.net")).isNull();
        assertThat(policy.checkOrigin("https://other.dev.triplej.ignition.classesarecode.net")).isNull();
    }
}
