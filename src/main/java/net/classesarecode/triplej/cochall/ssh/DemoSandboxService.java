package net.classesarecode.triplej.cochall.ssh;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;
import net.classesarecode.triplej.cochall.auth.AuditService;

/**
 * Gives demo users a throwaway machine (ADR 0007). It never touches a container runtime: it asks the sandbox VM's
 * forced-command wrapper, which decides every container option itself. The sandbox is an ordinary SSH host, and
 * this service is the only thing that can create a DEMO host or grant access to one without an administrator.
 */
@Service
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
public class DemoSandboxService implements SandboxEnsurer {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(DemoSandboxService.class);
    public static final String ACCOUNT = "demo";
    private static final Pattern IMAGE_KEY = Pattern.compile("^[a-z0-9]{1,20}$");
    private static final Pattern PORT = Pattern.compile("^port=(\\d{1,5})$", Pattern.MULTILINE);
    private static final Pattern HOST_KEY = Pattern.compile("^hostkey=(ssh-ed25519 [A-Za-z0-9+/=]{1,200})$", Pattern.MULTILINE);

    public record Image(String key, String label) { }

    private final SandboxControl control;
    private final HostService hosts;
    private final DemoSandboxRepository sandboxes;
    private final AppUserRepository users;
    private final SshConnector connector;
    private final ShellSessions sessions;
    private final AuditService audit;
    private final String sandboxHost;
    private final Duration idleTtl;
    private final Map<String, String> images = new LinkedHashMap<>();
    private final Map<UUID, Object> locks = new ConcurrentHashMap<>();
    private final org.springframework.beans.factory.ObjectProvider<SharedMachineService> shared;

    DemoSandboxService(SandboxControl control, HostService hosts, DemoSandboxRepository sandboxes, AppUserRepository users,
                       SshConnector connector, ShellSessions sessions, AuditService audit,
                       @Value("${shellogue.demo.sandbox-host}") String sandboxHost,
                       @Value("${shellogue.demo.idle-ttl}") Duration idleTtl,
                       @Value("${shellogue.demo.images}") String imageList,
                       org.springframework.beans.factory.ObjectProvider<SharedMachineService> shared) {
        this.shared = shared;
        this.control = control;
        this.hosts = hosts;
        this.sandboxes = sandboxes;
        this.users = users;
        this.connector = connector;
        this.sessions = sessions;
        this.audit = audit;
        this.sandboxHost = sandboxHost;
        this.idleTtl = idleTtl;
        for (String pair : imageList.split(",")) {
            int i = pair.indexOf(':');
            if (i < 1) continue;
            String key = pair.substring(0, i).strip();
            if (!IMAGE_KEY.matcher(key).matches()) throw new IllegalStateException("bad demo image key: " + key);
            images.put(key, pair.substring(i + 1).strip());
        }
    }

    /** The key under which a person's own account on the shared machine is offered, in place of the containers. */
    public static final String SHARED_KEY = "shared";

    /** A person with their own account on the shared machine is offered that account, not containers. */
    public boolean hasSharedAccount(UUID userId) {
        SharedMachineService machine = shared.getIfAvailable();
        return machine != null && machine.accountOf(userId).isPresent();
    }

    /** The name of the person's host on the shared machine, once it exists (it does not until their account has been made there). */
    public java.util.Optional<Host> sharedHost(UUID userId) {
        SharedMachineService machine = shared.getIfAvailable();
        if (machine == null) return java.util.Optional.empty();
        return machine.accountOf(userId).flatMap(a -> hosts.findByName(SharedMachineService.hostName(a.username())));
    }

    /** Makes the person's account on the shared machine if it is not there (after a rebuild, or if the machine was down when they started), and returns the host and the account to open. */
    public Ready openShared(AppUser user) {
        SharedMachineService machine = shared.getIfAvailable();
        if (machine == null) throw new IllegalArgumentException("The shared machine is not set up.");
        String account = machine.accountOf(user.id()).orElseThrow(() -> new IllegalArgumentException("This person has no account on the shared machine.")).username();
        return new Ready(machine.provision(user), account);
    }

    public List<Image> images() {
        return images.entrySet().stream().map(e -> new Image(e.getKey(), e.getValue())).toList();
    }

    /** The sandbox host this user already has for this image, if any (the container may be gone). */
    public java.util.Optional<Host> existing(UUID userId, String imageKey) {
        return sandboxes.findById(new DemoSandbox.Key(userId, imageKey)).flatMap(s -> hosts.find(s.hostId()));
    }

    static String hostName(String imageKey, UUID userId) { return "demo-" + imageKey + "-" + userId.toString().substring(0, 8); }

