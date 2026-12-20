package net.classesarecode.triplej.cochall.ssh;

/**
 * One shared demo machine: a VM where every demo person has a named account. There is one per distribution, so a person chooses
 * a distribution by choosing a machine. {@code port} is the VM's SSH port, used both by the person's shell and by Cochall's
 * account helper; {@code hostKey} is the VM's pinned ssh-ed25519 host key.
 */
public record DemoMachine(String key, String label, String host, int port, String hostKey) { }
