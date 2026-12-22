package net.classesarecode.triplej.cochall.ssh;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Programs that have been seen to need a terminal, on any host. See V8 and V21. */
@Component
public class TerminalPrograms {

    public record Entry(UUID id, String program, String evidence, int hits, Instant firstSeen, Instant lastSeen) { }

    private final JdbcClient jdbc;

    TerminalPrograms(JdbcClient jdbc) { this.jdbc = jdbc; }

    public boolean known(String program) {
        return jdbc.sql("select count(*) from terminal_program where program = ?")
                .params(program).query(Integer.class).single() > 0;
    }

    /** Records that this program needed a terminal. Returns true the first time it is seen. */
    public boolean learn(String program, String evidence) {
        return jdbc.sql("""
                insert into terminal_program (program, evidence) values (?, ?)
                on conflict (program) do update set hits = terminal_program.hits + 1, last_seen = now(), evidence = excluded.evidence
                returning (xmax = 0)""")
                .params(program, evidence).query(Boolean.class).single();
    }

    public List<Entry> all() {
        return jdbc.sql("select id, program, evidence, hits, first_seen, last_seen from terminal_program order by program")
                .query((rs, n) -> new Entry(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4),
                        rs.getTimestamp(5).toInstant(), rs.getTimestamp(6).toInstant()))
                .list();
    }

    public boolean remove(UUID id) {
        return jdbc.sql("delete from terminal_program where id = ?").param(id).update() > 0;
    }
}
