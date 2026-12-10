-- Default roles, permissions and role-permission matrix (design doc 7.7).
-- Display names here are the Vietnamese defaults; the UI shows translated labels from its message files.

insert into roles (code, name) values
  ('ADMIN', 'Quản trị hệ thống'),
  ('WH_MANAGER', 'Quản lý kho'),
  ('STOREKEEPER', 'Thủ kho'),
  ('PICKER', 'Nhân viên kho'),
  ('ACCOUNTANT', 'Kế toán');

insert into permissions (code, name, module) values
  ('USER_MANAGE', 'Quản lý người dùng', 'system'),
  ('ROLE_MANAGE', 'Quản lý vai trò', 'system'),
  ('AUDIT_VIEW', 'Xem nhật ký', 'system'),
  ('SETTINGS_MANAGE', 'Cấu hình hệ thống', 'system'),
  ('WAREHOUSE_MANAGE', 'Quản lý kho, khu, vị trí', 'system'),
  ('MASTER_VIEW', 'Xem dữ liệu gốc', 'masterdata'),
  ('MASTER_EDIT', 'Sửa dữ liệu gốc', 'masterdata'),
  ('INBOUND_VIEW', 'Xem phiếu nhập', 'inbound'),
  ('INBOUND_EDIT', 'Sửa phiếu nhập', 'inbound'),
  ('INBOUND_RECEIVE', 'Nhận hàng', 'inbound'),
  ('INBOUND_QC', 'Ghi kết quả QC', 'inbound'),
  ('RETURN_VIEW', 'Xem trả hàng', 'inbound'),
  ('RETURN_EDIT', 'Xử lý trả hàng', 'inbound'),
  ('INVENTORY_VIEW', 'Xem tồn kho', 'inventory'),
  ('INVENTORY_MOVE', 'Chuyển vị trí', 'inventory'),
  ('INVENTORY_ADJUST', 'Tạo điều chỉnh', 'inventory'),
  ('ADJUST_APPROVE', 'Duyệt điều chỉnh', 'inventory'),
  ('TRANSFER_CREATE', 'Tạo chuyển kho', 'inventory'),
  ('COUNT_VIEW', 'Xem kiểm kê', 'inventory'),
  ('COUNT_MANAGE', 'Quản lý kiểm kê', 'inventory'),
  ('COUNT_EXECUTE', 'Đếm kiểm kê', 'inventory'),
  ('OUTBOUND_VIEW', 'Xem đơn xuất', 'outbound'),
  ('OUTBOUND_EDIT', 'Sửa đơn xuất', 'outbound'),
  ('OUTBOUND_ALLOCATE', 'Phân bổ đơn xuất', 'outbound'),
  ('OUTBOUND_PACK', 'Đóng gói', 'outbound'),
  ('WAVE_MANAGE', 'Quản lý đợt soạn hàng', 'outbound'),
  ('SHIPMENT_VIEW', 'Xem chuyến giao', 'outbound'),
  ('SHIPMENT_MANAGE', 'Quản lý chuyến giao', 'outbound'),
  ('TASK_VIEW', 'Xem tác vụ', 'task'),
  ('TASK_EXECUTE', 'Thực hiện tác vụ', 'task'),
  ('TASK_ASSIGN', 'Giao tác vụ', 'task'),
  ('REPORT_VIEW', 'Xem báo cáo', 'report');

-- ADMIN gets everything
insert into role_permissions (role_id, permission_id)
select r.id, p.id from roles r cross join permissions p where r.code = 'ADMIN';

