package net.classesarecode.triplej.cochall.ai;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Cochall's own help, squeezed for the assistant, and the rule for when it goes with a question. It is made from the same
 * pages the user reads ({@code help/*.md}), so it cannot fall behind them: each page is tidied (links, emphasis, table
 * rules and blank lines dropped) and cut to a size, and only the pages that fit the question are sent, with a one-line
 * list of all the others so the answer can point at {@code /help <page>}.
 *
 * <p>A question is taken to be about Cochall only when it says so ("Cochall", a {@code /command} that is a page, or
 * a phrase that is Cochall's own: dashboard, pin icon, live panel, AI context, ...). Ordinary Linux questions
 * ("why is /var full") get nothing extra, so they cost nothing more than before.
 */
final class AiHelp {

    static final int MAX_PAGE = 1_800;      // characters of one page
    static final int MAX_PAGES = 3;         // pages sent with one question
    static final int MAX_BYTES = 9_500;     // the whole block
    static final int COMMANDS_PAGE = 5_000; // the visualisation page keeps its whole table of commands and the exact form each is drawn from
    static final String COMMANDS = "visualisation";
    static final int KEYS_PAGE = 3_200;     // the shortcuts page keeps its whole table of keys
    static final String KEYS = "shortcuts";

    /** How much of a page is kept: most are cut at a page's worth, the two that are tables of exact forms keep theirs. */
    static int capFor(String page) { return page.equals(COMMANDS) ? COMMANDS_PAGE : page.equals(KEYS) ? KEYS_PAGE : MAX_PAGE; }
    static final int SUMMARY = 80;          // characters of a page's line in the list

    /** One help page: its name ({@code /help <name>}), a one-line summary, and its tidied text. */
    record Page(String name, String summary, String text) { }

    /** What goes with a question: the text, and the names of the pages in it. */
    record Selection(String text, List<String> pages) { }

    private record Rule(Pattern pattern, List<String> pages) {
        Rule(String regex, String... pages) { this(Pattern.compile(regex, Pattern.CASE_INSENSITIVE), List.of(pages)); }
    }

    /** Phrases that are Cochall's own, and the pages that answer them. A plain word such as "table" or "stop" is not here: it is Linux's too. */
    private static final List<Rule> RULES = List.of(
            new Rule("\\bdashboard\\b|\\bpin(ned|ning)? (it|this|that|a|the|my|panel|output|icon|button)\\b|\\bpin (icon|button)\\b|\\bpinned panels?\\b", "pin"),
            new Rule("\\bvisuali[sz]ation (mode|setting|is (on|off))\\b|\\b(turn|switch) (on|off) (the )?visuali[sz]\\w*|\\bvisual (mode|view)\\b|\\braw (view|output|mode)\\b|\\brecipes?\\b.*\\b(output|command|visual)|\\b(output|command|visual)\\b.*\\brecipes?\\b", "visualisation", "visual"),
            new Rule("\\bvisuali[sz](e|es|ed|ing|ation|ations|er|ers)\\b|(?<![\\w-])graph(s|ical|ically)?\\b|\\bgraphics?\\b", "visualisation", "visual"),
            new Rule("\\b(which|what|any)\\b.{0,40}\\b(visuals?|charts?|graphs?|rings?|donuts?|doughnuts?)\\b"
                    + "|\\b(which|what)\\b.{0,30}\\b(drawn|shown|displayed|rendered)\\b.{0,8}\\b(as|in|with)\\b.{0,3}\\b(an? )?(rings?|donuts?|bars?|tables?|trees?|charts?|graphs?)\\b"
                    + "|\\b(rings?|donuts?|doughnuts?|pie)\\b.{0,12}\\b(style |type |shaped? )?(charts?|graphs?|visuals?|views?)\\b"
                    + "|\\b(charts?|graphs?|visuals?)\\b.{0,20}\\b(rings?|donuts?|doughnuts?|pie)\\b"
                    + "|\\b(as|in) (an? )?(rings?|donuts?|doughnuts?|pie)\\b(?! (buffer|tone|road|finger))"
                    + "|\\b(chart|graph|plot|draw|render|diagram|bars?|rings?|donut|doughnut|pie)\\b.{0,30}\\b(output|results?|panel)\\b"
                    + "|\\b(output|results?|panel)\\b.{0,30}\\b(as|in|into|like|with) (a |an )?(chart|graph|table|tree|bars?|rings?|donut|pie|diagram|picture|colou?rs?)\\b"
                    + "|\\b(prettier|nicer|easier to read|more readable) (output|results?)\\b|\\b(output|results?)\\b.{0,12}\\b(prettier|nicer|easier to read|more readable)\\b|\\brender\\b.{0,20}\\b(md|markdown|json|csv|tsv)\\b", "visualisation", "visual"),
            new Rule("\\blive (panel|button|update|refresh)\\w*|\\bmake (it|this|that|the|a)( panel)? live\\b|\\brefresh(es|ing)? (the |a |this |that )?panel\\b|\\bauto-?refresh|\\blive\\b.{0,40}\\b(grey|gray|disabled|not available|unavailable|can'?t|cannot|won'?t)\\b|\\b(can'?t|cannot|why)\\b.{0,40}\\blive\\b|\\b(refresh|live|update)\\w* (time|interval|rate|speed|frequency)\\b|\\bhow (often|fast|quickly)\\b.{0,30}\\b(refresh|update|live|re-?run)|\\b(change|set|choose|pick|slow|speed)\\b.{0,25}\\b(refresh|update|live)\\b", "visualisation", "pin"),
            new Rule("\\bai (assistant|panel|mode|context|question)s?\\b|\\b(turn|switch) (on|off) (the )?ai\\b|\\bai (on|off)\\b|\\bchat \\+ shell\\b|\\bchat only\\b|\\bcontext (button|level|mode|setting)\\b|\\bsent to the (ai|assistant)\\b", "ai"),
            new Rule("\\bkeyboard\\b|\\bshortcuts?\\b|\\bctrl ?\\+|\\bcmd ?\\+|\\balt ?\\+|\\boption ?\\+|\\bhotkeys?\\b|\\bkey ?bindings?\\b|\\b(up|down) arrow\\b|\\barrow keys?\\b", "shortcuts"),
            new Rule("\\b(suggested|suggests?|suggestion) commands?\\b|\\bwithout (asking|confirm\\w*)\\b|\\bskip (the )?confirm\\w*", "ai", "shortcuts"),
            new Rule("\\b(fold|collapse|expand)\\b.{0,30}\\bpanels?\\b|\\bpanels?\\b.{0,30}\\b(fold|collapse|expand)", "shortcuts", "visualisation"),
            new Rule("\\b(open|new|another|close|rename|name)\\b.{0,12}\\b(chat|terminal)s?\\b|\\bchats? (tab|and terminal)s?\\b|\\bterminal tabs?\\b", "chats-and-terminals", "chat", "terminal", "title"),
            new Rule("\\b(switch|move|jump|go|cycle|hop|navigate)\\b.{0,25}\\b(between|to|across|through)\\b.{0,25}\\b(chat|terminal|tab)s?\\b|\\b(next|previous|prev|other) (chat|terminal|tab)s?\\b", "chats-and-terminals", "shortcuts"),
            new Rule("\\bfull ?screen\\b|\\bctrl ?\\+ ?[wtn]\\b.{0,40}\\b(tab|close|terminal)|\\bclos\\w+ (the |my )?(browser )?(tab|window)\\b.{0,40}\\bterminal|\\bterminal\\b.{0,40}\\bclos\\w+ (the |my )?(browser )?(tab|window)", "terminal", "shortcuts"),
            new Rule("\\bdemo (machine|account|sandbox|host)s?\\b|\\bsandbox\\b", "demo"),
            new Rule("\\bexport\\b.{0,20}\\bcsv\\b|\\bcsv export\\b", "export"),
            new Rule("\\b(passkeys?|webauthn|fido2?|security keys?|hardware keys?)\\b|\\blost (my|your|a) (key|device)s?\\b.{0,30}\\b(sign|log) ?in\\b|\\b(sign|log) ?in\\b.{0,30}\\b(fingerprint|face id|biometric|pin)\\b", "passkeys"),
            new Rule("\\b(app|cochall|sidebar|ui|interface|screen)\\b.{0,40}\\b(themes?|dark|light|colou?rs?)\\b|\\b(themes?|dark|light|colou?rs?)\\b.{0,40}\\b(app|cochall|sidebar|ui|interface)\\b|\\b(dark|light) mode\\b|\\btheme (picker|box|button|toggle|switcher|selector)\\b|\\b(midnight indigo|graphite ember|forest ops|slate enterprise|paper mono|teal glass|catppuccin (mocha|latte)|kanagawa( wave)?)\\b", "themes"),
            new Rule("\\bsidebar\\b|\\bthis app\\b|\\bin shellogue\\b", "index"),
            new Rule("\\b(command box|command palette|slash commands?)\\b|\\bwhat can i type\\b", "input"));

    private static final Pattern SLASH = Pattern.compile("(?<![\\w/.~-])/([a-z][a-z-]*)\\b");

    private static volatile AiHelp shared;

    /** The help as shipped with the application. */
    static AiHelp shared() {
        AiHelp s = shared;
        if (s == null) shared = s = load();
        return s;
    }

    private final Map<String, Page> pages;
    private final String index;

    AiHelp(Map<String, Page> pages) {
        this.pages = pages;
        StringBuilder b = new StringBuilder("Help pages (the user reads one with /help <page>):\n");
        pages.values().stream().filter((p) -> !p.name().equals("index")).forEach((p) -> b.append("- ").append(p.name()).append(": ").append(p.summary()).append('\n'));
        this.index = b.toString();
    }

    static AiHelp load() {
        Map<String, Page> pages = new LinkedHashMap<>();
        try {
            Resource[] found = new PathMatchingResourcePatternResolver().getResources("classpath:/help/*.md");
            java.util.Arrays.sort(found, Comparator.comparing((r) -> String.valueOf(r.getFilename())));
            for (Resource r : found) {
                String file = r.getFilename();
                if (file == null || !file.endsWith(".md")) continue;
                String name = file.substring(0, file.length() - 3);
                String md = new String(r.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                pages.put(name, new Page(name, summary(md), compress(md, capFor(name))));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return new AiHelp(pages);
    }

    List<String> pageNames() { return List.copyOf(pages.keySet()); }

    Page page(String name) { return pages.get(name); }

    /**
     * What the page is, in a line: the first sentence of its opening paragraph, or, when a table or list comes before any
     * paragraph, its title. Short, because the line for every page goes with every question about Cochall.
     */
    static String summary(String md) {
        String title = "";
        for (String line : md.split("\n")) {
            String t = line.strip();
            if (t.isEmpty()) continue;
            if (t.startsWith("#")) { if (title.isEmpty()) title = tidyInline(t.replaceFirst("^#+\\s*", "")); continue; }
            if (t.startsWith("|") || t.startsWith("-") || t.startsWith(">")) break;   // no opening paragraph: the title will do
            t = tidyInline(t);
            int dot = t.indexOf(". ");
            if (dot > 0) t = t.substring(0, dot + 1);
            return t.length() > SUMMARY ? t.substring(0, SUMMARY - 3).stripTrailing() + "..." : t;
        }
        return title.length() > SUMMARY ? title.substring(0, SUMMARY - 3).stripTrailing() + "..." : title;
    }

    private static final Pattern IMAGE = Pattern.compile("!\\[[^\\]]*\\]\\([^)]*\\)");
    private static final Pattern LINK = Pattern.compile("\\[([^\\]]*)\\]\\([^)]*\\)");
    private static final Pattern BOLD = Pattern.compile("\\*\\*([^*]+)\\*\\*");
    private static final Pattern COMMENT = Pattern.compile("(?s)<!--.*?-->");

    /** A line with its markdown dressing taken off: links keep their text, emphasis goes. Code spans keep their backticks. */
    private static String tidyInline(String s) {
        String t = IMAGE.matcher(s).replaceAll("");
        t = LINK.matcher(t).replaceAll("$1");
        t = BOLD.matcher(t).replaceAll("$1");
        return t.replaceAll("[ \\t]+", " ").strip();
    }

    /** The page without what costs words and says nothing: links, emphasis, images, table rules, blank lines, and a long tail. */
    static String compress(String md) { return compress(md, MAX_PAGE); }

    static String compress(String md, int cap) {
        List<String> out = new ArrayList<>();
        for (String raw : COMMENT.matcher(md).replaceAll("").split("\n")) {
            String line = raw.strip();
            if (line.isEmpty()) { if (!out.isEmpty() && !out.get(out.size() - 1).isEmpty()) out.add(""); continue; }
            if (line.matches("\\|?[\\s:|-]+\\|?") && line.contains("-")) continue;                  // a table's rule line
            if (line.startsWith("#")) { out.add(tidyInline(line.replaceFirst("^#+\\s*", "")) + ":"); continue; }
            if (line.startsWith("|")) {                                                             // a table row: cells joined, no pipes at the ends
                line = line.replaceFirst("^\\|\\s*", "").replaceFirst("\\s*\\|$", "").replace("\\|", "/");
                out.add(tidyInline(line.replaceAll("\\s*\\|\\s*", " | ")));
                continue;
            }
            String t = tidyInline(line);
            if (t.isEmpty()) { if (!out.isEmpty() && !out.get(out.size() - 1).isEmpty()) out.add(""); continue; }   // an image on its own line
            out.add(t);
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) out.remove(out.size() - 1);
        String text = String.join("\n", out);
        if (text.length() <= cap) return text;
        String cut = text.substring(0, cap);
        int end = Math.max(cut.lastIndexOf(". "), cut.lastIndexOf('\n'));
        return (end > cap / 2 ? cut.substring(0, end + 1) : cut).stripTrailing() + "\n[cut: /help " + "<page> has the rest]";
    }

    /** Does the question look like it is about Cochall? */
    boolean aboutShellogue(String question) { return !score(question).isEmpty() || mentionsShellogue(question); }

    private static boolean mentionsShellogue(String q) { return q != null && named(q.toLowerCase(java.util.Locale.ROOT)); }

    /** The product is Cochall; it was Shellogue until it was renamed, and people (and old notes) still say that. */
    private static boolean named(String lower) { return lower.contains("cochall") || lower.contains("shellogue"); }

    /** Page name to how many times the question hit it: by /command, and by the phrases above. */
    private Map<String, Integer> score(String question) {
        Map<String, Integer> hits = new LinkedHashMap<>();
        if (question == null || question.isBlank()) return hits;
        Matcher m = SLASH.matcher(question);
        while (m.find()) if (pages.containsKey(m.group(1)) && !m.group(1).equals("index")) hits.merge(m.group(1), 3, Integer::sum);
        for (Rule r : RULES) {
            if (r.pattern().matcher(question).find()) for (String p : r.pages()) if (pages.containsKey(p)) hits.merge(p, 1, Integer::sum);
        }
        return hits;
    }

    /** What to send with the question, or null when it is not about Cochall. */
    Selection forQuestion(String question) {
        Map<String, Integer> hits = score(question);
        boolean named = mentionsShellogue(question);
        if (hits.isEmpty() && !named) return null;
        List<String> chosen = new ArrayList<>(hits.entrySet().stream()
                .sorted(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .limit(MAX_PAGES).map(Map.Entry::getKey).toList());
        if (chosen.isEmpty() && pages.containsKey("index")) chosen.add("index");
        StringBuilder b = new StringBuilder(index);
        List<String> used = new ArrayList<>();
        for (String name : chosen) {
            String piece = "\n== /help " + name + " ==\n" + pages.get(name).text() + "\n";
            if (b.toString().getBytes(StandardCharsets.UTF_8).length + piece.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) break;
            b.append(piece);
            used.add(name);
        }
        return new Selection(b.toString(), List.copyOf(used));
    }
}
