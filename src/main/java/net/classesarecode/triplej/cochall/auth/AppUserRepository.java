package net.classesarecode.triplej.cochall.auth;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;

public interface AppUserRepository extends JpaRepository<AppUser, UUID> {
    Optional<AppUser> findByUsernameIgnoreCase(String username);
    List<AppUser> findAllByEmailIgnoreCase(String email);

    /** The account an address names, when exactly one gives it. Shared addresses name nobody: those accounts sign in by username. */
    default Optional<AppUser> findOnlyByEmailIgnoreCase(String email) {
        var all = findAllByEmailIgnoreCase(email);
        return all.size() == 1 ? Optional.of(all.get(0)) : Optional.empty();
    }
    boolean existsByUsernameIgnoreCase(String username);
    Optional<AppUser> findFirstByAdminTrueOrderByCreatedAtAsc();
    long countByAdminTrueAndEnabledTrue();
    List<AppUser> findAllByOrderByUsernameAsc();
    List<AppUser> findAllByDemoTrueAndExpiresAtBefore(java.time.Instant when);
    long countByDemoTrueAndExpiresAtAfter(java.time.Instant when);
}
