package net.classesarecode.triplej.cochall.auth;

import java.util.UUID;

import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/** Loads an {@link AppUser} for form login, by username or by email address, and for a passkey sign-in, by username. */
@Service
public class CochallUserDetailsService implements UserDetailsService {

    private final AppUserRepository users;
    private final PasskeyService passkeys;
    private final PasswordEncoder encoder;
    private volatile String refused;

    public CochallUserDetailsService(AppUserRepository users, PasskeyService passkeys, PasswordEncoder encoder) {
        this.users = users;
        this.passkeys = passkeys;
        this.encoder = encoder;
    }

    /**
     * What stands in for the password of an account that uses passkeys: a real hash of a value nobody knows, so a password
     * sign-in fails exactly as it does for a wrong password (same answer, same time). A passkey sign-in never looks at it.
     */
    private String refusedHash() {
        String h = refused;
        if (h == null) refused = h = encoder.encode(UUID.randomUUID().toString());
        return h;
    }

    @Override
    public UserDetails loadUserByUsername(String login) throws UsernameNotFoundException {
        String l = login.strip();
        AppUser u = users.findByUsernameIgnoreCase(l)
                .or(() -> users.findOnlyByEmailIgnoreCase(l))
                .orElseThrow(() -> new UsernameNotFoundException("no such account"));
        return User.withUsername(u.username())
                .password(passkeys.passwordRefused(u) ? refusedHash() : u.passwordHash())
                .roles(u.admin() ? new String[] {"USER", "ADMIN"} : new String[] {"USER"})
                .disabled(!u.enabled())
                .build();
    }
}
