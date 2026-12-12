-- User administration, login lockout and audit log browsing (design doc 8.19).

alter table users add column failed_login_count integer not null default 0;
alter table users add column must_change_password boolean not null default false;
alter table users add column password_changed_at timestamptz;
alter table users add column tokens_revoked_at timestamptz;
alter table users add column version bigint not null default 0;
comment on column users.failed_login_count is 'Wrong passwords in a row; reaching auth.maxFailedLogins locks the account';
comment on column users.tokens_revoked_at is 'Access tokens issued before this time are rejected (lock, password reset, role or warehouse change)';
comment on column users.must_change_password is 'Set after an administrator creates the account or resets its password';

alter table roles add column description varchar(255);
alter table roles add column version bigint not null default 0;

-- Browsing the log is by time first
create index ix_audit_logs_created_at on audit_logs (created_at desc);
