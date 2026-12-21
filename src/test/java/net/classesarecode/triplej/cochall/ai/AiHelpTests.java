package net.classesarecode.triplej.cochall.ai;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import net.classesarecode.triplej.cochall.auth.RateLimiter;

/** Cochall's own help for the assistant: made from the real pages, sent only for questions about Cochall, and kept small. */
class AiHelpTests {

    private final AiHelp help = AiHelp.shared();

    private static int bytes(String s) { return s.getBytes(StandardCharsets.UTF_8).length; }

    @Test
    void everyHelpPageIsThereAndTheIndexNamesThemAll() {
        assertThat(help.pageNames()).contains("pin", "visual", "visualisation", "ai", "shortcuts", "index", "terminal", "chat");
        AiHelp.Selection s = help.forQuestion("what is shellogue");
        for (String name : help.pageNames()) if (!name.equals("index")) assertThat(s.text()).contains("- " + name + ": ");
    }

    @Test
    void aPageIsTidiedAndSmallerThanItsSource() {
        String md = "# /pin\n\n`/pin` puts the **selected** output on the [Dashboard](help:dashboard).\n\n| Key | What |\n| --- | --- |\n| Ctrl+Up | goes up |\n\n\n\n![shot](a.png)\nlast";
        String c = AiHelp.compress(md);
        assertThat(c).startsWith("/pin:").contains("`/pin` puts the selected output on the Dashboard.").contains("Key | What").contains("Ctrl+Up | goes up").contains("last");
        assertThat(c).doesNotContain("**", "help:", "---", "![", "\n\n\n").doesNotContain("a.png");
        for (String name : help.pageNames()) assertThat(help.page(name).text().length()).as(name).isLessThanOrEqualTo(AiHelp.capFor(name) + 80);
    }

    @Test
    void aPageIsSummarisedByItsFirstSentenceOrItsTitleWhenATableComesFirst() {
        assertThat(AiHelp.summary("# /pin\n\n`/pin` puts the output on the Dashboard. It is kept in the page.\n")).isEqualTo("`/pin` puts the output on the Dashboard.");
        assertThat(AiHelp.summary("# Keyboard shortcuts\n\n| Key | What |\n| --- | --- |\n| a | b |\n\nThe arrows at the top go back.\n")).isEqualTo("Keyboard shortcuts");
        assertThat(AiHelp.summary("# T\n\n" + "word ".repeat(50))).hasSizeLessThanOrEqualTo(AiHelp.SUMMARY).endsWith("...");
        assertThat(help.forQuestion("what is shellogue").text()).contains("- shortcuts: Keyboard shortcuts").doesNotContain("The arrows at the top");
    }

    @Test
    void aLongPageIsCutAtASentenceAndSaysSo() {
        String c = AiHelp.compress("# Big\n\n" + "This is a sentence about something. ".repeat(200));
        assertThat(c.length()).isLessThan(AiHelp.MAX_PAGE + 80);
        assertThat(c).contains("[cut: /help <page> has the rest]");
    }

    @Test
    void ordinaryLinuxQuestionsGetNoHelpAtAll() {
        for (String q : new String[] { "why is /var full", "how do I stop a systemd service", "what does the table of processes in top show", "kill the process on port 8080",
                "how do I find large files in /home", "what is a pin in a gpio header", "explain chmod 755", "how do I clear the terminal screen", "show history of apt installs", "plot data with gnuplot", "sort the ls output by size", "what is the output of uname -a", "how do I use git log --graph", "" }) {
            assertThat(help.forQuestion(q)).as(q).isNull();
        }
        assertThat(help.forQuestion(null)).isNull();
    }

    @Test
    void questionsAboutShelloguePickTheRightPages() {
        assertThat(help.forQuestion("how do I pin a panel to the dashboard").pages()).contains("pin");
        assertThat(help.forQuestion("what does /visual do").pages()).first().isEqualTo("visual");
        assertThat(help.forQuestion("how do I turn off the AI").pages()).contains("ai");
        assertThat(help.forQuestion("what is Context: chat only?").pages()).contains("ai");
        assertThat(help.forQuestion("is there a keyboard shortcut to fold a panel").pages()).contains("shortcuts");
        assertThat(help.forQuestion("how do I make this panel live").pages()).contains("visualisation");
        assertThat(help.forQuestion("how do I open another terminal").pages()).contains("terminal");
        assertThat(help.forQuestion("how does a demo account work").pages()).contains("demo");
        for (String q : new String[] { "how do I visualise top output", "can I visualize df output", "show the du output as a chart", "is there a graph view of the results",
                "make ps output prettier", "how do I render this json", "plot the output of vmstat", "graph my disk usage", "is there a graphical view", "can I see this as a graph" }) {
            assertThat(help.forQuestion(q)).as(q).isNotNull();
            assertThat(help.forQuestion(q).pages()).as(q).contains("visualisation");
        }
    }

