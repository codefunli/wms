-- Integration API and webhooks (design doc 8.23, SYS-06)

-- Each API client acts through a service account: documents and the audit log show who created them
alter table users add column is_service boolean not null default false;

create table api_clients (
  id bigint generated always as identity primary key,
  code varchar(30) not null unique,
  name varchar(150) not null,
  user_id bigint not null unique references users(id),
  key_prefix varchar(16) not null,
  key_hash char(64) not null unique,
  scopes varchar(200) not null,
  is_active boolean not null default true,
  expires_at timestamptz,
  last_used_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

create table webhooks (
  id bigint generated always as identity primary key,
  client_id bigint not null references api_clients(id),
  url varchar(500) not null,
  events varchar(200) not null,
  secret varchar(80) not null,
  description varchar(255),
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_webhooks_client on webhooks (client_id);

create table webhook_deliveries (
  id bigint generated always as identity primary key,
  webhook_id bigint not null references webhooks(id) on delete cascade,
  event varchar(40) not null,
  event_id uuid not null,
  warehouse_id bigint references warehouses(id),
  payload jsonb not null,
  status varchar(20) not null default 'PENDING',
  attempts integer not null default 0,
  next_attempt_at timestamptz not null default now(),
  last_attempt_at timestamptz,
  response_code integer,
  last_error varchar(500),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_webhook_deliveries_due on webhook_deliveries (status, next_attempt_at);
create index ix_webhook_deliveries_webhook on webhook_deliveries (webhook_id, id desc);

insert into permissions (code, name, module) values ('INTEGRATION_MANAGE', 'Quản lý tích hợp', 'system');
insert into role_permissions (role_id, permission_id)
select r.id, p.id from roles r, permissions p where r.code = 'ADMIN' and p.code = 'INTEGRATION_MANAGE';
