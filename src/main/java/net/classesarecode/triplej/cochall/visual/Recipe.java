package net.classesarecode.triplej.cochall.visual;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tells Cochall how to turn one command's output into something it can draw: which commands it applies to, a short
 * list of steps, and how to show the result. It is data, not code (see docs/visualisation-recipes.md). A recipe that
 * does not fit the output simply produces nothing, and the raw text is shown.
 */
final class Recipe {

    private static final JsonMapper MAPPER = JsonMapper.builder().build();
    private static final Set<String> VIEWS = Set.of("bars", "donut", "lines", "table", "tree", "document");
    private static final long BUDGET_MILLIS = 1500;

    /** A variable read from the command line, such as the unit {@code free -m} prints in. The last argument that matches a rule wins. */
    private record Var(Object fallback, List<Rule> rules) {
        record Rule(Pattern arg, Object value) { }
    }

    /** A further table read from the same output, shown above the recipe's own view under its own heading. */
    private record Section(String title, List<Steps.Step> steps) { }

    private final String id;
    private final String title;
    private final Pattern command;
    private final Pattern firstLine;
    private final Set<String> names;
    private final Map<String, Var> vars;
    private final List<Steps.Step> steps;
    private final List<Section> sections;
    private final JsonNode view;
    private final String defaultView; // "table" or "chart" when the recipe says which to open with, else null
    private final Map<String, String> env; // what the command is run with when this recipe matches it (COLUMNS only), else empty
    private final String liveRefusal; // why a panel of this kind cannot be made live, or null when it can

    /** Why a tree or a document is never made live, when the recipe does not say otherwise. */
    private static final String TREE_REFUSAL = "A tree is drawn again from scratch each time, so it cannot stay open or closed as you left it. Run the command again to see it fresh.";
    private static final String DOCUMENT_REFUSAL = "A document is not a state that changes, so repeating it shows nothing new. Run the command again if the file changes.";

    private Recipe(String id, String title, Pattern command, Pattern firstLine, Set<String> names, Map<String, Var> vars, List<Steps.Step> steps, List<Section> sections, JsonNode view, String defaultView, Map<String, String> env, String liveRefusal) {
        this.env = env;
        this.liveRefusal = liveRefusal;
        this.id = id;
        this.title = title;
        this.command = command;
        this.firstLine = firstLine;
        this.names = names;
        this.vars = vars;
        this.steps = steps;
        this.sections = sections;
        this.view = view;
        this.defaultView = defaultView;
    }

    String id() { return id; }

