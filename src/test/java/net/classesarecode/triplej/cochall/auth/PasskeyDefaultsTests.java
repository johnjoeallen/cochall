package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Where passkeys are allowed from, and the relying-party id, when they are not set: the browser refuses an id that is not its own domain. */
class PasskeyDefaultsTests {

    private static final String[] NONE = {};

    @Test
    void behindAProxyTheAllowedOriginsGiveTheSiteWithoutExtraSettings() {
        var origins = SecurityConfig.passkeyOrigins(NONE, new String[] { "https://cochall.apps.example.net", "https://*.example.net" }, "http://localhost:8080");
        assertThat(origins).containsExactly("https://cochall.apps.example.net");
        assertThat(SecurityConfig.relyingPartyId("", origins)).isEqualTo("cochall.apps.example.net");
    }

    @Test
    void aWildcardIsNeverUsedAsAPasskeyOrigin() {
        var origins = SecurityConfig.passkeyOrigins(NONE, new String[] { "https://*.example.net" }, "https://site.example.net/");
        assertThat(origins).containsExactly("https://site.example.net");
    }

    @Test
    void theConfiguredPasskeySettingsWinOverEverythingElse() {
        var origins = SecurityConfig.passkeyOrigins(new String[] { "https://id.example.com/" }, new String[] { "https://other.example.net" }, "https://site.example.net");
        assertThat(origins).containsExactly("https://id.example.com");
        assertThat(SecurityConfig.relyingPartyId("example.com", origins)).isEqualTo("example.com");
    }

    @Test
    void withNothingSetItIsThePublicUrlWithItsPort() {
        var origins = SecurityConfig.passkeyOrigins(NONE, NONE, "http://localhost:8080");
        assertThat(origins).containsExactly("http://localhost:8080");
        assertThat(SecurityConfig.relyingPartyId(null, origins)).isEqualTo("localhost");
    }
}
