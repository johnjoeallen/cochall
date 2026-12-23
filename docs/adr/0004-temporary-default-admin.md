# ADR 0004: temporary default administrator

Status: accepted as a temporary measure

The plan (Stage 1) says the first admin is created only through a local CLI or a single-use expiring
token, never through a first-visitor page, and that bootstrap disables itself once an admin exists.

To get development going before that exists, the app instead creates an administrator when there are
no accounts. Its username and password are random and are written to the log once. A deployment can
supply either (`COCHALL_ADMIN_USERNAME`, `COCHALL_ADMIN_INITIAL_PASSWORD` or
`COCHALL_ADMIN_PASSWORD_FILE`), and a supplied password is not logged. The first login must set an
email address and a new password that meets the password policy.

It was first `admin` with the password `admin`, which let anyone who reached a fresh deployment (or one
whose database had been wiped) take it over. The remaining cost: whoever can read the log before the
first login can claim the account.

This is a development convenience, not the Stage 1 design. The Stage 1 rule still applies and replaces it.

- It is created only when there are no accounts at all. An existing account is never
  replaced, renewed or reset by a restart.
- Switch it off with `COCHALL_DEFAULT_ADMIN=false` (`cochall.bootstrap.default-admin`).
- Remove `BootstrapService` and the `/admin/users` first-admin path when the local CLI lands, and reset any
  development database.
- Not yet in place from Stage 1: passkeys, login rate limiting, audit log, credential recovery.
- Do not expose a deployment with real access to it while this is on.

- Lost admin password: start once with `COCHALL_RESET_ADMIN=true`. The oldest administrator (or the one
  `COCHALL_ADMIN_USERNAME` names) gets a new password, logged as above, is enabled, and must change it at
  next login. It is the same account, so its email and management keys are kept; its passkeys and recovery
  code are removed. Remove the setting afterwards, because while it is on every restart resets the account.
