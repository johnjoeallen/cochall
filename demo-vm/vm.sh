#!/usr/bin/env bash
# A Cochall shared demo machine on this machine: plain QEMU/KVM, no libvirt, no root, no bridge. Every demo person has a named
# account on it. Run one per distribution, each with its own COCHALL_VM_DIR, COCHALL_VM_SSH_PORT and COCHALL_VM_IMAGE_URL.
#
#   demo-vm/vm.sh build                  download the cloud image (Debian 13 by default), set the machine up (needs internet, once)
#   demo-vm/vm.sh start                  boot it with NO network access for the guest (QEMU "restrict=yes")
#   demo-vm/vm.sh update                 install this checkout's cochall-accounts in the running VM (no rebuild)
#   demo-vm/vm.sh host-key               print the VM's SSH host key (it goes in COCHALL_DEMO_MACHINES)
#   demo-vm/vm.sh authorize-accounts KEY  allow Cochall's key to run ONLY cochall-accounts (it makes and removes the accounts)
#   demo-vm/vm.sh status | stop | ssh [args] | destroy
#
# Another distribution, on another port and in its own directory. Anything with apt and cloud-init (Ubuntu 26.04 LTS):
#   COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-ubuntu26 COCHALL_VM_SSH_PORT=2201 \
#   COCHALL_VM_IMAGE_URL=https://cloud-images.ubuntu.com/resolute/current/resolute-server-cloudimg-amd64.img demo-vm/vm.sh build
# or the Red Hat family (dnf and SELinux), which also needs COCHALL_VM_FAMILY=rhel (Rocky Linux 10):
#   COCHALL_VM_DIR=~/.local/share/cochall-demo-vm-rocky10 COCHALL_VM_SSH_PORT=2202 COCHALL_VM_FAMILY=rhel \
#   COCHALL_VM_IMAGE_URL=https://dl.rockylinux.org/pub/rocky/10/images/x86_64/Rocky-10-GenericCloud-Base.latest.x86_64.qcow2 demo-vm/vm.sh build
# To read the guest's console while working out why a new distribution does not come up: COCHALL_VM_SERIAL_LOG=/path/to/file demo-vm/vm.sh start
# COCHALL_VM_DIR and COCHALL_VM_SSH_PORT must be given to every later vm.sh command for that machine; the family is remembered
# in the directory when it is built. Cochall lists the machines in
# COCHALL_DEMO_MACHINES (see docs/running-a-demo.md).
#
# The people's home directories are on a second disk, $STATE/home.qcow2 (COCHALL_VM_HOME_DISK, default 20G). It is made
# once and `destroy` keeps it, so a rebuilt VM gets the same files back. Delete it yourself to wipe everyone's homes.
#
# The VM's SSH host key is made once, on this machine ($STATE/host_ed25519), and put into every VM built here: destroying
# and rebuilding the VM does not change it, so the host key in COCHALL_DEMO_MACHINES stays valid.
#
# The guest reaches nothing: user-mode networking with restrict=yes drops every outbound connection. The host reaches
# the guest on 127.0.0.1 (SSH on COCHALL_VM_SSH_PORT, 2200 by default), which is where a Cochall on this machine connects.
# To let a Cochall on ANOTHER machine use it, also listen on this machine's LAN address:
#   COCHALL_VM_BIND=10.0.0.160 demo-vm/vm.sh start
# which also needs the VM built with a route back to that network (once, when you build it):
#   COCHALL_VM_CLIENT_NET=10.0.0.0/24 demo-vm/vm.sh build
# and allow only that Cochall to reach that port (see docs/running-a-demo.md); the guest itself still reaches nothing. Cochall's egress policy blocks loopback by default, so run it with COCHALL_ALLOW_LOOPBACK=true.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
STATE="${COCHALL_VM_DIR:-$HOME/.local/share/cochall-demo-vm}"
IMAGE_URL="${COCHALL_VM_IMAGE_URL:-https://cloud.debian.org/images/cloud/trixie/latest/debian-13-genericcloud-amd64.qcow2}"
MEMORY="${COCHALL_VM_MEMORY:-8G}"
CPUS="${COCHALL_VM_CPUS:-4}"
DISK="${COCHALL_VM_DISK:-24G}"
HOME_DISK="${COCHALL_VM_HOME_DISK:-20G}"
SSH_PORT="${COCHALL_VM_SSH_PORT:-2200}"
# debian: apt, nftables.conf. rhel: dnf, SELinux (Rocky Linux, AlmaLinux, Fedora). Chosen when the VM is built and kept in its
# directory, so a later start makes the same first-boot configuration without being told again.
FAMILY="${COCHALL_VM_FAMILY:-$(cat "$STATE/family" 2>/dev/null || echo debian)}"
[[ "$FAMILY" =~ ^(debian|rhel)$ ]] || { echo "error: COCHALL_VM_FAMILY must be debian or rhel" >&2; exit 1; }
[[ "$SSH_PORT" =~ ^[0-9]{1,5}$ ]] || { echo "error: bad COCHALL_VM_SSH_PORT" >&2; exit 1; }
GUEST_IP=10.0.2.15   # the fixed address QEMU's user-mode network gives the guest
CLIENT_NET="${COCHALL_VM_CLIENT_NET:-}"   # build time: the network a remote Cochall connects from, e.g. 10.0.0.0/24
BIND="${COCHALL_VM_BIND:-}"   # optional extra address (this machine's LAN address) the forwarded ports also listen on

