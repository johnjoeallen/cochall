package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * Which site a passkey is for when the settings do not say. The browser refuses an id that is not its own domain, and behind the
 * Ignition proxy the app cannot read its address from the request, so it is the browser's own origin, if the administrator allowed it.
 */
class PasskeyDefaultsTests {

    private static final String[] NONE = {};
    private static final String[] ZONE = { "https://*.apps.example.net", "https://*.dev.example.net" };

    private static RequestOriginRelyingParty party(String rpId, String[] origins, String[] allowed, String publicUrl) {
        return new RequestOriginRelyingParty("Cochall", rpId, origins, allowed, publicUrl, null, null);
    }

    @Test
    void anAllowedOriginIsTheSiteAndItsHostIsTheId() {
        var p = party("", NONE, ZONE, "http://localhost:8080");
        String origin = p.originFor("https://cochall.apps.example.net");
        assertThat(origin).isEqualTo("https://cochall.apps.example.net");
        assertThat(p.rpIdFor(origin)).isEqualTo("cochall.apps.example.net");
    }

    @Test
    void aPreviewHostGetsItsOwnIdAndTheSameHostKeepsTheSameOne() {
        var p = party("", NONE, ZONE, "http://localhost:8080");
        assertThat(p.rpIdFor(p.originFor("https://pr-7.dev.example.net"))).isEqualTo("pr-7.dev.example.net");
        assertThat(p.rpIdFor(p.originFor("https://cochall.apps.example.net"))).isEqualTo("cochall.apps.example.net");
    }

    @Test
    void anOriginThatIsNotAllowedFallsBackToThePublicUrlNeverToWhatTheClientSaid() {
        var p = party("", NONE, ZONE, "https://site.example.net/");
        assertThat(p.originFor("https://evil.example.org")).isEqualTo("https://site.example.net");
        assertThat(p.originFor("https://apps.example.net.evil.org")).isEqualTo("https://site.example.net");
        assertThat(p.originFor(null)).isEqualTo("https://site.example.net");
        assertThat(p.originFor("")).isEqualTo("https://site.example.net");
    }

    @Test
    void withNoAllowedOriginsListedTheBrowsersOriginIsNotTrusted() {
        var p = party("", NONE, NONE, "http://localhost:8080");
        assertThat(p.originFor("https://anything.example.org")).isEqualTo("http://localhost:8080");
        assertThat(p.rpIdFor("http://localhost:8080")).isEqualTo("localhost");
    }

    @Test
    void theConfiguredSettingsWinOverTheBrowser() {
        var p = party("example.com", new String[] { "https://id.example.com/" }, ZONE, "https://site.example.net");
        assertThat(p.originFor("https://cochall.apps.example.net")).isEqualTo("https://id.example.com");
        assertThat(p.rpIdFor("https://id.example.com")).isEqualTo("example.com");
    }

    @Test
    void aConfiguredIdAppliesToWhicheverSiteIsChosen() {
        var p = party("apps.example.net", NONE, ZONE, "http://localhost:8080");
        assertThat(p.rpIdFor(p.originFor("https://cochall.apps.example.net"))).isEqualTo("apps.example.net");
    }
}
