package net.classesarecode.triplej.cochall.demo;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Base64;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Runs demo-vm/cochall-accounts against stand-ins for getent, useradd, userdel and the rest, backed by plain files.
 * Proves the helper refuses anything malformed or foreign before it changes a thing, and that a rebuilt machine gets
 * the same people back with the same uids.
 */
class AccountHelperTests {

    private static final Path HELPER = Path.of("demo-vm/cochall-accounts").toAbsolutePath();
    private static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIBpAHrS+FENQnwD5iLZNMuecFgY/TRzYTKU/tIs2lVr9 cochall:alice";

    @TempDir Path dir;
    Path passwd, group, calls, home, keys, systemd;

    record Result(int exit, String out, String err) { }

    @BeforeEach
    void stubs() throws IOException {
        passwd = dir.resolve("passwd");
        group = dir.resolve("group");
        calls = dir.resolve("calls.log");
        home = Files.createDirectory(dir.resolve("home"));
        keys = dir.resolve("authorized");
        systemd = dir.resolve("systemd");
        Files.writeString(passwd, "root:x:0:0:root:/root:/bin/bash\ndebian:x:1000:1000::/home/debian:/bin/bash\n");
        Files.writeString(group, "cochall-demo:x:900:\n");
        script("getent", """
                case "$1" in
                  passwd) if [[ "$2" =~ ^[0-9]+$ ]]; then awk -F: -v k="$2" '$3==k' "$STUB_PASSWD"; else awk -F: -v k="$2" '$1==k' "$STUB_PASSWD"; fi ;;
                  group) awk -F: -v k="$2" '$1==k' "$STUB_GROUP" ;;
                esac
                exit 0""");
        // useradd NAME: records the call, adds the account to passwd and to the managed group, makes the home when asked.
        script("useradd", """
                echo "useradd $*" >> "$STUB_CALLS"
                while [ $# -gt 1 ]; do case "$1" in --uid) uid=$2; shift 2 ;; --home-dir) h=$2; shift 2 ;; --create-home) mk=1; shift ;; *) shift ;; esac; done
                name=$1
                echo "$name:x:$uid:$uid::$h:/bin/bash" >> "$STUB_PASSWD"
                sed -i "s/^\\\\(cochall-demo:x:900:.*\\\\)$/\\\\1,$name/; s/:900:,/:900:/" "$STUB_GROUP"
                [ -n "${mk:-}" ] && mkdir -p "$h"
                exit 0""");
        script("userdel", """
                echo "userdel $*" >> "$STUB_CALLS"
                sed -i "/^$1:/d" "$STUB_PASSWD"; sed -i "s/,$1\\\\b//; s/:900:$1/:900:/" "$STUB_GROUP"
                exit 0""");
        script("pkill", "echo \"pkill $*\" >> \"$STUB_CALLS\"; exit 0");
        script("systemctl", "echo \"systemctl $*\" >> \"$STUB_CALLS\"; exit 0");
        script("chown", "echo \"chown $*\" >> \"$STUB_CALLS\"; exit 0");
        script("setquota", "echo \"setquota $*\" >> \"$STUB_CALLS\"; exit 0");
        // stat reports the owner the test says the home disk has, since a test cannot chown to another uid.
        script("stat", "echo \"${STUB_OWNER:-}\"");
    }

    private void script(String name, String body) throws IOException {
        Path p = dir.resolve(name);
        Files.writeString(p, "#!/usr/bin/env bash\n" + body + "\n");
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
    }

    private Result run(String original) throws Exception { return runWith(new ProcessBuilder("bash", HELPER.toString()), original); }