die() { echo "error: $*" >&2; exit 1; }
need() { command -v "$1" >/dev/null || die "$1 is not installed"; }

ssh_opts() {
    echo -n "-p $SSH_PORT -i $STATE/operator -o IdentitiesOnly=yes -o StrictHostKeyChecking=accept-new -o UserKnownHostsFile=$STATE/known_hosts -o LogLevel=ERROR"
}
# shellcheck disable=SC2046
# shellcheck disable=SC2029
vm_ssh() { ssh $(ssh_opts) sandbox@127.0.0.1 "$@"; }

running() { [ -f "$STATE/qemu.pid" ] && kill -0 "$(cat "$STATE/qemu.pid")" 2>/dev/null; }

forwards() {
    local addr
    for addr in 127.0.0.1 ${BIND:+"$BIND"}; do
        [ "$addr" = 127.0.0.1 ] || printf ','
        printf 'hostfwd=tcp:%s:%s-:22' "$addr" "$SSH_PORT"
    done
}

qemu_common() {
    echo -enable-kvm -cpu host -m "$MEMORY" -smp "$CPUS" -drive "file=$STATE/disk.qcow2,if=virtio,format=qcow2" \
         -drive "file=$STATE/seed.iso,if=virtio,format=raw,readonly=on" -drive "file=$STATE/home.qcow2,if=virtio,format=qcow2" \
         -display none -serial "${COCHALL_VM_SERIAL_LOG:+file:}${COCHALL_VM_SERIAL_LOG:-none}"
}

