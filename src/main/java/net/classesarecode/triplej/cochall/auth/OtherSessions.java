package net.classesarecode.triplej.cochall.auth;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;

import org.springframework.stereotype.Component;

/**
 * Signs an account out everywhere else, for when whoever holds an older session should lose it: a new password, a recovery, a removed
 * passkey. Its open shells and terminals go too, since a connection that is already open is never asked to sign in again.
 */
@Component
class OtherSessions {

    /** On the one session that stays: the moment, in milliseconds, at which the others were ended. */
    static final String KEPT = "cochall.sessionKept";

    private final AppUserRepository users;
    private final UserHostAccess hostAccess;

    OtherSessions(AppUserRepository users, UserHostAccess hostAccess) {
        this.users = users;
        this.hostAccess = hostAccess;
    }

    /** Ends the account's sessions, keeping the one {@code keep} came on; with null, ends them all. */
    void end(String username, HttpServletRequest keep) {
        users.findByUsernameIgnoreCase(username).ifPresent(u -> {
            Instant at = Instant.now().truncatedTo(ChronoUnit.MILLIS); // the database must give back exactly what is marked
            HttpSession s = keep == null ? null : keep.getSession(false);
            if (s != null) s.setAttribute(KEPT, at.toEpochMilli());
            u.endSessions(at);
            users.save(u);
            hostAccess.endShells(u.id());
        });
    }
}
