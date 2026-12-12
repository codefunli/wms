-- Stock counting scope, snapshot time and recounts; adjustment rejection reason (design doc 8.10)
alter table cycle_counts
  add column zone_id bigint references zones(id),
  add column location_id bigint references locations(id),
  add column product_id bigint references products(id),
  add column abc_class char(1),
  add column max_locations integer,
  add column started_at timestamptz,
  add column note text,
  add constraint ck_cycle_counts_type check (count_type in ('FULL', 'CYCLE', 'SPOT')),
  add constraint ck_cycle_counts_status check (status in ('DRAFT', 'IN_PROGRESS', 'REVIEW', 'COMPLETED', 'CANCELLED')),
  add constraint ck_cycle_counts_abc check (abc_class in ('A', 'B', 'C')),
  add constraint ck_cycle_counts_max_locations check (max_locations > 0);

alter table cycle_count_lines
  add column recount_no integer not null default 0,
  add constraint ck_cycle_count_lines_status check (status in ('PENDING', 'COUNTED', 'RECOUNT')),
  add constraint ck_cycle_count_lines_counted check (counted_qty >= 0);
create index ix_cycle_count_lines_location_id on cycle_count_lines (location_id);
-- One line per bin, product and lot in a count
create unique index uq_cycle_count_lines_key on cycle_count_lines (cycle_count_id, location_id, product_id, lot_id) nulls not distinct;

alter table stock_adjustments
  add column reject_reason varchar(255),
  add constraint ck_stock_adjustments_reason check (reason_code in ('COUNT_DIFF', 'DAMAGE', 'LOSS', 'FOUND', 'EXPIRED', 'DATA_ERROR')),
  add constraint ck_stock_adjustments_status check (status in ('DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'REJECTED'));
create index ix_stock_adjustments_cycle_count_id on stock_adjustments (cycle_count_id);
