package net.classesarecode.triplej.cochall.auth;

import org.springframework.ui.Model;

/** What the page that shows a new recovery code needs: the only time the secret is ever shown. */
final class RecoveryCodePage {

    private RecoveryCodePage() { }

    static void fill(Model m, String username, String url, boolean replaced) {
        m.addAttribute("username", username);
        m.addAttribute("url", url);
        m.addAttribute("qr", QrCodes.svgDataUri(url));
        m.addAttribute("replaced", replaced);
    }
}
