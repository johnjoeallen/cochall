package net.classesarecode.triplej.cochall.ssh;

import java.security.Principal;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/** The "Demo machines" section: one button per distribution, for a person who has an account on the shared demo machines. */
@RestController
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class DemoController {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DemoController.class);

    private final SharedMachineService machines;
    private final AppUserRepository users;

    DemoController(SharedMachineService machines, AppUserRepository users) {
        this.machines = machines;
        this.users = users;
    }

    private AppUser account(Principal p) {
        return users.findByUsernameIgnoreCase(p.getName()).filter(AppUser::enabled)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "Demo machines are not available for this account."));
    }

    /** The machines this person may open: one per distribution. Empty for anyone without a shared account. */
    @GetMapping("/api/demo")
    Map<String, Object> list(Principal p) {
        AppUser u = account(p);
        List<Map<String, Object>> images = machines.choices(u.id()).stream()
                .filter(c -> machines.hasAccount(u.id()))
                .map(c -> Map.<String, Object>of("key", c.key(), "label", c.label(), "host", c.host()))
                .toList();
        return Map.of("images", images);
    }

    /** Opens the person's account on that machine, making it first if it is not there. */
    @PostMapping("/api/demo/{machine}/start")
    ResponseEntity<Map<String, Object>> start(Principal p, @PathVariable String machine) {
        AppUser u = account(p);
        try {
            SharedMachineService.Opened o = machines.open(u, machine);
            return ResponseEntity.ok(Map.of("host", o.host().name(), "account", o.account()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("message", String.valueOf(e.getMessage())));
        } catch (SharedMachineService.Unavailable e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("message", String.valueOf(e.getMessage())));
        } catch (SshFailure e) {
            // Can't reach or log in to the machine: an operator problem, not something to explain to a visitor. /admin/demo shows why.
            log.warn("demo machine unavailable for {}: {}", u.username(), e.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("message", "Demo machines are not available right now. Please try again later."));
        }
    }
}
