package net.classesarecode.triplej.cochall.ssh;

import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import net.classesarecode.triplej.cochall.auth.AppUser;
import net.classesarecode.triplej.cochall.auth.AppUserRepository;

/** What the browser needs to list its hosts and conversations. A user only ever sees hosts they were granted. */
@RestController
public class ShellApiController {

    private final HostService hosts;
    private final ConversationRepository conversations;
    private final AppUserRepository users;
    private final ShellSessions sessions;
    private final HostPower power;
    private final net.classesarecode.triplej.cochall.auth.AuditService audit;
    private final CommandPolicy policy;
    private final Transcript transcript;
    private final net.classesarecode.triplej.cochall.visual.Visualiser visualiser;
    private final net.classesarecode.triplej.cochall.auth.RateLimiter limiter = new net.classesarecode.triplej.cochall.auth.RateLimiter(60, java.time.Duration.ofMinutes(1));

    /** Tab completion is asked for often, so it has a limit of its own. */
    private final net.classesarecode.triplej.cochall.auth.RateLimiter completionLimiter = new net.classesarecode.triplej.cochall.auth.RateLimiter(240, java.time.Duration.ofMinutes(1));

    static final int MAX_TITLE = 80;

    ShellApiController(HostService hosts, ConversationRepository conversations, AppUserRepository users, ShellSessions sessions,
                       net.classesarecode.triplej.cochall.auth.AuditService audit, CommandPolicy policy, Transcript transcript, net.classesarecode.triplej.cochall.visual.Visualiser visualiser, HostPower power) {
        this.power = power;
        this.transcript = transcript;
        this.visualiser = visualiser;
        this.hosts = hosts;
        this.conversations = conversations;
        this.users = users;
        this.sessions = sessions;
        this.audit = audit;
        this.policy = policy;
    }

