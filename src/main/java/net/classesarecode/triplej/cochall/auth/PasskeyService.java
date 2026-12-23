package net.classesarecode.triplej.cochall.auth;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Which accounts use passkeys, and the rule that follows from it: an account with a passkey cannot sign in with its password.
 * <ul>
 *   <li>One passkey is enough for an ordinary user; an administrator needs two, so losing one device does not leave an admin
 *       depending on email alone.</li>
 *   <li>An account with no email address keeps its password: the emailed link is how a lost passkey is recovered, so without
 *       an address there would be no way back in.</li>
 *   <li>Demo accounts are never held to the rule; they sign in by their demo link.</li>
 * </ul>
 * The rows live in the {@code user_entities} and {@code user_credentials} tables that Spring Security's WebAuthn support reads and writes.
 */
@Service
public class PasskeyService {

    /** A registered passkey as the account page shows it. The id is the credential id, base64url. */
    public record Passkey(String id, String label, Instant created, Instant lastUsed) { }

    static final int ADMIN_MINIMUM = 2;

    private final JdbcTemplate jdbc;

    public PasskeyService(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    /** Passkeys are looked up by username, so they are moved to the new one. */
    public void rename(String from, String to) {
        jdbc.update("update user_entities set name = ?, display_name = ? where lower(name) = lower(?)", to, to, from);
    }

    /** Removes an account's passkeys and the record they hang from, so that the name starts afresh if it is used again. */
    public void forget(String username) {
        removeAll(username);
        jdbc.update("delete from user_entities where lower(name) = lower(?)", username);
    }

    public List<Passkey> list(String username) {
        return jdbc.query("""
                select c.credential_id, c.label, c.created, c.last_used
                  from user_credentials c join user_entities e on e.id = c.user_entity_user_id
                 where lower(e.name) = lower(?) order by c.created nulls first, c.label""",
                (rs, i) -> new Passkey(rs.getString(1), rs.getString(2), instant(rs.getTimestamp(3)), instant(rs.getTimestamp(4))), username);
    }

    public int count(String username) {
        Integer n = jdbc.queryForObject("""
                select count(*) from user_credentials c join user_entities e on e.id = c.user_entity_user_id
                 where lower(e.name) = lower(?)""", Integer.class, username);
        return n == null ? 0 : n;
    }

    /** How many passkeys each account has, by lower-case username (accounts with none are absent). */
    public java.util.Map<String, Integer> counts() {
        var out = new java.util.HashMap<String, Integer>();
        jdbc.query("select lower(e.name), count(*) from user_credentials c join user_entities e on e.id = c.user_entity_user_id group by lower(e.name)",
                rs -> { out.put(rs.getString(1), rs.getInt(2)); });
        return out;
    }

    /** Removes one of the account's own passkeys. False if the account has no such passkey. */
    public boolean remove(String username, String credentialId) {
        return jdbc.update("""
                delete from user_credentials where credential_id = ?
                   and user_entity_user_id in (select id from user_entities where lower(name) = lower(?))""", credentialId, username) > 0;
    }

    /** Removes every passkey of the account, so it signs in with its password again. */
    public int removeAll(String username) {
        int n = jdbc.update("delete from user_credentials where user_entity_user_id in (select id from user_entities where lower(name) = lower(?))", username);
        jdbc.update("delete from user_entities where lower(name) = lower(?)", username);
        return n;
    }

    /** True when this account may not sign in with its password. */
    public boolean passwordRefused(AppUser u) {
        return passwordRefused(u, u.email() == null || u.demo() ? 0 : count(u.username()));
    }

    static boolean passwordRefused(AppUser u, int passkeys) {
        if (u.demo() || u.email() == null || u.email().isBlank()) return false;
        return passkeys >= (u.admin() ? ADMIN_MINIMUM : 1);
    }

    private static Instant instant(Timestamp t) { return t == null ? null : t.toInstant(); }
}
