-- Warehouse transfers (design doc 8.21): an outbound order at the source, an inbound order at the destination
create table transfer_orders (
  id bigint generated always as identity primary key,
  transfer_no varchar(30) not null unique,
  from_warehouse_id bigint not null references warehouses(id),
  to_warehouse_id bigint not null references warehouses(id),
  outbound_order_id bigint references outbound_orders(id),
  inbound_order_id bigint references inbound_orders(id),
  status varchar(20) not null default 'DRAFT',
  required_date date,
  shipped_at timestamptz,
  received_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint ck_transfer_orders_status check (status in ('DRAFT', 'CONFIRMED', 'IN_TRANSIT', 'COMPLETED', 'CANCELLED')),
  constraint ck_transfer_orders_warehouses check (from_warehouse_id <> to_warehouse_id)
);
create index ix_transfer_orders_from on transfer_orders (from_warehouse_id, status);
create index ix_transfer_orders_to on transfer_orders (to_warehouse_id, status);
create unique index uq_transfer_orders_outbound on transfer_orders (outbound_order_id);
create unique index uq_transfer_orders_inbound on transfer_orders (inbound_order_id);

create table transfer_order_lines (
  id bigint generated always as identity primary key,
  transfer_order_id bigint not null references transfer_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_transfer_order_lines_no unique (transfer_order_id, line_no)
);
