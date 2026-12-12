// Generates backend/src/main/resources/messages_{vi,en}.properties (plus messages.properties = vi fallback).
// Error and validation texts are listed here; enum labels cover every value of the generated domain enums.
// Run from the project root after gen/entities.js: node gen/messages.js
const fs = require('fs');
const path = require('path');

const errors = {
  VALIDATION_ERROR: ['Dữ liệu không hợp lệ', 'Có {0} trường không hợp lệ.', 'Invalid data', '{0} field(s) are invalid.'],
  MALFORMED_REQUEST: ['Yêu cầu sai định dạng', 'Nội dung gửi lên không đọc được.', 'Malformed request', 'The request body could not be read.'],
  UNAUTHORIZED: ['Chưa đăng nhập', 'Phiên đăng nhập không hợp lệ hoặc đã hết hạn.', 'Not signed in', 'Your session is invalid or has expired.'],
  INVALID_CREDENTIALS: ['Đăng nhập thất bại', 'Tên đăng nhập hoặc mật khẩu không đúng.', 'Sign-in failed', 'Incorrect username or password.'],
  ACCOUNT_LOCKED: ['Tài khoản bị khóa', 'Tài khoản đã bị khóa, liên hệ quản trị viên.', 'Account locked', 'This account is locked. Contact an administrator.'],
  FORBIDDEN: ['Không có quyền', 'Bạn không có quyền thực hiện thao tác này.', 'Access denied', 'You do not have permission to perform this action.'],
  NOT_FOUND: ['Không tìm thấy', 'Không tìm thấy {0} có id {1}.', 'Not found', '{0} with id {1} was not found.'],
  DUPLICATE_CODE: ['Mã đã tồn tại', 'Mã {0} đã được dùng.', 'Duplicate code', 'Code {0} is already in use.'],
  VERSION_CONFLICT: ['Dữ liệu đã thay đổi', 'Dữ liệu vừa được người khác cập nhật, hãy tải lại và thử lại.', 'Data changed', 'Someone else just updated this record. Reload and try again.'],
  UNSUPPORTED_LOCALE: ['Ngôn ngữ không hỗ trợ', 'Ngôn ngữ {0} chưa được hỗ trợ (chỉ có vi, en).', 'Unsupported language', 'Language {0} is not supported (only vi, en).'],
  WAREHOUSE_FORBIDDEN: ['Không được thao tác ở kho này', 'Bạn chưa được gán vào kho có id {0}.', 'Warehouse not allowed', 'You are not assigned to warehouse {0}.'],
  BARCODE_NOT_FOUND: ['Không tìm thấy mã', 'Mã {0} không khớp với dữ liệu nào.', 'Code not found', 'Code {0} does not match any record.'],
  INVALID_STATE: ['Trạng thái không phù hợp', '{0}', 'Invalid state', '{0}'],
  IN_USE: ['Dữ liệu đang được dùng', 'Bản ghi đang được dữ liệu khác tham chiếu nên không xóa được. Hãy ngừng dùng thay vì xóa.', 'Record in use', 'Other records still reference this one, so it cannot be deleted. Deactivate it instead.'],
  RETURN_EXCEEDS_SHIPPED: ['Vượt số đã giao', 'Sản phẩm {0} chỉ còn được trả tối đa {1} theo đơn xuất gốc.', 'More than was shipped', 'At most {1} of {0} can still be returned against the original order.'],
  APPROVAL_SELF: ['Không được tự duyệt', 'Bạn đã lập phiếu {0} nên không được tự duyệt; cần người khác duyệt.', 'Self-approval not allowed', 'You created {0}; someone else must approve it.'],
  INSUFFICIENT_STOCK: ['Không đủ tồn khả dụng', 'SKU {0} cần {1}, khả dụng {2}.', 'Insufficient stock', 'SKU {0} needs {1}, available {2}.'],
  INVALID_QUANTITY: ['Số lượng không hợp lệ', 'Số lượng {0} phải lớn hơn 0 và có tối đa 3 chữ số thập phân.', 'Invalid quantity', 'Quantity {0} must be greater than 0 with at most 3 decimal places.'],
  LOCATION_BLOCKED: ['Vị trí bị khóa', 'Vị trí {0} đang bị khóa.', 'Location blocked', 'Location {0} is blocked.'],
  LOT_REQUIRED: ['Thiếu số lô', 'SKU {0} quản lý theo lô, cần nhập số lô.', 'Lot required', 'SKU {0} is lot-tracked; a lot is required.'],
  BULK_LIMIT_EXCEEDED: ['Quá số lượng cho phép', 'Yêu cầu sinh {0} bản ghi, tối đa {1}.', 'Too many records', 'The request would create {0} records; the limit is {1}.'],
  EXPIRY_REQUIRED: ['Thiếu hạn dùng', 'SKU {0} quản lý hạn dùng, cần nhập hạn dùng.', 'Expiry date required', 'SKU {0} tracks expiry; an expiry date is required.'],
  LOT_EXPIRY_MISMATCH: ['Hạn dùng không khớp lô', 'Lô {0} đã có hạn dùng {1}, khác hạn vừa nhập {2}.', 'Expiry does not match lot', 'Lot {0} already has expiry {1}, not {2}.'],
  WRONG_PRODUCT: ['Sai sản phẩm', 'SKU {0} không có trong phiếu {1}.', 'Wrong product', 'SKU {0} is not on order {1}.'],
  WRONG_LOCATION: ['Sai vị trí', 'Vừa quét vị trí {0}, cần lấy hàng ở {1}.', 'Wrong location', 'Scanned location {0}; pick from {1}.'],
  WRONG_LOT: ['Sai lô', 'Lô {0} không dùng được, cần lô {1} (hoặc lô khác cùng vị trí, hết hạn không muộn hơn, còn đủ hàng).', 'Wrong lot', 'Lot {0} cannot be used; lot {1} is required (or another lot in the same bin expiring no later, with enough stock).'],
  OVER_RECEIPT: ['Nhận vượt số dự kiến', 'SKU {0}: tối đa còn nhận được {1}, vừa quét {2}.', 'Over-receipt', 'SKU {0}: at most {1} more can be received; scanned {2}.'],
  LOCATION_FULL: ['Vị trí không đủ chỗ', 'Vị trí {0} không đủ sức chứa (khối lượng hoặc thể tích).', 'Location full', 'Location {0} does not have enough capacity (weight or volume).'],
  REQUEST_IN_PROGRESS: ['Yêu cầu đang được xử lý', 'Yêu cầu với Idempotency-Key này đang được xử lý, hãy thử lại sau ít giây.', 'Request in progress', 'A request with this Idempotency-Key is still being processed; retry in a few seconds.'],
  IDEMPOTENCY_KEY_REUSED: ['Idempotency-Key đã dùng', 'Idempotency-Key này đã dùng cho một yêu cầu khác (khác đường dẫn hoặc nội dung).', 'Idempotency-Key reused', 'This Idempotency-Key was already used for a different request (other path or body).'],
  IDEMPOTENCY_KEY_INVALID: ['Idempotency-Key không hợp lệ', 'Idempotency-Key phải dài 8–64 ký tự, chỉ gồm chữ, số, dấu gạch ngang hoặc gạch dưới.', 'Invalid Idempotency-Key', 'Idempotency-Key must be 8–64 letters, digits, hyphens or underscores.'],
  INTERNAL_ERROR: ['Lỗi hệ thống', 'Đã có lỗi xảy ra, vui lòng thử lại sau.', 'System error', 'Something went wrong. Please try again later.'],
};
// Entity names used in NOT_FOUND details
const entities = {
  product: ['sản phẩm', 'Product'], uom: ['đơn vị tính', 'Unit of measure'], category: ['danh mục', 'Category'],
  partner: ['đối tác', 'Partner'], warehouse: ['kho', 'Warehouse'], zone: ['khu', 'Zone'], location: ['vị trí', 'Location'],
  lot: ['lô', 'Lot'], balance: ['dòng tồn', 'Stock row'],
  inboundOrder: ['phiếu nhập', 'Inbound order'], receipt: ['lần nhận', 'Receipt'], receiptLine: ['dòng nhận', 'Receipt line'],
  task: ['tác vụ', 'Task'], outboundOrder: ['đơn xuất', 'Outbound order'], wave: ['đợt soạn hàng', 'Pick wave'],
  package: ['thùng hàng', 'Carton'], packageItem: ['dòng trong thùng', 'Carton line'], shipment: ['chuyến giao', 'Shipment'], abc: ['phân loại ABC', 'ABC classification'], putawayRule: ['luật cất hàng', 'Putaway rule'], allocationRule: ['luật phân bổ', 'Allocation rule'], pickFace: ['vị trí cố định', 'Fixed pick location'], cycleCount: ['phiếu kiểm kê', 'Stock count'], report: ['báo cáo', 'Report'], countLine: ['dòng kiểm kê', 'Count line'], adjustment: ['phiếu điều chỉnh', 'Stock adjustment'], returnOrder: ['phiếu trả hàng', 'Return order'], returnLine: ['dòng trả hàng', 'Return line'], user: ['người dùng', 'User'],
};
// Texts used inside INVALID_STATE details
const states = {
  'state.zoneOtherWarehouse': ['Khu {0} không thuộc kho {1}.', 'Zone {0} does not belong to warehouse {1}.'],
  'state.locationOtherWarehouse': ['Vị trí {0} không thuộc kho {1}.', 'Location {0} does not belong to warehouse {1}.'],
  'state.lotOtherProduct': ['Lô {0} không thuộc sản phẩm {1}.', 'Lot {0} does not belong to product {1}.'],
  'state.sameStockKey': ['Nguồn và đích giống nhau.', 'Source and destination are the same.'],
  'state.categoryCycle': ['Danh mục cha tạo thành vòng lặp.', 'The parent category would create a cycle.'],
  'state.reserveExceedsOnHand': ['Số đã giữ ({0}) sẽ vượt số tồn thực tế.', 'Reserved quantity ({0}) would exceed on-hand.'],
  'state.releaseExceedsReserved': ['Chỉ đang giữ {0}, không nhả được {1}.', 'Only {0} is reserved; cannot release {1}.'],
  'state.orderStatus': ['Phiếu {0} đang ở trạng thái {1}, không thực hiện được thao tác này.', 'Order {0} is {1}; this action is not allowed.'],
  'state.receiptClosed': ['Lần nhận {0} đã hoàn tất.', 'Receipt {0} is already completed.'],
  'state.receiptNeedsDock': ['Vị trí nhận hàng phải thuộc khu RECEIVING của kho.', 'The dock location must be in a RECEIVING zone of the warehouse.'],
  'state.uomNotDefined': ['Đơn vị {0} chưa được khai báo quy đổi cho SKU {1}.', 'Unit {0} has no conversion defined for SKU {1}.'],
  'state.damagedExceedsQty': ['Số hỏng không được lớn hơn số nhận.', 'Damaged quantity cannot exceed the received quantity.'],
  'state.qcNotPending': ['Dòng nhận này không còn chờ QC.', 'This receipt line is no longer waiting for QC.'],
  'state.lineHasTasks': ['Lần nhận đã hoàn tất, không xóa dòng được.', 'The receipt is completed; its lines cannot be deleted.'],
  'state.taskStatus': ['Tác vụ {0} đang ở trạng thái {1}.', 'Task {0} is {1}.'],
  'state.taskOtherUser': ['Tác vụ {0} đang giao cho người khác.', 'Task {0} is assigned to someone else.'],
  'state.taskQtyExceeded': ['Tác vụ chỉ còn {0}, không xác nhận được {1}.', 'Only {0} remains on the task; cannot confirm {1}.'],
  'state.wrongZoneForStatus': ['Hàng trạng thái {0} không được cất vào vị trí {1} (khu {2}).', 'Stock with status {0} cannot be put away to {1} (zone {2}).'],
  'state.noLines': ['Phiếu phải có ít nhất một dòng.', 'The order needs at least one line.'],
  'label.lot': ['LÔ', 'LOT'], 'label.expiry': ['HẠN DÙNG', 'EXPIRY'], 'label.qty': ['SỐ LƯỢNG', 'QTY'],
  'label.putawayTo': ['CẤT VÀO VỊ TRÍ', 'PUT AWAY TO'], 'label.qcHold': ['CHỜ QC – KHÔNG XUẤT', 'QC HOLD – DO NOT SHIP'],
  'label.damaged': ['HÀNG HỎNG', 'DAMAGED'],
  'label.from': ['Người gửi', 'From'], 'label.to': ['Người nhận', 'Ship to'], 'label.carrier': ['Đơn vị vận chuyển', 'Carrier'],
  'label.order': ['Đơn hàng', 'Order'], 'label.carton': ['Thùng', 'Carton'], 'label.weight': ['Cân nặng', 'Weight'],
  'label.orders': ['Số đơn', 'Orders'], 'label.lines': ['Số dòng', 'Lines'], 'label.location': ['Vị trí', 'Location'],
  'label.product': ['Sản phẩm', 'Product'], 'label.task': ['Tác vụ', 'Task'], 'label.pickList': ['Danh sách soạn hàng', 'Pick list'],
  'state.orderOtherWarehouse': ['Đơn {0} không thuộc kho {1}.', 'Order {0} does not belong to warehouse {1}.'],
  'state.waveStatus': ['Đợt {0} đang ở trạng thái {1}.', 'Wave {0} is {1}.'],
  'state.noPackingLocation': ['Kho chưa có vị trí đóng gói {0} (cấu hình outbound.packingLocationCode).', 'The warehouse has no packing location {0} (setting outbound.packingLocationCode).'],
  'state.overPack': ['SKU {0}: chỉ còn {1} đã soạn chưa đóng gói, không đóng được {2}.', 'SKU {0}: only {1} picked and not yet packed; cannot pack {2}.'],
  'state.emptyPackage': ['Thùng {0} đang rỗng.', 'Carton {0} is empty.'],
  'state.weightRequired': ['Cần nhập cân nặng thùng {0}.', 'Enter the weight of carton {0}.'],
  'state.packageNotEmpty': ['Thùng {0} còn hàng, hãy bỏ hàng ra trước.', 'Carton {0} is not empty; remove its items first.'],
  'state.packageClosed': ['Thùng {0} đã đóng.', 'Carton {0} is already closed.'],
  'state.packageOpen': ['Thùng {0} chưa đóng.', 'Carton {0} is still open.'],
  'state.packageOnShipment': ['Thùng {0} đã xếp lên chuyến khác hoặc chưa đóng.', 'Carton {0} is on another shipment or not closed.'],
  'state.shipmentEmpty': ['Chuyến {0} chưa có thùng nào.', 'Shipment {0} has no cartons.'],
  'state.shipmentStatus': ['Chuyến {0} đang ở trạng thái {1}.', 'Shipment {0} is {1}.'],
  'state.orderSplitShipment': ['Đơn {0} còn thùng chưa xếp lên chuyến này.', 'Order {0} has cartons that are not on this shipment.'],
  'state.spotCountNote': ['Kiểm đột xuất sau khi báo thiếu ở tác vụ {0}, vị trí {1}.', 'Spot count after a short pick on task {0}, bin {1}.'],
  'state.countNoLocations': ['Không có vị trí nào trong phạm vi kiểm kê (hoặc các vị trí đang thuộc phiếu kiểm kê khác).', 'No location is in scope (or they all belong to another open count).'],
  'state.countLocationsOpen': ['Còn {0} vị trí chưa đếm xong.', '{0} location(s) are not finished yet.'],
  'state.countLocationNotOpen': ['Vị trí {0} không có trong phiếu hoặc đã đếm xong.', 'Location {0} is not in this count or is already finished.'],
  'state.lotNotFound': ['Không có lô {0} của SKU {1}.', 'Lot {0} does not exist for SKU {1}.'],
  'state.returnOrderNotShipped': ['Chỉ tạo phiếu trả hàng cho đơn xuất đã giao.', 'Returns can only be raised against a shipped order.'],
  'state.returnLineNotInOrder': ['Dòng hàng không thuộc đơn xuất gốc hoặc chưa được giao.', 'The line is not part of the original order or was not shipped.'],
  'state.returnNeedsLocation': ['Hàng trả phải nhận vào vị trí thuộc khu nhận hàng hoặc khu cách ly.', 'Returns must be received into a receiving or quarantine location.'],
  'state.returnLocationFixed': ['Phiếu {0} đang nhận tại vị trí {1}; mọi hàng của phiếu phải nhận cùng vị trí.', 'Return {0} is being received at {1}; receive all of it at the same location.'],
  'state.returnNothingReceived': ['Chưa nhận được hàng nào của phiếu này.', 'Nothing has been received on this return.'],
  'state.inspectQtyMismatch': ['Tổng số kiểm tra ({0}) phải bằng số đã nhận ({1}).', 'The inspected quantities ({0}) must add up to the received quantity ({1}).'],
  'report.stock-movement': ['Nhập – xuất – tồn','Stock movement'],
  'report.stock-movement.description': ['Tồn đầu kỳ, nhận hàng, trả về, điều chỉnh, xuất giao và tồn cuối kỳ theo sản phẩm hoặc danh mục.','Opening stock, receipts, returns, adjustments, shipments and closing stock per product or category.'],
  'report.abc': ['Phân loại ABC','ABC classification'],
  'report.abc.description': ['Xếp hạng sản phẩm theo số lượt soạn hàng; nhóm tính được và nhóm do quản lý ghi đè.','Products ranked by pick lines; calculated class and manager override.'],
  'report.expiring': ['Hàng sắp hết hạn','Expiring stock'],
  'report.expiring.description': ['Các lô còn tồn sẽ hết hạn trong số ngày chọn, kể cả lô đã hết hạn.','Lots on hand that expire within the chosen number of days, including expired lots.'],
  'report.slow-moving': ['Hàng chậm luân chuyển','Slow-moving stock'],
  'report.slow-moving.description': ['Sản phẩm còn tồn nhưng không được soạn hàng trong số ngày chọn.','Products on hand that were not picked within the chosen number of days.'],
  'report.inventory-accuracy': ['Độ chính xác tồn kho','Inventory accuracy'],
  'report.inventory-accuracy.description': ['Kết quả các phiếu kiểm kê đã hoàn tất: tỷ lệ dòng khớp và độ chính xác theo số lượng.','Completed stock counts: share of exact lines and quantity accuracy.'],
  'report.on-time-shipping': ['Giao hàng đúng hạn','On-time shipping'],
  'report.on-time-shipping.description': ['Đơn đã giao trong kỳ theo khách hàng: tỷ lệ đúng hạn so với ngày yêu cầu và tỷ lệ đáp ứng số lượng.','Orders shipped in the period by customer: on time against the required date, and fill rate.'],
  'report.productivity': ['Năng suất nhân viên','Staff productivity'],
  'report.productivity.description': ['Tác vụ hoàn thành theo người và loại tác vụ: số tác vụ, số lượng, thời gian trung bình, tác vụ mỗi giờ.','Finished tasks per person and task type: count, quantity, average time and tasks per hour.'],
  'report.period': ['Kỳ {0} – {1}','Period {0} – {1}'],
  'report.generated': ['Lập lúc {0} bởi {1}','Generated {0} by {1}'],
  'report.badPeriod': ['Ngày bắt đầu phải trước ngày kết thúc.','The start date must not be after the end date.'],
  'report.noCategory': ['(Chưa phân loại)','(No category)'],
  'report.noCustomer': ['(Không có khách hàng)','(No customer)'],
  'report.noUser': ['(Chưa giao người)','(Unassigned)'],
  'report.col.sku': ['SKU','SKU'],
  'report.col.productName': ['Tên sản phẩm','Product name'],
  'report.col.category': ['Danh mục','Category'],
  'report.col.uom': ['ĐVT','Unit'],
  'report.col.opening': ['Tồn đầu kỳ','Opening'],
  'report.col.received': ['Nhận hàng','Received'],
  'report.col.returned': ['Khách trả','Returned'],
  'report.col.adjustedIn': ['Điều chỉnh tăng','Adjusted in'],
  'report.col.shipped': ['Xuất giao','Shipped'],
  'report.col.adjustedOut': ['Điều chỉnh giảm','Adjusted out'],
  'report.col.closing': ['Tồn cuối kỳ','Closing'],
  'report.col.products': ['Số sản phẩm','Products'],
  'report.col.pickLines': ['Lượt soạn','Pick lines'],
  'report.col.pickQty': ['SL soạn','Picked qty'],
  'report.col.cumulativePercent': ['Tỷ trọng cộng dồn','Cumulative share'],
  'report.col.calculatedClass': ['Nhóm tính được','Calculated class'],
  'report.col.overrideClass': ['Nhóm ghi đè','Override'],
  'report.col.abcClass': ['Nhóm áp dụng','Class'],
  'report.col.lotNo': ['Số lô','Lot'],
  'report.col.expiryDate': ['Hạn dùng','Expiry date'],
  'report.col.daysLeft': ['Còn (ngày)','Days left'],
  'report.col.qty': ['Số lượng','Quantity'],
  'report.col.days': ['Số ngày','Days'],
  'report.col.lots': ['Số lô','Lots'],
  'report.col.expired': ['Đã hết hạn','Expired'],
  'report.col.lastPickAt': ['Soạn lần cuối','Last picked'],
  'report.col.daysIdle': ['Số ngày không xuất','Days idle'],
  'report.col.countNo': ['Số phiếu','Count no.'],
  'report.col.countType': ['Loại','Type'],
  'report.col.completedAt': ['Hoàn tất lúc','Completed'],
  'report.col.lines': ['Số dòng','Lines'],
  'report.col.exactLines': ['Dòng khớp','Exact lines'],
  'report.col.lineAccuracy': ['Tỷ lệ dòng khớp','Line accuracy'],
  'report.col.systemQty': ['SL trên sổ','Book qty'],
  'report.col.absDiffQty': ['Tổng lệch (tuyệt đối)','Absolute difference'],
  'report.col.qtyAccuracy': ['Độ chính xác SL','Qty accuracy'],
  'report.col.counts': ['Số phiếu kiểm kê','Counts'],
  'report.col.customer': ['Khách hàng','Customer'],
  'report.col.orders': ['Số đơn','Orders'],
  'report.col.withDueDate': ['Có ngày yêu cầu','With due date'],
  'report.col.onTime': ['Đúng hạn','On time'],
  'report.col.late': ['Trễ hạn','Late'],
  'report.col.onTimePercent': ['Tỷ lệ đúng hạn','On-time rate'],
  'report.col.orderedQty': ['SL đặt','Ordered qty'],
  'report.col.shippedQty': ['SL giao','Shipped qty'],
  'report.col.fillRate': ['Tỷ lệ đáp ứng','Fill rate'],
  'report.col.user': ['Nhân viên','Staff'],
  'report.col.taskType': ['Loại tác vụ','Task type'],
  'report.col.tasks': ['Số tác vụ','Tasks'],
  'report.col.avgMinutes': ['TB phút / tác vụ','Avg minutes / task'],
  'report.col.hours': ['Giờ làm','Hours'],
  'report.col.tasksPerHour': ['Tác vụ / giờ','Tasks / hour'],
  'report.col.people': ['Số nhân viên','Staff'],
  'state.countDiffManual': ['Lý do "Chênh lệch kiểm kê" chỉ được sinh từ phiếu kiểm kê.', 'Count differences can only come from a stock count.'],
  'state.adjustmentNoChange': ['Không có dòng nào thay đổi số lượng.', 'No line changes the quantity.'],
  'state.countAdjustment': ['Chênh lệch kiểm kê {0}, chờ duyệt.', 'Differences of count {0}, awaiting approval.'],
  'state.countAutoApproved': ['Chênh lệch nhỏ của kiểm kê {0}, tự duyệt.', 'Small differences of count {0}, approved automatically.'],
  'state.ruleOtherWarehouse': ['Không được chuyển luật sang kho khác.', 'A rule cannot be moved to another warehouse.'],
  'state.zoneTypeForStatus': ['Khu {0} ({1}) không chứa được hàng trạng thái {2}.', 'Zone {0} ({1}) cannot hold {2} stock.'],
  'state.pickFaceZone': ['{0} phải thuộc khu PICKING hoặc STORAGE.', '{0} must be in a PICKING or STORAGE zone.'],
  'state.minAboveMax': ['Mức tối thiểu lớn hơn mức tối đa.', 'Minimum is greater than maximum.'],
  'state.notCustomer': ['Đối tác {0} không phải khách hàng.', 'Partner {0} is not a customer.'],
  'state.partialShipment': ['Đơn {0} còn thiếu hàng; cấu hình hiện không cho giao một phần.', 'Order {0} is short; partial shipment is not allowed by the settings.'],
  'state.baseUomFactor': ['Đơn vị cơ sở phải có hệ số 1.', 'The base unit must have factor 1.'],
};
// Bean Validation messages; {1}, {2} are constraint attributes in alphabetical order
const validation = {
  NotBlank: ['Không được để trống', 'Must not be blank'],
  NotNull: ['Bắt buộc nhập', 'Required'],
  Size: ['Độ dài tối đa {1} ký tự', 'At most {1} characters'],
  Positive: ['Phải lớn hơn 0', 'Must be greater than 0'],
  Min: ['Phải lớn hơn hoặc bằng {1}', 'Must be at least {1}'],
  Max: ['Phải nhỏ hơn hoặc bằng {1}', 'Must be at most {1}'],
  Pattern: ['Sai định dạng', 'Invalid format'],
  Email: ['Email không hợp lệ', 'Invalid email'],
  PositiveOrZero: ['Phải là số không âm', 'Must be zero or positive'],
  DecimalMin: ['Phải lớn hơn hoặc bằng {2}', 'Must be at least {2}'],
};
const vi = {
  A: 'Nhóm A', B: 'Nhóm B', C: 'Nhóm C',
  ACTIVE: 'Đang hoạt động', ADJUST_IN: 'Điều chỉnh tăng', ADJUST_OUT: 'Điều chỉnh giảm', ALLOCATED: 'Đã phân bổ', APPROVED: 'Đã duyệt',
  ASSIGNED: 'Đã giao việc', AVAILABLE: 'Khả dụng', BIN: 'Ô kệ', BLOCKED: 'Bị khóa', CANCELLED: 'Đã hủy', CARRIER: 'Đơn vị vận chuyển',
  CLOSED: 'Đã đóng', COMPLETED: 'Hoàn tất', CONFIRMED: 'Đã xác nhận', COUNT: 'Kiểm kê', COUNTED: 'Đã đếm', CUSTOMER: 'Khách hàng',
  CUSTOMER_RETURN: 'Khách trả hàng', CYCLE: 'Kiểm kê định kỳ', DAMAGE: 'Hư hỏng', DAMAGED: 'Hỏng', DELIVERED: 'Đã giao', DOCK: 'Cửa nhập/xuất',
  DONE: 'Xong', DRAFT: 'Nháp', EXPIRED: 'Hết hạn', FAILED: 'Thất bại', FLOOR: 'Sàn', FULL: 'Toàn bộ', GOOD: 'Tốt', HOLD: 'Tạm giữ',
  INSPECTED: 'Đã kiểm tra', IN_PROGRESS: 'Đang thực hiện', MOVE: 'Chuyển vị trí', PACKED: 'Đã đóng gói', PACKING: 'Đóng gói',
  PALLET: 'Pallet', PASSED: 'Đạt', PENDING: 'Chờ xử lý', PENDING_APPROVAL: 'Chờ duyệt', PICK: 'Soạn hàng', PICKED: 'Đã soạn',
  PICKING: 'Đang soạn', PLANNED: 'Đã lên kế hoạch', PURCHASE: 'Mua hàng', PUTAWAY: 'Cất hàng', QUARANTINE: 'Chờ QC', READY: 'Sẵn sàng',
  RECEIPT: 'Nhận hàng', RECEIVED: 'Đã nhận', RECEIVING: 'Đang nhận', RECOUNT: 'Đếm lại', REJECTED: 'Từ chối', RELEASED: 'Đã phát hành',
  REPLENISH: 'Bổ sung hàng', REQUESTED: 'Đã yêu cầu', RESTOCK: 'Nhập lại kho', RETURN: 'Trả hàng', RETURN_TO_VENDOR: 'Trả nhà cung cấp',
  REVIEW: 'Chờ xem xét', SALES: 'Bán hàng', SCRAP: 'Hủy bỏ', SHIP: 'Xuất giao', SHIPPED: 'Đã xuất', SHIPPING: 'Đang giao', SPOT: 'Kiểm kê đột xuất',
  STAGING: 'Khu tập kết', STATUS_CHANGE: 'Đổi trạng thái', STORAGE: 'Lưu trữ', SUPPLIER: 'Nhà cung cấp', TRANSFER: 'Chuyển kho',
  LOCKED: 'Bị khóa',
  COUNT_DIFF: 'Chênh lệch kiểm kê', LOSS: 'Mất hàng', FOUND: 'Tìm thấy thêm', DATA_ERROR: 'Sửa sai dữ liệu',
  FIXED_LOCATION: 'Vị trí cố định', CONSOLIDATE: 'Gộp với hàng cùng mã', EMPTY_LOCATION: 'Vị trí trống', NEXT_AVAILABLE: 'Vị trí còn chỗ gần nhất', ABC_SLOTTING: 'Xếp theo phân loại ABC',
  PICK_FACE_FIRST: 'Ưu tiên khu soạn hàng', FEWEST_PICKS: 'Ít lần lấy nhất', CLEAN_UP: 'Dọn vị trí lẻ trước', WALK_PATH: 'Theo lộ trình đi',
  FEFO: 'Hết hạn trước xuất trước (FEFO)', FIFO: 'Nhập trước xuất trước (FIFO)', LIFO: 'Nhập sau xuất trước (LIFO)',
};
const en = {
  A: 'Class A', B: 'Class B', C: 'Class C',
  BIN: 'Bin', DOCK: 'Dock', FULL: 'Full count', CYCLE: 'Cycle count', SPOT: 'Spot count', QUARANTINE: 'QC pending',
  ADJUST_IN: 'Adjustment in', ADJUST_OUT: 'Adjustment out', RETURN_TO_VENDOR: 'Return to vendor', IN_PROGRESS: 'In progress',
  PENDING_APPROVAL: 'Pending approval', STATUS_CHANGE: 'Status change', CUSTOMER_RETURN: 'Customer return', RELEASED: 'Released',
  COUNT_DIFF: 'Count difference', LOSS: 'Loss', FOUND: 'Found', DATA_ERROR: 'Data correction',
  FIXED_LOCATION: 'Fixed location', CONSOLIDATE: 'Consolidate with same item', EMPTY_LOCATION: 'Empty location', NEXT_AVAILABLE: 'Next available location', ABC_SLOTTING: 'ABC slotting',
  PICK_FACE_FIRST: 'Pick face first', FEWEST_PICKS: 'Fewest picks', CLEAN_UP: 'Clean up partial bins first', WALK_PATH: 'Walk path order',
  FEFO: 'First expired, first out (FEFO)', FIFO: 'First in, first out (FIFO)', LIFO: 'Last in, first out (LIFO)',
  STAGING: 'Staging', PICK: 'Pick', SHIP: 'Ship', MOVE: 'Move', COUNT: 'Count', RECEIPT: 'Receipt',
};
const human = v => en[v] || (v[0] + v.slice(1).toLowerCase().replace(/_/g, ' '));

