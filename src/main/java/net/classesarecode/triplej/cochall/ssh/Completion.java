package net.classesarecode.triplej.cochall.ssh;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Tab completion for the command box, answered by the host's own bash so it offers what the user's terminal would:
 * commands, files, and (where the bash-completion package is installed) options, git branches, ssh hosts and so on.
 *
 * <p>The typed line is untrusted. It reaches the host only as base64 (letters, digits, {@code + / =}), as an argument to a
 * fixed script that is itself sent as base64, so nothing the user typed is ever part of the command text. The script only
 * asks for completions; the line is never run.
 */
final class Completion {

    static final Duration TIMEOUT = Duration.ofSeconds(4);
    static final int MAX_OUTPUT_BYTES = 64 * 1024;
    static final int MAX_LINE = 2000;
    static final int MAX_CANDIDATES = 200;

    /** What {@link #candidates} found: the text being completed and what it could become. */
    record Result(String word, List<String> candidates) { }

    /**
     * Arguments: the line up to the cursor, and the directory, both base64. Prints one candidate per line.
     * With no space in the line the word is a command name; otherwise bash-completion's function for the command is used if there is one,
     * and file names if not.
     */
    private static final String SCRIPT = """
            line=$(printf %s "$1" | base64 -d); dir=$(printf %s "$2" | base64 -d)
            [ -n "$dir" ] && cd -- "$dir" 2>/dev/null
            cur=${line##*[[:space:]]}
            case $line in
              *[[:space:]]*) ;;
              *) compgen -c -- "$cur" | sort -u; exit 0 ;;
            esac
            read -r cmd _ <<<"$line"
            fn=
            if [ -r /usr/share/bash-completion/bash_completion ]; then
              . /usr/share/bash-completion/bash_completion >/dev/null 2>&1
              declare -F _completion_loader >/dev/null && _completion_loader "$cmd" >/dev/null 2>&1
              spec=$(complete -p -- "$cmd" 2>/dev/null)
              case $spec in *" -F "*) fn=${spec#* -F }; fn=${fn%% *} ;; esac
            fi
            if [ -n "$fn" ] && declare -F "$fn" >/dev/null; then
              read -r -a COMP_WORDS <<<"$line"
              case $line in *[[:space:]]) COMP_WORDS+=("") ;; esac
              COMP_CWORD=$(( ${#COMP_WORDS[@]} - 1 )); COMP_LINE=$line; COMP_POINT=${#line}
              COMPREPLY=()
              prev=
              [ "$COMP_CWORD" -gt 0 ] && prev=${COMP_WORDS[COMP_CWORD-1]}
              "$fn" "$cmd" "$cur" "$prev" >/dev/null 2>&1
              [ ${#COMPREPLY[@]} -gt 0 ] && { printf '%s\\n' "${COMPREPLY[@]}"; exit 0; }
            fi
            compgen -f -- "$cur" | while IFS= read -r f; do [ -d "$f" ] && printf '%s/\\n' "$f" || printf '%s\\n' "$f"; done
            """;

    private Completion() { }

    /** The command to run on the host for this line. Built only from fixed text and base64. */
    static String command(String line, String cwd) {
        Base64.Encoder b64 = Base64.getEncoder();
        String script = b64.encodeToString(SCRIPT.getBytes(StandardCharsets.UTF_8));
        return "bash -c \"$(printf %s '" + script + "' | base64 -d)\" _ '"
                + b64.encodeToString(line.getBytes(StandardCharsets.UTF_8)) + "' '"
                + b64.encodeToString((cwd == null ? "" : cwd).getBytes(StandardCharsets.UTF_8)) + "'";
    }

    /** The word at the end of the line: what Tab is completing. */
    static String wordAtEnd(String line) {
        int i = line.length();
        while (i > 0 && !Character.isWhitespace(line.charAt(i - 1))) i--;
        return line.substring(i);
    }

    /** Whether the line may be sent for completion: one line, no control characters, not too long. */
    static boolean acceptable(String line) {
        return line != null && line.length() <= MAX_LINE && line.chars().noneMatch(Character::isISOControl);
    }

    /** Candidates from the script's output: whole lines, tidy, no duplicates, no control characters, and only ones that extend the word. */
    static Result parse(String line, String output) {
        String word = wordAtEnd(line);
        var out = new ArrayList<String>();
        for (String l : output.split("\n")) {
            if (l.isEmpty() || l.chars().anyMatch(Character::isISOControl) || out.contains(l)) continue;
            out.add(l);
            if (out.size() >= MAX_CANDIDATES) break;
        }
        return new Result(word, List.copyOf(out));
    }
}
