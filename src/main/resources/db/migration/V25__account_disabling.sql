-- Set when an administrator disables an account: every session that began before then is finished, even after it is enabled again.
alter table app_user add column sessions_ended_at timestamptz;
