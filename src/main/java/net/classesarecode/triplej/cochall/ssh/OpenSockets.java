package net.classesarecode.triplej.cochall.ssh;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/**
 * The shell and terminal connections open now, and whose they are. A connection is authenticated when it is opened and not again, so
 * signing an account out has to close them. A page that is still signed in connects again.
 */
@Component
class OpenSockets {

    private record Open(UUID user, WebSocketSession socket) { }

    private final Map<String, Open> open = new ConcurrentHashMap<>();
    private final AppUserRepository users;

    OpenSockets(AppUserRepository users) { this.users = users; }

    void add(WebSocketSession socket) {
        if (socket.getPrincipal() == null) return;
        users.findByUsernameIgnoreCase(socket.getPrincipal().getName()).map(AppUser::id)
                .ifPresent(id -> open.put(socket.getId(), new Open(id, socket)));
    }

    void remove(WebSocketSession socket) { open.remove(socket.getId()); }

    void closeUser(UUID user) {
        for (Open o : java.util.List.copyOf(open.values())) {
            if (!o.user().equals(user)) continue;
            open.remove(o.socket().getId());
            try {
                o.socket().close(CloseStatus.SERVICE_RESTARTED);
            } catch (IOException | RuntimeException ignored) {
                // already gone
            }
        }
    }
}
