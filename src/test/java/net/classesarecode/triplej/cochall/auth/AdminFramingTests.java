package net.classesarecode.triplej.cochall.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** The app shows an administration page in a frame beside its sidebar, so only those pages may be framed, and only by the app. */
class AdminFramingTests {

    @Test
    void anAdminPageMayBeFramedByTheAppItselfAndNothingElse() {
        assertThat(SecurityConfig.ADMIN_CSP).contains("frame-ancestors 'self'").doesNotContain("frame-ancestors 'none'");
        assertThat(SecurityConfig.ADMIN_CSP.replace("frame-ancestors 'self'", "frame-ancestors 'none'")).as("otherwise as strict as any page")
                .isEqualTo(SecurityConfig.STRICT_CSP);
        assertThat(SecurityConfig.ADMIN_CSP).contains("script-src 'self'").doesNotContain("unsafe");
    }

    @Test
    void onlyAdminPathsAndTheAccountPageGetTheFramablePolicy() {
        // The account page is shown beside the sidebar like an administration page (the Account entry and the passkey offer open it there).
        for (String path : new String[] { "/admin/users", "/admin/hosts", "/admin/hosts/3", "/admin/demo", "/admin/audit", "/admin/terminal-programs", "/account", "/account/passkeys/remove" }) {
            assertThat(SecurityConfig.ADMIN_PAGE.matches(new MockHttpServletRequest("GET", path))).as(path).isTrue();
        }
        for (String path : new String[] { "/", "/login", "/forgot", "/api/me", "/terminal.html", "/accounts", "/webauthn/register" }) {
            assertThat(SecurityConfig.ADMIN_PAGE.matches(new MockHttpServletRequest("GET", path))).as(path).isFalse();
        }
    }
}
