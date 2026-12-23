package net.classesarecode.triplej.cochall.auth;

import java.util.List;
import java.util.UUID;

/** What a person can reach on hosts, to be brought into line when their account is disabled or enabled. */
public interface UserHostAccess {

    /**
     * Ends the person's shells and terminals if the account is disabled, and installs or removes their keys on the hosts they are
     * granted to match, with the administrator's management key. Returns one line for each host where that could not be done.
     */
    List<String> apply(UUID userId, UUID adminId);

    /** Ends the person's shells and terminals, and closes the connections their pages hold to them. */
    void endShells(UUID userId);
}