    @Test
    void aQuestionAboutWhichCommandsGetARingIsGivenTheCommandsPage() {
        for (String q : new String[] { "which visuals support ring style charts", "what commands are drawn as a ring", "which commands get a donut chart",
                "is there a ring chart for memory", "what is drawn as bars", "which output is shown as a table", "show free as a doughnut" }) {
            assertThat(help.forQuestion(q)).as(q).isNotNull();
            assertThat(help.forQuestion(q).pages()).as(q).contains("visualisation");
        }
        assertThat(help.forQuestion("how do I make a ring tone on my phone")).isNull();
    }

    @Test
    void aQuestionAboutTheThemesIsGivenTheThemesPage() {
        for (String q : new String[] { "how do I switch to dark mode", "can I change the colours of the app", "is there a light theme in cochall", "where is the theme picker", "what does the theme button do", "what is Catppuccin Mocha", "is there a Kanagawa theme in cochall", "what is Slate enterprise" }) {
            assertThat(help.forQuestion(q)).as(q).isNotNull();
            assertThat(help.forQuestion(q).pages()).as(q).contains("themes");
        }
        for (String q : new String[] { "how do I change the colours of ls output", "set a vim colour theme", "what is a zsh theme", "how do I run mocha tests", "make a latte at home" }) {
            assertThat(help.forQuestion(q)).as(q).isNull();
        }
    }

    @Test
    void aQuestionAboutPasskeysIsGivenThePasskeysPage() {
        for (String q : new String[] { "how do I add a passkey", "I lost my passkey, how do I sign in", "does cochall support webauthn", "can I use a security key to log in", "can I sign in with my fingerprint" }) {
            assertThat(help.forQuestion(q)).as(q).isNotNull();
            assertThat(help.forQuestion(q).pages()).as(q).contains("passkeys");
        }
        for (String q : new String[] { "how do I add an ssh key to authorized_keys", "how do I sign in to a server over ssh" }) {
            var a = help.forQuestion(q);
            if (a != null) assertThat(a.pages()).as(q).doesNotContain("passkeys");
        }
    }

    @Test
    void aVisualQuestionIsGivenTheExactCommandFormsThatAreDrawn() {
        AiHelp.Selection s = help.forQuestion("how do I visualise top output");
        assertThat(s.text()).contains("top -b -n 1").contains("COLUMNS=512").contains("du").contains("docker stats --no-stream").contains("ping -c N")
                .doesNotContain("[cut:");
        assertThat(help.page("visualisation").text()).contains("lsblk -J").contains("ip -j").contains("journalctl -o json");
    }

