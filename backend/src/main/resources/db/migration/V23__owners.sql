-- Several clients (stock owners) in one warehouse (design doc 8.32). Every product, supplier, customer and document
-- belongs to one owner; SKU, barcode and partner code are unique per owner. Existing data goes to the DEFAULT owner.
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
insert into owners (code, name) values ('DEFAULT', 'Chủ hàng mặc định');

-- Products: SKU and barcode unique per owner; unit barcodes are checked per owner by the application
alter table products add column owner_id bigint references owners (id);
update products set owner_id = (select id from owners where code = 'DEFAULT');
alter table products alter column owner_id set not null;
alter table products drop constraint products_sku_key;
alter table products drop constraint products_barcode_key;
alter table products add constraint uq_products_owner_sku unique (owner_id, sku);
alter table products add constraint uq_products_owner_barcode unique (owner_id, barcode);
create index ix_products_sku on products (sku);
create index ix_products_barcode on products (barcode);
alter table product_uoms drop constraint product_uoms_barcode_key;
create index ix_product_uoms_barcode on product_uoms (barcode);

-- Partners: suppliers and customers belong to an owner, carriers are shared (owner_id null)
alter table partners add column owner_id bigint references owners (id);
update partners set owner_id = (select id from owners where code = 'DEFAULT') where type <> 'CARRIER';
alter table partners drop constraint partners_code_key;
alter table partners add constraint uq_partners_owner_code unique nulls not distinct (owner_id, code);
create index ix_partners_owner on partners (owner_id);

-- Documents
alter table inbound_orders add column owner_id bigint references owners (id);
alter table outbound_orders add column owner_id bigint references owners (id);
alter table return_orders add column owner_id bigint references owners (id);
alter table stock_adjustments add column owner_id bigint references owners (id);
alter table transfer_orders add column owner_id bigint references owners (id);
update inbound_orders set owner_id = (select id from owners where code = 'DEFAULT');
update outbound_orders set owner_id = (select id from owners where code = 'DEFAULT');
update return_orders set owner_id = (select id from owners where code = 'DEFAULT');
update stock_adjustments set owner_id = (select id from owners where code = 'DEFAULT');
update transfer_orders set owner_id = (select id from owners where code = 'DEFAULT');
alter table inbound_orders alter column owner_id set not null;
alter table outbound_orders alter column owner_id set not null;
alter table return_orders alter column owner_id set not null;
alter table stock_adjustments alter column owner_id set not null;
alter table transfer_orders alter column owner_id set not null;
create index ix_inbound_orders_owner on inbound_orders (owner_id, status);
create index ix_outbound_orders_owner on outbound_orders (owner_id, status);
create index ix_return_orders_owner on return_orders (owner_id);
create index ix_stock_adjustments_owner on stock_adjustments (owner_id);
create index ix_transfer_orders_owner on transfer_orders (owner_id);

-- A count may cover one owner's goods only
alter table cycle_counts add column owner_id bigint references owners (id);

-- Settings may be set per owner
alter table settings add column owner_id bigint references owners (id);
alter table settings drop constraint uq_settings_setting_key_warehouse;
alter table settings add constraint uq_settings_setting_key_warehouse_owner unique nulls not distinct (setting_key, warehouse_id, owner_id);

-- An integration client may act for one owner only
alter table api_clients add column owner_id bigint references owners (id);
