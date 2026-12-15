-- Client portal (design doc 8.33): a user bound to an owner signs in to the portal and sees only that owner's data

alter table users add column owner_id bigint references owners (id);
create index idx_users_owner on users (owner_id) where owner_id is not null;

insert into permissions (code, name, module) values
  ('PORTAL_VIEW', 'Cổng chủ hàng: xem tồn kho, đơn và báo cáo', 'portal'),
  ('PORTAL_ORDER', 'Cổng chủ hàng: tạo và hủy đơn', 'portal');

insert into roles (code, name, description) values
  ('CLIENT', 'Chủ hàng', 'Người của chủ hàng dùng cổng chủ hàng: xem tồn kho, đơn, báo cáo và tạo đơn');
insert into role_permissions (role_id, permission_id)
select r.id, p.id from roles r, permissions p where r.code = 'CLIENT' and p.code in ('PORTAL_VIEW', 'PORTAL_ORDER');
