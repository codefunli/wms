-- Outbound module (design doc 8.5-8.9)
alter table outbound_orders add column note text;
-- Quantity that will not be shipped: shortage found while picking or accepted at partial shipment
alter table outbound_order_lines add column short_qty numeric(18,3) not null default 0;
-- Optimistic locking for wave and shipment actions
alter table waves add column version bigint not null default 0;
alter table shipments add column version bigint not null default 0;
-- Pick tasks are looked up by reservation when a shortage is reported or an order is cancelled
create index ix_tasks_reservation_id on tasks (reservation_id);
create index ix_reservations_status on reservations (status);