    /** Reads and checks a recipe. Anything wrong is reported with where, so a bad file stops the application starting rather than failing later. */
    static Recipe parse(String json) {
        JsonNode r;
        try {
            r = MAPPER.readTree(json);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("not valid JSON: " + e.getMessage());
        }
        Steps.known(r, "id", "title", "match", "vars", "steps", "sections", "view", "default", "env", "live");
        String id = Steps.text(r, "id", null, true);
        if (!id.matches("[a-z][a-z0-9-]{0,40}")) throw new IllegalArgumentException("\"id\" must be lower case letters, digits and dashes");
        try {
            String title = Steps.text(r, "title", id, false);
            JsonNode match = r.get("match");
            if (match == null) throw new IllegalArgumentException("missing \"match\"");
            Steps.known(match, "command", "firstLine", "as");
            Pattern command = Steps.pattern(Steps.text(match, "command", null, true));
            Pattern firstLine = match.has("firstLine") ? Steps.pattern(match.get("firstLine").asString()) : null;

            // Names that /render <name> can use to ask for this recipe on any output, whatever command made it.
            Set<String> names = new java.util.LinkedHashSet<>();
            if (match.has("as")) {
                if (!match.get("as").isArray()) throw new IllegalArgumentException("\"as\" must be a list of names");
                for (JsonNode a : match.get("as")) {
                    if (!a.isString() || !a.asString().matches("[a-z][a-z0-9]{0,15}")) throw new IllegalArgumentException("\"as\" names are lower case letters and digits");
                    names.add(a.asString());
                }
            }

            Map<String, Var> vars = new LinkedHashMap<>();
            if (r.has("vars")) {
                for (var e : r.get("vars").properties()) {
                    Steps.known(e.getValue(), "default", "rules");
                    Object fallback = e.getValue().has("default") ? Steps.scalar(e.getValue().get("default")) : null;
                    List<Var.Rule> rules = new ArrayList<>();
                    if (e.getValue().has("rules")) {
                        for (JsonNode rule : e.getValue().get("rules")) {
                            Steps.known(rule, "arg", "value");
                            rules.add(new Var.Rule(Steps.pattern(Steps.text(rule, "arg", null, true)), Steps.scalar(rule.get("value"))));
                        }
                    }
                    vars.put(e.getKey(), new Var(fallback, rules));
                }
            }

            List<Steps.Step> steps = steps(r.get("steps"), vars.keySet());

            List<Section> sections = new ArrayList<>();
            if (r.has("sections")) {
                if (!r.get("sections").isArray()) throw new IllegalArgumentException("\"sections\" must be a list");
                for (JsonNode section : r.get("sections")) {
                    Steps.known(section, "title", "steps");
                    String heading = Steps.text(section, "title", null, true);
                    try {
                        sections.add(new Section(heading, steps(section.get("steps"), vars.keySet())));
                    } catch (IllegalArgumentException e) {
                        throw new IllegalArgumentException("section \"" + heading + "\": " + e.getMessage());
                    }
                }
            }

            JsonNode view = r.get("view");
            if (view == null || !view.isObject()) throw new IllegalArgumentException("missing \"view\"");
            String type = Steps.text(view, "type", null, true);
            if (!VIEWS.contains(type)) throw new IllegalArgumentException("view: unknown type \"" + type + "\" (known: " + new java.util.TreeSet<>(VIEWS) + ")");
            switch (type) {
                case "bars" -> { Steps.known(view, "type", "label", "value", "max", "colour", "tooltip"); Steps.text(view, "label", null, true); Steps.text(view, "value", null, true);
                    String colour = Steps.text(view, "colour", "blue", false);
                    if (!Set.of("blue", "threshold", "scale").contains(colour)) throw new IllegalArgumentException("view: \"colour\" is \"blue\", \"threshold\" or \"scale\""); }
                case "lines" -> { Steps.known(view, "type", "series", "unit"); if (Steps.text(view, "unit", "%", false).length() > 8) throw new IllegalArgumentException("view: \"unit\" is a short label such as \"ms\"");
                    if (!view.has("series") || Steps.strings(view.get("series"), "series").isEmpty() || Steps.strings(view.get("series"), "series").size() > 6) throw new IllegalArgumentException("view: \"series\" names from one to six columns"); }
                case "donut" -> {
                    Steps.known(view, "type", "label", "value", "total", "used", "remaining", "group", "each");
                    if (view.has("each")) {
                        // One ring a row (and one for all of them): swapon --show. Each row names its own total and used columns.
                        if (view.has("label") || view.has("value") || view.has("remaining") || view.has("group")) throw new IllegalArgumentException("view: \"each\" takes only \"total\" and \"used\" (the columns), not label, value, remaining or group");
                        for (String k : List.of("each", "total", "used")) Steps.text(view, k, null, true);
                    } else {
                        for (String k : List.of("label", "value", "total", "used", "remaining")) Steps.text(view, k, null, true);
                        Steps.text(view, "group", null, false); // a ring for each value of this column (free: Mem and Swap)
                    } }
                case "table" -> { Steps.known(view, "type", "label", "value", "sortable", "measures");
                    if (view.has("measures")) {
                        List<String> m = Steps.strings(view.get("measures"), "measures");
                        if (!view.has("label") || !view.has("value")) throw new IllegalArgumentException("view: \"measures\" needs the view to name a label and a value column");
                        if (m.size() < 2 || m.size() > 4) throw new IllegalArgumentException("view: \"measures\" names from two to four columns");
                    } }
                default -> Steps.known(view, "type");
            }
            String defaultView = r.has("default") ? Steps.text(r, "default", null, true) : null;
            if (defaultView != null) {
                if (!defaultView.equals("table") && !defaultView.equals("chart")) throw new IllegalArgumentException("\"default\" must be \"table\" or \"chart\"");
                if (type.equals("tree") || type.equals("document")) throw new IllegalArgumentException("\"default\" only applies to a table or a chart; a " + type + " has one view");
                boolean canChart = type.equals("bars") || type.equals("donut") || type.equals("lines") || (view.has("label") && view.has("value"));
                if (defaultView.equals("chart") && !canChart) throw new IllegalArgumentException("\"default\": \"chart\" needs the view to name a label and a value column");
            }
            String live = r.has("live") ? Steps.text(r, "live", null, true).strip() : null;
            if (live != null && (live.isEmpty() || live.length() > 240)) throw new IllegalArgumentException("\"live\" is the reason this cannot be made live, in a sentence of up to 240 characters");
            if (live == null && type.equals("tree")) live = TREE_REFUSAL;
            if (live == null && type.equals("document")) live = DOCUMENT_REFUSAL;
            return new Recipe(id, title, command, firstLine, Set.copyOf(names), vars, steps, List.copyOf(sections), view, defaultView, environment(r.get("env")), live);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("recipe \"" + id + "\": " + e.getMessage());
        }
    }

