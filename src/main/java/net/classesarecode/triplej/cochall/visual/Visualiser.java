package net.classesarecode.triplej.cochall.visual;

import org.springframework.stereotype.Service;

import tools.jackson.databind.node.ObjectNode;

/** Turns a command's output into a dataset the page can draw, if a recipe fits; otherwise nothing, and the raw text is shown. */
@Service
public class Visualiser {

    /** Longer output is not parsed: the page keeps no more than this either. */
    public static final int MAX_OUTPUT = 1024 * 1024;

    private final RecipeRegistry registry;

    Visualiser(RecipeRegistry registry) { this.registry = registry; }

    /** True if {@code as} is a name /render accepts. */
    public boolean knows(String as) { return as != null && registry.named(as) != null; }

    /** The names /render accepts. */
    public java.util.List<String> renderNames() { return registry.renderNames(); }

    /**
     * The dataset for output the user says is of a given kind (/render md): the recipe by that name is run on it whatever
     * command produced it. Null if the name is unknown or the output does not fit.
     */
    public ObjectNode visualiseAs(String command, String output, String as) {
        if (command == null || output == null || output.isBlank() || output.length() > MAX_OUTPUT) return null;
        Recipe r = registry.named(as);
        return r == null ? null : r.run(command, output);
    }

    /**
     * What a command should be run with so that a recipe can read its output: the first recipe that is for this command and
     * names an environment gives it. Empty for most commands. Does not depend on whether visualisation is switched on, because
     * the panel's visual and raw buttons only change how one captured output is shown, so it has to be captured the same way.
     */
    public java.util.Map<String, String> environmentFor(String command) {
        if (command == null) return java.util.Map.of();
        for (Recipe r : registry.all()) if (!r.env().isEmpty() && r.appliesToCommand(command)) return r.env();
        return java.util.Map.of();
    }

    /**
     * Why a panel for this command cannot be made live, or null when it can (or when no recipe knows the command, so there is
     * no reason against it). Decided from the command alone, because the server repeats the command, not the output.
     */
    public String liveRefusal(String command) {
        if (command == null) return null;
        for (Recipe r : registry.all()) if (r.liveRefusal() != null && r.appliesToCommand(command)) return r.liveRefusal();
        return null;
    }

    /** The command with that environment in front of it, as the shell will run it: {@code COLUMNS=512 top -b -n 1}. */
    public static String withEnvironment(String command, java.util.Map<String, String> env) {
        if (env.isEmpty()) return command;
        StringBuilder b = new StringBuilder();
        new java.util.TreeMap<>(env).forEach((k, v) -> b.append(k).append('=').append(v).append(' '));
        return b + command.stripLeading();
    }

    /**
     * For output that was longer than is kept: what was kept, cut at its last whole line, drawn as far as it goes. Only a table can be
     * (the first rows of a list are still a list); the dataset says it is partial and has no total, as nobody counted the rest.
     */
    public ObjectNode visualisePrefix(String command, String prefix) {
        int cut = prefix == null ? -1 : prefix.lastIndexOf('\n');
        if (cut <= 0) return null;
        ObjectNode ds = visualise(command, prefix.substring(0, cut + 1));
        if (ds == null || !"table".equals(ds.path("view").path("type").asString())) return null;
        ds.put("partial", true);
        ds.remove("rowsTotal");
        ds.put("rowsShown", ds.path("rows").size());
        return ds;
    }

    /**
     * A dataset that would be too big to send, cut down to the first rows that fit and marked partial; unchanged if it fits already.
     * Null when it is too big and is not a table (a chart of some of the data would mislead).
     */
    public static ObjectNode fit(ObjectNode ds, int maxChars) {
        if (ds == null) return null;
        int length = ds.toString().length();
        if (length <= maxChars) return ds;
        if (!"table".equals(ds.path("view").path("type").asString()) || !(ds.get("rows") instanceof tools.jackson.databind.node.ArrayNode rows) || rows.size() < 2) return null;
        int total = ds.has("rowsTotal") ? ds.get("rowsTotal").asInt() : rows.size();
        boolean countKnown = ds.has("rowsTotal") || !ds.path("partial").asBoolean(false);
        while (length > maxChars && rows.size() > 1) {
            int keep = Math.max(1, (int) Math.min(rows.size() - 1L, (long) rows.size() * maxChars / length * 9 / 10));
            while (rows.size() > keep) rows.remove(rows.size() - 1);
            length = ds.toString().length();
        }
        if (length > maxChars) return null;
        ds.put("partial", true);
        ds.put("rowsShown", rows.size());
        if (countKnown) ds.put("rowsTotal", total); else ds.remove("rowsTotal");
        return ds;
    }

    /** {@code output} must already be sanitised (see {@link OutputSanitizer}). Returns null when no recipe fits. */
    public ObjectNode visualise(String command, String output) {
        if (command == null || output == null || output.isBlank() || output.length() > MAX_OUTPUT) return null;
        for (Recipe r : registry.all()) {
            if (!r.applies(command, output)) continue;
            ObjectNode ds = r.run(command, output);
            if (ds != null) return ds;
        }
        return null;
    }
}
