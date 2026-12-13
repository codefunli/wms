-- Serial numbers captured at receipt, packing, shipping and returns (design doc 8.25)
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
  constraint uq_serial_numbers_product_id_serial_no unique (product_id, serial_no)
);
create index idx_serial_numbers_status_warehouse_id on serial_numbers (status, warehouse_id);
create index idx_serial_numbers_outbound_order_line_id on serial_numbers (outbound_order_line_id);
create index idx_serial_numbers_package_id on serial_numbers (package_id);
create index idx_serial_numbers_receipt_line_id on serial_numbers (receipt_line_id);
create index idx_serial_numbers_return_order_line_id on serial_numbers (return_order_line_id);
-- Lookup by the serial alone (a customer reads it off the device)
create index idx_serial_numbers_serial_no on serial_numbers (serial_no);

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
  created_by bigint
);
create index idx_serial_events_serial_id on serial_events (serial_id, id);