// Collect enum values from the generated Java enums plus the hand-written UserStatus
const values = new Set();
const walk = d => fs.readdirSync(d, { withFileTypes: true }).forEach(e => {
  const p = path.join(d, e.name);
  if (e.isDirectory()) return walk(p);
  if (!p.includes(path.sep + 'domain' + path.sep)) return;
  const src = fs.readFileSync(p, 'utf8');
  const m = src.match(/public enum \w+ \{([^}]*)\}/);
  if (m) m[1].split(',').map(s => s.trim()).filter(Boolean).forEach(v => values.add(v));
});
walk('backend/src/main/java/com/wms');

const esc = s => s.replace(/'/g, "''"); // MessageFormat needs doubled single quotes
const build = lang => {
  const L = lang === 'vi' ? 0 : 1, out = [`# GENERATED by gen/messages.js. Edit the generator, not this file.`, ''];
  out.push('# Errors (title / detail)');
  for (const [k, v] of Object.entries(errors)) {
    out.push(`error.${k}.title=${esc(v[L * 2])}`, `error.${k}.detail=${esc(v[L * 2 + 1])}`);
  }
  out.push('', '# Entity names');
  for (const [k, v] of Object.entries(entities)) out.push(`entity.${k}=${v[L]}`);
  out.push('', '# State messages');
  for (const [k, v] of Object.entries(states)) out.push(`${k}=${esc(v[L])}`);
  out.push('', '# Bean Validation');
  for (const [k, v] of Object.entries(validation)) out.push(`${k}=${esc(v[L])}`);
  out.push('', '# Enum labels');
  const missing = [];
  for (const v of [...values].sort()) {
    const label = L === 0 ? vi[v] : human(v);
    if (!label) missing.push(v);
    out.push(`enum.${v}=${label || v}`);
  }
  if (missing.length) throw new Error(`Missing ${lang} labels: ${missing.join(', ')}`);
  return out.join('\n') + '\n';
};
const codes = fs.readFileSync('backend/src/main/java/com/wms/common/error/ErrorCode.java', 'utf8').match(/^    ([A-Z_]+)\(/gm).map(c => c.trim().slice(0, -1));
const noText = codes.filter(c => !errors[c]);
if (noText.length) throw new Error('ErrorCode without texts: ' + noText.join(', '));
const dir = 'backend/src/main/resources';
fs.writeFileSync(`${dir}/messages_vi.properties`, build('vi'));
fs.writeFileSync(`${dir}/messages_en.properties`, build('en'));
fs.writeFileSync(`${dir}/messages.properties`, build('vi'));
console.log(`messages: ${values.size} enum values, ${Object.keys(errors).length} errors`);
