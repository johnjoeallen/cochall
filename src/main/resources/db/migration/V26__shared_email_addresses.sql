-- Several accounts may give the same email address. It then no longer identifies one of them: sign-in is by username.
drop index app_user_email_lower;
create index app_user_email_lower on app_user (lower(email));
