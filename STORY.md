# Building Cochall

*A development chronicle, from the first idea to today — written in the style of a blog post, and kept up to date as the project changes.*

> **2026-12-20** · ~190 commits and counting · one developer
> Sources: the git log, `docs/plan.md`, `docs/architecture.md`, the ADRs in `docs/adr/`, and the README.

---

**Cochall** (said "kuk-ul", Irish for a hood or covering) is a self-hosted, browser-based SSH workspace. It presents shell sessions as *conversations* — commands and their output as separate blocks you can inspect, fold, pin and chart — rather than as one continuous terminal scroll. Three capabilities are layered on top, each optional and independent:

1. **A shell first** — real, persistent SSH sessions to administrator-registered hosts.
2. **Visualisation** — deterministic, data-driven "recipes" that turn command output into native charts, tables and trees.
3. **AI on demand** — an advice-only assistant that never acts.

The product thesis, stated early and never abandoned: *a shell is the primary tool; visualisation appears when output benefits from it; an AI assistant exists only when you ask.* Cochall is fully functional with no AI provider, no API key, and no agent installed on the remote host — hosts need only standard SSH.

Underneath that is one hard truth that has shaped every decision since the first day: **Cochall is a secured, web-based remote shell access service.** Access control comes before function, because a compromise of the web app would otherwise be remote code execution on every registered host.

---

## The idea

The plan predates the code. Before a single class existed there was a product concept with ten acceptance scenarios (A through J), and a staged build plan that was deliberately unconventional: build the *security-critical core first* and the *visible features after it*.

> **"Order: identity, then host inventory and trust, then the signer and approvals, then the shell, then visualisation, monitoring and files, then multi-host, then optional AI, then hardening. AI comes last because it consumes everything else."**

The stages were numbered 0 to 10. Stage 4 — a passkey-authenticated user requests access to a host, an admin approves it, and the user works in a persistent conversational shell — was declared the first *usable* release. Everything before it was scaffolding nobody would ever see; everything after it would add capability to something already safe.

The reality, as the plan document candidly records, is that the build *did not follow that order*. The interface came first, then real shells, then the pieces around them — with temporary arrangements standing in for the slow-and-careful stages so there was something to use quickly. That tension — build it safe versus build it *now* — runs through the whole story.

---

## Day 0 — groundwork (16 December 2026)

The repository began as an "Ignition" starter: a deploy workflow, a Dockerfile, nginx config, a starter page, `compose.yaml` and `compose.override.yaml`, a committed `.env`, and a PR-preview workflow that would later turn out to matter a great deal for demos.

Then came **Stage 0**, in a single day's worth of commits:

- A **threat model** (`docs/threat-model.md`) that named the trust boundaries — browser, web app, signer, target hosts, AI provider — and spelled out exactly what a compromised web app could and could not reach.
- **ADRs 0001–0009**, short decisions on the expensive-to-reverse choices. ADR 0001 fixed the stack: **Java 25, Spring Boot 4.2, PostgreSQL 16 with Flyway, Apache MINA SSHD** for SSH, and — notably — a **plain HTML/CSS/ES-module frontend with no Node.js and no build step**.
- A Docker-based OpenSSH **test harness** (`harness/target-host`) that every later stage would test against: password authentication disabled, a changeable host key, a certificate-trusting variant.

The first code after that was, on purpose, not a shell at all. It was a **Stage 0 UI prototype** — a simulated interface — plus app versioning, and accounts with sign-in and a forced first login. The temporary default `admin` account (ADR 0004, later to be replaced by a proper local-CLI bootstrap) was marked as exactly that: temporary.

Then, the same day, the first real thing: **real SSH shells** — a host inventory, pinned host keys, a persistent shell streamed over a WebSocket.

---

## The security spine

What followed in those first two days is the part of Cochall that the flashier features all rest on, and it is the part that reads least like a demo:

- **Accounts and grants.** Per-account grants to specific host accounts; root refused; host keys pinned by an administrator; an **egress policy** that resolves a hostname once and connects to the resolved address, refusing loopback, link-local and cloud-metadata ranges so a DNS change can't rebind a connection.
- **Per-user, per-host keys.** Ed25519 keys generated server-side and stored encrypted under `COCHALL_SECRET` (ADR 0005) — users never upload keys, so there is no reusable credential to exfiltrate.
- **The audit log.** Append-only, hash-chained, written through an insert-only database role. A command is written to it *before* it runs, and the command does not run if the log can't be written.
- **Three invariants** that survived every refactor since: a command is audited before it runs; the host key is verified before any client key material is presented; and command output is *attributed, not trusted*.

