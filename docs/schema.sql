-- Product categories (tree)
create table categories (
  id bigint generated always as identity primary key,
  code varchar(50) not null unique,
  name varchar(150) not null,
  parent_id bigint references categories(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Units of measure
create table uoms (
  id bigint generated always as identity primary key,
  code varchar(20) not null unique,
  name varchar(100) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Clients (stock owners) of a 3PL warehouse
create table owners (
  id bigint generated always as identity primary key,
  code varchar(30) not null unique,
  name varchar(255) not null,
  tax_code varchar(20),
  phone varchar(20),
  email varchar(150),
  address text,
  note text,
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Products (SKU) and tracking flags
create table products (
  id bigint generated always as identity primary key,
  owner_id bigint not null references owners(id),
  sku varchar(64) not null,
  name varchar(255) not null,
  category_id bigint references categories(id),
  base_uom_id bigint not null references uoms(id),
  barcode varchar(64),
  track_lot boolean not null default false,
  track_expiry boolean not null default false,
  track_serial boolean not null default false,
  requires_qc boolean not null default false,
  shelf_life_days integer,
  length_cm numeric(10,2),
  width_cm numeric(10,2),
  height_cm numeric(10,2),
  weight_kg numeric(10,3),
  min_stock numeric(18,3),
  max_stock numeric(18,3),
  image_url varchar(500),
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_products_owner_sku unique (owner_id, sku),
  constraint uq_products_owner_barcode unique (owner_id, barcode)
);
create index ix_products_category_id on products (category_id);
create index ix_products_barcode on products (barcode);

-- Unit conversions per product
create table product_uoms (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  conversion_factor numeric(18,6) not null check (conversion_factor > 0),
  barcode varchar(64) unique,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_product_uoms_product_uom unique (product_id, uom_id)
);

-- Suppliers, customers and carriers
create table partners (
  id bigint generated always as identity primary key,
  owner_id bigint references owners(id),
  code varchar(50) not null,
  name varchar(255) not null,
  type varchar(20) not null,
  tax_code varchar(20),
  phone varchar(20),
  email varchar(150),
  address text,
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_partners_owner_code unique nulls not distinct (owner_id, code)
);
create index ix_partners_type on partners (type);

-- Physical warehouses
create table warehouses (
  id bigint generated always as identity primary key,
  code varchar(20) not null unique,
  name varchar(150) not null,
  address text,
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Zones inside a warehouse
create table zones (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  code varchar(20) not null,
  name varchar(100),
  zone_type varchar(20) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_zones_warehouse_code unique (warehouse_id, code)
);

-- Storage locations (bins)
create table locations (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  zone_id bigint not null references zones(id),
  code varchar(50) not null,
  aisle varchar(10),
  rack varchar(10),
  level varchar(10),
  bin varchar(10),
  location_type varchar(20) not null default 'BIN',
  max_weight_kg numeric(10,2),
  max_volume_m3 numeric(10,4),
  pick_sequence integer,
  status varchar(20) not null default 'AVAILABLE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_locations_warehouse_code unique (warehouse_id, code)
);
create index ix_locations_zone_id on locations (zone_id);

-- Lots with manufacturing and expiry dates
create table lots (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  lot_no varchar(64) not null,
  mfg_date date,
  expiry_date date,
  supplier_id bigint references partners(id),
  status varchar(20) not null default 'ACTIVE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_lots_product_lot_no unique (product_id, lot_no)
);
create index ix_lots_expiry_date on lots (expiry_date);

-- Current stock per location, product, lot and status (hot table)
create table inventory_balances (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  status varchar(20) not null default 'AVAILABLE',
  qty_on_hand numeric(18,3) not null default 0 check (qty_on_hand >= 0),
  qty_reserved numeric(18,3) not null default 0 check (qty_reserved >= 0),
  qty_available numeric(18,3) generated always as (qty_on_hand - qty_reserved) stored,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_inventory_balances_location_product_lot_status unique nulls not distinct (location_id, product_id, lot_id, status)
);
create index ix_inventory_balances_product_id_warehouse_id on inventory_balances (product_id, warehouse_id);
create index ix_inventory_balances_lot_id on inventory_balances (lot_id);

-- User accounts
create table users (
  id bigint generated always as identity primary key,
  username varchar(50) not null unique,
  password_hash varchar(255) not null,
  full_name varchar(150) not null,
  email varchar(150) unique,
  phone varchar(20),
  status varchar(20) not null default 'ACTIVE',
  locale varchar(5) not null default 'vi',
  last_login_at timestamptz,
  failed_login_count integer not null default 0,
  must_change_password boolean not null default false,
  password_changed_at timestamptz,
  tokens_revoked_at timestamptz,
  pin_hash varchar(255),
  pin_set_at timestamptz,
  is_service boolean not null default false,
  owner_id bigint references owners(id),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Append-only stock ledger
create table inventory_transactions (
  id bigint generated always as identity primary key,
  txn_no varchar(30) not null unique,
  txn_type varchar(30) not null,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  from_location_id bigint references locations(id),
  to_location_id bigint references locations(id),
  from_status varchar(20),
  to_status varchar(20),
  qty numeric(18,3) not null check (qty > 0),
  ref_type varchar(30),
  ref_id bigint,
  ref_line_id bigint,
  reason_code varchar(50),
  performed_by bigint not null references users(id),
  performed_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_inventory_transactions_product_id_performed_at on inventory_transactions (product_id, performed_at);
create index ix_inventory_transactions_ref_type_ref_id on inventory_transactions (ref_type, ref_id);
create index ix_inventory_transactions_from_location_id on inventory_transactions (from_location_id);
create index ix_inventory_transactions_to_location_id on inventory_transactions (to_location_id);

-- ABC classification per warehouse by pick velocity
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

-- Stock count headers
create table cycle_counts (
  id bigint generated always as identity primary key,
  count_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint references owners(id),
  count_type varchar(20) not null,
  blind boolean not null default true,
  status varchar(20) not null default 'DRAFT',
  zone_id bigint references zones(id),
  location_id bigint references locations(id),
  product_id bigint references products(id),
  abc_class char(1),
  max_locations integer,
  scheduled_date date,
  started_at timestamptz,
  completed_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Stock count lines
create table cycle_count_lines (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  system_qty numeric(18,3) not null,
  counted_qty numeric(18,3),
  diff_qty numeric(18,3),
  status varchar(20) not null default 'PENDING',
  recount_no integer not null default 0,
  counted_by bigint references users(id),
  counted_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_cycle_count_lines_cycle_count_id on cycle_count_lines (cycle_count_id);
create index ix_cycle_count_lines_location_id on cycle_count_lines (location_id);

-- Expected receipts (ASN / PO)
create table inbound_orders (
  id bigint generated always as identity primary key,
  order_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  supplier_id bigint references partners(id),
  order_type varchar(20) not null default 'PURCHASE',
  external_ref varchar(64),
  expected_date date,
  status varchar(20) not null default 'DRAFT',
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_inbound_orders_status_expected_date on inbound_orders (status, expected_date);

-- Physical receiving sessions
create table receipts (
  id bigint generated always as identity primary key,
  receipt_no varchar(30) not null unique,
  inbound_order_id bigint not null references inbound_orders(id),
  warehouse_id bigint not null references warehouses(id),
  dock_location_id bigint references locations(id),
  status varchar(20) not null default 'IN_PROGRESS',
  received_by bigint references users(id),
  received_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_receipts_inbound_order_id on receipts (inbound_order_id);

-- Expected receipt lines
create table inbound_order_lines (
  id bigint generated always as identity primary key,
  inbound_order_id bigint not null references inbound_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  expected_qty numeric(18,3) not null,
  received_qty numeric(18,3) not null default 0,
  lot_no varchar(64),
  expiry_date date,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_inbound_order_lines_inbound_order_line_no unique (inbound_order_id, line_no)
);

-- Pick waves
create table waves (
  id bigint generated always as identity primary key,
  wave_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  status varchar(20) not null default 'PLANNED',
  pick_method varchar(20) not null default 'DISCRETE',
  released_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Outbound orders (SO)
create table outbound_orders (
  id bigint generated always as identity primary key,
  order_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  customer_id bigint references partners(id),
  carrier_id bigint references partners(id),
  wave_id bigint references waves(id),
  sort_slot integer,
  order_type varchar(20) not null default 'SALES',
  external_ref varchar(64),
  priority smallint not null default 5,
  required_date date,
  ship_to_name varchar(150),
  ship_to_phone varchar(20),
  ship_to_address text,
  note text,
  status varchar(20) not null default 'DRAFT',
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_outbound_orders_status_required_date on outbound_orders (status, required_date);
create index ix_outbound_orders_wave_id on outbound_orders (wave_id);

-- lpns
create table lpns (
  id bigint generated always as identity primary key,
  lpn_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  location_id bigint references locations(id),
  sscc varchar(18),
  status varchar(20) not null,
  outbound_order_id bigint references outbound_orders(id),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_lpns_warehouse_id_status on lpns (warehouse_id, status);
create index ix_lpns_location_id on lpns (location_id);

-- Scanned received goods with QC result
create table receipt_lines (
  id bigint generated always as identity primary key,
  receipt_id bigint not null references receipts(id),
  inbound_order_line_id bigint not null references inbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  location_id bigint not null references locations(id),
  qty numeric(18,3) not null check (qty > 0),
  damaged_qty numeric(18,3) not null default 0,
  qc_status varchar(20) not null default 'PENDING',
  lpn_id bigint references lpns(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_receipt_lines_receipt_id on receipt_lines (receipt_id);
create index ix_receipt_lines_lpn_id on receipt_lines (lpn_id);

-- Shipments handed to carriers
create table shipments (
  id bigint generated always as identity primary key,
  shipment_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  carrier_id bigint references partners(id),
  tracking_no varchar(100),
  status varchar(20) not null default 'PACKING',
  shipped_by bigint references users(id),
  shipped_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Packed cartons
create table packages (
  id bigint generated always as identity primary key,
  package_no varchar(40) not null unique,
  shipment_id bigint references shipments(id),
  outbound_order_id bigint not null references outbound_orders(id),
  lpn_id bigint references lpns(id),
  weight_kg numeric(10,3),
  packed_by bigint references users(id),
  packed_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_packages_outbound_order_id on packages (outbound_order_id);
create index ix_packages_shipment_id on packages (shipment_id);

-- Outbound order lines
create table outbound_order_lines (
  id bigint generated always as identity primary key,
  outbound_order_id bigint not null references outbound_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  ordered_qty numeric(18,3) not null,
  allocated_qty numeric(18,3) not null default 0,
  picked_qty numeric(18,3) not null default 0,
  sorted_qty numeric(18,3) not null default 0,
  shipped_qty numeric(18,3) not null default 0,
  short_qty numeric(18,3) not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_outbound_order_lines_outbound_order_line_no unique (outbound_order_id, line_no)
);

-- Customer returns (RMA)
create table return_orders (
  id bigint generated always as identity primary key,
  return_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  outbound_order_id bigint references outbound_orders(id),
  customer_id bigint references partners(id),
  external_ref varchar(50),
  reason varchar(255),
  status varchar(20) not null default 'REQUESTED',
  receive_location_id bigint references locations(id),
  received_by bigint references users(id),
  received_at timestamptz,
  closed_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_orders_outbound_order_id on return_orders (outbound_order_id);

-- Customer return lines (requested and received)
create table return_order_lines (
  id bigint generated always as identity primary key,
  return_order_id bigint not null references return_orders(id),
  outbound_order_line_id bigint references outbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty >= 0),
  received_qty numeric(18,3) not null default 0,
  location_id bigint references locations(id),
  inspected_by bigint references users(id),
  inspected_at timestamptz,
  note varchar(255),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_order_lines_return_order_id on return_order_lines (return_order_id);

-- Stock reserved for outbound order lines
create table reservations (
  id bigint generated always as identity primary key,
  outbound_order_line_id bigint not null references outbound_order_lines(id),
  inventory_balance_id bigint not null references inventory_balances(id),
  product_id bigint not null references products(id),
  location_id bigint not null references locations(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  status varchar(20) not null default 'ACTIVE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_reservations_outbound_order_line_id on reservations (outbound_order_line_id);
create index ix_reservations_inventory_balance_id on reservations (inventory_balance_id);
create index ix_reservations_status on reservations (status);

-- Warehouse task queue (putaway, pick, move, replenish, count)
create table tasks (
  id bigint generated always as identity primary key,
  task_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  task_type varchar(20) not null,
  status varchar(20) not null default 'PENDING',
  priority smallint not null default 5,
  product_id bigint references products(id),
  lot_id bigint references lots(id),
  from_location_id bigint references locations(id),
  to_location_id bigint references locations(id),
  qty numeric(18,3) not null,
  done_qty numeric(18,3) not null default 0,
  reservation_id bigint references reservations(id),
  parent_task_id bigint references tasks(id),
  lpn_id bigint references lpns(id),
  ref_type varchar(30),
  ref_id bigint,
  assigned_to bigint references users(id),
  started_at timestamptz,
  completed_at timestamptz,
  stock_status varchar(20),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_tasks_warehouse_id_status_task_type on tasks (warehouse_id, status, task_type);
create index ix_tasks_assigned_to_status on tasks (assigned_to, status);
create index ix_tasks_ref_type_ref_id on tasks (ref_type, ref_id);
create index ix_tasks_reservation_id on tasks (reservation_id);
create index ix_tasks_parent_task_id on tasks (parent_task_id);
create index ix_tasks_lpn_id on tasks (lpn_id);

-- Inspection result and disposition per part of a return line
create table return_line_results (
  id bigint generated always as identity primary key,
  return_order_line_id bigint not null references return_order_lines(id),
  qty numeric(18,3) not null check (qty > 0),
  condition varchar(20) not null,
  disposition varchar(20) not null,
  task_id bigint references tasks(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_line_results_return_order_line_id on return_line_results (return_order_line_id);

-- serial_numbers
create table serial_numbers (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  serial_no varchar(64) not null,
  status varchar(20) not null,
  warehouse_id bigint not null references warehouses(id),
  lot_id bigint references lots(id),
  receipt_line_id bigint references receipt_lines(id),
  package_id bigint references packages(id),
  outbound_order_line_id bigint references outbound_order_lines(id),
  return_order_line_id bigint references return_order_lines(id),
  return_line_result_id bigint references return_line_results(id),
  received_at timestamptz,
  shipped_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_serial_numbers_product_serial_no unique (product_id, serial_no)
);
create index ix_serial_numbers_status_warehouse_id on serial_numbers (status, warehouse_id);
create index ix_serial_numbers_outbound_order_line_id on serial_numbers (outbound_order_line_id);
create index ix_serial_numbers_package_id on serial_numbers (package_id);
create index ix_serial_numbers_receipt_line_id on serial_numbers (receipt_line_id);
create index ix_serial_numbers_return_order_line_id on serial_numbers (return_order_line_id);

-- cycle_count_serials
create table cycle_count_serials (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  line_id bigint not null references cycle_count_lines(id),
  product_id bigint not null references products(id),
  serial_no varchar(64) not null,
  serial_id bigint references serial_numbers(id),
  found_status varchar(20),
  found_warehouse_id bigint references warehouses(id),
  lpn_id bigint references lpns(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_cycle_count_serials_cycle_count_product_serial_no unique (cycle_count_id, product_id, serial_no)
);
create index ix_cycle_count_serials_line_id on cycle_count_serials (line_id);

-- cycle_count_lpns
create table cycle_count_lpns (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  location_id bigint not null references locations(id),
  lpn_id bigint not null references lpns(id),
  book_location_id bigint references locations(id),
  book_status varchar(20) not null,
  intact boolean not null,
  matches boolean not null,
  book_contents jsonb not null,
  counted jsonb not null,
  counted_by bigint references users(id),
  counted_at timestamptz not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_cycle_count_lpns_cycle_count_lpn unique (cycle_count_id, lpn_id)
);

-- Stock adjustment headers (require approval)
create table stock_adjustments (
  id bigint generated always as identity primary key,
  adj_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  reason_code varchar(30) not null,
  cycle_count_id bigint references cycle_counts(id),
  status varchar(20) not null default 'DRAFT',
  approved_by bigint references users(id),
  approved_at timestamptz,
  reject_reason varchar(255),
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Stock adjustment lines
create table stock_adjustment_lines (
  id bigint generated always as identity primary key,
  adjustment_id bigint not null references stock_adjustments(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  status varchar(20) not null default 'AVAILABLE',
  qty_before numeric(18,3) not null,
  qty_after numeric(18,3) not null,
  qty_diff numeric(18,3) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_stock_adjustment_lines_adjustment_id on stock_adjustment_lines (adjustment_id);

-- Warehouse transfers between two warehouses
create table transfer_orders (
  id bigint generated always as identity primary key,
  transfer_no varchar(30) not null unique,
  from_warehouse_id bigint not null references warehouses(id),
  to_warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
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
  updated_by bigint
);
create index ix_transfer_orders_from_warehouse_id_status on transfer_orders (from_warehouse_id, status);
create index ix_transfer_orders_to_warehouse_id_status on transfer_orders (to_warehouse_id, status);

-- Warehouse transfer lines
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
  constraint uq_transfer_order_lines_transfer_order_line_no unique (transfer_order_id, line_no)
);

-- lpn_contents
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
  constraint uq_lpn_contents_lpn_product_lot unique (lpn_id, product_id, lot_id)
);
create index ix_lpn_contents_product_id on lpn_contents (product_id);

-- serial_events
create table serial_events (
  id bigint generated always as identity primary key,
  serial_id bigint not null references serial_numbers(id),
  event varchar(20) not null,
  from_status varchar(20),
  to_status varchar(20),
  warehouse_id bigint not null references warehouses(id),
  ref_type varchar(30),
  ref_id bigint,
  ref_no varchar(30),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_serial_events_serial_id on serial_events (serial_id);

-- Allocation strategy rules per customer / product / order type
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

-- Items inside each carton
create table package_items (
  id bigint generated always as identity primary key,
  package_id bigint not null references packages(id),
  outbound_order_line_id bigint not null references outbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_package_items_package_id on package_items (package_id);

-- External systems calling the integration API with an API key
create table api_clients (
  id bigint generated always as identity primary key,
  code varchar(30) not null unique,
  name varchar(150) not null,
  user_id bigint not null unique references users(id),
  owner_id bigint references owners(id),
  key_prefix varchar(16) not null,
  key_hash char(64) not null unique,
  scopes varchar(200) not null,
  is_active boolean not null default true,
  rate_limit_per_minute integer,
  expires_at timestamptz,
  last_used_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Event endpoints of an API client, HMAC-signed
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
create index ix_webhooks_client_id on webhooks (client_id);

-- Webhook outbox with retries
create table webhook_deliveries (
  id bigint generated always as identity primary key,
  webhook_id bigint not null references webhooks(id),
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
create index ix_webhook_deliveries_status_next_attempt_at on webhook_deliveries (status, next_attempt_at);
create index ix_webhook_deliveries_webhook_id_id on webhook_deliveries (webhook_id, id);

-- Per-user notifications (bell), pushed over WebSocket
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
create index ix_notifications_user_id_read_at on notifications (user_id, read_at);

-- push_subscriptions
create table push_subscriptions (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  endpoint varchar(1000) not null unique,
  p256dh varchar(200) not null,
  auth varchar(100) not null,
  codes varchar(300),
  user_agent varchar(255),
  last_success_at timestamptz,
  failure_count integer not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_push_subscriptions_user_id on push_subscriptions (user_id);

-- push_vapid_keys
create table push_vapid_keys (
  id bigint generated always as identity primary key,
  public_key varchar(100) not null,
  private_key varchar(100) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Locks so each clock-driven job runs on one backend only
create table scheduled_locks (
  id bigint generated always as identity primary key,
  name varchar(80) not null,
  locked_until timestamptz not null,
  locked_at timestamptz not null,
  locked_by varchar(160) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Refresh tokens per login session (hash only, rotated on use)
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
  locked_at timestamptz,
  pin_failures smallint not null default 0,
  user_agent varchar(255),
  ip varchar(45),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_refresh_tokens_user_id on refresh_tokens (user_id);
create index ix_refresh_tokens_family_id on refresh_tokens (family_id);

-- Roles
create table roles (
  id bigint generated always as identity primary key,
  code varchar(50) not null unique,
  name varchar(100) not null,
  description varchar(255),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Fine-grained permissions
create table permissions (
  id bigint generated always as identity primary key,
  code varchar(100) not null unique,
  name varchar(150) not null,
  module varchar(50) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Role to permission mapping
create table role_permissions (
  role_id bigint not null references roles(id),
  permission_id bigint not null references permissions(id),
  primary key (role_id, permission_id)
);

-- User to role mapping
create table user_roles (
  user_id bigint not null references users(id),
  role_id bigint not null references roles(id),
  primary key (user_id, role_id)
);

-- Warehouses a user may operate in
create table user_warehouses (
  user_id bigint not null references users(id),
  warehouse_id bigint not null references warehouses(id),
  primary key (user_id, warehouse_id)
);

-- System settings with optional per-warehouse override
create table settings (
  id bigint generated always as identity primary key,
  setting_key varchar(100) not null,
  warehouse_id bigint references warehouses(id),
  owner_id bigint references owners(id),
  value jsonb not null,
  description varchar(255),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_settings_setting_key_warehouse_owner unique nulls not distinct (setting_key, warehouse_id, owner_id)
);

-- Document number counters per prefix and day
create table document_sequences (
  prefix varchar(10) not null,
  seq_date date not null,
  last_value integer not null default 0,
  primary key (prefix, seq_date)
);

-- User action audit log
create table audit_logs (
  id bigint generated always as identity primary key,
  user_id bigint references users(id),
  action varchar(50) not null,
  entity_type varchar(50) not null,
  entity_id bigint,
  old_value jsonb,
  new_value jsonb,
  ip_address varchar(45),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_audit_logs_entity_type_entity_id on audit_logs (entity_type, entity_id);
create index ix_audit_logs_user_id on audit_logs (user_id);
create index ix_audit_logs_created_at_desc on audit_logs (created_at desc);
