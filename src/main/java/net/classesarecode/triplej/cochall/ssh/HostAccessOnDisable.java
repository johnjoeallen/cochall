package net.classesarecode.triplej.cochall.ssh;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.UserHostAccess;

/** Grants are kept, so enabling the account again puts its access back; keys are installed only for enabled accounts. */
@Component
class HostAccessOnDisable implements UserHostAccess {

    private final HostService hosts;
    private final AccessProvisioner provisioner;
    private final ShellSessions sessions;
    private final AppUserRepository users;

    private final OpenSockets sockets;

    HostAccessOnDisable(HostService hosts, AccessProvisioner provisioner, ShellSessions sessions, AppUserRepository users, OpenSockets sockets) {
        this.sockets = sockets;
        this.hosts = hosts;
        this.provisioner = provisioner;
        this.sessions = sessions;
        this.users = users;
    }

    @Override
    public void endShells(UUID userId) {
        sockets.closeUser(userId);
        sessions.closeUser(userId);
    }

    @Override
    public List<String> apply(UUID userId, UUID adminId) {
        boolean enabled = users.findById(userId).map(AppUser::enabled).orElse(false);
        if (!enabled) endShells(userId);
        List<String> problems = new ArrayList<>();
        String by = enabled ? "install" : "remove";
        for (Host h : hosts.all()) {
            var accounts = hosts.grants(h.id()).stream().filter(g -> g.userId().equals(userId)).map(HostAccess.Key::account).toList();
            if (accounts.isEmpty()) continue;
            if (h.managementAccount() == null) {
                problems.add(h.name() + ": it has no management account, so " + by + " the key by hand (" + String.join(", ", accounts) + ").");
                continue;
            }
            try {
                provisioner.apply(h, adminId).stream().filter(r -> !r.ok() && accounts.contains(r.account()))
                        .forEach(r -> problems.add(h.name() + ", " + r.account() + ": " + r.message()));
            } catch (IllegalArgumentException e) {
                problems.add(h.name() + ": " + e.getMessage());
            }
        }
        return problems;
    }
}
