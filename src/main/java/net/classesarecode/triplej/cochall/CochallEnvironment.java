package net.classesarecode.triplej.cochall;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

/**
 * Settings are read from {@code COCHALL_} environment variables. The project was once called Shellogue, so each
 * {@code SHELLOGUE_X} is still accepted for {@code COCHALL_X}. When both are set, {@code COCHALL_} wins. Settings given any other
 * way (a command-line argument, a system property) are untouched and still win over both.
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

    /** Each SHELLOGUE_X that has no COCHALL_X, under the name COCHALL_X that the settings are read by. */
    static Map<String, Object> alias(Map<String, Object> env) {
        Map<String, Object> out = new HashMap<>();
        env.forEach((name, value) -> {
            if (value != null && name.startsWith(OLD) && name.length() > OLD.length() && env.get(NEW + name.substring(OLD.length())) == null)
                out.put(NEW + name.substring(OLD.length()), value);
        });
        return out;
    }

    /** The old names in use, each with the name to use instead. Names only: the values may be secrets. */
    static List<String> oldNames(Map<String, ?> env) {
        return env.keySet().stream().filter(n -> n.startsWith(OLD) && n.length() > OLD.length()).sorted()
                .map(n -> n + " (now " + NEW + n.substring(OLD.length()) + ")").toList();
    }
}