    private AppUser user(Principal p) {
        return users.findByUsernameIgnoreCase(p.getName()).filter(AppUser::enabled)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN));
    }

    @GetMapping("/api/hosts")
    List<Map<String, Object>> hosts(Principal p) {
        UUID me = user(p).id();
        return hosts.accessibleTo(me).stream()
                .map(h -> Map.<String, Object>of("id", h.id().toString(), "name", h.name(), "hostname", h.hostname(),
                        "accounts", hosts.accountsFor(me, h.id()), "fingerprint", h.hostKeyFingerprint(),
                        // Restricted mode has no terminal, so the page leaves the terminal tabs out.
                        "terminals", !policy.enabled()))
                .toList();
    }

    /** For the badge on a host's chats and terminals: whether the host answers now, and whether it can be woken if not. */
    @GetMapping("/api/hosts/{name}/power")
    Map<String, Boolean> power(Principal p, @org.springframework.web.bind.annotation.PathVariable String name) {
        Host h = grantedHost(p, name);
        return Map.of("wakeable", HostPower.wakeable(h), "up", power.reachable(h));
    }

    @PostMapping("/api/hosts/{name}/wake")
    ResponseEntity<Map<String, String>> wake(Principal p, @org.springframework.web.bind.annotation.PathVariable String name) {
        Host h = grantedHost(p, name);
        if (!limiter.tryAcquire(p.getName())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        try {
            power.wake(h);
        } catch (IllegalArgumentException e) {
            audit.record(p.getName(), "host.power.wake", h.name(), "failed: " + e.getMessage());
            return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
        }
        audit.record(p.getName(), "host.power.wake", h.name(), "");
        return ResponseEntity.ok(Map.of("message", "Sent the wake packet to " + h.name() + "."));
    }

    /** A host the caller has been granted. */
    private Host grantedHost(Principal p, String name) {
        AppUser u = user(p);
        return hosts.accessibleTo(u.id()).stream().filter(h -> h.name().equals(name)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @GetMapping("/api/conversations")
    List<Map<String, Object>> list(Principal p) {
        AppUser u = user(p);
        return conversations.findAllByUserIdOrderByCreatedAtAsc(u.id()).stream()
                .filter(c -> hosts.canUse(u.id(), c.hostId(), c.account()))
                .map(c -> Map.<String, Object>of("id", c.id().toString(), "title", c.title(), "account", c.account(),
                        "host", hosts.find(c.hostId()).map(Host::name).orElse(""), "attached", sessions.exists(c.id()),
                        // The terminals still running on this chat's host account, so a reloaded page can attach to them again.
                        "terminals", sessions.workspaceOf(c).map(Workspace::terminalInfos).orElse(List.of()).stream()
                                .map(x -> Map.<String, Object>of("id", x.id(), "n", x.number(), "name", x.name() == null ? "" : x.name())).toList()))
                .toList();
    }

    private ResponseEntity<Void> refuseIfBusy(Principal p) {
        return limiter.tryAcquire(p.getName()) ? null : ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
    }

    private static UUID uuid(String s) {
        try {
            return UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** Ends one terminal, and what runs in it. Needs no socket and no connection to the host. */
    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversation}/terminals/{terminal}")
    ResponseEntity<Void> closeTerminal(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation,
                                       @org.springframework.web.bind.annotation.PathVariable String terminal) {
        UUID conv = uuid(conversation);
        if (conv == null) return ResponseEntity.notFound().build();
        return sessions.closeTerminal(p.getName(), conv, terminal) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** Disconnects from the chat's host account: its shells and terminals end. Connecting again starts new ones. */
    @PostMapping("/api/conversations/{conversation}/disconnect")
    ResponseEntity<Void> disconnect(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation) {
        UUID conv = uuid(conversation);
        if (conv == null || !sessions.disconnect(p.getName(), conv)) return ResponseEntity.notFound().build();
        audit.record(p.getName(), "shell.disconnect", "", "conversation " + conv);
        return ResponseEntity.noContent().build();
    }

    public record Name(String name) { }

    /** Names a terminal's tab. The terminal is found through one of the user's own chats on the same host account. */
    @org.springframework.web.bind.annotation.PatchMapping("/api/conversations/{conversation}/terminals/{terminal}")
    ResponseEntity<Void> renameTerminal(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation,
                                        @org.springframework.web.bind.annotation.PathVariable String terminal, @RequestBody Name body) {
        UUID conv = uuid(conversation);
        if (conv == null || body == null) return ResponseEntity.notFound().build();
        ResponseEntity<Void> busy = refuseIfBusy(p);
        if (busy != null) return busy;
        try {
            if (!sessions.renameTerminal(p.getName(), conv, terminal, body.name())) return ResponseEntity.notFound().build();
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
        audit.record(p.getName(), "terminal.rename", terminal, body.name() == null ? "" : body.name());
        return ResponseEntity.noContent().build();
    }

    /** A chat's name: one line of plain text, 1 to {@value #MAX_TITLE} characters. Null if it is not acceptable. */
    static String cleanTitle(String raw) {
        if (raw == null) return null;
        String s = raw.strip();
        if (s.isEmpty() || s.length() > MAX_TITLE || s.chars().anyMatch(Character::isISOControl)) return null;
        return s;
    }

    /** "Chat 1", "Chat 2" ...: the lowest number not already used as a default name on this host account. */
    static String defaultTitle(List<Conversation> mine) {
        java.util.Set<String> used = mine.stream().map(Conversation::title).collect(java.util.stream.Collectors.toSet());
        for (int n = 1; ; n++) if (!used.contains("Chat " + n)) return "Chat " + n;
    }

    public record NewConversation(String host, String account, String title) { }

    @PostMapping("/api/conversations")
    ResponseEntity<Map<String, Object>> create(Principal p, @RequestBody NewConversation req) {
        AppUser u = user(p);
        Host h = hosts.findByName(req.host() == null ? "" : req.host())
                .filter(x -> hosts.canUse(u.id(), x.id()))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "no access to that host"));
        List<String> mine = hosts.accountsFor(u.id(), h.id());
        String account = req.account() == null || req.account().isBlank() ? (mine.size() == 1 ? mine.get(0) : "") : req.account();
        if (!mine.contains(account)) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "no access to that account");
        if (!limiter.tryAcquire(p.getName())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("message", "Too many requests. Wait a moment."));
        List<Conversation> here = conversations.findAllByUserIdAndHostIdAndAccountOrderByCreatedAtAsc(u.id(), h.id(), account);
        int cap = sessions.limits().chatsPerHostAccount(u.demo());
        if (here.size() >= cap) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "There are already " + cap + " chats on " + account + "@" + h.name() + ". Close one first."));
        }
        String title = req.title() == null || req.title().isBlank() ? defaultTitle(here) : cleanTitle(req.title());
        if (title == null) return ResponseEntity.badRequest().body(Map.of("message", "A name is one line of plain text, up to " + MAX_TITLE + " characters."));
        Conversation c = conversations.save(new Conversation(u.id(), h.id(), account, title));
        audit.record(p.getName(), "chat.create", account + "@" + h.name(), title);
        return ResponseEntity.ok(Map.of("id", c.id().toString(), "title", c.title(), "host", h.name(), "account", account));
    }

    /**
     * What was done in this chat before, for showing again after a restart or a new sign-in. Read-only: it is text the page
     * draws, never a running shell. Commands come back with the dataset a recipe makes of their output, as when they ran.
     */
    @GetMapping("/api/conversations/{conversation}/transcript")
    ResponseEntity<Map<String, Object>> transcript(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        var out = new java.util.ArrayList<Map<String, Object>>();
        for (Transcript.Entry e : transcript.entries(c.id())) {
            var m = new java.util.LinkedHashMap<String, Object>();
            m.put("id", e.id());
            m.put("kind", e.kind());
            m.put("at", e.at());
            if ("command".equals(e.kind())) {
                if (e.view() != null) m.put("view", e.view());
                m.put("cmd", e.command()); m.put("raw", e.output() == null ? "" : e.output()); m.put("truncated", e.truncated());
                m.put("exit", e.exit()); m.put("cwd", e.cwd()); m.put("ms", e.durationMs());
                if (!e.truncated()) {
                    try { m.put("dataset", visualiser.visualise(e.command(), net.classesarecode.triplej.cochall.visual.OutputSanitizer.clean(e.output() == null ? "" : e.output()))); }
                    catch (RuntimeException ignored) { /* shown as text */ }
                }
            } else {
                m.put("question", e.question()); m.put("text", e.answer());
                m.put("commands", e.commands() == null || e.commands().isBlank() ? List.of() : List.of(e.commands().split("\n")));
                try { m.put("dataset", visualiser.visualise("cat answer.md", net.classesarecode.triplej.cochall.visual.OutputSanitizer.clean(e.answer() == null ? "" : e.answer()))); }
                catch (RuntimeException ignored) { /* shown as text */ }
            }
            out.add(m);
        }
        return ResponseEntity.ok(Map.of("enabled", transcript.enabled(), "retentionDays", transcript.retentionDays(), "entries", out));
    }

    /** How a panel was left, so it comes back that way. Only the name of the view is kept, never anything about the output. */
    record ViewBody(String view) { }

    @org.springframework.web.bind.annotation.PutMapping("/api/conversations/{conversation}/transcript/{entry}/view")
    ResponseEntity<Void> setView(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation,
                                 @org.springframework.web.bind.annotation.PathVariable long entry,
                                 @org.springframework.web.bind.annotation.RequestBody ViewBody body) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        if (body == null || body.view() == null || !Transcript.VIEWS.contains(body.view())) return ResponseEntity.badRequest().build();
        return transcript.setView(c.id(), entry, body.view()) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** Forgets one kept command and its output, because its panel was closed. */
    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversation}/transcript/{entry}")
    ResponseEntity<Void> removeEntry(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation,
                                     @org.springframework.web.bind.annotation.PathVariable long entry) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        return transcript.remove(c.id(), entry) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    /** Forgets what was kept of this chat (the chat itself, and its live shell, are untouched). */
    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversation}/transcript")
    ResponseEntity<Void> clearTranscript(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        transcript.clear(c.id());
        audit.record(p.getName(), "chat.history.clear", c.id().toString(), c.title());
        return ResponseEntity.noContent().build();
    }

    /** Forgets the questions and answers kept for this chat (the AI panel's /clear), and leaves its commands and their output. */
    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversation}/transcript/ai")
    ResponseEntity<Void> clearAiTranscript(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        int n = transcript.clearAi(c.id());
        audit.record(p.getName(), "chat.ai.clear", c.id().toString(), n + " kept exchanges with the assistant");
        return ResponseEntity.noContent().build();
    }

    public record Title(String title) { }

    /** The user's own chat, or null. */
    private Conversation mine(Principal p, String id) {
        UUID conv = uuid(id);
        if (conv == null) return null;
        AppUser u = user(p);
        return conversations.findById(conv).filter(c -> c.userId().equals(u.id())).orElse(null);
    }

    public record CompleteBody(String line) { }

    /**
     * Tab completion for the command box: what the host's bash would offer for the end of the line. It runs on a channel of
     * its own and never runs the line. Not offered in restricted mode, where only a fixed list of commands may run.
     */
    @PostMapping("/api/conversations/{conversation}/complete")
    ResponseEntity<Map<String, Object>> complete(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation,
                                                 @RequestBody CompleteBody body) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        if (policy.enabled() || body == null || !Completion.acceptable(body.line())) return ResponseEntity.badRequest().build();
        if (!completionLimiter.tryAcquire(p.getName())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        try {
            ShellSession session = sessions.forUser(p.getName(), c.id());
            ShellSession.ExecResult res = session.exec(Completion.command(body.line(), session.cwd()), Completion.TIMEOUT, Completion.MAX_OUTPUT_BYTES);
            Completion.Result r = Completion.parse(body.line(), res.timedOut() ? "" : res.output());
            return ResponseEntity.ok(Map.of("word", r.word(), "candidates", r.candidates()));
        } catch (SshFailure e) {
            return ResponseEntity.ok(Map.of("word", Completion.wordAtEnd(body.line()), "candidates", List.of()));
        }
    }

    /** Gives a chat a name. */
    @org.springframework.web.bind.annotation.PatchMapping("/api/conversations/{conversation}")
    ResponseEntity<Void> rename(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation, @RequestBody Title body) {
        Conversation c = mine(p, conversation);
        if (c == null || body == null) return ResponseEntity.notFound().build();
        String title = cleanTitle(body.title());
        if (title == null) return ResponseEntity.badRequest().build();
        ResponseEntity<Void> busy = refuseIfBusy(p);
        if (busy != null) return busy;
        String before = c.title();
        c.rename(title);
        conversations.save(c);
        audit.record(p.getName(), "chat.rename", c.id().toString(), before + " -> " + title);
        return ResponseEntity.noContent().build();
    }

    /**
     * Closes a chat: its shell ends and it is deleted. The last chat on a host account cannot be closed, and the host
     * account's terminals are not touched.
     */
    @org.springframework.web.bind.annotation.DeleteMapping("/api/conversations/{conversation}")
    ResponseEntity<Map<String, Object>> close(Principal p, @org.springframework.web.bind.annotation.PathVariable String conversation) {
        Conversation c = mine(p, conversation);
        if (c == null) return ResponseEntity.notFound().build();
        if (!limiter.tryAcquire(p.getName())) return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("message", "Too many requests. Wait a moment."));
        if (conversations.findAllByUserIdAndHostIdAndAccountOrderByCreatedAtAsc(c.userId(), c.hostId(), c.account()).size() <= 1) {
            return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("message", "That is the last chat on this host. Open another first."));
        }
        sessions.closeConversation(c.id());
        conversations.delete(c);
        audit.record(p.getName(), "chat.close", c.id().toString(), c.title());
        return ResponseEntity.noContent().build();
    }
}
