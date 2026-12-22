# Running a demo

Cochall gives each demo person a named account on a **shared demo machine**, and there is one machine per distribution (Debian 13, Ubuntu 26.04 LTS and
Rocky Linux 10 are what `demo-vm/vm.sh` builds). A person chooses a distribution by choosing a machine; they have the same username
and uid on every machine, with a home folder on each that is kept for as long as their demo lasts. This page builds a machine on a
development machine and turns the feature on. The reasons for the design are in [ADR 0009](adr/0009-shared-demo-machines.md).

There is no public "try a demo" page. The only way in is a **demo link** that an administrator makes for one named person.

## What you get

```
browser ──► Cochall ──ssh (one forced command: cochall-accounts)──► demo machine (Debian 13)
                │                                                   demo machine (Ubuntu 26.04)
                │                                                   demo machine (Rocky Linux 10)
                └────────── ordinary SSH to the person's own account on the machine ──────────┘
```

- A machine is a cloud-image guest built by `demo-vm/vm.sh`. On a development machine it is plain QEMU/KVM with user-mode networking
  (`restrict=yes`): **the guest can reach nothing**, not the internet and not your LAN. Only `127.0.0.1` on the host reaches it.
- Cochall holds **no root credential on the machine**. It holds one SSH key, and the machine lets that key run only
  `cochall-accounts` (through sudo, as a forced command). The helper validates every argument against a strict pattern, and only
  ever touches an account that it made itself: a member of the managed group, inside the managed uid range.
- Each person's home is on a disk of its own, mounted `nosuid,nodev`, with mode 0700, a disk quota and process limits. `/proc` is
  mounted `hidepid=2`, so nobody sees anyone else's processes.
- Cochall remembers each person's name and uid, so after a machine is rebuilt every account comes back with the same uid and
  therefore the same files (**Restore all accounts** on `/admin/demo`).

## Build and start a machine

You need `qemu-system-x86_64`, `qemu-img`, `cloud-localds` (package `cloud-image-utils`), `ssh`, `curl` and access to `/dev/kvm`.
No libvirt and no root.

```
demo-vm/vm.sh build          # downloads Debian 13 once; the only time the guest has network access
demo-vm/vm.sh start          # boots it with no network access for the guest
demo-vm/vm.sh host-key       # the machine's SSH host key, which Cochall pins
demo-vm/vm.sh update         # after changing demo-vm/cochall-accounts: installs this checkout's helper in the running VM
```

Everything lives in `~/.local/share/cochall-demo-vm` (override with `COCHALL_VM_DIR`). `vm.sh status`, `stop`, `ssh` and
`destroy` do what they say. `destroy` keeps the homes' disk.

**A second distribution** is a second machine, in its own directory and on its own port. Any cloud image that uses apt and
cloud-init works; Ubuntu 26.04 LTS is one:

```
export COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-ubuntu26 COCHALL_VM_SSH_PORT=2201
export COCHALL_VM_IMAGE_URL=https://cloud-images.ubuntu.com/resolute/current/resolute-server-cloudimg-amd64.img
demo-vm/vm.sh build && demo-vm/vm.sh start && demo-vm/vm.sh host-key
```