    /** Makes sure this user's sandbox exists and is running, creating or recreating it, and returns its host. */
    public Host provision(AppUser user, String imageKey) {
        if (!user.enabled()) throw new IllegalArgumentException("This account cannot use demo sandboxes.");
        if (!images.containsKey(imageKey)) throw new IllegalArgumentException("Unknown image.");
        synchronized (locks.computeIfAbsent(user.id(), k -> new Object())) {
            Host host = hosts.demoHost(hostName(imageKey, user.id()), sandboxHost);
            String publicKey = connector.publicKeyFor(host, user.id());
            String encoded = Base64.getEncoder().encodeToString(publicKey.getBytes(StandardCharsets.UTF_8));
            SandboxControl.Result r = control.run("create " + user.id() + " " + imageKey + " " + encoded);
            if (r.exit() == 3) throw new CapacityReached(friendly(r)); // every machine is in use
            if (!r.ok()) throw new SandboxUnavailable(friendly(r));
            int port = Integer.parseInt(match(PORT, r.out(), "no port"));
            String key = match(HOST_KEY, r.out(), "no host key");
            hosts.relocateDemo(host.id(), sandboxHost, port, key, SshConnector.fingerprintOf(key));
            hosts.grantDemo(host.id(), user.id(), ACCOUNT);
            remember(user.id(), imageKey, host.id());
            audit.record(user.username(), "demo.provision", host.name(), r.out().contains("state=created") ? "created" : "reused");
            return hosts.find(host.id()).orElseThrow();
        }
    }

    /** Removes the container. The host record and grant stay, so the next connect reprovisions. */
    public void destroy(AppUser user, String imageKey) {
        if (!images.containsKey(imageKey)) throw new IllegalArgumentException("Unknown image.");
        synchronized (locks.computeIfAbsent(user.id(), k -> new Object())) {
            SandboxControl.Result r = control.run("destroy " + user.id() + " " + imageKey);
            if (!r.ok()) throw new SandboxUnavailable(friendly(r));
            existing(user.id(), imageKey).ifPresent(h -> sessions.closeAllFor(h.id()));
            audit.record(user.username(), "demo.destroy", hostName(imageKey, user.id()), "");
        }
    }

    /** Throws away everything a demo user had: their containers, their sandbox hosts and the records of both. */
    public void retire(AppUser user) {
        SharedMachineService machine = shared.getIfAvailable();
        RuntimeException sharedFailure = null;
        if (machine != null) {
            try {
                machine.release(user);
            } catch (RuntimeException e) {
                sharedFailure = e; // the record stays, and the caller is told, so the account is tried again and not forgotten with its files
            }
        }
        synchronized (locks.computeIfAbsent(user.id(), k -> new Object())) {
            for (DemoSandbox s : sandboxes.findAllById_UserId(user.id())) {
                try {
                    SandboxControl.Result r = control.run("destroy " + user.id() + " " + s.id().imageKey());
                    if (!r.ok()) log.warn("could not remove the sandbox of {}: {}", user.username(), friendly(r));
                } catch (RuntimeException e) {
                    log.warn("could not remove the sandbox of {}: {}", user.username(), e.toString()); // the VM's own lifetime limit catches it
                }
                hosts.deleteDemo(s.hostId());
            }
            locks.remove(user.id());
        }
        if (sharedFailure != null) throw new SandboxUnavailable("The shared-machine account of " + user.username() + " could not be removed yet: " + sharedFailure.getMessage());
    }

    /** What a request for a sandbox came to: a machine now, or a place in the queue. */
    public sealed interface Start permits Ready, Waiting { }
    public record Ready(Host host, String account) implements Start {
        public Ready(Host host) { this(host, ACCOUNT); }
    }
    public record Waiting(int position) implements Start { }

    private final DemoQueue queue = new DemoQueue();

    /**
     * A machine now if one is free, otherwise a place in the queue. Anyone waiting asks again every few seconds and is
     * connected as soon as they reach the front and a machine is free. A person whose sandbox is already running
     * is not made to wait behind others for it.
     */
    public Start start(AppUser user, String imageKey) {
        Instant now = Instant.now();
        boolean queued = queue.contains(user.id(), now);
        boolean turn = queued ? queue.position(user.id(), now) == 1
                : queue.isEmpty(now) || existing(user.id(), imageKey).isPresent();
        if (turn) {
            try {
                Host host = provision(user, imageKey);
                queue.leave(user.id());
                return new Ready(host);
            } catch (CapacityReached e) {
                // still full: take (or keep) a place
            }
        }
        return new Waiting(queue.touch(user.id(), now));
    }

    /** Gives up a place in the queue. */
    public void cancelWaiting(AppUser user) { queue.leave(user.id()); }

    public int waiting() { return queue.size(Instant.now()); }

    /** A fresh sandbox: the old container is thrown away, then the usual queue applies. */
    public Start restart(AppUser user, String imageKey) {
        destroy(user, imageKey);
        return start(user, imageKey);
    }