    private Result runWith(ProcessBuilder pb, String original) throws Exception {
        var env = pb.environment();
        env.put("SSH_ORIGINAL_COMMAND", original);
        env.put("COCHALL_ACCOUNTS_CONF", dir.resolve("none.conf").toString());
        env.put("COCHALL_ACCOUNTS_LOCK", dir.resolve("lock").toString());
        env.put("COCHALL_HOME_ROOT", home.toString());
        env.put("COCHALL_AUTHKEYS_DIR", keys.toString());
        env.put("COCHALL_SYSTEMD_DIR", systemd.toString());
        for (String c : new String[] {"getent", "useradd", "userdel", "pkill", "systemctl", "chown", "setquota", "stat"})
            env.put("COCHALL_" + c.toUpperCase(), dir.resolve(c).toString());
        env.put("STUB_PASSWD", passwd.toString());
        env.put("STUB_GROUP", group.toString());
        env.put("STUB_CALLS", calls.toString());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        String err = new String(p.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(p.waitFor(30, TimeUnit.SECONDS)).isTrue();
        return new Result(p.exitValue(), out, err);
    }

    private static String b64(String s) { return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8)); }

    private String recorded() throws IOException { return Files.exists(calls) ? Files.readString(calls) : ""; }

    private boolean changedAnything() throws IOException {
        return recorded().lines().anyMatch(l -> l.startsWith("useradd") || l.startsWith("userdel") || l.startsWith("pkill"));
    }

    private Result create(String name, int uid) throws Exception { return run("create " + name + " " + uid + " " + b64(KEY)); }

    @Test
    void createMakesTheAccountItsKeyAndItsLimits() throws Exception {
        Result r = create("alice", 20001);
        assertThat(r.exit()).as(r.err()).isZero();
        assertThat(r.out()).contains("state=created", "uid=20001");
        assertThat(recorded()).contains("useradd --uid 20001 --user-group --groups cochall-demo --home-dir " + home.resolve("alice"))
                .contains("HOME_MODE=0700");
        assertThat(Files.readString(keys.resolve("alice"))).isEqualTo(KEY + "\n");
        assertThat(Files.readString(systemd.resolve("user-20001.slice.d/50-cochall.conf")))
                .contains("MemoryMax=1G", "TasksMax=256", "CPUQuota=100%");
        // Not readable by anyone else, and /home cannot be listed.
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(home.resolve("alice")))).isEqualTo("rwx------");
        assertThat(PosixFilePermissions.toString(Files.getPosixFilePermissions(home))).isEqualTo("rwx--x--x");
    }

    @Test
    void creatingAgainUpdatesTheKeyAndMakesNoSecondAccount() throws Exception {
        create("alice", 20001);
        String other = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOtherKeyOtherKeyOtherKeyOtherKeyOtherKey00 cochall:alice2";
        Result r = run("create alice 20001 " + b64(other));
        assertThat(r.exit()).as(r.err()).isZero();
        assertThat(r.out()).contains("state=updated");
        assertThat(Files.readString(keys.resolve("alice"))).isEqualTo(other + "\n");
        assertThat(recorded().lines().filter(l -> l.startsWith("useradd")).count()).isEqualTo(1);
    }

    private Result createOwnedBy(String name, int uid, String owner) throws Exception {
        var pb = new ProcessBuilder("bash", "-c", "STUB_OWNER=" + owner + " exec bash " + HELPER);
        return runWith(pb, "create " + name + " " + uid + " " + b64(KEY));
    }

    @Test
    void aRebuiltMachineGetsTheSameAccountBackWithItsOldFiles() throws Exception {
        create("alice", 20001);
        Files.writeString(home.resolve("alice/notes.txt"), "kept");
        // The rebuild loses /etc/passwd and /etc/group but not the home disk, whose files keep their numeric owner.
        Files.writeString(passwd, "root:x:0:0:root:/root:/bin/bash\n");
        Files.writeString(group, "cochall-demo:x:900:\n");
        Result r = createOwnedBy("alice", 20001, "20001");
        assertThat(r.exit()).as(r.err()).isZero();
        assertThat(r.out()).contains("state=created", "uid=20001");
        assertThat(recorded().lines().filter(l -> l.startsWith("useradd")).reduce((a, b) -> b).orElse(""))
                .contains("--no-create-home", "--uid 20001");
        assertThat(Files.readString(home.resolve("alice/notes.txt"))).isEqualTo("kept");
        assertThat(Files.readString(keys.resolve("alice"))).isEqualTo(KEY + "\n");
    }

    @Test
    void aHomeLeftByAnotherUidIsNeverHandedOver() throws Exception {
        create("alice", 20001);
        Files.writeString(home.resolve("alice/notes.txt"), "someone else's");
        Files.writeString(passwd, "root:x:0:0:root:/root:/bin/bash\n");
        Files.writeString(group, "cochall-demo:x:900:\n");
        // Same name, but the directory on the disk belongs to a different uid than the one being asked for.
        Result r = createOwnedBy("alice", 20009, "20001");
        assertThat(r.exit()).isEqualTo(3);
        assertThat(r.err()).contains("belongs to uid 20001, not 20009");
        assertThat(recorded().lines().filter(l -> l.startsWith("useradd")).count()).isEqualTo(1);
    }

    @Test
    void anAccountItDidNotMakeIsNeverTouched() throws Exception {
        Result r = create("debian", 20002);
        assertThat(r.exit()).isEqualTo(3);
        assertThat(r.err()).contains("not a demo account");
        assertThat(changedAnything()).isFalse();
        assertThat(run("delete debian").exit()).isEqualTo(3);
        assertThat(run("delete root").exit()).isEqualTo(3);
        assertThat(changedAnything()).isFalse();
    }

    @Test
    void aUidInUseOrOutsideTheRangeIsRefused() throws Exception {
        create("alice", 20001);
        assertThat(create("bobby", 20001).err()).contains("already belongs to alice");
        assertThat(create("alice", 20003).err()).contains("already exists with uid 20001");
        for (String uid : new String[] {"0", "999", "1000", "19999", "30000"})
            assertThat(run("create carol " + uid + " " + b64(KEY)).err()).as(uid).contains("outside the managed range");
        for (String uid : new String[] {"-1", "20001x", "x"})
            assertThat(run("create carol " + uid + " " + b64(KEY)).exit()).as(uid).isNotZero();
        assertThat(recorded().lines().filter(l -> l.startsWith("useradd")).count()).isEqualTo(1);
    }

    @Test
    void badUsernamesStartNothing() throws Exception {
        for (String name : new String[] {"ab", "Alice", "1alice", "al ice", "a;b;c", "$(id)", "../etc", "-rf", "a".repeat(40),
                "root", "sandbox", "cochall-admin", "admin", "nobody", "sshd"}) {
            assertThat(run("create " + name + " 20010 " + b64(KEY)).exit()).as(name).isNotZero();
        }
        assertThat(changedAnything()).isFalse();
    }

    @Test
    void onlyAPlainEd25519KeyIsAccepted() throws Exception {
        for (String bad : new String[] {"ssh-rsa AAAAB3NzaC1yc2E x", "command=\"id\" " + KEY, KEY + "\nssh-ed25519 AAAA2 y", "not a key"}) {
            assertThat(run("create alice 20001 " + b64(bad)).exit()).as(bad).isNotZero();
        }
        assertThat(run("create alice 20001 !!notbase64!!").exit()).isNotZero();
        assertThat(changedAnything()).isFalse();
    }

    @Test
    void deleteEndsTheProcessesAndWipesTheHome() throws Exception {
        create("alice", 20001);
        Files.writeString(home.resolve("alice/notes.txt"), "secret");
        Result r = run("delete alice");
        assertThat(r.exit()).as(r.err()).isZero();
        assertThat(recorded()).contains("pkill -KILL -u alice").contains("userdel alice");
        assertThat(home.resolve("alice")).doesNotExist();
        assertThat(keys.resolve("alice")).doesNotExist();
        assertThat(systemd.resolve("user-20001.slice.d")).doesNotExist();
        assertThat(home).exists();
    }

    @Test
    void listShowsOnlyTheManagedAccounts() throws Exception {
        create("alice", 20001);
        create("bobby", 20002);
        Result r = run("list");
        assertThat(r.exit()).as(r.err()).isZero();
        assertThat(r.out().lines().toList()).containsExactlyInAnyOrder("alice 20001", "bobby 20002");
    }

    @Test
    void unknownCommandsAndExtraWordsAreRefused() throws Exception {
        assertThat(run("").exit()).isNotZero();
        assertThat(run("shell").exit()).isNotZero();
        assertThat(run("list extra").exit()).isNotZero();
        assertThat(run("delete alice extra").exit()).isNotZero();
        assertThat(run("create alice 20001").exit()).isNotZero();
        assertThat(changedAnything()).isFalse();
    }
}
