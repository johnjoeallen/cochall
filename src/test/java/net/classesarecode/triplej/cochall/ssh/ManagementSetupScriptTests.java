package net.classesarecode.triplej.cochall.ssh;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class ManagementSetupScriptTests {

    static final String KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIAbcdefghijklmnopqrstuvwxyz0123456789ABCDEFGH";

    static final String WAKE = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIWakeKeyNotReal000000000000000000000000000";

    @Test
    void theScriptCarriesTheAccountTheKeyAndTheHelperAndNothingUnexpanded() throws Exception {
        String s = ManagementSetupScript.render("web-1", "fleet-ops", KEY, "alice", WAKE, false);
        assertThat(s).startsWith("#!/bin/sh").contains("ACCOUNT='fleet-ops'")
                .contains("ADMIN_KEY='" + KEY + " cochall-admin:alice'")
                .contains("# cochall-authkeys <account>")
                .contains("# cochall-allow:")
                .contains("WAKE_KEY='" + WAKE + "'").contains("# cochall-wake")
                .doesNotContain("@@");
    }

    @Test
    void valuesThatCouldInjectShellAreRefused() {
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", "x'; rm -rf /; '", KEY, "alice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", "root", KEY, "alice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", "ops", KEY + "'; id; '", "alice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", "ops", KEY, "al'ice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("Web 1", "ops", KEY, "alice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", null, KEY, "alice", WAKE, false)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> ManagementSetupScript.render("web-1", "ops", KEY, "alice", WAKE + "'; id; '", false)).isInstanceOf(IllegalArgumentException.class);
    }
}
