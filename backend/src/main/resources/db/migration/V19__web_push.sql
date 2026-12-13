-- Web Push (design doc 8.28): notifications reach a device while no WMS page is open
create table push_subscriptions (
  id              bigserial primary key,
  user_id         bigint not null references users(id) on delete cascade,
  endpoint        varchar(1000) not null,
  p256dh          varchar(200) not null,
  auth            varchar(100) not null,
  codes           varchar(300),
  user_agent      varchar(255),
  last_success_at timestamptz,
  failure_count   integer not null default 0,
  created_at      timestamptz not null default now(),
  created_by      bigint,
  updated_at      timestamptz,
  updated_by      bigint,
  constraint uq_push_subscriptions_endpoint unique (endpoint)
);
create index idx_push_subscriptions_user_id on push_subscriptions (user_id);
comment on column push_subscriptions.codes is 'Notification codes sent to this device, comma separated; null: all';

-- Server key pair that signs pushes (VAPID); made once, unless set in the configuration
create table push_vapid_keys (
  id          smallint primary key default 1 check (id = 1),
  public_key  varchar(100) not null,
  private_key varchar(100) not null,
  created_at  timestamptz not null default now()
);
