package net.classesarecode.triplej.cochall.ssh;

/** Runs one command on a shared demo machine's account helper (demo-vm/cochall-accounts), through its forced command. */
public interface AccountControl {

    record Result(int exit, String out, String err) {
        public boolean ok() { return exit == 0; }
    }

    /** {@code command} is what the helper receives as SSH_ORIGINAL_COMMAND, e.g. {@code list}. */
    Result run(DemoMachine machine, String command);
}
