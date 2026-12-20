# Running a demo

Cochall can give each demo user a throwaway Debian 13, Ubuntu 24.04 or Rocky Linux 9 machine. This page builds the sandbox VM on a
development machine and turns the feature on. The design and its reasons are in
[demo-sandboxes.md](demo-sandboxes.md) and [ADR 0007](adr/0007-demo-sandboxes.md).

## What you get

```
browser ──► Cochall ──ssh (one forced command)──► sandbox VM ──► rootless Podman ──► demo containers
                │                                                                          ▲
                └────────────── ordinary SSH to the container's published port ────────────┘
```

- The VM is a Debian 13 guest with rootless Podman, built by `demo-vm/vm.sh`. On a development machine it is plain
  QEMU/KVM with user-mode networking (`restrict=yes`): **the guest can reach nothing**, not the internet and not your
  LAN. Only `127.0.0.1` on the host reaches it (SSH on 2200, sandboxes on 22000 to 22039).
- Cochall holds **no container runtime credential**. It holds one SSH key, and the VM lets that key run only
  `/usr/local/bin/shellogue-sandbox`, which validates its arguments, takes images from its own table and always applies
  the hardened options. Nothing a compromised web app sends can choose a container option.
- Each container has 256 MB of memory, half a CPU, 128 processes, no capabilities beyond what sshd and sudo need, tmpfs
  `/tmp`, home, `/srv/data`, `/var/log` and `/opt/backups`, its own user-namespace range, and no network access. At most 20 run at once. They are removed after
  30 idle minutes (Cochall) and 4 hours (the VM's own timer), whichever comes first.

## Build and start the VM

You need `qemu-system-x86_64`, `qemu-img`, `cloud-localds` (package `cloud-image-utils`), `ssh`, `curl`, access to
`/dev/kvm`, and Docker or Podman to build the images. No libvirt and no root.

```
demo-vm/vm.sh build          # downloads Debian 13 once, installs Podman; the only time the guest has network access
demo-vm/vm.sh start          # boots it with no network access for the guest
demo-vm/vm.sh load-images    # builds shellogue-demo:debian13, :ubuntu24 and :rocky9 here and copies them into the VM
demo-vm/vm.sh update         # after changing demo-vm/shellogue-sandbox: installs this checkout's wrapper in the running VM
```

Everything lives in `~/.local/share/cochall-demo-vm` (override with `COCHALL_VM_DIR`). `vm.sh status`, `stop`, `ssh`
and `destroy` do what they say.

**Changing the wrapper without a rebuild.** The wrapper (`/usr/local/bin/shellogue-sandbox`) is owned by root, and the
`sandbox` account has no general sudo. `vm.sh update` pipes the new wrapper to `/usr/local/sbin/shellogue-install-wrapper`,
the one command the `sandbox` account may run as root (a sudoers rule for exactly that program, with no arguments). The
program reads the script from standard input, refuses it unless it is under 64 KiB, starts with `#!/usr/bin/env bash` and
passes `bash -n`, and replaces the old wrapper in one step. Only the operator key in `$STATE` can do this: Cochall's
control key is restricted to the wrapper and cannot run sudo. `update` then compares checksums. Containers that are already
running keep the options they were created with, so press Reset on a demo machine (or wait for the reaper) to see a
change to the mounts. Images are separate: `vm.sh load-images`. A VM built before this existed has no installer; rebuild it
once. Adding a distribution or changing the limits in `/etc/shellogue-sandbox.conf` still needs a rebuild.

**The VM's SSH host key is stable.** It is generated once, on this machine (`$STATE/host_ed25519`, kept by `destroy`), and
put into every VM `vm.sh build` makes, so rebuilding does not change what Cochall pins. A VM built before this has a
random key of its own; the first rebuild changes it once, and after that it stays the same. To start again with a new
key, delete the two `host_ed25519` files and rebuild, then update `SHELLOGUE_DEMO_CONTROL_HOST_KEY`.

## Turn it on

1. Start Cochall with the feature enabled and loopback allowed (development only; the egress policy blocks loopback
   by default):

   ```
   SHELLOGUE_DEMO_ENABLED=true \
   SHELLOGUE_ALLOW_LOOPBACK=true \
   SHELLOGUE_DEMO_CONTROL_HOST_KEY="$(demo-vm/vm.sh host-key)" \
   mvn spring-boot:run
   ```

2. Sign in as an administrator and open `/admin/demo`. It shows Cochall's control key and the exact command that
   installs it, restricted to the one wrapper command:

   ```
   demo-vm/vm.sh authorize-control 'ssh-ed25519 AAAA…'
   ```

3. Create a **demo user** at `/admin/users` (tick "Demo user"). Sign in as them: the sidebar offers the demo machines.
   Clicking one creates the sandbox in a few seconds and opens a shell on it. "Reset" throws it away and starts afresh.

A demo user can use nothing but demo sandboxes, and an administrator cannot grant them anything else or be one. Sandbox
hosts are created and granted only by the demo service, never through the add-host pages, and are not listed there.

**As many demo accounts as you like, 20 machines at a time.** Accounts cost almost nothing; the limit is the sandbox cap on
the VM (20 by default). A demo user picks a distribution and gets a machine in a few seconds. If all are in use, picking one shows "We are at
capacity. Please wait: we will connect you as soon as a machine is free" and their place in the queue, and are connected
automatically when it is their turn. The queue is first come first served; only the person at the front tries for a
machine, and anyone who closes the tab drops out after 30 seconds so they never hold up the rest. Machines come free as
idle sandboxes are removed (30 minutes by default). `/admin/demo` shows how many are waiting. The queue is kept in
memory, so it assumes one Cochall instance and is emptied by a restart (people simply ask again).

## Demo links to send to anyone

An administrator can make a link on the Users page (Demo links) and send it however they like. It needs `SHELLOGUE_DEMO_ENABLED=true` and the shared demo machine. There is no public "try a demo" page: the only way in is a link an administrator makes, and every link is for a named person, so a username is required when making one.

- **One person per link.** The first press of "Start my demo" (opening the link only shows the button, so chat and mail scanners cannot start a demo) creates a demo account with the usual 24 hours, sandboxes and AI allowance, and signs them in. The account has a placeholder address (`demo-xxxx@invite.invalid`) that can never receive mail.
- **Going back.** Pressing the same link again signs in to that same demo while it runs, without extending it. If the demo has ended but the link is still good, the next press starts a new one.
- **The link's own life.** The administrator picks 1 to 30 days (7 by default). After that, or once revoked, the link does nothing and says to ask whoever sent it; there is no address to email a new one to. Revoking leaves a demo that is already running alone.
- **Copy it any time.** The link is kept while it works, so the list on the Users page has a **Copy link** button beside **Revoke** and nothing has to be saved when it is made. Anyone who can read the database can therefore read a working link, which is acceptable for a throwaway demo account that can only use sandboxes; the link is forgotten when it is revoked or runs out, and the emailed links are never kept. The list shows who each link was made for (your note, visible only to administrators), its state and the demo account it started. Making and revoking are audited (`demo.invite.create`, `demo.invite.revoke`), without the link or the note.
- The cap on live demo accounts and the sandbox limits still apply; a link never overrides them.

## Adding a distribution

1. Add `key=base-image` to `IMAGES` in `demo-images/build.sh`.
2. Add `IMAGE_<key>=localhost/shellogue-demo:<key>` to the VM's `/etc/shellogue-sandbox.conf` (in `demo-vm/vm.sh build`,
   next to the others).
