package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class SetupScriptLinksTests {

    @Test
    void aLinkWorksForItsLifetimeOnly() {
        var now = new AtomicReference<>(Instant.parse("2026-01-01T00:00:00Z"));
        var links = new SetupScriptLinks(new Clock() {
            @Override public java.time.ZoneId getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId z) { return this; }
            @Override public Instant instant() { return now.get(); }
        });
        UUID host = UUID.randomUUID(), admin = UUID.randomUUID();
        String token = links.create(host, admin);

        assertThat(links.find(token)).hasValueSatisfying(l -> assertThat(l.hostId()).isEqualTo(host));
        assertThat(links.find("nonsense")).isEmpty();
        now.set(now.get().plus(SetupScriptLinks.LIFETIME).minusSeconds(1));
        assertThat(links.find(token)).isPresent();
        now.set(now.get().plusSeconds(1));
        assertThat(links.find(token)).isEmpty();
    }
}