cmd_build() {
    need qemu-system-x86_64; need qemu-img; need cloud-localds; need curl; need ssh-keygen; need base64
    [ -w /dev/kvm ] || die "/dev/kvm is not writable: add yourself to the kvm group"
    mkdir -p "$STATE"; chmod 700 "$STATE"
    echo "$FAMILY" > "$STATE/family"
    [ -f "$STATE/operator" ] || ssh-keygen -q -t ed25519 -N '' -C shellogue-vm-operator -f "$STATE/operator"
    # The VM's own SSH host key, made once and reused by every build, so a rebuild does not change what Cochall pins.
    [ -f "$STATE/host_ed25519" ] || ssh-keygen -q -t ed25519 -N '' -C shellogue-vm-host -f "$STATE/host_ed25519"
    if [ ! -f "$STATE/base.qcow2" ]; then
        echo "==> downloading $IMAGE_URL"
        curl -fL --progress-bar -o "$STATE/base.qcow2.part" "$IMAGE_URL"
        mv "$STATE/base.qcow2.part" "$STATE/base.qcow2"
    fi
    # The homes' disk is made once and never replaced, so a rebuild keeps everyone's files.
    [ -f "$STATE/home.qcow2" ] || qemu-img create -q -f qcow2 "$STATE/home.qcow2" "$HOME_DISK"
    echo "==> creating the disk"
    cp "$STATE/base.qcow2" "$STATE/disk.qcow2"
    qemu-img resize -q "$STATE/disk.qcow2" "$DISK"

    [[ -z "$CLIENT_NET" || "$CLIENT_NET" =~ ^[0-9]{1,3}(\.[0-9]{1,3}){3}/[0-9]{1,2}$ ]] \
        || die "COCHALL_VM_CLIENT_NET must look like 10.0.0.0/24"
    local pub accounts
    pub="$(cat "$STATE/operator.pub")"
    accounts="$(base64 -w0 "$HERE/cochall-accounts")"
    local skel_readme skel_servers skel_metrics
    skel_readme="$(base64 -w0 "$HERE/skel/README.md")"
    skel_servers="$(base64 -w0 "$HERE/../demo-images/files/servers.csv")"
    skel_metrics="$(base64 -w0 "$HERE/../demo-images/files/metrics.json")"
    local other=debian nft=/etc/nftables.conf   # where the nftables service reads its rules from
    if [ "$FAMILY" = debian ]; then other=rhel; else nft=/etc/sysconfig/nftables.conf; fi
    # Lines that end in "#only:debian" or "#only:rhel" belong to one family: the other family's are dropped, this one's marker is removed.
    sed -e "/#only:$other\$/d" -e "s| *#only:$FAMILY\$||" \
        -e "s|@NFT_CONF@|$nft|" -e "s|@OPERATOR_KEY@|$pub|" -e "s|@ACCOUNTS_B64@|$accounts|" -e "s|@SKEL_README_B64@|$skel_readme|" -e "s|@SKEL_SERVERS_B64@|$skel_servers|" -e "s|@SKEL_METRICS_B64@|$skel_metrics|" -e "s|@RETURN_ROUTE@|$CLIENT_NET|" \
        "$HERE/cloud-init.yaml" > "$STATE/user-data"
    {
        echo
        echo 'ssh_keys:'
        echo '  ed25519_private: |'
        sed 's/^/    /' "$STATE/host_ed25519"
        echo "  ed25519_public: $(cut -d' ' -f1,2 "$STATE/host_ed25519.pub")"
    } >> "$STATE/user-data"
    printf 'instance-id: shellogue-sandbox-%s\nlocal-hostname: shellogue-sandbox\n' "$(date +%s)" > "$STATE/meta-data"
    cloud-localds "$STATE/seed.iso" "$STATE/user-data" "$STATE/meta-data"

    echo "==> first boot (this is the only time the guest has network access; it installs packages, then powers off)"
    # shellcheck disable=SC2046
    timeout 1500 qemu-system-x86_64 $(qemu_common) -no-reboot -netdev user,id=n0 -device virtio-net-pci,netdev=n0
    echo "==> built. Next: $0 start, then $0 host-key and $0 authorize-accounts KEY"
}

cmd_start() {
    [ -f "$STATE/disk.qcow2" ] || die "run '$0 build' first"
    if running; then echo "already running"; return 0; fi
    # shellcheck disable=SC2046
    qemu-system-x86_64 $(qemu_common) -daemonize -pidfile "$STATE/qemu.pid" \
        -monitor "unix:$STATE/monitor.sock,server,nowait" \
        -netdev "user,id=n0,restrict=yes,$(forwards)" -device virtio-net-pci,netdev=n0
    echo -n "waiting for the VM"
    for _ in $(seq 1 90); do
        if vm_ssh true 2>/dev/null; then echo " ... up"; return 0; fi
        echo -n .; sleep 2
    done
    die "the VM did not answer on SSH in time"
}

