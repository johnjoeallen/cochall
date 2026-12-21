package net.classesarecode.triplej.cochall.ssh;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CompletionTests {

    /** Runs the command as the host's shell would, here in a local bash. */
    private static String run(String line, Path dir) throws Exception {
        Process p = new ProcessBuilder("bash", "-c", Completion.command(line, dir.toString())).redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertTrue(p.waitFor(10, TimeUnit.SECONDS));
        return out;
    }

    @Test
    void theLineNeverAppearsInTheCommandText() {
        String cmd = Completion.command("rm -rf / ; $(reboot) 'x\"", "/tmp/a b");
        assertFalse(cmd.contains("reboot"));
        assertFalse(cmd.contains("rm -rf"));
        assertTrue(cmd.matches("[A-Za-z0-9+/=' _%$()\"|-]+"), cmd);
    }

    @Test
    void completesFileNamesAndMarksDirectories(@TempDir Path dir) throws Exception {
        Files.createFile(dir.resolve("notes.txt"));
        Files.createFile(dir.resolve("notebook.md"));
        Files.createDirectory(dir.resolve("nodes"));
        var r = Completion.parse("cat no", run("cat no", dir));
        assertEquals("no", r.word());
        assertEquals(java.util.Set.of("notes.txt", "notebook.md", "nodes/"), java.util.Set.copyOf(r.candidates()));
    }

    @Test
    void completesCommandNamesForTheFirstWord(@TempDir Path dir) throws Exception {
        var r = Completion.parse("ech", run("ech", dir));
        assertTrue(r.candidates().contains("echo"), r.candidates().toString());
    }

    @Test
    void aTypedLineIsNeverRun(@TempDir Path dir) throws Exception {
        run("touch pwned; touch ", dir);
        run("$(touch pwned2) ", dir);
        assertFalse(Files.exists(dir.resolve("pwned")));
        assertFalse(Files.exists(dir.resolve("pwned2")));
    }

    @Test
    void wordAtEndAndAcceptable() {
        assertEquals("", Completion.wordAtEnd("ls "));
        assertEquals("fo", Completion.wordAtEnd("ls -l fo"));
        assertFalse(Completion.acceptable("a\nb"));
        assertFalse(Completion.acceptable(null));
        assertTrue(Completion.acceptable("git ch"));
    }
}
