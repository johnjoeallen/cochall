-- A program that needs a terminal needs one on every host, so what is learned is no longer kept per host.
-- Entries for the same program are merged: the latest one is kept, with all the sightings.
update terminal_program t set hits = g.hits, first_seen = g.first_seen
  from (select program, sum(hits) as hits, min(first_seen) as first_seen from terminal_program group by program) g
 where g.program = t.program;
delete from terminal_program a using terminal_program b
 where a.program = b.program and (a.last_seen, a.id) < (b.last_seen, b.id);
alter table terminal_program drop column host_id;
alter table terminal_program add constraint terminal_program_program_key unique (program);