That last invariant is worth a sentence. A remote shell can lie about where its output begins and ends, so Cochall wraps every command in markers carrying a random 128-bit nonce that remote output cannot forge. Exit status and working directory are read from the end marker and are *still only as trustworthy as the remote shell* — a boundary the design accepts explicitly rather than pretending away.

---

## The demo problem

Almost immediately there was a problem with no perfect answer: *how do you show this to someone?*

The first answer (17 December) was **demo sandboxes** — throwaway Debian, Ubuntu and Rocky Linux containers on a dedicated VM, reached through a forced-command wrapper, with **self-service signup by email**. Anyone could ask for a demo; the account existed only once the emailed link was used; it lived 24 hours and a sweeper cleaned up after it. It was a lot of machinery — a queue for a limited number of machines, mail limits, an expiry clock — and it would later be radically simplified. But it got the thing in front of people, and the PR-preview workflow from day zero meant demos could run on a live preview URL.

---

## The interface matures

With the shell and the security spine in place, the interface grew quickly:

- **`/history`**, nested and expandable, and no invented conversation titles.
- **`/man` and `/info`** — the remote host's own manual pages and Info nodes, in a panel beside the chat, cross-references as links. A genuinely clever touch: reading the *host's* documentation, not a copy of it.
- **`/render`** — files rendered as documents, tables and trees.
- **A real terminal.** `2a8b9f0` introduced a real PTY in the browser (xterm.js, vendored), and — more interestingly — the system *notices commands that need one*: known programs, then failures, then commands that go quiet.
- **Terminals and chats as tabs**, several per conversation, kept across reloads.

This is where the conversational metaphor hardened into the product's shape: chats, terminals, and panels all living as tabs of a host account, each with its own history.

---

## Visualisation — data, not code

The visualisation engine (17–19 December) is where the project's design taste shows most clearly, and it deserves to be described as it was built.

The problem: turning arbitrary command output into charts is usually a pile of per-command parsers that break constantly. The answer was to make it a **declarative language**. A *recipe* is a small JSON file — which commands it matches, a short pipeline of steps, and how to draw the result — run by a small interpreter on the server. Adding a command is adding a file, not writing code.

The constraints were the point:

- The step language has **no loops and no code**. Steps are total functions `Data → Data`; a step can't consume a shape it doesn't understand.
- A bad recipe **stops the application starting**, not a request.
- The same output always yields the same dataset; a recipe that doesn't fit throws and the caller shows raw text. The renderer **never invents columns, units or values**.
- Resource bounds are *structural*: a time budget checked inside the regex matcher, row/node/depth/column caps, and a 1 MiB output is simply not parsed.

By the 19th the engine drew **`df`, `free`, `lsblk`, `ps`, `ip`, `du`, `top`, `ss`, `pstree`, `vmstat`, `lsof`, `journalctl`, `docker ps`, `ping`** and dozens more — capacity bars, memory donuts, device trees, sortable tables, bar charts. `du` grew a nested tree with size bars coloured green-to-yellow-to-red; `top` was taught to draw itself with any column set; `ps aux` got a chart of the top processes by memory, CPU and virtual size.

---

## The AI assistant

The AI feature (18–19 December) was built with a discipline unusual for the category: **it can never act.** Answers come back as text and as *suggested commands* the person may paste and run, but nothing in the AI path can execute on a host.

The details mattered. Answers stream in as they're written. Two context levels — chat only, or chat plus redacted recent shell output — so the *user* chooses what leaves the building. Secrets are scrubbed first, and shell output is wrapped in `<context>` with a system prompt telling the model to disregard anything that looks like an order. The provider is deliberately unnamed: "stop naming a provider" was its own commit, because Cochall speaks any OpenAI-compatible API and the point is the mechanism, not the vendor.

---

## Polish

The middle commits are a study in the last 10% being 90% of the feel:

- **Output panels** you can fold and close, with a button to switch between visual and raw.
- **Ctrl+click** anywhere in a panel to fold or unfold it; **Ctrl+Up / Ctrl+Down** to hop between panels.
- **Live panels** that re-run a command every five seconds; **pinned panels** that refresh with no time limit.
- **Per-user preferences** kept on the server — visualisation on, AI on, AI context level — so they survive a reload, an update, a new sign-in or another browser.
- **Chat history** that survives a restart (redacted, capped, expiring), with the interface honest about the difference between *saved text* and a *live shell*.