**The Red Hat family** (Rocky Linux, and in principle AlmaLinux or Fedora) uses `dnf` and SELinux, so it is built with
`COCHALL_VM_FAMILY=rhel`. `demo-vm/cloud-init.yaml` serves both families: a line ending in `#only:debian` or `#only:rhel`
belongs to that family alone (the package names, the `nftables` config file, and the SELinux labels for the homes' disk).

```
export COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-rocky10 COCHALL_VM_SSH_PORT=2202 COCHALL_VM_FAMILY=rhel
export COCHALL_VM_IMAGE_URL=https://dl.rockylinux.org/pub/rocky/10/images/x86_64/Rocky-10-GenericCloud-Base.latest.x86_64.qcow2
demo-vm/vm.sh build && demo-vm/vm.sh start && demo-vm/vm.sh host-key
```

Give `COCHALL_VM_DIR` and `COCHALL_VM_SSH_PORT` to every later `vm.sh` command for that machine. The family is remembered in the
machine's directory when it is built, so only `build` needs `COCHALL_VM_FAMILY`.

**The machine's SSH host key is stable.** It is generated once, on this machine (`$STATE/host_ed25519`, kept by `destroy`), and put
into every VM `vm.sh build` makes there, so rebuilding does not change what Cochall pins.

## Turn it on

1. Start Cochall with the feature enabled and loopback allowed (development only; the egress policy blocks loopback by default):

   ```
   COCHALL_DEMO_ENABLED=true COCHALL_ALLOW_LOOPBACK=true mvn spring-boot:run
   ```

2. Sign in as an administrator and open `/admin/demo`. **Add a machine** for each VM: a key (`debian13`), the label people see
   (`Debian 13`), the address and the SSH port. Cochall fetches the host key the machine presents and shows its fingerprint; check it
   against `demo-vm/vm.sh host-key` and press **Pin this key**. The page also shows Cochall's control key, the exact command that installs it,
   and whether each machine answers. Under each machine it shows the full command that installs the key on it, restricted to the one helper, with the VM's directory and port. The first VM (port 2200, in the default directory) uses:

   ```
   COCHALL_VM_DIR=~/.local/share/cochall-demo-vm COCHALL_VM_SSH_PORT=2200 demo-vm/vm.sh authorize-accounts 'ssh-ed25519 AAAA…'
   ```

   and any other VM, built in its own `cochall-demo-vm-KEY` directory, uses that directory and its own port, for example
   `COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-ubuntu26 COCHALL_VM_SSH_PORT=2201 demo-vm/vm.sh authorize-accounts '…'`.

   A machine that was rebuilt has a new host key if its host-key files were lost: add it again with the same key to pin the new one.
   **Remove this machine** stops offering it; people's accounts stay on the machine itself, and come back if it is added again and you
   press **Restore all accounts**.

   The machines are rows in the database, so there is nothing to put in a setting. A deployment that already names them in
   `COCHALL_DEMO_MACHINES` (`key|Label|host|port|host key`, separated by `;`) or in `COCHALL_DEMO_HOST`, `COCHALL_DEMO_CONTROL_PORT` and
   `COCHALL_DEMO_CONTROL_HOST_KEY` has them copied into the database the first time it starts with an empty list; after that those
   settings are not read, and the page is where machines change.

3. On the Demo users page, make a **demo link** for a named person and send it to them (below). When they open it and press the button,
   they have an account on every machine, and the sidebar offers one button per distribution.

A demo user can use nothing but their own demo accounts, and an administrator cannot grant them anything else or be one. Demo hosts
are created and granted only by the demo service, never through the add-host pages, and are not listed there. An optional cap on live
demo accounts is `COCHALL_DEMO_MAX_ACCOUNTS` (0, no cap, by default).

## Demo links

An administrator makes a link on the Demo users page (**Demo → Users** in the sidebar, under Demo links) and sends it however they like. It needs `COCHALL_DEMO_ENABLED=true`,
and a **username is required**: it becomes both the person's Cochall username's counterpart on the machines and their Linux account name.

The Demo users page keeps demo users apart from ordinary ones: a **Demo users** table shows who each is for (the note typed when the link was made), the account, its state and when the demo ends, with an **End demo** button. A demo account can only be made by a link, so the create-an-account form has no demo option.

- **One person per link.** The first press of "Start my demo" (opening the link only shows the button, so chat and mail scanners cannot start a demo) creates a demo account that lasts as long as the link is good and signs them in. The Cochall account has a placeholder address (`demo-xxxx@invite.invalid`) that can never receive mail.
- **Checked when the link is made.** The username must be 3 to 31 lower case letters, digits, `-` or `_`, starting with a letter, not a name the machines use themselves, and free. A link that cannot work is never made.
- **Going back.** Pressing the same link again signs in to that same demo while it runs, without extending it. If the demo has ended but the link is still good, the next press starts a new one.
- **The link's own life.** The administrator picks 1 to 30 days (7 by default). After that, or once revoked, the link does nothing and says to ask whoever sent it. Revoking also ends the demo: the account and its files are removed from every machine within a minute.
- **Copy it any time.** The link is kept while it works, so the list on the Demo users page has a **Copy link** button beside **Revoke**. Anyone who can read the database can therefore read a working link, which is acceptable for a throwaway demo account that can only use the demo machines; the link is forgotten when it is revoked or runs out. The list shows who each link was made for (your note, visible only to administrators), its state and the account it started. Making and revoking are audited (`demo.invite.create`, `demo.invite.revoke`), without the link or the note.
- **Ending a demo.** An administrator can end a demo from the Demo users page. The account is unusable at once, and the sweeper removes it, its accounts on every machine and their files within a minute. If a machine cannot be reached the account is kept and removed on a later sweep, so no files are forgotten.

## Cochall on another machine (the PR preview on spitfire, the machines on tornado)

A machine listens only on its host's loopback by default. To let a Cochall elsewhere use it, also listen on this machine's LAN
address and let only that Cochall in:

1. Build the machine with a route back to the network Cochall connects from, then start it listening on the LAN address. A
   connection that arrives on the LAN address shows the guest the client's real address (10.0.0.138), and a guest with no route
   back to it silently drops the handshake: the symptom is "timed out waiting for the host key". Loopback connections need
   nothing. Only that one network gets a route, through QEMU's gateway; the guest still has no default route and QEMU still drops
   everything it tries to send out. Rebuilding replaces the VM disk, so restore the accounts afterwards:

   ```
   demo-vm/vm.sh stop
   demo-vm/vm.sh destroy
   COCHALL_VM_CLIENT_NET=10.0.0.0/24 demo-vm/vm.sh build
   COCHALL_VM_BIND=10.0.0.160 demo-vm/vm.sh start     # tornado's address
   demo-vm/vm.sh host-key                                # pin it on /admin/demo (it does not change on a rebuild)
   demo-vm/vm.sh status                                  # shows "also listening on 10.0.0.160:2200"
   ```

2. Allow only spitfire (10.0.0.138) to reach the forwarded port of each machine. The machines' SSH is key-only, but there is no
   reason for anything else on the LAN to reach it. Put the rule in a drop-in so it survives a reboot:

   ```
   # /etc/nftables.d/shellogue-vm.nft
   table inet shellogue_vm
   delete table inet shellogue_vm
   table inet shellogue_vm {
       chain input {
           type filter hook input priority 0; policy accept;
           iifname != "lo" ip saddr != 10.0.0.138 ip daddr 10.0.0.160 tcp dport { 2200, 2201 } drop
       }
   }
   ```

   Debian's stock `/etc/nftables.conf` does not read that directory, so add `include "/etc/nftables.d/*.nft"` as its last line,
   then `sudo nft -c -f /etc/nftables.conf` (check only) and `sudo systemctl enable --now nftables`. That file starts with
   `flush ruleset`: restarting nftables after boot also removes Docker's rules, so restart Docker afterwards (or load just the
   drop-in with `sudo nft -f /etc/nftables.d/shellogue-vm.nft`). Check with `sudo nft list table inet shellogue_vm`; from any
   machine other than spitfire, `nc -vz 10.0.0.160 2200` should time out.