    private static List<Steps.Step> steps(JsonNode defs, Set<String> vars) {
        if (defs == null || !defs.isArray() || defs.size() == 0) throw new IllegalArgumentException("\"steps\" must be a non-empty list");
        List<Steps.Step> steps = new ArrayList<>();
        int n = 0;
        for (JsonNode def : defs) {
            n++;
            try {
                steps.add(Steps.parse(def, vars));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("step " + n + ": " + e.getMessage());
            }
        }
        return List.copyOf(steps);
    }

    /**
     * What a recipe may ask the command to be run with. Only COLUMNS, and a plain width: it is how wide a program with no
     * terminal (top) lays its lines out, and a recipe that needs the whole line says so here. Anything else is refused,
     * so a recipe cannot change what a command does, only how wide it prints.
     */
    private static Map<String, String> environment(JsonNode e) {
        if (e == null) return Map.of();
        if (!e.isObject()) throw new IllegalArgumentException("\"env\" is an object such as {\"COLUMNS\": \"512\"}");
        Map<String, String> out = new LinkedHashMap<>();
        for (var f : e.properties()) {
            if (!f.getKey().equals("COLUMNS")) throw new IllegalArgumentException("env: only COLUMNS can be set, not \"" + f.getKey() + "\"");
            String v = f.getValue().asString();
            if (!v.matches("[1-9][0-9]{1,3}") || Integer.parseInt(v) < 40 || Integer.parseInt(v) > 1000) throw new IllegalArgumentException("env: COLUMNS is a width from 40 to 1000");
            out.put(f.getKey(), v);
        }
        return Map.copyOf(out);
    }

    Map<String, String> env() { return env; }

    /** True if the command is one this recipe is for, before it has run (the output is not known yet). */
    boolean appliesToCommand(String cmd) { return command.matcher(withoutSudo(cmd)).find(); }

    /** {@code sudo}, {@code sudo -n} or {@code sudo -u root} in front of a command. The command is what a recipe is for, whoever runs it. */
    private static final Pattern SUDO = Pattern.compile("^(?:sudo|doas)(?:\\s+(?:-[ugCDhpRrT]\\s+\\S+|-\\S+))*\\s+(?=\\S)");

    /** The command without a leading sudo (and its options), so {@code sudo swapon --show} is read as {@code swapon --show}. */
    static String withoutSudo(String cmd) {
        String c = cmd.strip();
        return SUDO.matcher(c).replaceFirst("").strip();
    }

    /** Why a panel for this recipe cannot be live, or null. */
    String liveRefusal() { return liveRefusal; }

