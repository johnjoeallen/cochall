-- How a panel was last left (raw, table, chart ...), so it comes back the same way after a restart or a new sign-in.
-- Null means nobody changed it: it opens the way a new output would. Only the choice is kept, never anything about the output.
alter table chat_entry add column view text check (view in ('raw', 'table', 'chart', 'native', 'tree', 'document'));