Each one is small; together they're the difference between a shell with a web page over it and a *workspace*.

---

## The rename

On 19 December the project gained its name. It had been called something else; it became **Cochall** — the Irish word for a hood or covering, which is a fitting metaphor for a tool whose whole purpose is to sit over your servers and let you reach in safely. The commits were thorough and careful, in a way that tells you the kind of engineering this is: a hood logo, a dark-ink variant for light pages, every screenshot retaken, the package renamed to `net.classesarecode.triplej.cochall`, the Maven coordinates to match, and — the part that shows the operational care — **an environment-variable aliasing layer** that accepts each `COCHALL_*` as its old `SHELLOGUE_*` so a deployment can move one variable at a time.

---

## The demo model, reconsidered

The last major arc (19–20 December) is the current one, and it's a good story about deleting things.

The container sandboxes had been built for a case — *anyone* can walk up and get a demo — that turned out not to be how demos are actually used. Demos are for people *someone has chosen to invite*, and those people want their files to stay for as long as the demo lasts. The queue, the idle reaper, the public sign-up form, the mail limits, the expiry clock: all machinery for a case that wasn't used.

**ADR 0009** replaced it all. Every demo is now a **named account on shared machines, one machine per distribution**. The per-user containers, the wrapper, the queue and the public sign-up are removed. A demo link is made by an administrator for one named person, with the username required. Cochall holds **no root credential** on any machine — just one SSH key that may run a single forced command, `cochall-accounts`, which validates every argument and only touches accounts it made itself. People share a kernel now, which containers avoided, so the mitigations moved to the machine: unprivileged accounts, `mode 0700` homes on a `nosuid,nodev` disk, `/proc` hiding other people's processes, and limits that now matter more than ever.

This is the work on the current branch: dropping Podman and the container wrapper, one VM per distribution, and a `demo_machine` table managed from an admin page.

---

## Where we are today

As of 20 December 2026, Cochall is **early development; it should be safe to use, but use it at your own risk** — but it is already substantial: **101 production classes and 49 test classes**, ~190 commits in five days, migrations V1–V19, and ADRs 0001–0008.

**Working today:** accounts and an append-only audit log; an admin-managed host inventory with pinned keys; real persistent SSH shells and a real terminal; native visualisation of command output and files; manual pages beside the chat; an advice-only AI assistant; and invitation-only demo machines, one per distribution.

**Not built yet** — and acknowledged openly in the architecture document rather than hidden:

- The **separate signer and approval flow** (Stage 3), the riskiest component, which would stop a compromised web app from minting access.
- The local-CLI admin bootstrap and off-host audit-log shipping (passkeys are built).
- **Dashboards that survive a reload** (live panels already refresh, and a pinned one keeps refreshing), and **SFTP**.
- **AI that can act** — deliberately deferred.

The next step on the list is characteristically unglamorous: *when `COCHALL_SECRET` changes, stored keys become unreadable and the user sees "the host refused the key" — make it fail loudly instead of silently.*

---

## Reading the tea leaves

A few threads worth pulling on when looking back:

- **The plan documents its own deviation.** `docs/plan.md` has a whole section on "what the build found that the plan did not say" — the WebSocket handshake failing behind the Ignition proxy, the need for a stable `COCHALL_SECRET`, rootless-container uid mapping, and the public demo form being an abuse surface in its own right. The willingness to write those down is the whole engineering culture of the project.
- **Correctness before cleverness.** Wherever a choice was available between a clever parse and a strict one, the strict one won. A command, an output, a host key or a recipe that doesn't fit fails loudly and falls back to raw text.
- **Migrations are immutable.** `MigrationsAreNeverEditedTests` enforces the rule that released migrations are never edited — the kind of discipline that pays off later, invisibly.
- **Temporary is temporary.** ADR 0004, ADR 0005 and the reset-admin recovery setting are all explicitly flagged as temporary arrangements to retire. The plan names its own debt.

---

## How this document is maintained

This chronicle is derived from the git log and the docs, and is meant to be updated *alongside* the changes — a new section or a revised "where we are today" when a milestone lands, not a retrospective written at the end.

**Change log**

| Date | What changed |
| --- | --- |
| 2026-12-20 | First written, covering the history up to the `remove-container-demos` work (ADR 0009, per-distribution shared demo machines). |