cmd_stop() {
    running || { echo "not running"; return 0; }
    local pid
    pid="$(cat "$STATE/qemu.pid")"
    # Ask the guest to power off, as pressing the power button would, and wait: killing QEMU outright loses whatever the guest has
    # not yet written to disk, and the people's home directories are on that disk. Only if it does not go in time is it killed.
    if [ -S "$STATE/monitor.sock" ] && command -v python3 >/dev/null; then
        python3 -I - "$STATE/monitor.sock" <<'PY' 2>/dev/null || true
import socket, sys
s = socket.socket(socket.AF_UNIX); s.settimeout(5); s.connect(sys.argv[1])
s.recv(4096); s.sendall(b"system_powerdown\n"); s.close()
PY
        for _ in $(seq 1 60); do kill -0 "$pid" 2>/dev/null || break; sleep 1; done
    fi
    if kill -0 "$pid" 2>/dev/null; then
        # A VM started by an older vm.sh has no monitor socket to ask, so it can only be killed, which can lose its last writes.
        echo "the guest could not be asked to power off, or did not in time: stopping it the hard way" >&2
        kill "$pid"
    fi
    rm -f "$STATE/qemu.pid" "$STATE/monitor.sock"; echo stopped
}

cmd_status() {
    if running; then
        echo "running (pid $(cat "$STATE/qemu.pid")); ssh: $0 ssh; machine: 127.0.0.1:$SSH_PORT"
        ss -ltn 2>/dev/null | awk -v p=":$SSH_PORT" '$4 ~ p"$" && $4 !~ /^127\./ {print "also listening on " $4 " (for a Cochall on another machine)"}'
    else echo "stopped"; fi
}

cmd_update() {
    running || die "start the VM first"
    vm_ssh 'sudo -n /usr/local/sbin/cochall-install accounts-helper' < "$HERE/cochall-accounts" >/dev/null 2>&1 \
        || die "the VM could not install cochall-accounts. A VM built before it had an installer has none: rebuild it once ($0 stop && $0 destroy && $0 build); the homes' disk is kept"
    echo "account helper updated (sha256 $(sha256sum "$HERE/cochall-accounts" | cut -c1-12))"
}

cmd_authorize_accounts() {
    local key="${1:-}"
    [[ "$key" =~ ^ssh-ed25519\ [A-Za-z0-9+/=]{1,200}(\ [A-Za-z0-9@._:-]{1,64})?$ ]] || die "give the key as one ssh-ed25519 public key line"
    running || die "start the VM first"
    printf '%s\n' "$key" | vm_ssh 'sudo -n /usr/local/sbin/cochall-install control-key'
}

cmd_host_key() {
    running || die "start the VM first"
    need ssh-keyscan
    ssh-keyscan -p "$SSH_PORT" -t ed25519 127.0.0.1 2>/dev/null | grep -v '^#' | cut -d' ' -f2,3
}

cmd_destroy() {
    cmd_stop || true
    rm -f "$STATE/disk.qcow2" "$STATE/seed.iso" "$STATE/user-data" "$STATE/meta-data" "$STATE/known_hosts"
    echo "disk removed (the downloaded base image, operator key and the homes' disk home.qcow2 are kept in $STATE)"
}

case "${1:-}" in
    build) cmd_build ;;
    start) cmd_start ;;
    stop) cmd_stop ;;
    status) cmd_status ;;
    ssh) shift; vm_ssh "$@" ;;
    update) cmd_update ;;
    host-key) cmd_host_key ;;
    authorize-accounts) cmd_authorize_accounts "${2:-}" ;;
    destroy) cmd_destroy ;;
    *) sed -n '2,21p' "$0"; exit 1 ;;
esac
