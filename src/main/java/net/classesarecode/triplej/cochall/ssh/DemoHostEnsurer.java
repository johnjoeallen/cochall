package net.classesarecode.triplej.cochall.ssh;

import java.util.UUID;

/** Makes sure a demo host's account exists on its machine before a shell is opened on it. Implemented by the shared machine service. */
public interface DemoHostEnsurer {
    /** Throws SshFailure if the account cannot be made ready. A no-op for a host that is not a demo host. */
    void ensure(Host host, UUID userId);
}
