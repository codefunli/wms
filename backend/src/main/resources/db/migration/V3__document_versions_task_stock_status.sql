-- Optimistic locking for document headers: PUT and document actions send back "version" (design doc 7.1)
alter table inbound_orders add column version bigint not null default 0;
alter table return_orders add column version bigint not null default 0;
alter table outbound_orders add column version bigint not null default 0;
alter table stock_adjustments add column version bigint not null default 0;
alter table cycle_counts add column version bigint not null default 0;
alter table tasks add column version bigint not null default 0;

-- Stock status of the goods a task moves (putaway of QC-pending or damaged goods keeps that status)
alter table tasks add column stock_status varchar(20);
