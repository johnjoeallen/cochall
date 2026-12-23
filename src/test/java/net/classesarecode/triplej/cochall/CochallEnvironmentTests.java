package net.classesarecode.triplej.cochall;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.ResourcePropertySource;

/** A setting can be given as COCHALL_X or the old SHELLOGUE_X, and COCHALL_ wins when both are there. */
class CochallEnvironmentTests {

    /** An environment as the application sees it: the real application.properties, and these variables as the process environment. */
    private static StandardEnvironment with(Map<String, Object> variables, Map<String, Object> others) throws Exception {
        var env = new StandardEnvironment();
        var sources = env.getPropertySources();
        sources.remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        sources.remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        sources.addLast(new MapPropertySource("others", others));
        sources.addLast(new SystemEnvironmentPropertySource(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, variables));
        sources.addLast(new ResourcePropertySource(new ClassPathResource("application.properties")));
        // Standing in for the real environment's variables: the post-processor reads them from here.
        var post = new CochallEnvironment();
        post.postProcessEnvironment(new StandardEnvironment() {
            @Override public Map<String, Object> getSystemEnvironment() { return variables; }
            @Override public org.springframework.core.env.MutablePropertySources getPropertySources() { return sources; }
        }, null);
        return env;
    }

    private static String secret(StandardEnvironment env) { return Binder.get(env).bind("cochall.secret", String.class).orElse("(unset)"); }

    private static String aiKey(StandardEnvironment env) { return Binder.get(env).bind("cochall.ai.api-key", String.class).orElse("(unset)"); }

    @Test
    void theNewNameIsAccepted() throws Exception {
        var env = with(Map.of("COCHALL_SECRET", "new", "COCHALL_AI_API_KEY", "key"), Map.of());
        assertThat(secret(env)).isEqualTo("new");
        assertThat(aiKey(env)).isEqualTo("key");
    }

    @Test
    void theOldNameStillWorks() throws Exception {
        var env = with(Map.of("SHELLOGUE_SECRET", "old", "SHELLOGUE_AI_API_KEY", "key"), Map.of());
        assertThat(secret(env)).isEqualTo("old");
        assertThat(aiKey(env)).isEqualTo("key");
    }

    @Test
    void whenBothAreSetTheNewNameWins() throws Exception {
        var env = with(Map.of("SHELLOGUE_SECRET", "old", "COCHALL_SECRET", "new"), Map.of());
        assertThat(secret(env)).isEqualTo("new");
    }

    @Test
    void oneCanBeMovedWhileTheOthersStayOnTheOldName() throws Exception {
        var env = with(Map.of("COCHALL_SECRET", "new", "SHELLOGUE_AI_API_KEY", "oldkey"), Map.of());
        assertThat(secret(env)).isEqualTo("new");
        assertThat(aiKey(env)).isEqualTo("oldkey");
    }

    @Test
    void oldNamesAreReportedWithoutTheirValues() {
        assertThat(CochallEnvironment.oldNames(Map.of("SHELLOGUE_SECRET", "s3cret", "COCHALL_AI_MODEL", "m")))
                .containsExactly("SHELLOGUE_SECRET (now COCHALL_SECRET)");
    }

    @Test
    void neitherSetLeavesTheDefault() throws Exception {
        assertThat(secret(with(Map.of(), Map.of()))).isEmpty();
    }

    @Test
    void aNameThatIsOnlyThePrefixIsIgnored() {
        assertThat(CochallEnvironment.alias(Map.of("SHELLOGUE_", "x", "SHELLOGUEX", "y", "OTHER_SHELLOGUE_Z", "z"))).isEmpty();
    }
}
