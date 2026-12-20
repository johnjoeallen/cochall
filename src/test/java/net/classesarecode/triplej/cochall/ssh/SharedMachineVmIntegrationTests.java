package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.sshd.client.session.ClientSession;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import net.classesarecode.triplej.cochall.auth.AccountService;
import net.classesarecode.triplej.cochall.auth.AppUser;

/**
 * Opt-in: the shared demo machine against a real VM, over real SSH with Cochall's own control key and the pinned host key.
 * Needs the VM running (demo-vm/vm.sh start); run with COCHALL_SHARED_VM=1. The vm.sh settings in the environment
 * (COCHALL_VM_DIR, COCHALL_VM_SSH_PORT) say which VM, so a second test VM beside a real one is safe. It authorises
 * Cochall's control key for the account helper itself, through the operator key, and removes the accounts it makes.
 */
@SpringBootTest
@EnabledIfEnvironmentVariable(named = "COCHALL_SHARED_VM", matches = "1")
class SharedMachineVmIntegrationTests {

    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16-alpine");
    static String vmHostKey;

    static String vm(String... args) throws Exception {
        String[] cmd = new String[args.length + 1];
        cmd[0] = Path.of("demo-vm/vm.sh").toAbsolutePath().toString();
        System.arraycopy(args, 0, cmd, 1, args.length);
        Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertThat(p.waitFor(120, TimeUnit.SECONDS)).isTrue();
        assertThat(p.exitValue()).as(out).isZero();
        return out.strip();
    }

    @BeforeAll
    static void start() throws Exception {
        try {
            Assumptions.assumeTrue(DockerClientFactory.instance().isDockerAvailable(), "no usable Docker environment");
        } catch (RuntimeException e) {
            Assumptions.abort("no usable Docker environment: " + e.getMessage());
        }
        POSTGRES.start();
        vmHostKey = vm("host-key");
    }

    @AfterAll
    static void stop() { POSTGRES.stop(); }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        String port = System.getenv().getOrDefault("COCHALL_VM_SSH_PORT", "2200");
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("shellogue.bootstrap.default-admin", () -> "false");
        r.add("shellogue.ssh.allow-loopback", () -> "true");
        r.add("shellogue.demo.enabled", () -> "true");
        r.add("shellogue.demo.shared.enabled", () -> "true");
        r.add("shellogue.demo.reap-interval", () -> "1h");
        r.add("shellogue.demo.control-port", () -> port);
        r.add("shellogue.demo.shared.port", () -> port);
        r.add("shellogue.demo.control-host-key", () -> vmHostKey);
    }

    @Autowired SharedMachineService shared;
    @Autowired DemoMachines machines;
    @Autowired SshConnector connector;
    @Autowired AccountService accounts;

    private AppUser person() {
        String n = UUID.randomUUID().toString().substring(0, 8);
        return accounts.createUser("it-" + n, "it-" + n + "@example.com", false, true).user();
    }

    @Test
    void twoPeopleGetSeparateAccountsAndTheirFilesSurviveAReconnectButNotARelease() throws Exception {
        vm("authorize-accounts", connector.controlPublicKey());
        String tag = UUID.randomUUID().toString().replace("-", "").substring(0, 6);
        String ann = "ann" + tag, ben = "ben" + tag;
        AppUser a = person(), b = person();
        shared.assign(a, ann);
        shared.assign(b, ben);
        try {
            Host ha = shared.provision(a, machines.all().get(0));
            Host hb = shared.provision(b, machines.all().get(0));
            try (ClientSession s = connector.connect(ha, ann, a.id())) {
                assertThat(s.executeRemoteCommand("id -un").strip()).isEqualTo(ann);
                assertThat(s.executeRemoteCommand("stat -c %a ~").strip()).isEqualTo("700");
                s.executeRemoteCommand("echo mine > ~/note.txt");
                assertThat(s.executeRemoteCommand("sudo -n true 2>&1 || echo no-sudo")).contains("no-sudo");
            }
            try (ClientSession s = connector.connect(hb, ben, b.id())) {
                assertThat(s.executeRemoteCommand("id -un").strip()).isEqualTo(ben);
                assertThat(s.executeRemoteCommand("cat /srv/homes/" + ann + "/note.txt 2>&1 || true")).contains("Permission denied");
                assertThat(s.executeRemoteCommand("ls /srv/homes 2>&1 || true")).contains("Permission denied");
            }
            // Providing it again (a reconnect, or a restore after a rebuild) keeps the same account and the same files.
            shared.provisionAll(a);
            try (ClientSession s = connector.connect(ha, ann, a.id())) {
                assertThat(s.executeRemoteCommand("cat ~/note.txt").strip()).isEqualTo("mine");
            }
            // Ann's key is hers alone: Ben's key does not open her account.
            try (ClientSession s = connector.connect(hb, ben, b.id())) {
                assertThat(s.executeRemoteCommand("id -un").strip()).isEqualTo(ben);
            }
        } finally {
            shared.release(a);
            shared.release(b);
        }
        assertThat(shared.accountOf(a.id())).isEmpty();
        assertThat(shared.accountOf(b.id())).isEmpty();
    }
}
