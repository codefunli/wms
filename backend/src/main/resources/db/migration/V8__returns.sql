-- Customer returns (design doc 8.8): receiving into quarantine, inspection split by condition, disposition

alter table return_orders
  add column external_ref varchar(50),
  add column receive_location_id bigint references locations(id),
  add column received_by bigint references users(id),
  add column received_at timestamptz,
  add column closed_at timestamptz,
  add column note text;
alter table return_orders add constraint ck_return_orders_status
  check (status in ('REQUESTED', 'RECEIVING', 'RECEIVED', 'INSPECTED', 'CLOSED', 'CANCELLED'));
create index ix_return_orders_outbound_order_id on return_orders (outbound_order_id);
create index ix_return_orders_warehouse_status on return_orders (warehouse_id, status);

-- Inspection results move to return_line_results; no data exists yet in these two columns
alter table return_order_lines
  drop column condition,
  drop column disposition,
  add column outbound_order_line_id bigint references outbound_order_lines(id),
  add column received_qty numeric(18,3) not null default 0,
  add column location_id bigint references locations(id),
  add column inspected_by bigint references users(id),
  add column inspected_at timestamptz,
  add column note varchar(255);
-- Lines found in the box but not on the request have qty 0
alter table return_order_lines drop constraint return_order_lines_qty_check;
alter table return_order_lines add constraint ck_return_order_lines_qty check (qty >= 0);
alter table return_order_lines add constraint ck_return_order_lines_received check (received_qty >= 0);
create index ix_return_order_lines_return_order_id on return_order_lines (return_order_id);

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
  updated_by bigint,
  constraint ck_return_line_results_condition check (condition in ('GOOD', 'DAMAGED')),
  constraint ck_return_line_results_disposition check (disposition in ('RESTOCK', 'SCRAP', 'RETURN_TO_VENDOR'))
);
create index ix_return_line_results_return_order_line_id on return_line_results (return_order_line_id);
