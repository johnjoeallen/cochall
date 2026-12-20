#!/usr/bin/env bash
# The Cochall sandbox VM on this machine: plain QEMU/KVM, no libvirt, no root, no bridge.
#
#   demo-vm/vm.sh build                  download Debian 13, install rootless Podman, set the VM up (needs internet, once)
#   demo-vm/vm.sh start                  boot it with NO network access for the guest (QEMU "restrict=yes")
#   demo-vm/vm.sh load-images            build the demo images here and copy them into the VM
#   demo-vm/vm.sh update                 install this checkout's demo-vm/shellogue-sandbox and cochall-accounts in the running VM (no rebuild)
#   demo-vm/vm.sh host-key               print the VM's SSH host key (set it as COCHALL_DEMO_CONTROL_HOST_KEY)
#   demo-vm/vm.sh authorize-control KEY  allow Cochall's control key to run ONLY shellogue-sandbox
#   demo-vm/vm.sh authorize-accounts KEY  allow Cochall's key to run ONLY cochall-accounts (the shared machine's accounts)
#   demo-vm/vm.sh status | stop | ssh [args] | destroy
#
# The people's home directories are on a second disk, $STATE/home.qcow2 (COCHALL_VM_HOME_DISK, default 20G). It is made
# once and `destroy` keeps it, so a rebuilt VM gets the same files back. Delete it yourself to wipe everyone's homes.
#
# The VM's SSH host key is made once, on this machine ($STATE/host_ed25519), and put into every VM built here: destroying
# and rebuilding the VM does not change it, so COCHALL_DEMO_CONTROL_HOST_KEY stays valid.
#
# The guest reaches nothing: user-mode networking with restrict=yes drops every outbound connection. The host reaches
# the guest on 127.0.0.1 (SSH on 2200, sandboxes on 22000-22039), which is where a Cochall on this machine connects.
# To let a Cochall on ANOTHER machine use it, also listen on this machine's LAN address:
#   COCHALL_VM_BIND=10.0.0.160 demo-vm/vm.sh start
# which also needs the VM built with a route back to that network (once, when you build it):
#   COCHALL_VM_CLIENT_NET=10.0.0.0/24 demo-vm/vm.sh build
# and allow only that Cochall to reach those ports (see docs/running-a-demo.md); the guest itself still reaches nothing. Cochall's egress policy blocks loopback by default, so run it with COCHALL_ALLOW_LOOPBACK=true.
# On a server, use a bridge instead (see docs/running-a-demo.md).
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
STATE="${COCHALL_VM_DIR:-$HOME/.local/share/cochall-demo-vm}"
IMAGE_URL="${COCHALL_VM_IMAGE_URL:-https://cloud.debian.org/images/cloud/trixie/latest/debian-13-genericcloud-amd64.qcow2}"
MEMORY="${COCHALL_VM_MEMORY:-8G}"
CPUS="${COCHALL_VM_CPUS:-4}"
DISK="${COCHALL_VM_DISK:-24G}"
HOME_DISK="${COCHALL_VM_HOME_DISK:-20G}"
SSH_PORT="${COCHALL_VM_SSH_PORT:-2200}"
PORT_MIN="${COCHALL_VM_PORT_MIN:-22000}"   # the ports are only worth changing to run a second VM beside the first, for testing
PORT_MAX="${COCHALL_VM_PORT_MAX:-22039}"
[[ "$SSH_PORT" =~ ^[0-9]{1,5}$ && "$PORT_MIN" =~ ^[0-9]{1,5}$ && "$PORT_MAX" =~ ^[0-9]{1,5}$ && "$PORT_MIN" -le "$PORT_MAX" ]] || { echo "error: bad COCHALL_VM_SSH_PORT or port range" >&2; exit 1; }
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
    local addr p
    for addr in 127.0.0.1 ${BIND:+"$BIND"}; do
        [ "$addr" = 127.0.0.1 ] || printf ','
        printf 'hostfwd=tcp:%s:%s-:22' "$addr" "$SSH_PORT"
        for ((p = PORT_MIN; p <= PORT_MAX; p++)); do printf ',hostfwd=tcp:%s:%s-%s:%s' "$addr" "$p" "$GUEST_IP" "$p"; done
    done
}

qemu_common() {
    echo -enable-kvm -cpu host -m "$MEMORY" -smp "$CPUS" -drive "file=$STATE/disk.qcow2,if=virtio,format=qcow2" \
         -drive "file=$STATE/seed.iso,if=virtio,format=raw,readonly=on" -drive "file=$STATE/home.qcow2,if=virtio,format=qcow2" \
         -display none -serial none
}