    /** True if /render {@code name} asks for this recipe. */
    boolean answersTo(String name) { return names.contains(name); }

    Set<String> names() { return names; }

    boolean applies(String cmd, String output) {
        if (!command.matcher(withoutSudo(cmd)).find()) return false;
        if (firstLine == null) return true;
        for (String l : output.split("\n", 50)) {
            if (!l.isBlank()) return firstLine.matcher(l).find();
        }
        return false;
    }

    /** The dataset for this output, or null if the output is not what this recipe is for. */
    ObjectNode run(String cmd, String output) {
        Guard guard = new Guard(BUDGET_MILLIS);
        try {
            Map<String, Object> values = new LinkedHashMap<>();
            String[] args = withoutSudo(cmd).split("\\s+");
            for (var e : vars.entrySet()) {
                Object value = e.getValue().fallback();
                for (int i = 1; i < args.length; i++) {
                    for (Var.Rule rule : e.getValue().rules()) {
                        if (guard.find(rule.arg(), args[i])) { value = rule.value(); break; }
                    }
                }
                values.put(e.getKey(), value);
            }
            Steps.Run run = new Steps.Run(values, guard);
            Data data = new Data.Text(output);
            for (Steps.Step s : steps) data = s.apply(data, run);
            ObjectNode ds = assemble(cmd, data, run.partial());
            for (Section section : sections) addSection(ds, section, output, values, guard);
            return ds;
        } catch (RecipeFailure e) {
            return null;
        } catch (RuntimeException e) {
            return null; // a recipe never takes the shell down: show the raw text
        }
    }

    private ObjectNode assemble(String cmd, Data data, Steps.Partial partial) {
        String type = view.get("type").asString();
        ObjectNode ds = MAPPER.createObjectNode();
        ds.put("adapter", id);
        ds.put("title", title);
        ds.put("source", cmd);
        if (liveRefusal != null) ds.put("liveRefusal", liveRefusal);
        if (data instanceof Data.Tree tree) {
            if (!type.equals("tree")) throw new RecipeFailure("a tree needs the tree view");
            ds.put("kind", "tree");
            ArrayNode roots = ds.putArray("roots");
            for (Data.Node n : tree.roots()) roots.add(node(n));
        } else if (data instanceof Data.Doc doc) {
            if (!type.equals("document")) throw new RecipeFailure("a document needs the document view");
            ds.put("kind", "document");
            ds.put("format", doc.format());
            ds.set("blocks", doc.blocks());
        } else if (data instanceof Data.Table table) {
            if (type.equals("tree") || type.equals("document")) throw new RecipeFailure("the " + type + " view needs a " + (type.equals("tree") ? "tree" : "document"));
            ds.put("kind", "table");
            putTable(ds, table);
            checkView(table);
            if (view.has("label")) ds.put("labelColumn", view.get("label").asString());
            if (view.has("value")) ds.put("valueColumn", view.get("value").asString());
            if (view.path("sortable").asBoolean(false)) ds.put("sortable", true);
            if (view.has("measures")) {
                List<String> m = Steps.strings(view.get("measures"), "measures");
                if (!m.contains(view.get("value").asString())) throw new RecipeFailure("the measures must include the value column");
                for (String c : m) if (table.column(c) == null || !allNumbers(table, c)) throw new RecipeFailure("the measures need numeric columns: " + c);
                ArrayNode ms = ds.putArray("measureColumns");
                m.forEach(ms::add);
            }
        } else {
            throw new RecipeFailure("the steps did not end with a table or a tree");
        }
        ds.set("view", view);
        if (partial.set()) {
            // Only a list of rows can be drawn from some of them: a chart or a ring of part of the data would be wrong, not partial.
            if (!type.equals("table")) throw new RecipeFailure("too many rows to draw a " + type);
            ds.put("partial", true);
            ds.put("rowsShown", partial.shown);
            ds.put("rowsTotal", partial.total);
        }
        if (defaultView != null) ds.put("defaultView", defaultView); // parse() refused it for a tree or a document
        return ds;
    }

