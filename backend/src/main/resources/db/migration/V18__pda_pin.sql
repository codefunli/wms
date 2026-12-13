-- PDA unlock PIN (design doc 8.27): a locked handheld session is reopened with a short PIN instead of the password
alter table users add column pin_hash varchar(255);
alter table users add column pin_set_at timestamptz;
comment on column users.pin_hash is 'BCrypt of the PDA unlock PIN (4 to 6 digits); null: no PIN, an idle PDA signs out';

alter table refresh_tokens add column locked_at timestamptz;
alter table refresh_tokens add column pin_failures smallint not null default 0;
comment on column refresh_tokens.locked_at is 'Session locked (PDA idle or lock button): refresh refused until unlocked with the PIN';

-- Too many wrong PINs end the session
alter table refresh_tokens drop constraint ck_refresh_tokens_reason;
alter table refresh_tokens add constraint ck_refresh_tokens_reason
  check (revoke_reason in ('ROTATED', 'LOGOUT', 'REUSE', 'REVOKED', 'PIN_FAILED'));