3. Add the machines on `/admin/demo` with their LAN address (`10.0.0.160`) and port.

4. Once the deployment is up, open `/admin/demo` on it. It shows the deployment's own control key and whether each machine can be
   reached. Install the key on every machine, from this machine, with `demo-vm/vm.sh authorize-accounts 'ssh-ed25519 AAAA…'`
   (with that machine's `COCHALL_VM_DIR` and port). Each deployment (a PR preview, the release) generates its own control key, so
   each needs this once.

## On a server

Use a real VM with an isolated bridge instead of QEMU user networking: give the guest a private address that only Cochall can
reach, block its outbound traffic at the host firewall, and add its address on `/admin/demo`. Do not put it on a network
with anything else you care about. The machine holds nothing of value except people's demo files, and can be rebuilt from
`demo-vm/cloud-init.yaml` at any time.

## Tests

- `DemoMachineAdminTests` covers the machines as database rows: adding, changing a pinned key, removing, refusing a bad one, administrators only, and the settings filling an empty list once.
- `DemoDistroChoiceTests` covers two machines: the same name and uid on both, one button per distribution, only the chosen machine
  touched, a machine that is down not stopping the other, and the sweeper removing an account from every machine.
- `SharedMachineTests` covers names, uids, rebuild and restore, the demo links and the admin page against a scripted helper.
- `AccountHelperTests` runs the real `cochall-accounts` against stand-ins for the system commands.
- `SharedMachineVmIntegrationTests` (opt-in, `COCHALL_DEMO_VM=1`, a machine running) makes real accounts, connects with the
  generated key and checks that people cannot see each other's files.
