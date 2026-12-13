-- Refresh tokens (design doc 8.19): only the SHA-256 hash is stored; every refresh rotates the token
create table refresh_tokens (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  token_hash char(64) not null unique,
  family_id uuid not null,
  client varchar(10) not null default 'WEB',
  expires_at timestamptz not null,
  last_used_at timestamptz,
  revoked_at timestamptz,
  revoke_reason varchar(20),
  user_agent varchar(255),
  ip varchar(45),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint ck_refresh_tokens_client check (client in ('WEB', 'PDA')),
  constraint ck_refresh_tokens_reason check (revoke_reason in ('ROTATED', 'LOGOUT', 'REUSE', 'REVOKED'))
);
create index ix_refresh_tokens_user_id on refresh_tokens (user_id);
create index ix_refresh_tokens_family_id on refresh_tokens (family_id);
