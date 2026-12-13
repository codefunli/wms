-- Shipping whole pallets and SSCC-18 codes for LPNs (design doc 8.26)
alter table lpns add column sscc varchar(18);
alter table lpns add column outbound_order_id bigint references outbound_orders(id);
create unique index uq_lpns_sscc on lpns(sscc) where sscc is not null;
create index ix_lpns_outbound_order on lpns(outbound_order_id) where outbound_order_id is not null;

alter table packages add column lpn_id bigint references lpns(id);
create index ix_packages_lpn on packages(lpn_id) where lpn_id is not null;

-- Serial reference part of the SSCC (GS1 company prefix + serial reference + check digit)
create sequence sscc_serial_seq;
