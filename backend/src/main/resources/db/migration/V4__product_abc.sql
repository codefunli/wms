-- ABC classification per warehouse by pick velocity (design doc 8.4, slotting)
create table product_abc (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  abc_class char(1) not null,
  override_class char(1),
  pick_lines integer not null default 0,
  pick_qty numeric(18,3) not null default 0,
  cumulative_percent numeric(7,3) not null default 0,
  calculated_at timestamptz not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_product_abc_warehouse_product unique (warehouse_id, product_id)
);
