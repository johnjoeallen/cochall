package net.classesarecode.triplej.cochall.ssh;

/** Runs one command on the shared demo machine's account helper (demo-vm/cochall-accounts), through its forced command. */
public interface AccountControl {

    /** {@code command} is what the helper receives as SSH_ORIGINAL_COMMAND, e.g. {@code list}. */
    SandboxControl.Result run(String command);
}
