-- Counting by pallet (LPN) and by serial (design doc 8.10, 8.25, 8.26)
create table cycle_count_serials (
  id                 bigserial primary key,
  cycle_count_id     bigint not null references cycle_counts(id) on delete cascade,
  line_id            bigint not null references cycle_count_lines(id) on delete cascade,
  product_id         bigint not null references products(id),
  serial_no          varchar(64) not null,
  serial_id          bigint references serial_numbers(id),
  found_status       varchar(20),
  found_warehouse_id bigint references warehouses(id),
  lpn_id             bigint references lpns(id),
  created_at         timestamptz not null default now(),
  created_by         bigint,
  constraint uq_cycle_count_serials unique (cycle_count_id, product_id, serial_no)
);
create index idx_cycle_count_serials_line_id on cycle_count_serials (line_id);
comment on column cycle_count_serials.found_status is 'Status of the serial in the system when scanned; null: not known to the system';

create table cycle_count_lpns (
  id               bigserial primary key,
  cycle_count_id   bigint not null references cycle_counts(id) on delete cascade,
  location_id      bigint not null references locations(id),
  lpn_id           bigint not null references lpns(id),
  book_location_id bigint references locations(id),
  book_status      varchar(20) not null,
  intact           boolean not null,
  matches          boolean not null,
  book_contents    jsonb not null,
  counted          jsonb not null,
  counted_by       bigint references users(id),
  counted_at       timestamptz not null default now(),
  constraint uq_cycle_count_lpns unique (cycle_count_id, lpn_id)
);
create index idx_cycle_count_lpns_location on cycle_count_lpns (cycle_count_id, location_id);
comment on column cycle_count_lpns.intact is 'Confirmed as labelled without opening the pallet';
comment on column cycle_count_lpns.matches is 'Counted contents equal the book contents at scan time';
comment on column cycle_count_lpns.counted is 'What the pallet holds as counted: [{productId, lotId, qty}]';
