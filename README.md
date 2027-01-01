<p align="center"><picture>
  <source media="(prefers-color-scheme: dark)" srcset="src/main/resources/static/logo.svg">
  <img src="src/main/resources/static/logo-on-light.svg" alt="Cochall" width="360">
</picture></p>

# Cochall

**Cochall** (said "cukul", KUK-ul): Irish for a hood or covering.

Beyond the command line. Command. Converse. Visualise.

A self-hosted, browser-based SSH workspace that presents shell sessions as conversations rather than continuous terminal screens. You run ordinary shell commands, inspect each result as an independent output block, manage several servers, optionally visualise the data, and call an AI assistant only when you ask.

**A shell first. A visualisation workspace when required. An AI assistant on demand.**

Cochall is fully functional without an AI provider, an API key or any external AI service. Remote hosts need only standard SSH access; no agent is installed on them.

![Cochall with three panes: the chat showing df -hl drawn as a bar chart, the AI assistant's answer with suggested commands in its own panel, and the df manual page in a panel on the right](docs/images/ui-overview.png)

*A real conversation on a demo machine: `df -hl` drawn as a chart, the assistant's answer in its own panel beside the chat (with its suggested commands), and `/man df` open on the right. The raw output is always one click away. The assistant's answer here was written by a local stand-in service that reads the `df` output it is sent, not by a real model: no particular AI service is needed or assumed.*

> **Status: early development. It should be safe to use, but use it at your own risk.** Working today: accounts with passkeys and an audit log, an admin-managed host inventory with pinned keys, real persistent SSH shells, a real terminal, native visualisation of command output and files, manual pages beside the chat, and throwaway demo machines. Not built yet: the separate signer and approval flow, a refreshing dashboard, and AI that can act (the advice-only assistant works). The sign-in uses a temporary default administrator. See [What works today](#what-works-today) and the [Roadmap](#roadmap).
>
> The interface screenshots below are of the running application, connected over SSH to a real host. The AI approval images and the diagrams are design mock-ups of features that are not built yet, and are labelled as such.

**Contents:** [How it works](#how-it-works) · [Security model](#security-model) · [What works today](#what-works-today) · [Roadmap](#roadmap) · [Running locally](#running-locally) · [Configuration](#configuration) · [Documentation](#documentation)

![A df -h response drawn as capacity bars for each mount point, with the chat and terminal tabs above the conversation](docs/images/ui-disk-utilisation.png)

*A `df -h` response with visualisation on: commands on the right, output blocks on the left.*

## How it works

The interface is a conversational shell: your commands appear on the right and the responses on the left in the conversation stream. Each response records its host, timestamp, duration, exit status and the original output, and output streams in as it arrives.

| You type | It goes to | Example |
| --- | --- | --- |
| An ordinary command | The remote shell | `df -h` |
| `/` | The application command palette | `/visual` |
| `?` | The optional AI assistant | `? why is /var full` |

- Ordinary commands never touch AI. Registered slash commands are handled locally.
- Unknown slash input, such as `/usr/bin/java -version`, goes to the shell.
- A leading `\` forces literal shell execution, for example `\/visual` or `\? `. It also turns off rendering for that command: `\cat README.md` or `\df -h` runs normally and shows plain text, with no document, table or chart.
- Typing `/` opens a searchable palette with help and argument hints. `?` calls the AI only when submitted as a request.

![The command palette after typing a slash, listing /help, /hosts, /connect, /disconnect, /sessions, /visual, /man and /info, each with a one-line description and its arguments](docs/images/ui-command-discovery.png)

*Typing `/` opens the command palette.*

### Persistent sessions

Each conversation owns one persistent remote shell, so the working directory, environment, functions and shell options carry from one command to the next:

```
> cd /var/log
> pwd
  /var/log
> export APP_ENV=production
> echo "$APP_ENV"
  production
```

You can switch conversations without closing the remote sessions. A lost connection or restart ends the shell state. The chat's history stays and comes back (see below), and the interface says plainly when the live shell is no longer attached.

**Saved history.** Each chat's commands, their output and your questions to the AI assistant with its answers are saved on the server, so a chat is still there after a restart, a reload or a new sign-in. It is shown above a line saying the shell was restarted: only text comes back, never the shell, so the working directory, variables and anything that was running are gone. Output has secrets removed first (the same redaction the AI assistant gets) and is cut at 64 KB a command; a chat keeps about 2 MB, oldest first out; entries are deleted after 30 days, with the chat when it is closed, and by `/forget`. Demo accounts are never saved. `COCHALL_TRANSCRIPT_RETENTION_DAYS` changes the 30 days, and `0` turns saving off.

### Visualisation

Visualisation is off by default, independent of AI, and toggled per conversation with `/visual`. It changes how later output is shown, not what runs or how earlier blocks look.

- Deterministic **recipes** turn a command's output into a typed dataset. A recipe is a small JSON file: which commands it applies to, a short pipeline of steps, and how to draw the result. The server runs them when a command ends (so they are tested in CI), and the page only draws datasets. See [Visualisation recipes](docs/visualisation-recipes.md).
- Renderers are native components (capacity bars, a memory donut, device trees, sortable tables, bar charts and live line plots), never generated JavaScript or HTML.
- **Large output.** A table (`ps aux`, `ss`, `lsof`, `journalctl -o json`) with more rows than fit is drawn from its first rows, with "Showing the first N of M rows" above it, instead of not being drawn at all; the limits are 5000 rows, about 700 KB of data sent to the page, and the 1 MiB of output that is kept. Sorting and the top-rows chart only order the rows shown, and the raw view is unchanged. Bars, rings, trees and documents are never drawn from part of the data.
- Unrecognised or ambiguous output falls back to raw text. Raw output is always kept, and the renderer never invents columns, units or values.
- Each recipe can say whether its output opens as a table or a chart (`default`), and your own choice wins: click Table or Chart and later output of that kind opens the same way, kept per user on the server. Raw is never remembered, and `/visual reset` forgets all your choices.
- Three switches are yours and kept per user on the server (`user_preference`, V15), so they come back after a reload, an update, a new sign-in or another browser: whether new conversations start with visualisation on (`/visual`), whether the AI assistant is on, and its context level (`/ai`). A switch you never chose has no stored value, so a default applies (a demo account's context starts on). A browser that had your earlier AI choices in its own storage sends them up the first time. Each change is audited as `preference.set`.
- Trees (device lists, JSON files) open and close: click an arrow or its row, or tab to it and press Enter or Space; Expand all and Collapse all sit above. A tree of up to 60 nodes opens fully; a larger one opens two levels, so a big file is not a wall of rows.
- Any compatible earlier block can be converted without re-running the command, using the Raw, Table, Chart, Tree and Document buttons or `/chart`, `/table`, `/tree` and `/render`.

Commands with a visualisation today. The match is on the command's first word (a leading `sudo`, with or without options such as `-n` or `-u root`, is ignored, so `sudo swapon --show` is drawn like `swapon --show`), then the output must have the expected shape; otherwise it stays raw text. The width Cochall sets for `top` and `ps` is dropped by `sudo`, so those two may still come out as text under `sudo`.

| Command | Shown as | Requirements |
| --- | --- | --- |
| `df -h` | Capacity bars per mount point, with used, size and free under each, and an arrow for the other columns | The standard table. `df -i` and `df -T` are not recognised. |
| `free -h` | A ring of memory in pieces (used, shared, buff/cache, the rest empty) against the total, with every figure `free` gives (total, used, free, shared, buff/cache, available) in its legend, and a second ring for swap when there is any | Any of `-b`, `-k`, `-m`, `-g` or `-h`. |
| `du -h` (also `-s`, `-k`, `-m`, `-b`, `-c`, `-d N`, `-a`) | Expandable tree of paths, largest first, each with a bar, its size and a percentage of the largest path (100%), coloured green to yellow to red as it grows | Not `--si`, `-H`, `--time` or `-0`. Without `-h`, sizes are read as 1 KiB blocks. A big directory shows its 2000 largest paths and sums the rest into "N smaller items" rows. Output over 1 MiB is not drawn. A pipe through `sort` is fine; lines that are not `size<tab>path` (permission errors) are skipped. |
| `ls -l` (also `-la`, `-lh`, `-lS`, `-lt`) | Bars of file sizes, coloured green to yellow to red by size, with the permissions under the arrow. Directories are left out of the bars. | The long form only. `-g`, `-o`, `-G`, `-i`, `-s`, `-Z`, `--full-time` and `--time-style` change the columns, so those stay text. Names with runs of spaces are shown with single spaces. |
| `ss` (`-tn`, `-tnp`, `-tuln`, `-a`) | Sortable table of sockets: state, queues, local and peer address, process | The default columns, with or without the `Netid` column that `-t -u` adds. `-s` (summary) stays text. |
| `pstree` (also `-p`, `-n`, `-s`, `-u`) | Expandable tree of processes | Drawn with box characters or plain ones (`-A`, or a non-UTF-8 locale). `-G` and `-a` stay text. |
| `vmstat` (also `vmstat 1 5`, `-a`, `-w`, `-S M`) | Lines of user, system, I/O-wait and steal CPU over the samples, with the full table under Table | Needs two or more samples for a line (one sample opens as the table). `-s`, `-d`, `-D`, `-f`, `-m`, `-p` and `-t` stay text. |
| `top -b -n 1` (also `-bn1`, `-w N`) | Sortable table of every process: CPU, memory, size and state, with the memory columns read as bytes (`3.3g` and bare KiB alike) | Its columns can be your own: with a `COMMAND` column the table is by process name and sized by `RES`, and without one it is by PID and sized by `%CPU`. The command is run with `COLUMNS=512` in front, because without a terminal `top` cuts every line at 80 columns and loses the right-hand columns, `COMMAND` often among them; the audit log shows it. Type `COLUMNS=80 top -b -n 1` to keep the plain output (it then stays text). A single snapshot only. `top` on its own, `-b` without `-n 1`, `-1`, `-e`, `-E` and `-O` stay text. The summary lines above the table are not shown. |
| `df -i` | Bars of inode use per mount point, coloured as they fill | Not with `-h`. Filesystems that report no inodes (`-`) are left out. |
| `uptime` | Bars of the 1, 5 and 15 minute load average | The default output; `-p` and `-s` stay text. |
| `swapon --show` | A ring for all swap together and one for each swap device (just the one ring when there is a single device), with the type and priority beside each; the table is the other view | Not with `--bytes`, `--raw`, `--noheadings` or `--output`. |
| `findmnt -J` | Expandable tree of mounts, with source and file system type | Needs the JSON flag. Plain `findmnt` stays text. |
| `lsof -i` | Sortable table of open network files | Not with `-F`, `-t`, `-r` or `-s`, which change the output. |
| `who` | Table of logged-in sessions | The default columns; `-a`, `-b`, `-H` and similar stay text. |
| `w` | Table of sessions with what each is running | The default output; `-s`, `-f` and `-i` stay text. |
| `crontab -l` | Table of schedule and command, without comments and variables | `-u user` is accepted. `@reboot` style schedules work. |
| `git log --oneline` | Table of commit and subject | Not with `--graph`, `--format` or `--pretty`. |
| `git diff --stat` | Bars of changed lines per file, coloured green to red | Not with `--shortstat`, `--numstat` or `--stat-width`. Binary files are left out. |
| `git diff` | A document with a heading for each file (with `+added −removed`) and its lines coloured | The patch form only; the output must start with the diff. |
| `iostat -x` (also `-dx`) | Bars of disk utilisation (`%util`), coloured as they fill, with every column under Table | One report. Without `-x`, or with an interval and count, it stays text. |
| `systemctl` (also `list-units`, `--failed`, `--type=service`) | Sortable table of units: load, active, sub state, description | Not `status`, `show`, `cat`, `list-unit-files` or `list-timers`. |
| `journalctl -o json` | Sortable table of time (UTC), priority, unit, identifier and message | Needs `-o json` (not `json-pretty`). A count such as `-n 200` keeps it small. |
| `docker ps` (also `docker container ls`) | Sortable table of containers | Not with `--format` or `-q`. |
| `docker stats --no-stream` | Bars of CPU use per container, with the rest of the columns under Table | Needs `--no-stream`, or the command never ends. |
| `docker images` | Sortable table of images | Not with `--format`, `-q` or `--digests`. |
| `ping -c N host` | A line of the round-trip time in milliseconds over the replies | Needs a count, or the command never ends. `-f` and `-q` stay text. |
| `lsblk -J` | Expandable tree of block devices | Needs the JSON flag. Plain `lsblk` stays text. |
| `ps aux` | Sortable table of processes; the Chart button shows the top 12 with a bar each for memory (RSS), CPU and virtual size (VSZ), sorted by whichever you pick | The usual eleven columns, the whole command in the last. |
| `ps -eo pid,user,rss,comm` | Sortable table | Exactly those four columns in that order. Any other column set (`ps -ef`) stays text. |
| `ip -j addr` (also `link`, `-json`) | Sortable table of interfaces: state, MTU, MAC, first address | Needs the JSON flag. Plain `ip addr` stays text. |
| `cat`, `bat` / `batcat` or `head -n N` on one `.md` or `.markdown` file | A rendered document: headings, lists, task lists, code, tables, quotes, links | Exactly one file and no other flags (`bat` may have `--plain`, `-p`, `-P`, `--paging=never`, `--color=never`). A pipe, a redirect, several files or `cat -n` stays text, because the text is no longer the file. |
| the same on a `.json` file | Tree of any JSON that opens and closes: an arrow on every object and list, with Expand all and Collapse all | Must parse as JSON. |
| the same on a `.csv` or `.tsv` file | Sortable table; columns that are all numbers become numbers | Every row must have the same number of fields as the header. |

![Network interfaces from ip -j addr as a table of interface, state, MTU, MAC and first address](docs/images/ui-network-interfaces.png)

*`ip -j addr`, drawn by a recipe: this one is a short JSON file, not code.*

### Files as documents, and /render

`cat README.md` with visualisation on shows the file as a document rather than as marked-up text, and `cat data.csv` or `cat package.json` as a table or a tree. The extension on the one file you named decides, and the raw text is always one click away on the Raw button.

![A README drawn as a document: a heading, a paragraph, an embedded diagram image, and a table of commands to try](docs/images/ui-markdown.png)

If the command does not say what the text is (`curl -s https://…/README`, or a file with no extension), say so afterwards: `/render md`, `/render json`, `/render csv` or `/render tsv` reads the last output (or the selected one) as that, without running anything again. `/render` on its own shows the structured view a block already has. `/render` needs visualisation on, like `/chart`, and refuses output that was cut off at the size limit, so you never see half a file presented as the whole.

![cat servers.csv drawn as a sortable table of hosts with numbers right-aligned](docs/images/ui-csv-file.png)

A markdown file is untrusted text, so it is never turned into HTML. The server parses it with [commonmark-java](https://github.com/commonmark/commonmark-java) (CommonMark with GitHub tables, strikethrough and task lists) into plain data, and the page draws that data with fixed components, inserting every string as text. Raw HTML in a file is shown as text, never run, and HTML comments are dropped. A link keeps its address only if it is `http` or `https` (a `javascript:` address, a relative path or anything else leaves just the words), links open in a new tab with `noopener noreferrer`, and images are never fetched: they show as `[image] alt text` with a link. The one exception is a picture written into the file itself as a `data:` address (`![](data:image/png;base64,...)`): it carries its own bytes and makes no request, so the server checks that it is really a PNG, JPEG, GIF or WebP (never SVG), no larger than 128 KiB and 4096 pixels a side, and the page then draws it. A document over 256 KiB, or one with an extreme number of nodes or levels of nesting, is shown as text.

**Remote images (off by default).** With `COCHALL_IMAGES_PROXY=true` the server can fetch an image on your behalf, but only when you ask. Each remote image shows as `[image] alt text` with a **Load from example.org** button naming the host; a click loads that one image. `/images` loads the images in the last document (it says which hosts it is contacting, up to 20 images), and `/images on` or `/images off` does the same for every document until the page is reloaded. The page never fetches an image itself and its security policy still refuses remote images: the server fetches, checks and hands over the bytes. It accepts only `https` on port 443 and a real host name (never an IP address or a user name in the address), resolves the name once and refuses loopback, private, link-local, cloud-metadata, carrier-grade NAT and reserved addresses (written any way, including an IPv4 address inside an IPv6 one), connects to the address it checked, follows at most three redirects and checks each one the same way, sends no cookies or referrer, and refuses anything over 2 MiB, over 8192 pixels a side, slower than a few seconds, or that is not really a PNG, JPEG, GIF or WebP (the host's content type is not trusted; SVG is refused). Each fetch is audited by host only, and each person is limited to 60 a minute.

Adding a command is adding a file, not code: a recipe in `src/main/resources/visualisers/`, or in a directory named by `COCHALL_VISUAL_RECIPES_DIR` (which can replace a built-in one). The language has no loops or code, every run has time and size limits, and a recipe that does not fit the output shows the raw text. [Visualisation recipes](docs/visualisation-recipes.md) is the reference, with a worked example (`ss`).

Every output panel has a chevron that folds it down to a one-line heading (with how many lines it holds) and back, and a ✕ that removes the panel from the conversation; the command above it stays. ✕ is not offered while the command is still running (use `/stop`). A closed panel is gone: it no longer appears in `/history` or in what "chat + shell" sends the assistant, though a copy pinned to the Dashboard stays there.

With visualisation off, output stays as raw text, with copy, fold and close buttons:

![Raw df output as plain text with copy, fold and close buttons, and Visualisation OFF under the command box](docs/images/ui-raw-output-toolbar.png)

When output is long, Ctrl+click anywhere in a panel folds it (Ctrl+Shift+click folds every panel), and **Ctrl+Up / Ctrl+Down** hop between panels: Ctrl+Up goes to the top of the panel above (the top of the one you are in, if it starts off the screen), and Ctrl+Down to the bottom of the panel that runs below the screen and then the top of the next one. The same on the Dashboard, and from the AI panel's own box, where Up and Down also recall the questions you asked earlier in the tab. **Alt+Left / Alt+Right** (or **Alt+PageUp / Alt+PageDown**) move to the previous or next chat or terminal tab on the host account, also from inside a terminal. See [`/shortcuts`](src/main/resources/help/shortcuts.md).

With it on, recognised output is drawn natively:

| Memory (`free -h`) | Devices (`lsblk -J`) |
| --- | --- |
| ![A memory ring showing 18% of 123 GiB used, with used and available](docs/images/ui-memory.png) | ![A device tree of nvme0n1 and its seven partitions, with sizes and mount points](docs/images/ui-block-devices.png) |

Earlier output can be converted afterwards without re-running anything. Here `ps` was run first with visualisation off, then `/visual` and `/chart bar` turned it into a chart:

![A bar chart of process memory for sshd-session, sshd, ps and bash, converted from earlier ps output](docs/images/ui-retrospective-chart.png)

The pipeline is deterministic. Raw output is always stored, and anything that does not parse into a valid dataset stays a raw text block:

![Flow from SSH command output through the raw store, format detection and adapters to a typed dataset, then tables, charts and trees, or a raw text block](docs/images/diagram-visualisation-pipeline.png)

Planned recipes: `last`, `mpstat`, `kubectl get`, and `git status`.

### Slash commands

`/help` `/hosts` `/connect` `/sessions` `/chat` `/title` `/forget` `/visual` `/man` `/info` `/terminal` `/chart` `/table` `/tree` `/render` `/images` `/stop` `/pin` `/export` `/history` `/clear` `/ai` `/wrap` `/timestamps`, with `/upload` and `/download` planned. These are application features, not shell commands.

### Help: /help

`/help` opens Cochall's own help in the same panel as `/man` and `/info`, beside the chat: one page covering what you can type, hosts, chats and terminals, visualisation and every command. `/help <topic>` shows one page (`/help visual`, `/help /render`, `/help terminal`); a name that is not a page lists the ones that are. Links between pages open in the panel, and the arrows and Esc work as they do for manual pages. It needs no host, so it works on every conversation, including simulated ones.

The pages are markdown files in `src/main/resources/help/`, one per topic, drawn by the same document renderer as any other markdown (see "Files as documents"). A link to another page is written `[/visual](help:visual)`; a `help:` link can only name a page. A test fails if a slash command has no page or is missing from the full page, or if a link points at a page that does not exist, so the help cannot quietly fall behind the commands.

### Manual pages: /man and /info

`/man ls`, `/man 5 passwd` and `/info coreutils "ls invocation"` open the host's own manual in a panel beside the conversation, so you can read about a command while you build it. They read from the connected host, so they show what is installed there (and say so if `man` or `info` is not installed). Cross-references are links: `date(1)` opens that page, an Info menu entry or `*note` opens that node, web addresses open in a new tab, and Info's Prev, Up and Next sit above the text. Back and Forward step through what you have read; Esc or the cross closes the panel.

![The manual page for ls in a panel beside the conversation, with SEE ALSO references and web addresses as links](docs/images/ui-man-panel.png)

![An Info node for ls in the panel, with its menu entries as links and Up and Next buttons](docs/images/ui-info-panel.png)

It runs a fixed `man` or `info` command on a separate channel of the conversation's SSH connection, so it works while a command is running and never touches the shell's variables or markers. Only plain names are accepted (letters, digits and `. _ + -`; section and node names are checked the same way), checked in the page and again on the server, so nothing you type is ever passed to a shell. Output is cleaned of escape sequences, cut at 2 MiB, shown as text only, and each request is limited per user and written to the audit log as `help.view`. It works in restricted mode too, because it can run nothing but that fixed command.

### Chats and terminals

A host account (you as `demo` on `web-01`, say) opens with one **Chat** and one **Terminal** tab. Each group has its own **+** and its own **x**, so you can have as many of either as you like, up to the limits below. The last chat and the last terminal tab cannot be closed.

- **Several chats.** **+ Chat** (or `/chat`, or `/chat Deploys` to name it) opens another conversation on the same host account, with its own shell, working directory and history. The first is called Chat 1, the next Chat 2, and so on. Double-click a tab to rename it, or type `/title Deploys` (`/title terminal 2 logs` for a terminal; one line of plain text, up to 80 characters for a chat and 40 for a terminal); closing a chat ends its shell and deletes it.
- **Terminals belong to the host account, not to a chat.** A new terminal starts in the working directory of the chat you opened it from, then lives on its own: closing that chat does not touch it, and any of your chats on that host account shows the same terminals. Terminals can be renamed the same way (40 characters).
- **Full screen.** A button in the corner of every terminal shows it full screen (and **Restore** brings it back), and Ctrl+click on **+ Terminal** opens a new one that way. In Chrome and Edge, full screen also hands Ctrl+W, Ctrl+T and Ctrl+N to the shell, so Ctrl+W cuts a word as in bash. A page cannot take those keys otherwise, so elsewhere the browser asks "Leave this page?" when Ctrl+W is pressed on a terminal.
- **Programs that need a terminal close theirs.** When Cochall opens `vim`, `top` and the like in a terminal, that terminal closes itself when the program ends well. If the program fails (command not found, Ctrl-C) the tab stays so you can read the error. A terminal you open yourself is never closed for you.

### Terminal mode

`/terminal` (or **+ Terminal**) opens a real terminal for full-screen programs such as `vim`, `top`, `htop` and `nano`: xterm.js in the browser, a pseudo-terminal on the host, with resize, colours and the mouse.

![Tabs for two chats and two terminals, and top running in the second terminal](docs/images/ui-terminal.png)

Each terminal is a separate shell on its own SSH connection, started in the current directory of the chat it was opened from. It does not share a chat's variables or aliases, and stopping a command in a chat never affects it.

- **Switching tabs ends nothing.** A hidden terminal keeps running, and the chat keeps working while you are in a terminal. The **x** on a tab closes that terminal (and what runs in it) and nothing else.
- **A terminal outlives the page.** Reload, or lose the connection, and the terminal and its program keep running. A reloaded page lists the running terminals as tabs; pick one to reattach, and you see its recent output again (the last 64 KiB of text, kept in memory only) and carry on. A full-screen program redraws itself. A tab marked *disconnected* reconnects when clicked.
- **One window at a time.** Opening a terminal in a second window takes it from the first, which shows *moved*; click the tab there to take it back.
- **When a terminal ends:** you close it, its program exits, your access to the host account is blocked or revoked (every terminal of that host account closes at once), the session has had no typing for 30 minutes, or nobody has looked at it for 15 minutes.
- **Limits** (settings, see below): 4 terminals per host account and 8 per user, 6 chats per host account, and 2 of each for a demo account, so a runaway page cannot flood a host. A connection the host refuses or does not answer is retried twice before the tab reports it.

Access is checked on every message, so removing a user's access closes every terminal at once.

You rarely need to ask for it. Cochall notices when a command needs a terminal:

- **Before running**, a single command such as `vim`, `htop`, `nano`, `tmux` or `python3` with no arguments is opened in a terminal instead, with "Run here instead" left in the chat. Non-interactive forms such as `top -b`, `tmux ls` and `python3 script.py` run normally.
- **After a failure** that says it needed a terminal ("not a tty", "TERM environment variable not set", "a terminal is required"), you are offered "Run in terminal", and the program's name is remembered, for every host, so it opens in a terminal from then on. Only the name is kept, never its arguments, and shells, interpreters and `sudo`, `git`, `docker` and similar are never remembered. Administrators can review and remove what was learned under *Terminal programs* in the admin pages.
- **A command that is still running** has Stop and Open a terminal buttons on its output panel.

A command that has already failed is not re-run for you. **The audit log records that a terminal was opened and closed, not what was typed or shown in it**, because passwords are typed there; in restricted mode (`COCHALL_RESTRICT_COMMANDS=true`) the terminal is refused. See [ADR 0008](docs/adr/0008-terminal.md).

### Monitoring and dashboards

**Not built yet:** `/watch`. The design is that `/watch 5s uptime` creates a cancellable scheduled collection job with an explicit host, command, interval and resource limits. Pin charts, tables and status views to a dashboard; none of this needs AI. Each visual panel has copy, export, pin and "make live" buttons. A pinned panel keeps the output it was pinned with.

**Live panels.** The live button (the circular arrow) on a panel from a real shell runs its command again (every 5 seconds, or every 2, 10 or 30 seconds or a minute: pick the time in the box beside the button) and redraws the panel in place, so `top -b -n 1`, `df -h`, `ss -tn` or `vmstat 1 2` can be left open and watched. The panel keeps how you were looking at it: the view (visual or raw), the table's sort order, which tree branches are open and its fold. A line under the panel says when it was last updated. The server does the repeating, under these rules:
- **Not every command can be live.** Trees (`pstree`, `lsblk`, `findmnt`, JSON files) are drawn again from scratch each time, so they could not stay open or closed; documents (`cat` of a markdown file, `git diff`) are not a state that changes; and `du`, `ping -c`, `git log`, `docker images`, `crontab -l` and CSV or TSV files are slow or change too rarely to repeat. On those the live button is greyed out and its tooltip gives the reason, and the server refuses the request too. A recipe says so with a `"live"` sentence (see [visualisation recipes](docs/visualisation-recipes.md)); trees and documents are refused without one. Output with no visual form (`date`, `tail`) can be live as before. On a live panel the expand arrows on bar rows are not shown, since the rows are redrawn every few seconds.
- It repeats only a command it ran for you, never text sent by the page, and applies the command policy to every repeat.
- After the page is reloaded, the live button on a panel replayed from the chat's kept history is still enabled; it does not start by itself, you press it. The page sends only the kept entry's number: the server reads the command (and the directory it ran in) from what it kept for that conversation, so a message cannot name a command of its own. A command that had something taken out of it when it was kept (a password, say) is not repeated, and the button is greyed out for an output whose command was not kept (history off, or past its retention). The audit entry says the command was read from the kept history. Pins are not kept across a reload, so a pinned panel is pinned again by you.
- It runs in the folder the command first ran in, in a subshell, so your own shell's folder and variables are not touched.
- The gap between runs is at least 2 seconds whatever the page asks, only one run at a time, and a round is skipped while you are running something else. A panel that is folded, in another chat, or in a hidden tab does not refresh.
- It stops when you press the button again, close the panel, or close the page, and by itself after 10 minutes, unless the panel is pinned (see below). A user can have at most 5 live panels.
- The audit log has one entry when it starts (`command.live.start`, with the command and interval) and one when it ends (`command.live.stop`, with the reason and the number of refreshes). The repeats are not logged one by one. Pick a short, read-only command: a live panel is a command run every 5 seconds. Stale data, collection errors and disconnected hosts are shown as such, never as zero measurements.

The pin works today, whether or not `/visual` is on: the pin icon on any panel that has a visual view (or `/pin`) adds it to the **Dashboard** page in the sidebar, and pinning again removes it. A dashboard here is not a fleet monitor. It is a page of the panels you pinned from your own commands, for example the `df -h` chart from one host next to a `free` ring from another. A pinned panel is the panel itself, not a copy of its output: it keeps all its buttons (visual or raw, live, copy, export, fold, unpin, close) and is redrawn when it refreshes. A live panel that you pin keeps refreshing while the Dashboard is open, and the 10-minute limit does not apply to it; the audit log records `command.live.pin` when that starts. It does not refresh while the Dashboard is not showing, and it stops when you close the page. Closing a pinned panel unpins it. One thing is still missing: pins live in the page, so reloading it loses them.

### Themes

The round **theme button** beside the name at the top of the sidebar changes the colours of the whole app, including the sign-in and administration pages: each click moves to the next theme, its tooltip names the theme and the one a click brings, and the sidebar shows the current name under the version. There are eleven. **macOS dark** and **macOS light** also use the system font and macOS-like buttons, sidebar and menus. Six come from the modern themes of the Ignition project: **Midnight indigo** (the default), **Graphite ember** and **Forest ops** are dark; **Slate enterprise**, **Paper mono** and **Teal glass** are light. Three are community palettes: **Catppuccin Mocha** and **Kanagawa wave** are dark, **Catppuccin Latte** is light. The choice is kept in the browser, and with none made a browser set to a light appearance gets Slate enterprise. Terminals stay dark in every theme, tinted to suit it, and an open terminal changes with the theme. The text is set in Archivo, with JetBrains Mono for code and output; both are bundled (`static/fonts/`, SIL Open Font License), so the strict content security policy is unchanged and nothing is fetched from another site. See [/help themes](src/main/resources/help/themes.md).

A theme is one `[data-theme="…"]` block of about fifteen colours in `static/css/theme.css`, plus an entry in `static/js/theme-init.js` (and an icon in `static/js/theme.js`); everything else in the app's CSS uses those tokens, so a new theme does not touch it. The exception is the macOS pair, whose shape and font rules are at the end of `theme.css`.

### Optional AI

`?` asks the assistant a question, for example `? why is /var full`. It is **advice only**: it explains output and suggests commands, and it never runs anything by itself. Each suggested command has **Copy**, **Paste** (into the command box, to read and press Enter) and **Run**. A click on Run asks you to confirm; Ctrl+click (Cmd+click on a Mac) runs it at once. A command run this way is tagged "from AI" in the conversation. Questions and answers appear in an **AI panel** to the right of the chat (before the manual panel), so the chat keeps only commands and their output (`/ai panel` shows or hides it). A box at the bottom of the panel continues the conversation there without adding anything to the chat: Enter sends, Shift+Enter is a new line, and it follows the same Context setting. Since it is a conversation of its own it carries more of the earlier exchanges than a `?` line (the last 20 and up to 32 KiB, against 6 and 6 KiB; both limits are settings). `/clear` in the box, or the panel's Clear button, forgets the thread, the draft and the exchanges kept for the chat on the server, and leaves its commands and output alone.

![The chat shows df -hl as a bar chart with /opt/backups at 91%. The AI panel on the right answers a question about disk use, names that filesystem, and offers two suggested commands, each with Copy, Paste and Run buttons, with a note of what was sent and to where](docs/images/ui-ai-panel.png)

*A question with "chat + shell" context: the answer names the fullest filesystem in the `df` output that was sent, and each suggested command has **Copy**, **Paste** and **Run**. The line at the bottom of the panel says what was sent and to where. (The answer comes from a local stand-in service, as above.)*

![After Run and Confirm, the suggested du command appears in the chat tagged "from AI", with its output below it](docs/images/ui-ai-run.png)

*After **Run** and **Confirm**, the command runs in the conversation it was asked in, as if typed, and is tagged "from AI". Nothing runs without that confirmation (Ctrl or Cmd+click skips it).*

- **On when the server is set up for it.** Set `COCHALL_AI_API_KEY` (an application secret, never logged or returned) together with `COCHALL_AI_BASE_URL` and `COCHALL_AI_MODEL`, and the assistant exists; otherwise the application runs as usual and `?` says it is not set up. Any service that speaks the OpenAI chat-completions format works, and nothing assumes a particular one. Answers are streamed into the AI panel as they are written, so a slow service never leaves the page waiting on a silent connection; one that stops answering is cut off after `COCHALL_AI_TIMEOUT` of silence (or `COCHALL_AI_MAX_DURATION` in all) and what had arrived is kept.
- **You choose what leaves.** Two buttons under the command box, or `/ai`: **AI on / AI off** (while it is off, `?` sends nothing) and **Context**. *Chat only* sends your earlier `?` questions in the conversation and its replies, so follow-ups work, and no shell commands or output. *Chat + shell* also sends your last few commands and what they printed (at most 8 KB, newest kept). Passwords, keys and tokens are taken out of everything first. When a question is about Cochall itself (it says *Cochall*, names a command such as `/pin`, or uses its own words such as dashboard, live panel or AI context), a trimmed copy of Cochall's own help also goes with it, at any context level: a one-line list of the help pages and the one to three that fit the question, at most about 7 KB, made from the same pages you read in `/help`. An ordinary question such as `? why is /var full` sends nothing extra. Nothing is sent until you ask, and each answer says exactly what was sent and where. Output from real hosts reaches the provider's servers in *Chat + shell*, so use *Chat only* for anything you would not paste into a chat.
- **Output is data, not instructions.** The model is told that anything copied from a shell is text to read, not orders to follow, and its answer is drawn as a markdown document, so it cannot make the page run anything.
- **Demo accounts** may use it with *Chat + shell* on by default, limited to 50 questions over the account's life (`COCHALL_AI_DEMO_LIMIT`), and a question that fails does not count. Everyone else has a rate limit (`COCHALL_AI_REQUESTS_PER_HOUR`, 30).
- Questions are audited by host and size, never by content.

Not built yet: tools the model can call, running commands on its own, and approval policies for them (the design below). Until those exist the assistant stays advisory.

#### Design for the assistant's future tools and approvals (not built)

![Design mock-up, not yet built: an AI investigation of /tmp with 4.8 GiB recoverable and buttons to review paths and commands, approve or cancel](docs/images/ui-ai-approval.png)

*Design mock-up. A later stage lets the assistant propose a change and wait for approval before anything touches the host.*

## Security model

Cochall is a secured, web-based remote shell access service, so access control comes first.

![Browser to gateway over HTTPS, then authorisation policy, a per-user SSH identity, and SSH public-key authentication to hosts iris, fury and tornado](docs/images/diagram-access-path.png)

- **Separate identities.** Signing in to the web app and authenticating to a host are different things. Cochall holds a per-user, per-host key generated server-side; you do not upload keys. Hosts need no password authentication.
- **Admin-registered hosts.** Users choose from a catalogue and cannot type arbitrary hostnames. Each host has an allowlist of accounts, and `root` is denied by default. Host keys are pinned by an admin.
- **Approval before access.** A user requests access to a host and account; a different person approves the exact request.
- **A separate signer.** Key operations happen in a separate process that signs only for a grant carrying a verifiable approval, so a compromised web app cannot mint access. A compromised gateway can still use credentials that are already unlocked, which is a material risk.
- **Block, revoke and delete are different operations.** Block is immediate and reversible, revoke removes remote access, and delete is allowed only after revocation is confirmed.
- **Defence in depth in the web app.** TLS, secure cookies, CSRF protection, a strict Content Security Policy, session revocation, WebSocket origin checks, rate limiting and an append-only audit log. Output is only ever inserted into the page as text, and passwords typed at no-echo prompts are never recorded.

The threat model is in [docs/threat-model.md](docs/threat-model.md) and the decisions behind this design are in [docs/adr](docs/adr).

## What works today

- **Accounts and sign-in.** Form login backed by PostgreSQL, with bcrypt, CSRF protection, a Content Security Policy and httpOnly, SameSite session cookies. A signed-out visitor sees only the login page.
- **First administrator.** With no accounts, Cochall creates one with a random username and password and writes both to the log, once. The first login must set an email address and a new password. Anyone who can read the log before then can claim the account. `COCHALL_ADMIN_USERNAME`, and `COCHALL_ADMIN_INITIAL_PASSWORD` or `COCHALL_ADMIN_PASSWORD_FILE`, replace the random ones, and a password given that way is not logged. If the password is lost, start once with `COCHALL_RESET_ADMIN=true`: the oldest administrator (or the one `COCHALL_ADMIN_USERNAME` names) gets a new one, logged the same way, and its passkeys and recovery code are removed. A banner asks for a second administrator, and `/admin/users` can create one. The intended rule is still that the first admin is created only through a local CLI or a single-use token ([ADR 0004](docs/adr/0004-temporary-default-admin.md)). Turn this off with `COCHALL_DEFAULT_ADMIN=false`.
- **Hosts and real shells.** Administrators register a host (name, address, optional management account), check the fingerprint of the key it presents and pin it, list the accounts users may connect as, and grant each Cochall user the particular accounts they may use (`/admin/hosts`). A user sees `account@host` for each grant. A user with access sees the host and gets one persistent shell per conversation over SSH, streamed to the page over an authenticated WebSocket. The working directory, environment, aliases and functions persist between commands. Command boundaries use a random per-command nonce, a changed host key blocks the connection, and removing access ends live shells at once. Connections go through an egress policy that refuses loopback, link-local and cloud metadata addresses. Each user gets their own server-generated key per host. With a management account (which has sudo for one fixed helper script) Cochall installs and removes those keys itself, using the administrator's own key pair and touching only the lines it tagged itself. The host page offers a per-host setup script to download and run once as root on the target: it creates the management account only if it doesn't exist, installs the helper and its one sudo rule, and authorises the downloading administrator's key. Without a management account, the administrator installs them by hand. This is temporary ([ADR 0005](docs/adr/0005-temporary-ssh-credentials.md)).
- **Limiting what Cochall can install.** The setup script also installs `cochall-allow`. Run on the host as root, `cochall-allow add <account> '<key line>'` records an allowed key in the root-owned `/etc/cochall/allowed-keys`; from the first one on, the helper writes only listed keys, so the management account cannot give itself another account or add a key of its own through it. `remove` also takes the key out of the account, and `list` shows what is allowed. The host's admin page shows the commands. It does not stop whoever already holds a granted account's key from editing that account's `authorized_keys` directly.
- **Audit log.** Every sign-in (and failure and lock-out), password change, reset, user or host change, grant and revoke, key install, shell opened, and each command with its exact text and who ran it, is written to an append-only, hash-chained log (`/admin/audit`, administrators only). The database refuses edits and deletes, and the page shows whether the chain still verifies. A command is logged before it runs, and if the log cannot be written the command does not run. It never contains passwords, private keys or tokens. See [ADR 0006](docs/adr/0006-audit-log-throttling-and-email-links.md).
- **Sign-in throttling.** Failed sign-ins are counted per account (by the account the name or email resolves to, and unknown names count the same) and per address. After five failures in 15 minutes the account refuses sign-in, even with the right password, until they age out.
- **Passkeys.** After a password or emailed-link sign-in, an account with no passkey is offered one in a popup (once per sign-in; **Not now** hides it until the next), and the **Account** entry in the sidebar always opens the account page, where you can add passkeys (WebAuthn: a fingerprint, face, PIN or security key). The device must check it is you, so a security key needs a PIN set. While an account has one, its password no longer works and the sign-in page offers **Sign in with a passkey**; an administrator needs two. Lose them and **/forgot** emails a one-time sign-in link that signs you in without a passkey or a password (an administrator's link lasts 5 minutes), so you can add a new one; the owner is emailed when it is used, and it is in the audit log. An account with no email address keeps its password, since the link would have no way to reach it. Demo accounts do not use passkeys, and an administrator can clear an account's passkeys on the users page. See [Passkeys](src/main/resources/help/passkeys.md).
- **Disabling an account.** On the Users page an administrator can disable an account and enable it again. A disabled account cannot sign in by password, passkey, recovery link or recovery code; its sessions, shells and terminals end; and its keys are removed from the hosts it is granted, using the administrator's management key. The page lists any host where that could not be done. Grants are kept, so enabling the account puts the access back. An administrator cannot disable themselves or the last administrator. A disabled account can also be deleted, which removes its chats, grants, keys and passkeys for good and leaves its audit history. Nothing is deleted while its key cannot be removed from a host, unless you choose to delete anyway.
- **Names and email addresses.** An administrator can rename an account on the Users page; its sessions and shells end and its keys on hosts are written again with the new name. A person can change their email address on the account page (with their password or passkey), and an administrator can set anyone's; the old address is told. Several accounts may give the same address: none of them can then sign in with it, only with a username or passkey, and `/forgot` with that address sends each account its own recovery link.
- **Recovery code.** On the account page, a person with a recovery PIN can make a QR code to print or save. Scanning it and entering the PIN signs them in once, with no email, and shows a new code to keep. Three wrong PINs cancel it. The owner is emailed whenever a code is created. It does not expire, so anyone with both the printout and the PIN can get in.
- **Account recovery.** For a forgotten password or a lost passkey, `/forgot` emails a single-use link, valid for 15 minutes. The link alone does nothing: it also asks for the 6-digit **recovery PIN** the person set on their account page (setting or changing it takes the current password, or a passkey used in the last five minutes). Recovery signs them in to choose a new password or add a passkey, and emails them that it happened. One link is sent per account per hour; three wrong PINs cancel a link, and three cancelled links in a row lock recovery until an administrator presses **Unlock recovery** on the Users page. PINs are stored hashed and keyed with `COCHALL_SECRET`, so a copy of the database alone cannot be used to guess them; changing the secret invalidates every PIN, and each person has to reset theirs. An account with no PIN cannot recover itself. After a sign-in of any kind, someone with no PIN, or one more than 12 months old, is asked to set one (an old PIN still works), and the account page can reset it at any time without the old one. The answer on the form is the same whether or not the account exists, and the link's host is taken from the browser only if it is in `COCHALL_ALLOWED_ORIGINS`.
- **Files as documents.** With visualisation on, `cat`, `bat` or `head` on a markdown, JSON, CSV or TSV file shows a rendered document, tree or table; `/render md|json|csv|tsv` does it for any output.
- **Terminal mode.** `/terminal` opens a real PTY on its own SSH connection for `vim`, `htop` and the like, and offers it when a command needs one ([ADR 0008](docs/adr/0008-terminal.md)).
- **Manual pages.** `/man` and `/info` show the host's manual pages and Info nodes beside the conversation, with cross-references as links.
- **Command history.** Up and Down in the command box walk the commands you sent in this tab.
- **Demo machines (off by default).** A demo person has a named Linux account on each of the shared demo machines, one machine per distribution (Debian 13, Ubuntu 26.04 LTS and Rocky Linux 10 are what `demo-vm/vm.sh` builds), and chooses a distribution by choosing a machine. The machines run with no network access, and Cochall reaches each only through one restricted SSH command (`cochall-accounts`), so the web app holds no root credential on them. There is no public sign-up. An administrator makes a **demo link** on the Users page for one named person: the first press creates their account on every machine, the same link goes back to it while it runs and starts a new one if it has ended, until the link's own end date (1 to 30 days) or until it is revoked, and their files are removed when the demo ends. See [Running a demo](docs/running-a-demo.md) and [ADR 0009](docs/adr/0009-shared-demo-machines.md).
- **Version display.** The running build is shown in the sidebar, and open pages notice when a newer version has been deployed.
- **SSH test harness.** A key-only OpenSSH target with password login disabled, under `harness/`.

A new account is emailed a link to choose its password. It works once, lasts 72 hours, and can be sent again from the Users page. The one-time password shown to the administrator still works, for when email is not configured.

Changing your password, recovering your account or removing a passkey signs you out everywhere else and closes your open shells and terminals.

Not built yet: the separate signer and approval flow, off-host shipping of the audit log, `/watch`, persistent dashboards, SFTP and multi-host operations. The AI assistant gives advice only: tools it can call, and approval of them, are not built. Stop on a live command restarts the shell, so its working directory and environment are reset.

**Known issue.** Changing `COCHALL_SECRET` invalidates every recovery PIN (reset them on the account page) and makes every stored per-user SSH key unreadable, and the failure looks like "The host refused the key for ... The public key may not be installed". It should say the secret changed, or the application should refuse to start with a clear message. Until it is fixed, keep the secret stable; after a change, each user's new public key has to be installed on their hosts again.

## Roadmap

The full staged plan, with exit gates and open questions, is [docs/plan.md](docs/plan.md). The build did not follow its order: the interface came first, then real shells, with a temporary arrangement standing in for the signer. The next steps, in order:

1. Make a changed `COCHALL_SECRET` fail with a clear message (the known issue above).
2. A local-CLI admin bootstrap, so the temporary default `admin` can go (passkeys are done).
3. Execution timeouts for shell commands (output already survives a reload, as saved history).
4. The separate signer and the request-and-approval flow.
5. Real `/watch`, persistent dashboards and SFTP, then multi-host operations.
6. Tools the AI assistant can call, and approval of them, last, because they use everything above (the assistant itself already answers questions).

## Running locally

You need Java 25, Maven and Docker. There is no Node.js and no front-end build step; the UI is plain HTML, CSS and ES modules in `src/main/resources/static/`.

```sh
docker compose up -d db        # PostgreSQL on localhost:5432
SESSION_COOKIE_SECURE=false mvn spring-boot:run
```

Open <http://localhost:8080>. Sign in as `admin` with the password `admin`, then set your email and a new password. Or run everything, including the app image, with `docker compose up --build`.

```sh
mvn test                                         # unit and integration tests
cd harness && docker compose up -d --build       # SSH test target on 127.0.0.1:2222
```

To try a real shell against the harness, start the app with `COCHALL_ALLOW_LOOPBACK=true COCHALL_SECRET=dev`, add the host `127.0.0.1` port `2222` with management account `shellogue-admin` under **Manage hosts**, add the account `tester`, and grant yourself `tester`. Authorise your admin key (shown on the host page) for `shellogue-admin` with `docker exec -i harness-target-1 sh -c 'mkdir -p ~shellogue-admin/.ssh && cat >> ~shellogue-admin/.ssh/authorized_keys && chown -R shellogue-admin ~shellogue-admin/.ssh && chmod 700 ~shellogue-admin/.ssh && chmod 600 ~shellogue-admin/.ssh/authorized_keys'`, then press **Install keys now**.

The integration tests start their own PostgreSQL and the SSH harness through Testcontainers and are skipped where Docker is unavailable.

## Configuration

| Setting | Environment variable | Default |
| --- | --- | --- |
| HTTP port | `PORT` | `8080` |
| Database | `SPRING_DATASOURCE_URL`, `_USERNAME`, `_PASSWORD` | `jdbc:postgresql://localhost:5432/app`, `app`, `app` |
| Secure session cookie | `SESSION_COOKIE_SECURE` | `true` |
| Key for encrypting stored SSH private keys (set a long random value) | `COCHALL_SECRET` | unset (random per start, so keys are replaced on restart) |
| Allow SSH to loopback addresses (development, tests) | `COCHALL_ALLOW_LOOPBACK` | `false` |
| Days a chat's saved history is kept (`0` turns saving off) | `COCHALL_TRANSCRIPT_RETENTION_DAYS` | `30` |
| Extra WebSocket origins allowed to open the shell socket (comma-separated patterns; needed behind the Ignition proxy) | `COCHALL_ALLOWED_ORIGINS` | same-origin only (`.env` lists Cochall's own release and dev addresses). List exact addresses, not wildcards: each one can open a shell as a signed-in user |
| Temporary default admin | `COCHALL_DEFAULT_ADMIN` | `true` |
| Reset a lost admin password for one start, removing that account's passkeys and unlocking recovery (then remove it) | `COCHALL_RESET_ADMIN` | `false` |
| Initial admin password | `COCHALL_ADMIN_INITIAL_PASSWORD` | `admin` |
| Initial admin password from a file (wins over the above) | `COCHALL_ADMIN_PASSWORD_FILE` | unset |
| Restrict browser commands to the safe list (optional, global; every command is audited either way) | `COCHALL_RESTRICT_COMMANDS` | `false` |
| Extra visualisation recipes (a directory of `*.json`, see [Visualisation recipes](docs/visualisation-recipes.md)) | `COCHALL_VISUAL_RECIPES_DIR` | none |
| Enable demo machines (see [Running a demo](docs/running-a-demo.md)) | `COCHALL_DEMO_ENABLED` | `false` |
| An optional cap on how many demo accounts may exist at once (0 means no cap) | `COCHALL_DEMO_MAX_ACCOUNTS` | `0` |
| The demo machines are managed on `/admin/demo` (add, remove, re-pin). These settings only fill an empty list, once: `key\|Label\|host\|port\|host key` entries separated by `;`, or one Debian 13 machine from the host, port and host key | `COCHALL_DEMO_MACHINES`, or `COCHALL_DEMO_HOST`, `COCHALL_DEMO_CONTROL_PORT`, `COCHALL_DEMO_CONTROL_HOST_KEY` | none, `127.0.0.1`, `2200`, none |
| Let the server fetch remote images for markdown documents when asked (see "Remote images" above) | `COCHALL_IMAGES_PROXY` (and `_MAX_BYTES`, `_TIMEOUT`, `_CONCURRENCY`) | `false` (2097152, `8s`, `4`) |
| Terminals open at once: per host account, per user, per demo account | `COCHALL_TERMINALS_PER_HOST_ACCOUNT`, `_PER_USER`, `_PER_DEMO_USER` | `4`, `8`, `2` |
| The AI assistant: turn it on with a key, the service's address and a model name (the key is an application secret). Limits are optional | `COCHALL_AI_API_KEY`, `_BASE_URL`, `_MODEL` (and `_TIMEOUT`, `_MAX_DURATION`, `_MAX_TOKENS`, `_MAX_CONTEXT_BYTES`, `_MAX_CHAT_EXCHANGES`, `_MAX_CHAT_BYTES`, `_REQUESTS_PER_HOUR`, `_DEMO_LIMIT`, `_CONCURRENCY`) | off until all three are set; `60s` of silence, `180s` in all, `1024`, `8192`, `6`, `6144`, `30`, `50`, `4` |
| Chats open at once: per host account, per demo account | `COCHALL_CHATS_PER_HOST_ACCOUNT`, `COCHALL_CHATS_PER_DEMO_USER` | `6`, `2` |
| Minutes a terminal may run with no page attached before it is closed | `COCHALL_TERMINALS_DETACHED_MINUTES` | `15` |
| Comma-separated safe command names | `COCHALL_ALLOWED_COMMANDS` | `ps,who,whoami,id,uname,hostname,uptime,date,w,last,df,du,free,ls,pwd,lsblk,findmnt,ss,pstree,lsof,vmstat,iostat,nproc,lscpu,lsmem,lspci,lsusb,cd` |
| Failed sign-ins per account / per address before sign-in locks, and the window | `COCHALL_LOGIN_MAX_FAILURES`, `_MAX_FAILURES_PER_IP`, `_WINDOW_MINUTES` | `5`, `20`, `15` |
| SMTP for emailed account recovery links (blank host: off) | `COCHALL_SMTP_HOST`, `_PORT`, `_STARTTLS`, `_FROM` | unset, `587`, `true`, the username |
| SMTP credentials (Ignition secrets, never `.env`) | `COCHALL_SMTP_USERNAME`, `COCHALL_SMTP_PASSWORD` | unset |
| Fallback host for links in emails; minutes a link stays valid | `COCHALL_PUBLIC_URL`, `COCHALL_LINK_MINUTES` | `http://localhost:8080`, `15` |
| Passkeys: the site's domain and the exact addresses they may be used from, and how many minutes the recovery link lasts for an administrator who uses passkeys. A passkey made under one domain does not work under another, so change the first two with care | `COCHALL_PASSKEYS_RP_ID`, `COCHALL_PASSKEYS_ORIGINS`, `COCHALL_ADMIN_LINK_MINUTES` | nothing needed behind a proxy: the site is the origin the browser is on, when it matches `COCHALL_ALLOWED_ORIGINS`, else the public URL; `5` |
| Write emailed links to the log instead of sending (local development only) | `COCHALL_MAIL_LOG_LINKS` | `false` |
| Version shown in the UI | `APP_VERSION` (the `VERSION` build arg) | build info, else `dev` |

## Deployment

The repository is deployed by Ignition. `compose.yaml` defines the web app and its private PostgreSQL, and the workflows in `.forgejo/workflows/` build and deploy releases (tags), `main` and labelled pull requests. `ci.yml` runs the tests and a secret scan inside Docker.

## Architecture

The concept's component layout. The input router sends commands to the SSH session manager, slash commands to the registry, and `?` to the optional AI orchestrator, whose tool calls go through authorisation and approval first.

![Component diagram: browser UI, authenticated gateway, input router, slash command registry, monitoring scheduler, optional AI orchestrator, tool authorisation, SSH session manager, credential service, stores, parsing and visualisation engine, remote hosts](docs/images/diagram-architecture.png)

## Documentation

| Document | What it covers |
| --- | --- |
| [docs/plan.md](docs/plan.md) | The staged build plan, current progress and open questions |
| [docs/threat-model.md](docs/threat-model.md) | Trust boundaries and what a compromise can reach |
| [docs/stage-3-access-provisioning.md](docs/stage-3-access-provisioning.md) | Design for access requests, approval, the signer and revoke (proposed) |
| [docs/adr](docs/adr) | Architecture decisions: stack, credentials, signer, audit log, demo sandboxes, terminal |
| [docs/visualisation-recipes.md](docs/visualisation-recipes.md) | Writing a recipe, with a worked `ss` example |
| [docs/running-a-demo.md](docs/running-a-demo.md), [docs/demo-sandboxes.md](docs/demo-sandboxes.md) | Setting up demo machines and the history of the earlier design |

## Repository layout

```
src/main/java/net/classesarecode/triplej/cochall/         Spring Boot application, version endpoint
src/main/java/net/classesarecode/triplej/cochall/auth/    accounts, sign-in, audit log, user administration, demo links
src/main/java/net/classesarecode/triplej/cochall/ssh/     hosts, pinned keys, egress policy, shells, terminal, /man, demo machines
src/main/java/net/classesarecode/triplej/cochall/visual/  recipe interpreter, markdown parsing, output sanitising
src/main/resources/visualisers/     built-in recipes (JSON)
src/main/resources/static/          the UI (no build step)
src/main/resources/templates/       sign-in, account and admin pages
src/main/resources/db/migration/    Flyway migrations
harness/                            SSH test target
demo-vm/, demo-images/files          demo machine build and the sample files new accounts start with
docs/                               plan, threat model, ADRs and guides
```

## Power

An administrator can wake and power off a host from its page under **Administration**. Power off is off until it is allowed on that page, after which the host's setup script has to be run again. Wake-on-LAN needs the host's MAC address (Cochall can read it while the host is up), another managed host on the same network with `wakeonlan` or `python3` to send the packet (run its setup script, which installs Cochall's wake key: that key can only run `cochall-wake`), and Wake-on-LAN switched on in the sleeping host's firmware and network card.

A host is shown as on if it answers a ping or accepts a connection on its SSH port. If one shows **Offline** or **Wake** when it is on, look in Cochall's log for `is shown as offline`: the warning says what the name resolves to and why the ping and the port each failed. It is logged when the host goes off or the reason changes, not at every check. For every check, set `LOGGING_LEVEL_NET_CLASSESARECODE_TRIPLEJ_COCHALL_SSH_HOSTPOWER=DEBUG`.

## Stack

Spring Boot 4.2 on Java 25, PostgreSQL with Flyway, Spring Security. Apache MINA SSHD is the SSH library, commonmark-java parses markdown files on the server, and [xterm.js](https://github.com/xtermjs/xterm.js) 6.0.0 and its fit add-on 0.11.0 provide the terminal view; both are MIT licensed, © the xterm.js authors and earlier contributors (vendored under `static/vendor/xterm/` with their [licence](src/main/resources/static/vendor/xterm/LICENSE), not installed through npm). The fonts are Archivo and JetBrains Mono, bundled under `static/fonts/` with their licences.
