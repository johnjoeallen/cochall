-- The shared demo machines, one per distribution, managed on the demo administration page. They used to be listed in a setting.
-- The host key is the machine's pinned ssh-ed25519 key. seq keeps them in the order they were added.
create table demo_machine (
    key        varchar(20) primary key,
    label      text        not null,
    host       text        not null,
    port       integer     not null check (port between 1 and 65535),
    host_key   text        not null,
    seq        bigserial   not null,
    created_at timestamptz not null default now()
);
