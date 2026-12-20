package net.classesarecode.triplej.cochall.ssh;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.EnumSet;

import org.apache.sshd.client.channel.ChannelExec;
import org.apache.sshd.client.channel.ClientChannelEvent;
import org.apache.sshd.client.session.ClientSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Reaches a shared demo machine's account helper over SSH with Cochall's own control key, to the machine's pinned host key, through the
 * egress policy, as the account that may run only that helper.
 */
@Component
@ConditionalOnProperty(name = "shellogue.demo.enabled", havingValue = "true")
class SshAccountControl implements AccountControl {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final SshConnector connector;
    private final String user;

    SshAccountControl(SshConnector connector, @Value("${shellogue.demo.shared.control-user}") String user) {
        this.connector = connector;
        this.user = user;
    }

    @Override
    public Result run(DemoMachine machine, String command) {
        if (machine.hostKey().isEmpty()) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE,
                    "The host key of " + machine.label() + " is not configured (COCHALL_DEMO_MACHINES, or COCHALL_DEMO_CONTROL_HOST_KEY for a single machine). Run: demo-vm/vm.sh host-key");
        }
        Host control = new Host("demo-control", machine.host(), machine.port(), null, machine.hostKey(), SshConnector.fingerprintOf(machine.hostKey()));
        try (ClientSession session = connector.connectControl(control, user);
             ChannelExec ch = session.createExecChannel(command)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            ch.setOut(out);
            ch.setErr(err);
            ch.open().verify(TIMEOUT);
            ch.waitFor(EnumSet.of(ClientChannelEvent.CLOSED), TIMEOUT);
            Integer status = ch.getExitStatus();
            return new Result(status == null ? 255 : status, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new SshFailure(SshFailure.Kind.UNREACHABLE, machine.label() + " could not be reached (" + SshConnector.rootMessage(e) + ").", e);
        }
    }
}