-- Other roles: matrix from design doc 7.7
insert into role_permissions (role_id, permission_id)
select r.id, p.id
from (values
  ('WH_MANAGER', 'AUDIT_VIEW'), ('WH_MANAGER', 'WAREHOUSE_MANAGE'), ('WH_MANAGER', 'MASTER_VIEW'), ('WH_MANAGER', 'MASTER_EDIT'),
  ('WH_MANAGER', 'INBOUND_VIEW'), ('WH_MANAGER', 'INBOUND_EDIT'), ('WH_MANAGER', 'INBOUND_RECEIVE'), ('WH_MANAGER', 'INBOUND_QC'),
  ('WH_MANAGER', 'RETURN_VIEW'), ('WH_MANAGER', 'RETURN_EDIT'), ('WH_MANAGER', 'INVENTORY_VIEW'), ('WH_MANAGER', 'INVENTORY_MOVE'),
  ('WH_MANAGER', 'INVENTORY_ADJUST'), ('WH_MANAGER', 'TRANSFER_CREATE'), ('WH_MANAGER', 'COUNT_MANAGE'), ('WH_MANAGER', 'ADJUST_APPROVE'),
  ('WH_MANAGER', 'WAVE_MANAGE'), ('WH_MANAGER', 'TASK_ASSIGN'), ('WH_MANAGER', 'COUNT_VIEW'), ('WH_MANAGER', 'COUNT_EXECUTE'),
  ('WH_MANAGER', 'OUTBOUND_VIEW'), ('WH_MANAGER', 'OUTBOUND_EDIT'), ('WH_MANAGER', 'OUTBOUND_ALLOCATE'), ('WH_MANAGER', 'SHIPMENT_VIEW'),
  ('WH_MANAGER', 'SHIPMENT_MANAGE'), ('WH_MANAGER', 'OUTBOUND_PACK'), ('WH_MANAGER', 'TASK_VIEW'), ('WH_MANAGER', 'TASK_EXECUTE'),
  ('WH_MANAGER', 'REPORT_VIEW'),
  ('STOREKEEPER', 'MASTER_VIEW'), ('STOREKEEPER', 'MASTER_EDIT'), ('STOREKEEPER', 'INBOUND_VIEW'), ('STOREKEEPER', 'INBOUND_EDIT'),
  ('STOREKEEPER', 'INBOUND_RECEIVE'), ('STOREKEEPER', 'INBOUND_QC'), ('STOREKEEPER', 'RETURN_VIEW'), ('STOREKEEPER', 'RETURN_EDIT'),
  ('STOREKEEPER', 'INVENTORY_VIEW'), ('STOREKEEPER', 'INVENTORY_MOVE'), ('STOREKEEPER', 'INVENTORY_ADJUST'), ('STOREKEEPER', 'TRANSFER_CREATE'),
  ('STOREKEEPER', 'COUNT_MANAGE'), ('STOREKEEPER', 'COUNT_VIEW'), ('STOREKEEPER', 'COUNT_EXECUTE'), ('STOREKEEPER', 'OUTBOUND_VIEW'),
  ('STOREKEEPER', 'OUTBOUND_EDIT'), ('STOREKEEPER', 'OUTBOUND_ALLOCATE'), ('STOREKEEPER', 'SHIPMENT_VIEW'), ('STOREKEEPER', 'SHIPMENT_MANAGE'),
  ('STOREKEEPER', 'OUTBOUND_PACK'), ('STOREKEEPER', 'TASK_VIEW'), ('STOREKEEPER', 'TASK_EXECUTE'), ('STOREKEEPER', 'REPORT_VIEW'),
  ('PICKER', 'MASTER_VIEW'), ('PICKER', 'INVENTORY_VIEW'), ('PICKER', 'INVENTORY_MOVE'), ('PICKER', 'COUNT_VIEW'),
  ('PICKER', 'COUNT_EXECUTE'), ('PICKER', 'OUTBOUND_PACK'), ('PICKER', 'TASK_VIEW'), ('PICKER', 'TASK_EXECUTE'),
  ('ACCOUNTANT', 'MASTER_VIEW'), ('ACCOUNTANT', 'INVENTORY_VIEW'), ('ACCOUNTANT', 'REPORT_VIEW')
) as m(role_code, permission_code)
join roles r on r.code = m.role_code
join permissions p on p.code = m.permission_code;
