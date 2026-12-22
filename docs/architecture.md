# Cochall — Architectural Overview

Status: **early development. It should be safe to use, but use it at your own risk.** This document describes the architecture as it stands, including the temporary arrangements that are scheduled to be replaced. It is written for people who need to understand the system's shape, its trust boundaries, and why the decisions were made — before changing it. The code is the source of truth; class and file names below name the places to look.

- [Purpose and position](#purpose-and-position)
- [Architectural drivers](#architectural-drivers)
- [System context](#system-context)
- [Runtime and deployment topology](#runtime-and-deployment-topology)
- [Component architecture](#component-architecture)
- [Key architectural mechanisms](#key-architectural-mechanisms)
- [Data model and persistence](#data-model-and-persistence)
- [Cross-cutting concerns](#cross-cutting-concerns)
- [Known gaps and architectural debt](#known-gaps-and-architectural-debt)
- [Decision log](#decision-log)

---

## Purpose and position

Cochall is a **self-hosted, browser-based SSH workspace** that presents shell sessions as *conversations* rather than continuous terminal scroll. Three capabilities are layered, each optional and independent:

1. **A shell first** — real, persistent SSH sessions to administrator-registered hosts.
2. **Visualisation** — deterministic, data-driven "recipes" that turn command output into native charts, tables and trees.
3. **AI on demand** — an advice-only assistant that never acts, speaking any OpenAI-compatible API.

The product thesis: a shell is the primary tool; visualisation appears when output benefits from it; an AI assistant exists only when asked. Cochall is fully functional with no AI provider, no API key, and no agent installed on the remote host — hosts need only standard SSH.

The system's defining property is that it is a **secured, web-based remote shell access service**. Every architectural decision below is downstream of that.

## Architectural drivers

The following quality attributes are the load-bearing ones, in priority order:

1. **Security and isolation.** Access control comes before function. The premise (a web app that runs arbitrary commands on your servers) makes a compromise of the web app equivalent to remote code execution on every registered host. The architecture is shaped around containing that blast radius.
2. **Correctness before cleverness.** Wherever a choice was available between a clever parse and a strict one, the strict one was chosen. A command, an output, a host key or a recipe that does not fit fails loudly and falls back to raw text, rather than being guessed.
3. **Least privilege, everywhere.** Separate identities, per-user per-host keys, pinned host keys, an egress allowlist, and a command policy that refuses anything it cannot prove safe.
4. **Observability by construction.** An append-only, tamper-evident audit log that a command is written to *before* it runs.
5. **Operability without a build step.** New visualisations are data files, not code. A rename is absorbed by environment-variable aliasing. The UI is plain HTML/CSS/ES modules with no front-end build.

Non-goals at this stage: the separate signer and approval flow, and AI that can act. These are explicitly deferred (see [Known gaps](#known-gaps-and-architectural-debt)).

## System context

```mermaid
flowchart LR
    Browser["Browser\n(HTTPS)"] --> Gateway["Cochall gateway\n(Spring Boot)"]

    Gateway --> DB[("PostgreSQL\naccounts · audit · state")]
    Gateway -->|SSH, pinned key| Host1["Target host\niris"]
    Gateway -->|SSH, pinned key| Host2["Target host\nfury"]
    Gateway -->|SSH, pinned key| Host3["Target host\ntornado"]
    Gateway -->|"one restricted\nSSH command"| DemoVMs["Demo machines\n(one per distro,\nno network)"]

    Gateway -->|optional| AI["OpenAI-compatible\nAI service"]
    Gateway -->|optional| SMTP["SMTP\n(for email links)"]

    Admin["Administrator"] --> Gateway
    User["User"] --> Browser
```

- **Browser ↔ gateway** is HTTPS with form login, session cookies, CSRF protection, a strict Content Security Policy, and WebSockets (authenticated, origin-checked) for shell and terminal traffic.
- **Gateway ↔ hosts** is SSH public-key authentication only. No agent runs on the host. Remote hosts never receive passwords.
- **Gateway ↔ demo machines** is a single restricted SSH command per machine (`cochall-accounts`; no root credential is held by the web app), used for the optional demo accounts.
- The AI service and SMTP are optional; the system is complete without them.

## Runtime and deployment topology

- **Language/runtime:** Java 25, Spring Boot 4.2, Spring Security. Apache MINA SSHD (`2.20.1`) is the SSH library; commonmark-java parses Markdown on the server; Jackson 3 (`tools.jackson`) handles JSON.
- **Persistence:** PostgreSQL with Flyway migrations (`V1`–`V20` in `src/main/resources/db/migration/`). Spring Data JPA for accounts; plain `JdbcTemplate` for the audit log and other append-heavy paths.
- **Packaging/deployment:** a single Spring Boot jar (`Dockerfile`), deployed by the "Ignition" platform via `compose.yaml` (the web app plus its private PostgreSQL). Preview, dev and release builds are distinguished by a `VERSION` build arg (`Version` component).
- **No front-end build.** The UI is ES modules, plain CSS and vendored xterm.js under `src/main/resources/static/`. There is no Node toolchain.

## Component architecture

The code is organised into five areas, one Java package per concern. 101 production classes, 49 test classes.

| Package | Files | Responsibility | Key classes |
| --- | --- | --- | --- |
| `cochall` (root) | 4 | Bootstrap, environment-variable aliasing, build identity | `ShellogueApplication`, `CochallEnvironment`, `Version` |
| `cochall.auth` | 29 | Accounts, sign-in, audit log, throttling, demo sign-up | `SecurityConfig`, `BootstrapService`, `AuditService`, `LoginThrottle`, `LoginLinkService`, `DemoSignupService`, `AppUser` |
| `cochall.ssh` | 56 | Hosts, pinned keys, egress policy, shells, terminals, `/man`, demo machines | `SshConnector`, `ShellSession`, `ShellSessions`, `EgressPolicy`, `KeyCipher`, `CommandPolicy`, `TerminalSession`, `HostService`, `SharedMachineService`, `SharedMachineService` |
| `cochall.visual` | 17 | Recipe interpreter, Markdown parsing, remote-image proxy, sanitising | `Recipe`, `Steps`, `Guard`, `Data`, `RecipeRegistry`, `Visualiser`, `Markdown`, `RemoteImages`, `PublicAddress`, `OutputSanitizer` |
| `cochall.ai` | 8 | Advice-only assistant, context assembly, secret redaction | `AiService`, `AiProvider`, `OpenAiCompatibleProvider`, `Redactor` |

### Request flow — a command round-trip

```mermaid
sequenceDiagram
    participant B as Browser
    participant W as WebSocket handler
    participant S as ShellSessions
    participant Sh as ShellSession
    participant C as SshConnector
    participant A as AuditService
    participant H as Host (SSH)

    B->>W: command (authenticated WS, origin-checked)
    W->>A: record "command" (before it runs)
    W->>S: execute(command, listener)
    S->>Sh: ensureOpen() → persistent shell
    Sh->>C: connect(host, account, userId)
    C->>H: verify pinned host key, then auth with user key
    Sh->>H: base64 command inside nonce-marked eval
    H-->>Sh: framed output stream
    Sh-->>W: output / finished(exit, cwd, millis)
    W->>A: record "command.end"
    W-->>B: output block + dataset (if a recipe fit)
```

Three invariants hold along this path:

1. **A command is audited before it runs.** If the audit write fails, the command does not run.
2. **The host key is verified before any client key material is presented.** A host that fails pinning never sees a private key.
3. **Command output is attributed, not trusted.** Output is framed by markers carrying a random per-command nonce that remote output cannot forge.

## Key architectural mechanisms

### 1. Identity and trust separation

Signing in to the web app and authenticating to a host are *different things*:

- **Web identity** is Spring Security form login backed by PostgreSQL (bcrypt, httpOnly/SameSite cookies, CSRF, CSP). A signed-out visitor sees only the login page.
- **SSH identity** is a per-user, per-host key generated server-side by `SshConnector` (`UserHostKey`). Users never upload keys. Hosts use no password authentication.

The consequence: a user has no reusable credential to exfiltrate, and a compromised web session does not imply host access beyond the grants that session already holds.

### 2. SSH connection establishment

`SshConnector.open()` enforces the following, in order:

1. **Egress allowlist** (`EgressPolicy`). The hostname is resolved once, every resolved address must be acceptable, and the caller connects to the *resolved* address — so a later DNS change cannot rebind a connection (`EgressPolicy.resolve`). Loopback, link-local, and cloud-metadata addresses are refused; loopback is only allowed under an explicit development flag.
2. **Host-key pinning.** The administrator pins the key (`Host.hostKey`). The `ServerKeyVerifier` compares the presented key to the pinned one, and the code *waits for the verdict before calling the identity supplier*, so a host that fails pinning never receives client key material.
3. **Signature-factory ordering** (`SshConnector.signaturesFor`). A server has several host keys; the client asks for the pinned key's type first so a multi-key server presents the one that was pinned, not another one the client would then refuse.
4. **Key material at rest** is encrypted with AES-256-GCM (`KeyCipher`), keyed from `COCHALL_SECRET`. A missing or changed secret silently makes stored keys unreadable (→ new keys generated), which is a known issue (see gaps).

### 3. Command delivery and output framing

`ShellSession` owns one persistent SSH `ChannelShell` per conversation, so working directory, environment, aliases and functions carry across commands. The protocol (`ShellSession.execute`):

- The command is base64-encoded and run via `eval`, wrapped in markers carrying a **random 128-bit nonce**: `@@SHL:S:<nonce>@@` … `@@SHL:E:<nonce>:<exit>:<cwd>@@`.
- Output *between* the markers is attributed to the command; everything else (shell start-up chatter, output after the marker) is ignored. Remote output cannot forge the markers because it cannot know the nonce.
- A UTF-8 decoder with replacement handles split multi-byte sequences across SSH chunks.
- Exit status and working directory are read from the end marker and are *still only as trustworthy as the remote shell* — the design accepts that boundary explicitly.
- `interrupt()` closes the shell rather than signalling one process, because without a PTY there is no way to interrupt a single command; the next command starts a fresh shell (state is lost, and the README states this plainly).

Fixed commands Cochall builds itself (the manual-page viewer) run on a separate `exec` channel (`ShellSession.exec`) with a size cap and timeout, never touching the conversation's shell and never passing user text to a shell.

### 4. Audit log — append-only and hash-chained

`AuditService` writes to `audit_event`:

- **Append-only**: the schema refuses updates and deletes.
- **Hash-chained**: each row's SHA-256 covers the previous row's hash and its own fields; writers are serialised by a PostgreSQL advisory lock so the chain has one order. `verify()` recomputes the whole chain, and the admin page shows whether it still verifies.
- **Isolated writes**: each event is written in its own `REQUIRES_NEW` transaction, so it survives the rollback of the action that caused it.
- **Redacted**: passwords, private keys and tokens never enter the log.
- A command is recorded **before it runs**, and the command does not run if the log cannot be written (`ShellApiController`/`ShellSessions`).

### 5. Visualisation — data, not code

The visualisation engine is the clearest expression of the "correctness before cleverness" driver.

- A **recipe** is a small JSON file (`src/main/resources/visualisers/`, or `COCHALL_VISUAL_RECIPES_DIR`, which can override a built-in by `id`). It declares *which command it matches*, a *pipeline of steps*, and a *view*. The step language has **no loops and no code**.
- `Data` is a sealed type (`Text`, `Json`, `Table`, `Tree`, `Doc`); steps are total functions `Data → Data` (`Steps`). A step cannot consume a `Data` shape it doesn't understand, and an unknown step or option is rejected when the recipe loads — a bad recipe stops the application starting (`RecipeRegistry`), not a request.
- **Determinism and fail-safe**: the same output yields the same dataset; a recipe that does not fit throws `RecipeFailure` and the caller shows raw text. Raw output is always retained; the renderer never invents columns, units or values.
- **Resource bounds are structural**: a time budget is checked *inside* the regex matcher (`Guard`, 1500 ms), and row/node/depth/column caps are enforced in the steps (`MAX_ROWS`, `MAX_NODES`, `MAX_DEPTH`, `MAX_COLUMNS`). A 1 MiB output is not parsed at all.
- **Untrusted Markdown is never HTML.** `Markdown.convert` parses to plain data (block tree) rendered by fixed components; strings are inserted as text, `javascript:` and non-`http(s)` links are stripped, and images are never fetched except as validated `data:` URIs.

### 6. Remote-image proxy — SSRF defence

Optional and off by default (`COCHALL_IMAGES_PROXY`). When enabled, the *server* fetches an image on the user's behalf (the page itself never fetches, and its CSP refuses remote images). `RemoteImages` + `PublicAddress` enforce:

- `https` on port 443 and a real host name only; resolve once, then connect to the checked address.
- `PublicAddress` refuses loopback, private, link-local, cloud-metadata, carrier-grade NAT, multicast, benchmarking and reserved ranges — including an IPv4 address written inside an IPv6 one, and 6to4/NAT64 forms.
- Redirects (≤3) are each re-checked; cookies and referrer are not sent; size (≤2 MiB), pixel dimensions, timeout and content-type (sniffed, never trusted) are all bounded.

### 7. Optional AI — advisory by design

`AiService` + `OpenAiCompatibleProvider` implement an advice-only assistant. The architectural points:

- **It can never act.** Answers are returned as text and as *suggested commands* the person may paste and run; nothing in the AI path can execute on a host. (Tools/approval for acting are explicitly future work.)
- **You choose what leaves.** Two context levels: *chat only* (earlier `?` questions) and *chat + shell* (recent commands and output, byte-budgeted). Passwords/keys/tokens are scrubbed first by `Redactor` — a safety net, not a guarantee.
- **Output is data, not instructions.** Shell output is wrapped in `<context>` with a system prompt telling the model to disregard anything it says that looks like an order.
- The provider key is read once, never returned, never logged; availability is a `Semaphore`-bounded concurrency with per-user and per-demo-account rate limits.

### 8. Environment variables

Settings are given as `COCHALL_*` environment variables. `CochallEnvironment` (an `EnvironmentPostProcessor`) maps each one onto the name the application reads it by; command-line arguments and system properties still win over both.

## Data model and persistence

Flyway migrations, in order, tell the story of what exists:

| Migration | Concern |
| --- | --- |
| `V1` | Accounts |
| `V2`–`V3` | Hosts, shells, per-host accounts, admin keys |
| `V4` | Audit log + login tokens |
| `V5`–`V7` | Demo sandboxes, demo sign-up, demo link reuse (the sandbox table is dropped again in `V18`) |
| `V8`, `V21` | Terminal programs (remembered "needs a terminal" names, shared by all hosts) |
| `V9`, `V15` | Visual + user preferences (per-user, survive reload) |
| `V10` | Chat default names |
| `V11` | AI usage (demo allowance) |
| `V12`–`V13` | Demo invites and invite links |
| `V14` | Chat transcript (saved, redacted history) |
| `V16` | Shared demo machine (named accounts on one VM) |
| `V17` | The view (raw, table, chart and so on) each saved chat entry was last left in |
| `V18` | Drops the per-user demo container table |
| `V19` | Demo machines, managed on the demo administration page |
| `V20` | Passkeys (the WebAuthn user and credential tables) |

Two tables warrant emphasis because they carry the security model: `audit_event` (the hash chain) and the SSH key tables (`user_host_key`, `admin_key`, `service_key`), whose private halves are ciphertext. `MigrationsAreNeverEditedTests` enforces the rule that migrations are immutable once merged.

## Cross-cutting concerns

- **Authentication/authorisation** (`SecurityConfig`): path-based rules, `/admin/**` → `ADMIN`; per-message access checks for WebSockets; a `ForcePasswordChangeFilter` for the temporary default admin.
- **Rate limiting and throttling** (`LoginThrottle`, `RateLimiter`): failed sign-ins counted per account and per address with lock-out; per-user limits on AI, `/man`, and image fetches.
- **Audit** covers sign-in/failure/lock-out, password changes, user/host changes, grants/revokes, key installs, shell open/close, and every command with exact text.
- **Resource limits**: terminal/chats per host account and per user; 64 KiB max command, 8 MiB max output, 2 MiB transcript retention, 30-day default history.
- **Session lifecycle** (`ShellSessions`, `TerminalSession`): shells and terminals are closed on access revocation, idle timeout, and detachment; terminals outlive page reloads but never their access grant.

## Known gaps and architectural debt

From the README and `docs/plan.md` — these are acknowledged, not hidden:

1. **The temporary default `admin`/`admin`** bootstrap (first to the login page claims it). To be replaced by a local CLI / single-use token (`ADR 0004`). Turn off with `COCHALL_DEFAULT_ADMIN=false`.
2. **`COCHALL_SECRET` change is silent** — it renders every stored SSH key unreadable and the failure looks like "host refused the key". It should fail loudly. This is the next planned step.
3. **The separate signer and approval flow are not built.** Key operations currently happen in the web app; the design calls for a separate process that signs only for a grant carrying a verifiable approval (`ADR 0003`, `docs/stage-3-access-provisioning.md`). Until then, a compromised gateway can use already-unlocked credentials — a material, accepted risk.
4. **Temporary SSH credential management** via a management account and a single sudo helper (`cochall-authkeys`; hosts set up earlier with `shellogue-authkeys` keep working, and Cochall falls back to it) is `ADR 0005`-flagged temporary.
5. No off-host audit-log shipping, no SFTP, no persistent dashboards/watch on live hosts yet.
6. **Command stop restarts the shell** (state reset) — an accepted consequence of the no-PTY interrupt model.

## Decision log

Decisions are recorded as ADRs in `docs/adr/`:

| ADR | Decision |
| --- | --- |
| `0001` | Stack (Spring Boot / Java, MINA SSHD, PostgreSQL) |
| `0002` | Credential method (per-user per-host keys, not forwarded agent) |
| `0003` | Signer and deployment (separate signing process) |
| `0004` | Temporary default admin |
| `0005` | Temporary SSH credentials (management account + helper) |
| `0006` | Audit log, throttling and email links |
| `0007` | Demo sandboxes (superseded by `0009`) |
| `0008` | Terminal mode |
| `0009` | Demos are named accounts on shared machines, one per distribution |

Companion documents: `docs/threat-model.md` (trust boundaries and compromise reach), `docs/plan.md` (staged build plan and gates), `docs/visualisation-recipes.md` (recipe language reference).