3. Add `key:Label` to `SHELLOGUE_DEMO_IMAGES`.

The Containerfile works for any Debian-family base with `openssh-server`, `sudo` and `useradd`.

## Cochall on another machine (the PR preview on spitfire, the VM on tornado)

The VM listens only on this machine's loopback by default. To let a Cochall elsewhere use it, also listen on this
machine's LAN address and let only that Cochall in:

1. Build the VM with a route back to the network Cochall connects from, then start it listening on the LAN address.
   A connection that arrives on the LAN address shows the guest the client's real address (10.0.0.138), and a guest with
   no route back to it silently drops the handshake: the symptom is "timed out waiting for the host key". Loopback
   connections arrive from QEMU's own gateway and need nothing. Only that one network gets a route, through QEMU's gateway;
   the guest still has no default route and QEMU still drops everything it tries to send out. Rebuilding replaces the VM
   disk, so reload the images afterwards:

   ```
   demo-vm/vm.sh stop
   demo-vm/vm.sh destroy
   COCHALL_VM_CLIENT_NET=10.0.0.0/24 demo-vm/vm.sh build
   COCHALL_VM_BIND=10.0.0.160 demo-vm/vm.sh start     # tornado's address
   demo-vm/vm.sh load-images
   demo-vm/vm.sh host-key                                # copy it into .env as SHELLOGUE_DEMO_CONTROL_HOST_KEY (it only changes the first time a VM built before the stable key was rebuilt)
   demo-vm/vm.sh status                                  # shows "also listening on 10.0.0.160:2200"
   ```