    private static void putTable(ObjectNode into, Data.Table table) {
        ArrayNode cols = into.putArray("columns");
        for (Data.Col c : table.columns()) {
            ObjectNode o = cols.addObject();
            o.put("name", c.name());
            o.put("type", c.type() != null ? c.type() : allNumbers(table, c.name()) ? "number" : "string");
            if (c.unit() != null) o.put("unit", c.unit());
        }
        ArrayNode rows = into.putArray("rows");
        for (Map<String, Object> r : table.rows()) rows.add(MAPPER.valueToTree(r));
    }

    /** A section that does not fit the output is left out; the rest is still drawn. */
    private static void addSection(ObjectNode ds, Section section, String output, Map<String, Object> values, Guard guard) {
        try {
            Steps.Run run = new Steps.Run(values, guard);
            Data data = new Data.Text(output);
            for (Steps.Step s : section.steps()) data = s.apply(data, run);
            if (!(data instanceof Data.Table table) || run.partial().set()) return;
            ObjectNode o = ds.withArray("sections").addObject();
            o.put("title", section.title());
            putTable(o, table);
        } catch (RuntimeException e) {
            // left out
        }
    }

    /** The view may only name columns (and, for the donut, rows) that exist, with numbers where numbers are needed. */
    private void checkView(Data.Table t) {
        for (String k : List.of("label", "value", "tooltip")) {
            if (view.has(k) && t.column(view.get(k).asString()) == null) throw new RecipeFailure("the view names a column that is not there: " + view.get(k).asString());
        }
        String type = view.get("type").asString();
        if (type.equals("lines")) {
            for (String c : Steps.strings(view.get("series"), "series")) {
                if (t.column(c) == null || !allNumbers(t, c)) throw new RecipeFailure("the lines need numeric columns: " + c);
            }
        }
        if (type.equals("bars") && !allNumbers(t, view.get("value").asString())) throw new RecipeFailure("the bars need a numeric value column");
        if (type.equals("donut") && view.has("each")) {
            String total = view.get("total").asString(), used = view.get("used").asString();
            if (t.column(total) == null || t.column(used) == null || !allNumbers(t, total) || !allNumbers(t, used)) throw new RecipeFailure("the rings need numeric " + total + " and " + used + " columns");
            if (t.rows().stream().noneMatch(r -> ((Number) r.get(total)).doubleValue() > 0)) throw new RecipeFailure("every total is zero");
        } else if (type.equals("donut")) {
            String label = view.get("label").asString(), value = view.get("value").asString();
            String group = view.has("group") ? view.get("group").asString() : null;
            // With a group, the first one (free: Mem) must have all the figures; the others (Swap) are drawn if they have a total.
            Object first = group == null || t.rows().isEmpty() ? null : t.rows().get(0).get(group);
            Data.Table of = group == null ? t : new Data.Table(t.columns(), t.rows().stream().filter(r -> java.util.Objects.equals(r.get(group), first)).toList());
            double total = metric(of, label, value, view.get("total").asString());
            metric(of, label, value, view.get("used").asString());
            metric(of, label, value, view.get("remaining").asString());
            if (total <= 0) throw new RecipeFailure("the total is zero");
        }
    }

    private static double metric(Data.Table t, String label, String value, String name) {
        for (Map<String, Object> r : t.rows()) {
            if (name.equals(r.get(label)) && r.get(value) instanceof Number n) return n.doubleValue();
        }
        throw new RecipeFailure("no \"" + name + "\" value");
    }

    private static boolean allNumbers(Data.Table t, String column) {
        return t.rows().stream().allMatch(r -> r.get(column) instanceof Number);
    }

    private static ObjectNode node(Data.Node n) {
        ObjectNode o = MAPPER.createObjectNode();
        o.put("label", n.label());
        o.put("detail", n.detail());
        if (n.share() != null) o.put("share", n.share());
        ArrayNode kids = o.putArray("children");
        for (Data.Node c : n.children()) kids.add(node(c));
        return o;
    }
}