cmd_build() {
    need qemu-system-x86_64; need qemu-img; need cloud-localds; need curl; need ssh-keygen; need base64
    [ -w /dev/kvm ] || die "/dev/kvm is not writable: add yourself to the kvm group"
    mkdir -p "$STATE"; chmod 700 "$STATE"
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
    local pub wrapper conf accounts
    pub="$(cat "$STATE/operator.pub")"
    wrapper="$(base64 -w0 "$HERE/shellogue-sandbox")"
    accounts="$(base64 -w0 "$HERE/cochall-accounts")"
    local skel_readme skel_servers skel_metrics
    skel_readme="$(base64 -w0 "$HERE/skel/README.md")"
    skel_servers="$(base64 -w0 "$HERE/../demo-images/files/servers.csv")"
    skel_metrics="$(base64 -w0 "$HERE/../demo-images/files/metrics.json")"
    conf="$(printf 'BIND=%s\nPORT_MIN=%s\nPORT_MAX=%s\nMAX_CONTAINERS=20\nMAX_LIFETIME_SECONDS=14400\nIMAGE_debian13=localhost/shellogue-demo:debian13\nIMAGE_ubuntu24=localhost/shellogue-demo:ubuntu24\nIMAGE_rocky9=localhost/shellogue-demo:rocky9\n' "$GUEST_IP" "$PORT_MIN" "$PORT_MAX" | base64 -w0)"
    sed -e "s|@OPERATOR_KEY@|$pub|" -e "s|@WRAPPER_B64@|$wrapper|" -e "s|@CONF_B64@|$conf|" -e "s|@ACCOUNTS_B64@|$accounts|" -e "s|@SKEL_README_B64@|$skel_readme|" -e "s|@SKEL_SERVERS_B64@|$skel_servers|" -e "s|@SKEL_METRICS_B64@|$skel_metrics|" -e "s|@RETURN_ROUTE@|$CLIENT_NET|" \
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
    echo "==> built. Next: $0 start && $0 load-images"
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
        echo "running (pid $(cat "$STATE/qemu.pid")); ssh: $0 ssh; control host: 127.0.0.1:$SSH_PORT; sandboxes: 127.0.0.1:$PORT_MIN-$PORT_MAX"
        ss -ltn 2>/dev/null | awk -v p=":$SSH_PORT" '$4 ~ p"$" && $4 !~ /^127\./ {print "also listening on " $4 " (for a Cochall on another machine)"}'
    else echo "stopped"; fi
}

cmd_load_images() {
    running || die "start the VM first"
    local ssh_cmd
    ssh_cmd="ssh $(ssh_opts) sandbox@127.0.0.1"
    SANDBOX_SSH="$ssh_cmd" "$HERE/../demo-images/build.sh" --load
}

cmd_update() {
    running || die "start the VM first"
    vm_ssh 'sudo -n /usr/local/sbin/shellogue-install-wrapper' < "$HERE/shellogue-sandbox" >/dev/null 2>&1 \
        || die "the VM could not install the wrapper. A VM built before 'update' existed has no installer: rebuild it once ($0 stop && $0 destroy && $0 build). If it has one, the wrapper may not parse: run 'bash -n $HERE/shellogue-sandbox'"
    vm_ssh 'sudo -n /usr/local/sbin/cochall-install accounts-helper' < "$HERE/cochall-accounts" >/dev/null 2>&1 \
        || die "the VM could not install cochall-accounts. A VM built before the shared machine existed has no installer: rebuild it once ($0 stop && $0 destroy && $0 build); the homes' disk is kept"
    local want have
    want="$(sha256sum "$HERE/shellogue-sandbox" | cut -d' ' -f1)"
    have="$(vm_ssh 'sha256sum /usr/local/bin/shellogue-sandbox' | cut -d' ' -f1)"
    [ "$want" = "$have" ] || die "the installed wrapper is not the one in this checkout"
    echo "wrapper updated (sha256 ${want:0:12}). Sandboxes already running keep their old layout until they are reset."
}

cmd_authorize() {
    local key="${1:-}"
    [[ "$key" =~ ^ssh-ed25519\ [A-Za-z0-9+/=]{1,200}(\ [A-Za-z0-9@._:-]{1,64})?$ ]] || die "give the control key as one ssh-ed25519 public key line"
    running || die "start the VM first"
    local b64
    b64="$(printf '%s' "$key" | base64 -w0)"
    vm_ssh "k=\$(printf %s '$b64' | base64 -d); f=\$HOME/.ssh/authorized_keys; grep -qF \"\$k\" \$f || printf 'restrict,command=\"/usr/local/bin/shellogue-sandbox\" %s\n' \"\$k\" >> \$f; echo authorized"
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
    load-images) cmd_load_images ;;
    update) cmd_update ;;
    host-key) cmd_host_key ;;
    authorize-control) cmd_authorize "${2:-}" ;;
    authorize-accounts) cmd_authorize_accounts "${2:-}" ;;
    destroy) cmd_destroy ;;
    *) sed -n '2,19p' "$0"; exit 1 ;;
esac
