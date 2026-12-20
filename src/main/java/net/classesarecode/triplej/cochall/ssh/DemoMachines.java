package net.classesarecode.triplej.cochall.ssh;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * The shared demo machines this server offers, in the order they are shown. Configured as {@code SHELLOGUE_DEMO_MACHINES}:
 * machines separated by {@code ;}, each {@code key|Label|host|port|ssh-ed25519 host key}, for example
 * {@code debian13|Debian 13|10.0.0.5|2200|ssh-ed25519 AAAA…;ubuntu24|Ubuntu 24.04|10.0.0.6|2200|ssh-ed25519 AAAA…}.
 * When that is empty the single machine of {@code SHELLOGUE_DEMO_HOST}, {@code SHELLOGUE_DEMO_CONTROL_PORT} and
 * {@code SHELLOGUE_DEMO_CONTROL_HOST_KEY} is offered as Debian 13.
 */
@Component
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
public class DemoMachines {

    private static final Pattern KEY = Pattern.compile("^[a-z0-9]{1,20}$");

    private final List<DemoMachine> machines;

    DemoMachines(@Value("${shellogue.demo.machines:}") String configured,
                 @Value("${shellogue.demo.sandbox-host}") String host,
                 @Value("${shellogue.demo.control-port}") int port,
                 @Value("${shellogue.demo.control-host-key:}") String hostKey) {
        this.machines = parse(configured, host, port, hostKey);
    }

    static List<DemoMachine> parse(String configured, String host, int port, String hostKey) {
        List<DemoMachine> found = new ArrayList<>();
        if (configured == null || configured.isBlank()) {
            found.add(new DemoMachine("debian13", "Debian 13", host, port, hostKey == null ? "" : hostKey.strip()));
            return List.copyOf(found);
        }
        for (String entry : configured.split(";")) {
            if (entry.isBlank()) continue;
            String[] f = entry.split("\\|", -1);
            if (f.length != 5) throw new IllegalStateException("bad demo machine (want key|Label|host|port|host key): " + entry);
            String key = f[0].strip();
            if (!KEY.matcher(key).matches()) throw new IllegalStateException("bad demo machine key: " + key);
            if (found.stream().anyMatch(m -> m.key().equals(key))) throw new IllegalStateException("demo machine key used twice: " + key);
            int p;
            try {
                p = Integer.parseInt(f[3].strip());
            } catch (NumberFormatException e) {
                throw new IllegalStateException("bad port for demo machine " + key + ": " + f[3]);
            }
            found.add(new DemoMachine(key, f[1].strip(), f[2].strip(), p, f[4].strip()));
        }
        if (found.isEmpty()) throw new IllegalStateException("SHELLOGUE_DEMO_MACHINES has no machines");
        return List.copyOf(found);
    }

    public List<DemoMachine> all() { return machines; }

    public Optional<DemoMachine> find(String key) { return machines.stream().filter(m -> m.key().equals(key)).findFirst(); }
}
