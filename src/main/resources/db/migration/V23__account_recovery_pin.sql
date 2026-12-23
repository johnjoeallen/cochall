-- Account recovery needs a PIN the person chose as well as the emailed link.
alter table app_user add column recovery_pin_hash text;
-- When it was chosen: after 12 months the person is asked for a new one at sign-in.
alter table app_user add column recovery_pin_set_at timestamptz;
-- Links cancelled by wrong PINs since the last successful recovery. At the limit recovery is locked.
alter table app_user add column recovery_failed_links int not null default 0;
alter table login_token add column pin_attempts int not null default 0;
