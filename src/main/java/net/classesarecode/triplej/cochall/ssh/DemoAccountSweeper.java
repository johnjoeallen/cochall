package net.classesarecode.triplej.cochall.ssh;

import java.time.Instant;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.AuditService;

/**
 * Ends demo accounts when their time is up: their shells are closed, their accounts and homes on the shared machines are removed and
 * the Cochall account is deleted. An account is also unusable the moment it expires, so a late sweep never extends a demo.
 */
@Component
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class DemoAccountSweeper {

    private final AppUserRepository users;
    private final SharedMachineService machines;
    private final AuditService audit;

    DemoAccountSweeper(AppUserRepository users, SharedMachineService machines, AuditService audit) {
        this.users = users;
        this.machines = machines;
        this.audit = audit;
    }

    @Scheduled(fixedDelayString = "${shellogue.demo.sweep-interval:60s}")
    void sweep() {
        for (AppUser u : users.findAllByDemoTrueAndExpiresAtBefore(Instant.now())) {
            try {
                machines.release(u);
            } catch (RuntimeException e) {
                // The machine could not be cleaned up (the VM is down). Keep the account and try again next time: deleting it now
                // would forget a Linux account and its files that nothing could then remove, and its name would be stuck.
                org.slf4j.LoggerFactory.getLogger(DemoAccountSweeper.class).warn("demo account {} is not removed yet: {}", u.username(), e.getMessage());
                continue;
            }
            users.delete(u);
            audit.recordQuietly("system", "demo.expire", u.username(), "demo account ended", null);
        }
    }
}
