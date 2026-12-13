-- Per-user notifications (design doc 8.22, SYS-05): stored so the bell shows them after a reload, pushed over STOMP
create table notifications (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  warehouse_id bigint references warehouses(id),
  code varchar(50) not null,
  params jsonb,
  link varchar(255),
  read_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_notifications_user_unread on notifications (user_id, read_at, id desc);
