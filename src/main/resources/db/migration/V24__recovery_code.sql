-- A recovery code the person keeps (printed or saved as a QR code). It signs them in once, with their recovery PIN, and is then
-- replaced. One per account; only a hash of the secret is stored.
create table recovery_code (
    user_id      uuid        primary key references app_user (id) on delete cascade,
    token_hash   text        not null unique,
    pin_attempts int         not null default 0,
    created_at   timestamptz not null default now()
);
