-- The shared demo machine: each person has a named Linux account on one shared VM instead of a container of their own.
-- The uid is allocated once and kept, because the home directories live on a separate disk and are matched to people by
-- their numeric owner: after the VM is rebuilt, the accounts are recreated from this table with the same uids.
create table shared_account (
    user_id    uuid        primary key references app_user (id) on delete cascade,
    username   text        not null unique,
    uid        integer     not null unique,
    created_at timestamptz not null default now()
);
-- An invite an administrator made for a named person on the shared machine.
alter table demo_request add column shared_username text;
