package net.classesarecode.triplej.cochall.auth;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Demo links an administrator makes. Each is for one named person, who gets an account on the shared demo machine that lasts as
 * long as the link is good. Built to be abused safely:
 * <ul>
 *   <li>Opening a link only checks it; a button press uses it, so mail scanners and link previews that fetch links do not start a demo.</li>
 *   <li>The first press creates the account (exactly one caller can); later presses sign in to that same account, without extending it.</li>
 *   <li>The name is checked when the link is made, so the link cannot fail later because the name was no good.</li>
 * </ul>
 */
@Service
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
public class DemoSignupService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final AppUserRepository users;
    private final AccountService accounts;
    private final AuditService audit;
    private final org.springframework.beans.factory.ObjectProvider<SharedAccountAssigner> shared;
    private final int maxAccounts;

    DemoSignupService(JdbcTemplate jdbc, AppUserRepository users, AccountService accounts, AuditService audit,
                      @Value("${shellogue.demo.max-accounts:0}") int maxAccounts,
                      org.springframework.beans.factory.ObjectProvider<SharedAccountAssigner> shared) {
        this.shared = shared;
        this.jdbc = jdbc;
        this.users = users;
        this.accounts = accounts;
        this.audit = audit;
        this.maxAccounts = maxAccounts;
    }

    /**
     * True when a configured cap on live demo accounts has been reached. By default there is no cap: accounts are cheap,
     * and the real limit is the number of machines (people wait for one). Safe to show: it says nothing about any person.
     */
    public boolean full() { return maxAccounts > 0 && users.countByDemoTrueAndExpiresAtAfter(Instant.now()) >= maxAccounts; }

    /** What a link is: one that starts a demo, one that goes back to a running demo, one that has run out, or one we do not know. */
    public enum State { NEW, RETURNING, EXPIRED, UNKNOWN }

    /** {@code linkEnds} is when the link stops working, if it is known. */
    public record Lookup(State state, Instant linkEnds) {
        public Lookup(State state) { this(state, null); }
        public boolean valid() { return state == State.NEW || state == State.RETURNING; }
    }

    /** Whether the link is good, and for what. Changes nothing. */
    public Lookup lookup(String token) {
        if (token == null || token.isBlank()) return new Lookup(State.UNKNOWN);
        record Row(UUID user, boolean live, Instant ends) { }
        List<Row> found = jdbc.query("select user_id, expires_at > now(), expires_at from demo_request where token_hash = ? and invite and shared_username is not null",
                (rs, i) -> new Row((UUID) rs.getObject(1), rs.getBoolean(2), rs.getTimestamp(3).toInstant()), hash(token));
        if (found.isEmpty()) return new Lookup(State.UNKNOWN); // never existed, or long since deleted
        Row r = found.get(0);
        if (!r.live()) return new Lookup(State.EXPIRED);
        if (r.user() == null) return new Lookup(State.NEW, r.ends());
        // A demo counts as running only until it ends, even if it has not been swept away yet. Once it has ended, the link is still good and starts a new one.
        boolean running = liveDemo(r.user()).filter(u -> u.expiresAt() == null || u.expiresAt().isAfter(Instant.now())).isPresent();
        return new Lookup(running ? State.RETURNING : State.NEW, r.ends());
    }

    private Optional<AppUser> liveDemo(UUID id) {
        return users.findById(id).filter(u -> u.demo() && u.enabled());
    }

    /**
     * Uses the link. The first press creates the account (exactly one caller can); later presses sign in to that same
     * account for as long as it lives, without extending it.
     */
    public Optional<AppUser> activate(String token, String ip) {
        if (token == null || token.isBlank()) return Optional.empty();
        String hash = hash(token);
        recycleIfDemoEnded(hash);
        record First(Instant ends, String sharedUsername) { }
        List<First> first = jdbc.query("update demo_request set used_at = now() where token_hash = ? and used_at is null and expires_at > now() and invite and shared_username is not null returning expires_at, shared_username",
                (rs, i) -> new First(rs.getTimestamp(1).toInstant(), rs.getString(2)), hash);
        if (first.isEmpty()) return again(hash, ip);
        String sharedName = first.get(0).sharedUsername();
        if (full()) {
            jdbc.update("update demo_request set used_at = null where token_hash = ?", hash); // not their fault: the link stays good
            audit.recordQuietly(sharedName, "demo.activate.refused", "", "demo accounts are at capacity", ip);
            return Optional.empty();
        }
        try {
            // The account keeps going for as long as the link is good, not for a day: it is the administrator who decides when it ends.
            AppUser u = accounts.createInviteDemo(first.get(0).ends());
            giveSharedAccount(u, sharedName, hash, ip);
            jdbc.update("update demo_request set user_id = ? where token_hash = ?", u.id(), hash);
            audit.recordQuietly(u.username(), "demo.activate", "", "expires " + u.expiresAt(), ip);
            return Optional.of(u);
        } catch (IllegalArgumentException e) {
            audit.recordQuietly(sharedName, "demo.activate.refused", "", e.getMessage(), ip);
            return Optional.empty();
        }
    }

    /**
     * Gives a new demo user their account on the shared machine. If the machine cannot be reached just now the record is kept and the account
     * is made when they first connect, so a machine that is down does not spoil the link; any other failure undoes the account.
     */
    private void giveSharedAccount(AppUser u, String name, String hash, String ip) {
        SharedAccountAssigner machine = shared.getIfAvailable();
        if (machine == null) throw new IllegalArgumentException("The shared demo machine is not switched on.");
        try {
            machine.assign(u, name);
        } catch (IllegalArgumentException e) {
            users.delete(u);
            jdbc.update("update demo_request set used_at = null where token_hash = ?", hash); // the link stays good
            throw e;
        } catch (RuntimeException e) {
            audit.recordQuietly(u.username(), "demo.shared.deferred", "", "the machine could not be reached: " + e.getMessage(), ip);
        }
    }

    /**
     * A link an administrator made whose demo has ended but which is still good becomes unused again, so the next press starts a
     * new demo. One statement, so two presses at once cannot both do it.
     */
    private void recycleIfDemoEnded(String hash) {
        jdbc.update("""
                update demo_request r set used_at = null, user_id = null
                where r.token_hash = ? and r.invite and r.revoked_at is null and r.expires_at > now() and r.user_id is not null
                  and not exists (select 1 from app_user u where u.id = r.user_id and u.enabled and u.expires_at > now())""", hash);
    }

    /** A link that has started a demo that is still running. */
    private Optional<AppUser> again(String hash, String ip) {
        List<UUID> owner = jdbc.query("select user_id from demo_request where token_hash = ? and user_id is not null and expires_at > now()",
                (rs, i) -> (UUID) rs.getObject(1), hash);
        if (owner.isEmpty()) return Optional.empty();
        Optional<AppUser> u = liveDemo(owner.get(0));
        u.ifPresent(x -> audit.recordQuietly(x.username(), "demo.link.reused", "", "signed in again with the demo link", ip));
        return u;
    }

    /** One link an administrator made, as the administrator sees it. {@code token} is there only while the link works, so it can be copied again. */
    public record Invite(UUID id, String note, String createdBy, Instant createdAt, String status, Instant until, String demoUser, boolean active, String token) { }

    /**
     * Makes a link for a named person on the shared demo machine, good for {@code days}: {@code sharedUsername} becomes both their
     * Cochall username and their Linux account there, and the account lasts as long as the link is good. The first press starts the
     * demo; later presses sign in to that same demo while it runs, and start a new one if it has ended. Everything is checked now,
     * so the link cannot fail later because the name was no good. The token is kept (it is what the Users page copies) until the
     * link is revoked or runs out.
     */
    public String createInvite(String admin, String note, int days, String baseUrl, String ip, String sharedUsername) {
        String named = sharedUsername == null ? "" : sharedUsername.strip();
        if (named.isEmpty()) throw new IllegalArgumentException("Give the username this person will have on the shared demo machine.");
        SharedAccountAssigner machine = shared.getIfAvailable();
        if (machine == null) throw new IllegalArgumentException("The shared demo machine is not switched on for this server.");
        // The name is only the Linux account's, so it only has to be free on the shared machine: a Cochall user of the same name is no obstacle.
        String problem = machine.problemWith(named);
        if (problem != null) throw new IllegalArgumentException(problem);
        Integer waiting = jdbc.queryForObject("select count(*) from demo_request where lower(shared_username) = ? and invite and revoked_at is null and expires_at > now() and used_at is null", Integer.class, named);
        if (waiting != null && waiting > 0) throw new IllegalArgumentException("A demo link for " + named + " is already waiting to be used: revoke it first.");
        int valid = Math.min(Math.max(days, 1), 30);
        String clean = note == null ? "" : note.strip().replaceAll("\\s+", " ");
        if (clean.length() > 80) clean = clean.substring(0, 80);
        String token = newToken();
        UUID id = UUID.randomUUID();
        jdbc.update("insert into demo_request (id, email, token_hash, expires_at, invite, note, created_by, link_token, shared_username) values (?, '', ?, now() + (? * interval '1 day'), true, ?, ?, ?, ?)",
                id, hash(token), valid, clean, admin, token, named);
        audit.recordQuietly(admin, "demo.invite.create", id.toString(), "good for " + valid + " days, shared machine account " + named, ip);
        return baseUrl + "/demo/activate?token=" + token;
    }

    /** Who each demo account is for: the note typed when its link was made, by account id. A demo with no link (or no note) is absent. */
    public java.util.Map<UUID, String> notesByAccount() {
        var out = new java.util.HashMap<UUID, String>();
        jdbc.query("select user_id, note from demo_request where invite and user_id is not null and note is not null and note <> ''",
                rs -> { out.put((UUID) rs.getObject(1), rs.getString(2)); });
        return out;
    }

    /** The links administrators made, newest first. */
    public List<Invite> invites() {
        return jdbc.query("""
                select r.id, r.note, r.created_by, r.created_at, r.expires_at, r.revoked_at, r.user_id,
                       coalesce(r.shared_username, u.username), u.expires_at, u.enabled, r.expires_at > now(), r.link_token
                from demo_request r left join app_user u on u.id = r.user_id
                where r.invite order by r.created_at desc limit 100""", (rs, i) -> {
            Instant ends = rs.getTimestamp(9) == null ? null : rs.getTimestamp(9).toInstant();
            boolean demoLive = rs.getObject(7) != null && rs.getBoolean(10) && ends != null && ends.isAfter(Instant.now());
            boolean linkLive = rs.getBoolean(11);
            String status;
            boolean active = false;
            if (rs.getTimestamp(6) != null) status = "Revoked";
            else if (!linkLive) status = rs.getObject(7) == null ? "Expired unused" : "Link expired";
            else if (rs.getObject(7) == null) { status = "Waiting to be used"; active = true; }
            else if (demoLive) { status = "Demo running"; active = true; }
            else { status = "Demo ended; the link starts a new one"; active = true; }
            Instant until = rs.getTimestamp(6) != null ? null : rs.getTimestamp(5).toInstant(); // the link's own end date
            return new Invite((UUID) rs.getObject(1), rs.getString(2), rs.getString(3), rs.getTimestamp(4).toInstant(), status, until, rs.getString(8), active, active ? rs.getString(12) : null);
        });
    }

    /** Stops the link working. A demo it already started runs to its end, but the link cannot start another. */
    public boolean revokeInvite(UUID id, String admin, String ip) {
        int n = jdbc.update("update demo_request set expires_at = now(), revoked_at = now(), link_token = null where id = ? and invite and revoked_at is null", id);
        if (n > 0) {
            audit.recordQuietly(admin, "demo.invite.revoke", id.toString(), "", ip);
            // A link for a named account on the shared machine takes the account with it: the person has no other way in, and it would keep their name
            // (and their files) for good. The sweeper removes the account within a minute. A container demo is left to run out, as before.
            for (UUID owner : jdbc.query("select user_id from demo_request where id = ? and shared_username is not null and user_id is not null",
                    (rs, i) -> (UUID) rs.getObject(1), id)) {
                if (accounts.endDemo(owner)) audit.recordQuietly(admin, "demo.account.end", owner.toString(), "link revoked", ip);
            }
        }
        return n > 0;
    }

    @Scheduled(fixedDelayString = "PT1H")
    void purgeOldRequests() {
        jdbc.update("delete from demo_request where expires_at < now() - interval '1 day'");
        jdbc.update("update demo_request set link_token = null where link_token is not null and expires_at < now()"); // a link that has run out is no longer kept
    }

    private static String newToken() {
        byte[] b = new byte[32];
        RANDOM.nextBytes(b);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(b);
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