2. Allow only spitfire (10.0.0.138) to reach the forwarded ports. The VM's own SSH and the sandboxes' sshd are key-only,
   but there is no reason for anything else on the LAN to reach them. Put the rule in a drop-in so it survives a reboot:

   ```
   # /etc/nftables.d/shellogue-vm.nft
   table inet shellogue_vm
   delete table inet shellogue_vm
   table inet shellogue_vm {
       chain input {
           type filter hook input priority 0; policy accept;
           iifname != "lo" ip saddr != 10.0.0.138 ip daddr 10.0.0.160 tcp dport { 2200, 22000-22039 } drop
       }
   }
   ```

   Debian's stock `/etc/nftables.conf` does not read that directory, so add `include "/etc/nftables.d/*.nft"` as its last
   line, then `sudo nft -c -f /etc/nftables.conf` (check only) and `sudo systemctl enable --now nftables`. That file
   starts with `flush ruleset`: restarting nftables after boot also removes Docker's rules, so restart Docker afterwards
   (or load just the drop-in with `sudo nft -f /etc/nftables.d/shellogue-vm.nft`). Check with
   `sudo nft list table inet shellogue_vm`; from any machine other than spitfire, `nc -vz 10.0.0.160 2200` should time out.

3. Point the deployment at it. `SHELLOGUE_DEMO_HOST` and `SHELLOGUE_DEMO_CONTROL_HOST_KEY` (a public key, not a secret) are
   in `.env`. The VM keeps the same host key across rebuilds (see above), so it only needs copying again if you start over with a new one.

4. Once the deployment is up, open `/admin/demo` on it. It shows the deployment's own control key and whether the VM can be
   reached. Install the key on the VM, from this machine:

   ```
   demo-vm/vm.sh authorize-control 'ssh-ed25519 AAAA…'
   ```

   Each deployment (a PR preview, the release) generates its own control key, so each needs this once.

Sandboxes are published on the same LAN address (ports 22000 to 22039), and Cochall on spitfire opens its shells to
them there. The guest still has no route to anything: the forwards only carry connections in.

## On a server

Use a real VM with an isolated bridge instead of QEMU user networking: give the guest a private address that only
Cochall can reach, block its outbound traffic at the host firewall, and set `SHELLOGUE_DEMO_HOST` to that address. Do not
put it on a network with anything else you care about. The VM holds nothing of value and can be rebuilt from
`demo-vm/cloud-init.yaml` at any time.

## Tests

- `SandboxWrapperTests` runs the real wrapper against a stub `podman`: hardened options always present, every malformed
  argument refused with nothing started, the cap and the reaper.
- `DemoSandboxTests` covers the approval bypass and the rules around it against a scripted VM.
- `DemoSignupTests` covers the emailed-link flow, the limits, expiry and the sweeper.
- `DemoVmIntegrationTests` (opt-in, `COCHALL_DEMO_VM=1`, VM running with images loaded) provisions a real Debian
  sandbox, connects with the generated key, runs `cat /etc/os-release` and destroys it.
