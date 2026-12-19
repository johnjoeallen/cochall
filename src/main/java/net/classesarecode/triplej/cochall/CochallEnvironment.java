package net.classesarecode.triplej.cochall;

import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * The project is now called Cochall, but every setting is still read from a {@code SHELLOGUE_} environment variable. So that a
 * deployment can move over one variable at a time, each {@code COCHALL_X} is also accepted as {@code SHELLOGUE_X}. When both are set,
 * {@code COCHALL_} wins. Settings given any other way (a command-line argument, a system property) are untouched and still win over both.
 */
public class CochallEnvironment implements EnvironmentPostProcessor {

    static final String NEW = "COCHALL_";
    static final String OLD = "SHELLOGUE_";
    static final String SOURCE = "cochallEnvironment";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> aliased = alias(environment.getSystemEnvironment());
        if (aliased.isEmpty()) return;
        var source = new SystemEnvironmentPropertySource(SOURCE, aliased);
        var sources = environment.getPropertySources();
        if (sources.contains(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME)) {
            sources.addBefore(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, source);
        } else {
            sources.addLast(source);
        }
    }

    /** Each COCHALL_X in the environment, under the name SHELLOGUE_X that the settings are read by. */
    static Map<String, Object> alias(Map<String, Object> env) {
        Map<String, Object> out = new HashMap<>();
        env.forEach((name, value) -> {
            if (name.startsWith(NEW) && name.length() > NEW.length() && value != null) out.put(OLD + name.substring(NEW.length()), value);
        });
        return out;
    }
}
