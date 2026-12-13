-- License plates (LPN) for pallets and cases (design doc 8.26): a tracking layer above stock per location
create table lpns (
  id bigint generated always as identity primary key,
  lpn_no varchar(30) not null,
  warehouse_id bigint not null references warehouses(id),
  location_id bigint references locations(id),
  status varchar(20) not null,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_lpns_lpn_no unique (lpn_no)
);
create index idx_lpns_warehouse_id_status on lpns (warehouse_id, status);
create index idx_lpns_location_id on lpns (location_id);

create table lpn_contents (
  id bigint generated always as identity primary key,
  lpn_id bigint not null references lpns(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_lpn_contents_lpn_id_product_id_lot_id unique nulls not distinct (lpn_id, product_id, lot_id)
);
create index idx_lpn_contents_product_id on lpn_contents (product_id);

alter table receipt_lines add column lpn_id bigint references lpns(id);
create index idx_receipt_lines_lpn_id on receipt_lines (lpn_id);
alter table tasks add column lpn_id bigint references lpns(id);
create index idx_tasks_lpn_id on tasks (lpn_id);
