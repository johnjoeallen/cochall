package net.classesarecode.triplej.cochall.ssh;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Reaches the shared demo machine's account helper with the same control key as the sandbox wrapper, as the account that may run only that helper. */
@Component
@ConditionalOnProperty(name = "shellogue.demo.shared.enabled", havingValue = "true")
class SshAccountControl implements AccountControl {

    private final SshConnector connector;
    private final String host;
    private final int port;
    private final String user;
    private final String hostKey;

    SshAccountControl(SshConnector connector,
                      @Value("${shellogue.demo.sandbox-host}") String host,
                      @Value("${shellogue.demo.control-port}") int port,
                      @Value("${shellogue.demo.shared.control-user}") String user,
                      @Value("${shellogue.demo.control-host-key:}") String hostKey) {
        this.connector = connector;
        this.host = host;
        this.port = port;
        this.user = user;
        this.hostKey = hostKey == null ? "" : hostKey.strip();
    }

    @Override
    public SandboxControl.Result run(String command) { return SshSandboxControl.exec(connector, host, port, user, hostKey, command); }
}
