package net.classesarecode.triplej.cochall.ssh;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

class OpenSocketsTests {

    private final AppUserRepository users = mock(AppUserRepository.class);

    private WebSocketSession socket(String id, String username, UUID userId) {
        AppUser u = mock(AppUser.class);
        when(u.id()).thenReturn(userId);
        when(users.findByUsernameIgnoreCase(username)).thenReturn(Optional.of(u));
        WebSocketSession s = mock(WebSocketSession.class);
        when(s.getId()).thenReturn(id);
        when(s.getPrincipal()).thenReturn(() -> username);
        return s;
    }

    @Test
    void closesOnlyThatAccountsConnections() throws Exception {
        var sockets = new OpenSockets(users);
        UUID ann = UUID.randomUUID();
        var hers = socket("1", "ann", ann);
        var his = socket("2", "bob", UUID.randomUUID());
        sockets.add(hers);
        sockets.add(his);

        sockets.closeUser(ann);

        verify(hers).close(CloseStatus.SERVICE_RESTARTED);
        verify(his, never()).close(any(CloseStatus.class));
    }
}
