package net.classesarecode.triplej.cochall.auth;

/** Gives a demo user a named account on the shared demo machine. Implemented by the shared machine service when it is switched on. */
public interface SharedAccountAssigner {

    /** Throws IllegalArgumentException if the name is not allowed or is taken. */
    void assign(AppUser user, String username);

    /**
     * Null if this name can be given to someone on the shared machine, else why not, in words for an administrator. The name is only the
     * Linux account's: it has nothing to do with Cochall usernames, so a real user called the same is no obstacle.
     */
    String problemWith(String username);

    /** Removes the person's account on the shared machine and everything in their home directory. A no-op if they have none. */
    void release(AppUser user);
}
