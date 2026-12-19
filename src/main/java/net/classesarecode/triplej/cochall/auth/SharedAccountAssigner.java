package net.classesarecode.triplej.cochall.auth;

/** Gives a demo user a named account on the shared demo machine. Implemented by the shared machine service when it is switched on. */
public interface SharedAccountAssigner {

    /** Throws IllegalArgumentException if the name is not allowed or is taken. */
    void assign(AppUser user, String username);

    /** True if this name is already someone's shared account. */
    boolean taken(String username);

    /** Removes the person's account on the shared machine and everything in their home directory. A no-op if they have none. */
    void release(AppUser user);
}
