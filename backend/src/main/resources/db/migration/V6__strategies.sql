-- Configurable putaway and allocation strategies (design doc 8.4, 8.5): fixed pick faces, putaway rules, allocation rules.
-- Fixed pick locations per product with min / max
create table pick_faces (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  location_id bigint not null references locations(id),
  min_qty numeric(18,3),
  max_qty numeric(18,3),
  priority integer not null default 1,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_pick_faces_location_product unique (location_id, product_id)
);
create index ix_pick_faces_product_id on pick_faces (product_id);

-- Putaway strategy rules evaluated in sequence
create table putaway_rules (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  seq integer not null,
  name varchar(100) not null,
  product_id bigint references products(id),
  category_id bigint references categories(id),
  abc_class char(1),
  stock_status varchar(20),
  target_zone_id bigint references zones(id),
  method varchar(20) not null,
  max_fill_percent integer,
  allow_mixed_products boolean,
  allow_mixed_lots boolean,
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_putaway_rules_warehouse_id on putaway_rules (warehouse_id);
alter table putaway_rules add constraint ck_putaway_rules_method check (method in ('FIXED_LOCATION', 'CONSOLIDATE', 'EMPTY_LOCATION', 'NEXT_AVAILABLE', 'ABC_SLOTTING'));
alter table putaway_rules add constraint ck_putaway_rules_fill check (max_fill_percent is null or max_fill_percent between 1 and 100);

create table allocation_rules (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  seq integer not null,
  name varchar(100) not null,
  customer_id bigint references partners(id),
  product_id bigint references products(id),
  category_id bigint references categories(id),
  order_type varchar(20),
  rotation varchar(10) not null,
  location_order varchar(20) not null default 'PICK_FACE_FIRST',
  source_zone_id bigint references zones(id),
  min_shelf_life_days integer,
  min_shelf_life_percent integer,
  single_lot boolean not null default false,
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_allocation_rules_warehouse_id on allocation_rules (warehouse_id);
alter table allocation_rules add constraint ck_allocation_rules_rotation check (rotation in ('FEFO', 'FIFO', 'LIFO'));
alter table allocation_rules add constraint ck_allocation_rules_location_order check (location_order in ('PICK_FACE_FIRST', 'FEWEST_PICKS', 'CLEAN_UP', 'WALK_PATH'));
alter table allocation_rules add constraint ck_allocation_rules_shelf_percent check (min_shelf_life_percent is null or min_shelf_life_percent between 0 and 100);