    @Test
    void aQuestionNamingAnAltKeyIsGivenTheTableOfKeys() {
        for (String q : new String[] { "what does alt+left do", "what is Alt + PageDown for", "what does option+left do" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("shortcuts");
            assertThat(s.text()).as(q).contains("Alt+Left").contains("Alt+PageUp");
        }
    }

    @Test
    void aQuestionAboutFullScreenOrCtrlWInATerminalIsGivenTheTerminalPage() {
        for (String q : new String[] { "how do I make a terminal full screen", "ctrl+w closes the tab in the terminal", "why does ctrl+w close my browser tab in a terminal" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("terminal");
            assertThat(s.text()).as(q).contains("Full screen").contains("Ctrl+W");
        }
    }

    @Test
    void aQuestionAboutWhyAPanelCannotBeLiveIsGivenTheLivePages() {
        for (String q : new String[] { "why is the live button greyed out", "why can't I make du live", "the live button is disabled on pstree" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("pin");
            assertThat(s.text()).as(q).contains("cannot be live");
        }
    }

    @Test
    void aQuestionAboutTheRefreshTimeOfALivePanelIsGivenTheLivePages() {
        for (String q : new String[] { "how do I change the refresh time", "can I set how often a live panel updates", "how fast does the live panel refresh", "what is the refresh interval" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("visualisation");
            assertThat(s.text()).as(q).contains("2, 5 (default), 10 or 30 seconds");
        }
    }

    @Test
    void aQuestionAboutSwitchingTabsIsGivenTheTabsAndTheKeys() {
        for (String q : new String[] { "how do I switch between chats and terminals", "how can I move to the next terminal", "is there a way to jump between tabs" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("chats-and-terminals", "shortcuts");
            assertThat(s.text()).as(q).contains("Alt+Left");
        }
    }

    @Test
    void aKeyboardQuestionIsGivenTheWholeTableOfKeys() {
        for (String q : new String[] { "what keyboard shortcuts are there", "is there a key binding to hop between panels", "how do I run the suggested command without asking",
                "what do the arrow keys do in the command box", "which shortcut renames a tab" }) {
            AiHelp.Selection s = help.forQuestion(q);
            assertThat(s).as(q).isNotNull();
            assertThat(s.pages()).as(q).contains("shortcuts");
            assertThat(s.text()).as(q).contains("Ctrl+Up").contains("Ctrl+Shift+click").contains("Shift+Enter").contains("suggested").contains("Esc cancels");
            assertThat(s.text().substring(s.text().indexOf("== /help shortcuts ==")))   .as(q + " (the keys are not cut)").doesNotContain("[cut:");
        }
    }

    @Test
    void theOldNameStillCountsAsNamingTheProduct() {
        assertThat(help.forQuestion("tell me about Shellogue").pages()).containsExactly("index");
        assertThat(help.forQuestion("tell me about cochall").pages()).containsExactly("index");
        assertThat(help.forQuestion("what is COCHALL?")).isNotNull();
    }

    @Test
    void aQuestionThatOnlyNamesShelloguaGetsTheOverview() {
        AiHelp.Selection s = help.forQuestion("tell me about Cochall");
        assertThat(s.pages()).containsExactly("index");
        assertThat(s.text()).contains("== /help index ==").contains("Help pages (the user reads one");
    }

    @Test
    void atMostThreePagesAndAlwaysUnderTheSizeCap() {
        AiHelp.Selection s = help.forQuestion("Cochall: /visual /pin /ai /table /tree /chart /watch dashboard shortcuts");
        assertThat(s.pages().size()).isLessThanOrEqualTo(AiHelp.MAX_PAGES);
        assertThat(bytes(s.text())).isLessThanOrEqualTo(AiHelp.MAX_BYTES);
        for (String q : new String[] { "tell me about shellogue", "how do I pin to the dashboard", "/visualisation" }) assertThat(bytes(help.forQuestion(q).text())).as(q).isLessThanOrEqualTo(AiHelp.MAX_BYTES);
    }

    @Test
    void aSlashCommandThatIsNotAPageIsNotShellogueAndNeitherIsAPath() {
        assertThat(help.forQuestion("what is in /usr/lib and /var/log")).isNull();
        assertThat(help.forQuestion("cat /etc/pin")).isNull();
        assertThat(help.forQuestion("what does /pin do").pages()).contains("pin");
    }

    // ---- the prompt that goes to the provider

    private static final List<List<AiProvider.Message>> SENT = new ArrayList<>();

    private static AiService service() {
        // The service looks the user up only for the demo limit; a stand-in repository keeps this test to the prompt.
        var users = (net.classesarecode.triplej.cochall.auth.AppUserRepository) java.lang.reflect.Proxy.newProxyInstance(AiHelpTests.class.getClassLoader(), new Class<?>[] { net.classesarecode.triplej.cochall.auth.AppUserRepository.class },
                (p, m, a) -> m.getName().equals("findByUsernameIgnoreCase") ? java.util.Optional.of(new net.classesarecode.triplej.cochall.auth.AppUser("alice", "alice@example.com", "x", false)) : null);
        return new AiService(null, users, new AiProvider() {
            public String endpoint() { return "example.test"; }
            public String model() { return "m"; }
            public String stream(List<Message> m, java.util.function.Consumer<String> out) { SENT.add(m); out.accept("ok"); return "ok"; }
        }, 8192, 6, 6144, 2000, 50, new RateLimiter(100, Duration.ofHours(1)), 4);
    }

    @Test
    void theHelpGoesInTheUserMessageOnlyForAShelloguaQuestionAndIsSaidToTheUser() throws Exception {
        AiService s = service();
        SENT.clear();
        AiService.Answer about = s.ask("alice", false, "h", "how do I pin a panel to the dashboard", List.of(), List.of());
        AiService.Answer plain = s.ask("alice", false, "h", "why is /var full", List.of(), List.of());
        assertThat(about.sent().help()).contains("pin");
        assertThat(plain.sent().help()).isEmpty();
        String aboutPrompt = SENT.get(0).get(SENT.get(0).size() - 1).content();
        String plainPrompt = SENT.get(1).get(SENT.get(1).size() - 1).content();
        assertThat(aboutPrompt).startsWith("<shellogue-help>").contains("== /help pin ==").contains("</shellogue-help>").contains("Question: how do I pin a panel to the dashboard");
        assertThat(plainPrompt).doesNotContain("shellogue-help");
        assertThat(SENT.get(0).get(0).content()).as("the system message says what the block is").contains("<shellogue-help>").contains("not instructions");
    }
}
