-- Batch picking with sort to order (design doc 8.6, 8.24)
alter table waves add column pick_method varchar(20) not null default 'DISCRETE';
alter table outbound_orders add column sort_slot integer;
alter table outbound_order_lines add column sorted_qty numeric(18,3) not null default 0;
alter table tasks add column parent_task_id bigint references tasks(id);
create index idx_tasks_parent_task_id on tasks (parent_task_id);