    public Host reset(AppUser user, String imageKey) {
        destroy(user, imageKey);
        return provision(user, imageKey);
    }

    @Override
    public void ensure(Host host, UUID userId) {
        if (!host.isDemo()) return;
        SharedMachineService machine = shared.getIfAvailable();
        if (machine != null && host.name().startsWith(SharedMachineService.HOST_PREFIX)) {
            machine.ensure(host, userId);
            return;
        }
        DemoSandbox s = sandboxes.findByHostId(host.id()).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "This sandbox is no longer available."));
        AppUser user = users.findById(userId).orElseThrow(() -> new SshFailure(SshFailure.Kind.NO_ACCESS, "Your account is not available."));
        try {
            provision(user, s.id().imageKey());
        } catch (CapacityReached e) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE,
                    "We are at capacity. Choose your demo machine in the sidebar to wait for a free one: you will be connected as soon as one is.", e);
        } catch (SandboxUnavailable e) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE, e.getMessage(), e);
        } catch (IllegalArgumentException e) {
            throw new SshFailure(SshFailure.Kind.NO_ACCESS, e.getMessage(), e);
        }
    }

    /** Sandboxes nobody has used for a while are removed; the VM also enforces an absolute lifetime by itself. */
    @Scheduled(fixedDelayString = "${shellogue.demo.reap-interval:60s}")
    void reapIdle() {
        SandboxControl.Result listing;
        try {
            listing = control.run("list");
        } catch (RuntimeException e) {
            return; // the VM is down: nothing to reap, and nothing to log every minute
        }
        if (!listing.ok()) return;
        Set<String> running = new HashSet<>();
        for (String line : listing.out().split("\n")) {
            String name = line.strip().split(" ")[0];
            if (!name.isEmpty()) running.add(name);
        }
        Instant cutoff = Instant.now().minus(idleTtl);
        for (DemoSandbox s : sandboxes.findAll()) {
            String name = "shellogue-demo-" + s.id().userId() + "-" + s.id().imageKey();
            if (!running.contains(name)) continue;
            Instant last = sessions.lastActivity(s.hostId()).filter(a -> a.isAfter(s.lastUsed())).orElse(s.lastUsed());
            if (last.isAfter(cutoff)) continue;
            SandboxControl.Result r = control.run("destroy " + s.id().userId() + " " + s.id().imageKey());
            if (r.ok()) {
                sessions.closeAllFor(s.hostId());
                audit.record("system", "demo.reap", hostName(s.id().imageKey(), s.id().userId()), "idle");
            }
        }
    }

    /** Null if the sandbox VM answers; otherwise why it does not (for the administrator, not for visitors). */
    public String connectionProblem() {
        try {
            SandboxControl.Result r = control.run("list");
            return r.ok() ? null : "The sandbox VM refused the command: " + friendly(r);
        } catch (SshFailure e) {
            return e.getMessage();
        } catch (RuntimeException e) {
            return e.toString();
        }
    }

    /** A summary for the administrator page. */
    public List<Map<String, String>> overview() {
        List<Map<String, String>> rows = new ArrayList<>();
        for (DemoSandbox s : sandboxes.findAll()) {
            String who = users.findById(s.id().userId()).map(AppUser::username).orElse("(deleted)");
            rows.add(Map.of("user", who, "image", s.id().imageKey(), "userId", s.id().userId().toString(),
                    "host", hosts.find(s.hostId()).map(Host::name).orElse(""), "lastUsed", s.lastUsed().toString()));
        }
        return rows;
    }

    @Transactional
    void remember(UUID userId, String imageKey, UUID hostId) {
        DemoSandbox s = sandboxes.findById(new DemoSandbox.Key(userId, imageKey)).orElseGet(() -> new DemoSandbox(userId, imageKey, hostId));
        s.moveTo(hostId);
        s.touch();
        sandboxes.save(s);
    }

    private static String match(Pattern p, String text, String missing) {
        var m = p.matcher(text);
        if (!m.find()) throw new SandboxUnavailable("The sandbox machine gave an unexpected answer (" + missing + ").");
        return m.group(1);
    }

    private static String friendly(SandboxControl.Result r) {
        String e = r.err() == null ? "" : r.err().strip();
        if (e.startsWith("error: ")) e = e.substring(7);
        if (e.isEmpty()) e = "The sandbox machine could not do that.";
        return e.length() > 200 ? e.substring(0, 200) : e;
    }

    /** Every machine is in use right now. */
    public static class CapacityReached extends SandboxUnavailable {
        public CapacityReached(String message) { super(message); }
    }

    /** The wrapper refused or failed; the message is fit to show the visitor. */
    public static class SandboxUnavailable extends RuntimeException {
        public SandboxUnavailable(String message) { super(message); }
    }
}
