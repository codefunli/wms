## 7. Thiết kế API

API REST, tài liệu hóa bằng OpenAPI 3 (springdoc-openapi). Swagger UI tại `/swagger-ui.html`; frontend sinh client TypeScript từ `/v3/api-docs`.

### 7.1. Quy ước chung

| Chủ đề | Quy ước |
|---|---|
| Đường dẫn gốc | `/api/v1`. Tài nguyên dạng danh từ số nhiều, `kebab-case`: `/inbound-orders`, `/cycle-counts` |
| Định dạng | JSON, tên trường `camelCase`. Ngày `yyyy-MM-dd`, thời điểm ISO-8601 có múi giờ (`2026-12-10T08:30:00+07:00`) |
| Số lượng | Kiểu `BigDecimal`, tối đa 3 chữ số thập phân. Trong JSON gửi dạng số, không gửi dạng chuỗi |
| Xác thực | `Authorization: Bearer <accessToken>`. Access token sống 15 phút; refresh token trong cookie `HttpOnly`, sống 7 ngày trên web / 12 giờ trên PDA tính từ lần dùng cuối, xoay vòng mỗi lần làm mới (mục 8.19) |
| Phân quyền | Mỗi endpoint gắn một quyền (`@PreAuthorize("hasAuthority('INBOUND_RECEIVE')")`). Cột "Quyền" ở các bảng dưới là mã trong bảng `permissions` |
| Phạm vi kho | Dữ liệu theo kho bắt buộc có `warehouseId` (trong query khi đọc, trong body khi tạo). Server kiểm tra `user_warehouses`; sai kho trả `403 WAREHOUSE_FORBIDDEN` |
| CRUD chuẩn | `GET /x` (danh sách), `GET /x/{id}`, `POST /x`, `PUT /x/{id}`, `DELETE /x/{id}`. Dữ liệu gốc: `DELETE` là xóa mềm (đặt `isActive=false`) |
| Hành động nghiệp vụ | `POST /x/{id}/<động-từ>`, ví dụ `POST /inbound-orders/{id}/confirm`. Không đổi trạng thái qua `PUT` |
| Chứng từ có dòng | Tạo cả phiếu và dòng trong một request. Chỉ sửa được khi ở `DRAFT`; `PUT` thay toàn bộ danh sách dòng |
| Phân trang | Query `page` (từ 0), `size` (mặc định 20, tối đa 200), `sort=field,asc\|desc`. Response dạng `PageResponse` (mục 7.3) |
| Lọc | Query param theo tên trường: `status=DRAFT,CONFIRMED` (nhiều giá trị cách bằng dấu phẩy), `fromDate`, `toDate`, `q` (tìm theo mã hoặc tên) |
| Khóa lạc quan | Bản ghi trả về có `version`. `PUT` và các hành động trên chứng từ gửi lại `version`; lệch thì trả `409 VERSION_CONFLICT` |
| Chống gửi trùng | Hành động quét mã và xác nhận trên PDA gửi header `Idempotency-Key: <uuid>`. Server lưu kết quả 24 giờ (Redis); gửi lại cùng key thì trả lại kết quả cũ, không ghi tồn hai lần |
| Ngôn ngữ | Client gửi `Accept-Language: vi` hoặc `en` (mặc định `vi`). Server dịch `title`, `detail`, `errors[].message`, nhãn trong `/lookups/enums`, phiếu in PDF và tiêu đề cột file Excel. `code`, giá trị enum và dữ liệu gốc (tên sản phẩm, đối tác) **không** đổi theo ngôn ngữ |
| Lỗi | Chuẩn RFC 7807 `application/problem+json`, có thêm trường `code` (mục 7.2) |
| Xuất file | Endpoint báo cáo nhận `format=xlsx\|pdf`, trả file với `Content-Disposition: attachment` |
| Đánh số chứng từ | Server tự sinh: `PN-20261210-0001` (nhập), `PX-…` (xuất), `NH-…` (nhận hàng), `KK-…` (kiểm kê), `DC-…` (điều chỉnh), `TS-…` (tác vụ), `DS-…` (đợt soạn), `GH-…` (chuyến giao), `TH-…` (trả hàng), `GD-…` (giao dịch tồn kho) |

### 7.2. Mã lỗi

| HTTP | `code` | Khi nào |
|---|---|---|
| 400 | `VALIDATION_ERROR` | Dữ liệu vào sai; `errors[]` liệt kê theo trường |
| 400 | `MALFORMED_REQUEST` | Body không đọc được (JSON sai cú pháp, sai kiểu) |
| 400 | `UNSUPPORTED_LOCALE` | Ngôn ngữ gửi lên không phải `vi` / `en` |
| 401 | `UNAUTHORIZED` / `TOKEN_EXPIRED` | Chưa đăng nhập / token hết hạn (frontend gọi refresh) |
| 401 | `INVALID_CREDENTIALS` | Sai tên đăng nhập hoặc mật khẩu |
| 403 | `ACCOUNT_LOCKED` | Tài khoản bị khóa (do quản trị hoặc sai mật khẩu quá số lần cho phép) |
| 403 | `FORBIDDEN` / `WAREHOUSE_FORBIDDEN` | Thiếu quyền / không được thao tác ở kho này |
| 404 | `NOT_FOUND` | Không có bản ghi |
| 404 | `BARCODE_NOT_FOUND` | Mã quét không khớp sản phẩm hoặc vị trí nào |
| 404 | `ENDPOINT_NOT_FOUND` | Không có API ở đường dẫn này |
| 405 | `METHOD_NOT_ALLOWED` | API có nhưng không nhận phương thức này; `detail` nêu phương thức được nhận |
| 415 | `UNSUPPORTED_MEDIA_TYPE` | Body không phải `application/json` |
| 409 | `VERSION_CONFLICT` | Bản ghi đã bị người khác sửa |
| 409 | `DUPLICATE_CODE` | Trùng mã (SKU, mã vị trí, số chứng từ…) |
| 409 | `IN_USE` | Xóa bản ghi còn được dữ liệu khác tham chiếu; nên ngừng dùng (`isActive=false`) thay vì xóa |
| 409 | `INVALID_STATE` | Hành động không hợp lệ với trạng thái hiện tại (ví dụ giao đơn chưa đóng gói) |
| 422 | `INSUFFICIENT_STOCK` | Không đủ tồn khả dụng để phân bổ hoặc chuyển |
| 422 | `INVALID_QUANTITY` | Số lượng ≤ 0 hoặc quá 3 chữ số thập phân (mục 8.2) |
| 422 | `BULK_LIMIT_EXCEEDED` | Sinh hàng loạt vượt giới hạn (vị trí: 5.000 bản ghi một lần) |
| 422 | `OVER_RECEIPT` | Nhận vượt số dự kiến quá ngưỡng cho phép |
| 422 | `WRONG_LOCATION` / `WRONG_PRODUCT` / `WRONG_LOT` | Quét sai vị trí, sản phẩm hoặc lô so với tác vụ |
| 422 | `LOCATION_BLOCKED` / `LOCATION_FULL` | Vị trí bị khóa / vượt sức chứa |
| 422 | `LOT_REQUIRED` / `EXPIRY_REQUIRED` | SKU có theo dõi lô hoặc hạn dùng nhưng không nhập |
| 422 | `SERIAL_COUNT_MISMATCH`, `SERIAL_DUPLICATE`, `SERIAL_INVALID`, `SERIAL_NOT_FOUND`, `SERIAL_NOT_AVAILABLE`, `SERIAL_NOT_ON_ORDER`, `SERIAL_ALREADY_COUNTED` | Serial thiếu, trùng, sai định dạng, không có, đang ở trạng thái khác, không thuộc đơn gốc (mục 8.25), hoặc đã đếm ở vị trí khác trong cùng phiếu kiểm kê (mục 8.10) |
| 422 | `LPN_NOT_FOUND` | Mã LPN không có trong kho (chưa tạo hoặc thuộc kho khác) |
| 422 | `PIN_WEAK`, `PIN_NOT_SET`, `PIN_INVALID` | Mã PIN không hợp lệ, chưa đặt PIN, sai PIN (kèm số lần còn lại) |
| 401 | `PIN_ATTEMPTS_EXCEEDED` | Sai PIN quá số lần, phiên bị thu hồi |
| 422 | `PUSH_SUBSCRIPTION_INVALID` | Đăng ký đẩy không hợp lệ: khóa sai, địa chỉ không phải dịch vụ đẩy của trình duyệt, mã thông báo lạ |
| 423 | `SESSION_LOCKED` | Phiên PDA đang khóa, mở bằng `/auth/unlock` |
| 422 | `LOT_EXPIRED` | Lô đã hết hạn, không được phân bổ |
| 422 | `LOT_EXPIRY_MISMATCH` | Lô đã tồn tại với hạn dùng khác hạn vừa nhập |
| 409 | `REQUEST_IN_PROGRESS` | Request cùng `Idempotency-Key` đang được xử lý |
| 422 | `IDEMPOTENCY_KEY_REUSED` | Dùng lại `Idempotency-Key` cho một request có nội dung khác |
| 400 | `IDEMPOTENCY_KEY_INVALID` | `Idempotency-Key` sai định dạng (8–64 ký tự chữ, số, `-`, `_`) |
| 422 | `APPROVAL_SELF` | Người tạo phiếu điều chỉnh tự duyệt phiếu của mình |
| 422 | `WEAK_PASSWORD` | Mật khẩu mới không đạt quy tắc (mục 8.19) |
| 422 | `WRONG_PASSWORD` | Mật khẩu hiện tại sai khi đổi mật khẩu |
| 409 | `LAST_ADMIN` | Khóa hoặc bỏ vai trò của quản trị viên cuối cùng đang hoạt động |

Ví dụ:

```json
{
  "type": "https://wms.local/errors/insufficient-stock",
  "title": "Không đủ tồn khả dụng",
  "status": 422,
  "code": "INSUFFICIENT_STOCK",
  "detail": "SKU SP-001 cần 120, khả dụng 80",
  "instance": "/api/v1/outbound-orders/58/allocate",
  "traceId": "9f2c1e7a4b",
  "errors": [{ "field": "lines[0].orderedQty", "message": "Thiếu 40" }]
}
```

### 7.3. Mẫu dữ liệu dùng chung

```json
// PageResponse<T>
{ "content": [ ... ], "page": 0, "size": 20, "totalElements": 135, "totalPages": 7 }

// Tham chiếu rút gọn, dùng trong mọi response có khóa ngoại
{ "id": 12, "code": "SP-001", "name": "Nước suối 500ml" }
```

Response của chứng từ luôn trả kèm `id`, `xxxNo`, `status`, `version`, `createdAt`, `createdBy` (tham chiếu rút gọn) và `allowedActions` (danh sách hành động người dùng hiện tại được làm, ví dụ `["confirm","cancel"]`) để frontend bật/tắt nút mà không phải lặp lại logic trạng thái.

### 7.4. Danh sách endpoint

Ký hiệu cột **Mã CN** là mã chức năng ở mục 3. Đường dẫn đều nằm dưới `/api/v1`.

#### 7.4.1. Xác thực và người dùng

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| POST | `/auth/login` | Đăng nhập (`client`: `WEB` / `PDA`), trả access token, đặt cookie refresh token | công khai | SYS-01 |
| POST | `/auth/refresh` | Đổi cookie refresh token lấy access token mới và cookie mới (xoay vòng); dùng lại token cũ thì thu hồi cả phiên | cookie | SYS-01 |
| POST | `/auth/logout` | Thu hồi refresh token của phiên này, xóa cookie | cookie | SYS-01 |
| POST | `/auth/lock` | **Khóa phiên PDA** (để lâu không dùng hoặc bấm 🔒): từ đó `/auth/refresh` trả 423 `SESSION_LOCKED` và giữ cookie. Tài khoản chưa có PIN thì 422 `PIN_NOT_SET` | cookie | SYS-01 |
| POST | `/auth/unlock` | Mở phiên đang khóa bằng `{ pin }`, trả lời như `/auth/refresh`. Sai PIN: 422 `PIN_INVALID` kèm số lần còn lại; sai đủ `auth.maxPinAttempts` lần thì thu hồi phiên, 401 `PIN_ATTEMPTS_EXCEEDED` | cookie | SYS-01 |
| GET | `/auth/me` | Thông tin người dùng, quyền, danh sách kho được gán | đã đăng nhập | SYS-02 |
| PUT | `/auth/me/password` | Đổi mật khẩu (`currentPassword`, `newPassword`); trả token mới vì các token cũ của người dùng bị thu hồi | đã đăng nhập | SYS-01 |
| PUT | `/auth/me/pin` | Đặt hoặc đổi mã PIN mở khóa PDA (`currentPassword`, `pin`); trả hồ sơ người dùng với `hasPin` | đã đăng nhập | SYS-01 |
| DELETE | `/auth/me/pin` | Bỏ mã PIN | đã đăng nhập | SYS-01 |
| PUT | `/auth/me/preferences` | Lưu ngôn ngữ (`locale`: `vi` / `en`) và kho mặc định | đã đăng nhập | SYS-07 |
| GET / POST | `/users` | Danh sách (lọc `q`, `status`, `roleId`) / tạo người dùng; tạo trả `temporaryPassword` hiện một lần | `USER_MANAGE` | SYS-02 |
| GET / PUT | `/users/{id}` | Xem / sửa hồ sơ, vai trò (`roleIds[]`) và kho (`warehouseIds[]`) cùng một lần, kèm `version` | `USER_MANAGE` | SYS-02 |
| POST | `/users/{id}/lock`, `/unlock`, `/reset-password` | Khóa, mở khóa (xóa bộ đếm sai mật khẩu), đặt lại mật khẩu (trả `temporaryPassword`) | `USER_MANAGE` | SYS-01 |
| GET | `/roles` | Danh sách vai trò, số người dùng, mã quyền | `ROLE_MANAGE` hoặc `USER_MANAGE` | SYS-02 |
| POST / PUT / DELETE | `/roles`, `/roles/{id}` | Tạo, sửa (tên, mô tả, `permissions[]` là mã quyền, `version`), xóa vai trò không còn người dùng | `ROLE_MANAGE` | SYS-02 |
| GET | `/permissions` | Danh sách quyền theo module, nhãn theo ngôn ngữ | `ROLE_MANAGE` hoặc `USER_MANAGE` | SYS-02 |

Quy tắc phân quyền, khóa tài khoản và thu hồi phiên ở mục 8.19.

#### 7.4.2. Dữ liệu gốc

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| CRUD | `/categories` | Danh mục | `MASTER_VIEW` / `MASTER_EDIT` | MD-04 |
| GET | `/categories/tree` | Cây danh mục | `MASTER_VIEW` | MD-04 |
| CRUD | `/uoms` | Đơn vị tính | `MASTER_VIEW` / `MASTER_EDIT` | MD-02 |
| CRUD | `/products` | Sản phẩm; lọc `q`, `categoryId`, `isActive`, `trackLot`. Thân gồm cờ quản lý, kích thước (`lengthCm`, `widthCm`, `heightCm`, `weightKg`), `imageUrl`, `minStock` ≤ `maxStock`; barcode không trùng sản phẩm hay đơn vị quy đổi khác | `MASTER_VIEW` / `MASTER_EDIT` | MD-01, MD-03 |
| GET / PUT | `/products/{id}/uoms` | Xem / thay danh sách đơn vị quy đổi | `MASTER_VIEW` / `MASTER_EDIT` | MD-02 |
| GET | `/products/lookup?barcode=` | **Quét mã:** trả sản phẩm + đơn vị + hệ số quy đổi ứng với barcode | `MASTER_VIEW` | MD-01 |
| POST | `/products/import?dryRun=` | Import Excel (multipart `file`); trả `{applied, rows, created, updated, errors[{row, column, message}]}`; có lỗi thì không ghi dòng nào (mục 8.20) | `MASTER_EDIT` | MD-07 |
| GET | `/products/import/template` | File Excel mẫu: tiêu đề "Nhãn (khóa)", một dòng ví dụ, trang hướng dẫn | `MASTER_VIEW` | MD-07 |
| POST | `/locations/import?warehouseId=&dryRun=` | Import vị trí của một kho, cùng cách như sản phẩm | `WAREHOUSE_MANAGE` | MD-07 |
| GET | `/locations/import/template` | File Excel mẫu vị trí | `MASTER_VIEW` | MD-07 |
| CRUD | `/partners` | Đối tác; lọc `type=SUPPLIER\|CUSTOMER\|CARRIER` | `MASTER_VIEW` / `MASTER_EDIT` | MD-06 |
| CRUD | `/warehouses` | Kho | `WAREHOUSE_MANAGE` | MD-05 |
| CRUD | `/warehouses/{id}/zones` | Khu trong kho (đọc danh sách: thêm `MASTER_VIEW`) | `WAREHOUSE_MANAGE` | MD-05 |
| CRUD | `/locations` | Vị trí; lọc `warehouseId`, `zoneId`, `status`, `q` | `MASTER_VIEW` / `WAREHOUSE_MANAGE` | MD-05 |
| POST | `/locations/bulk` | Sinh hàng loạt theo dải: dãy A–C, kệ 01–10, tầng 1–4, ô 01–05. Mã dạng `A-01-02-03`; mã đã có thì bỏ qua; trả `{created, skipped}` | `WAREHOUSE_MANAGE` | MD-05 |
| GET | `/locations/lookup?warehouseId=&code=` | **Quét mã** vị trí | `MASTER_VIEW` | MD-05 |
| GET | `/locations/labels?ids=&format=pdf\|zpl` | In nhãn vị trí 100 × 50 mm | `MASTER_VIEW` | MD-05 |
| GET | `/barcodes/resolve?code=` | **Giải mã một lần quét**: mã sản phẩm, mã đơn vị, SKU hoặc GS1-128; trả sản phẩm, đơn vị, hệ số quy đổi, cờ lô/hạn/QC/serial (`trackSerial`, `serial` từ AI 21 của GS1) và lô, hạn dùng, ngày sản xuất, số lượng đọc từ GS1 (mục 8.16) | `MASTER_VIEW` | MD-01 |
| GET | `/abc-classifications?warehouseId=&abcClass=` | Kết quả phân loại ABC: lượt soạn, tỷ lệ cộng dồn, nhóm tính được, nhóm ghi đè, nhóm áp dụng | `REPORT_VIEW` hoặc `MASTER_VIEW` | RPT-03 |
| POST | `/abc-classifications/recalculate?warehouseId=` | Tính lại ngay (job đêm cũng gọi) | `MASTER_EDIT` | RPT-03 |
| PUT | `/abc-classifications/{warehouseId}/{productId}` | Ghi đè nhóm `{overrideClass: "A"\|"B"\|"C"\|null}` | `MASTER_EDIT` | RPT-03 |
| POST | `/locations/{id}/block`, `/unblock` | Khóa / mở vị trí | `WAREHOUSE_MANAGE` | MD-05 |
| GET / POST | `/putaway-rules?warehouseId=` | Danh sách / tạo luật cất hàng (mục 8.4) | `MASTER_VIEW` / `WAREHOUSE_MANAGE` | IN-05 |
| PUT / DELETE | `/putaway-rules/{id}` | Sửa / xóa luật (`version` để khóa lạc quan) | `WAREHOUSE_MANAGE` | IN-05 |
| GET | `/putaway-rules/simulate?warehouseId=&productId=&qty=&status=&lotId=` | **Thử luật**: các luật khớp và 10 vị trí sẽ gợi ý | `MASTER_VIEW` | IN-05 |
| GET / POST | `/pick-faces?warehouseId=&productId=` | Vị trí cố định của sản phẩm (`min_qty`, `max_qty`, `priority`) | `MASTER_VIEW` / `WAREHOUSE_MANAGE` | MD-05 |
| PUT / DELETE | `/pick-faces/{id}` | Sửa / xóa vị trí cố định | `WAREHOUSE_MANAGE` | MD-05 |
| GET / POST | `/allocation-rules?warehouseId=` | Danh sách / tạo luật phân bổ (mục 8.5) | `MASTER_VIEW` / `WAREHOUSE_MANAGE` | OUT-02 |
| PUT / DELETE | `/allocation-rules/{id}` | Sửa / xóa luật phân bổ | `WAREHOUSE_MANAGE` | OUT-02 |
| GET | `/allocation-rules/preview?warehouseId=&productId=&qty=&customerId=&orderType=&strategy=` | **Xem trước phân bổ**: luật áp dụng và các dòng tồn sẽ lấy; không giữ hàng | `MASTER_VIEW` | OUT-02 |
| GET | `/lots` | Lô kèm SKU, nhà cung cấp, số ngày còn hạn, tồn hiện có; lọc `productId`, `q` (số lô / SKU), `expiryBefore`, `status`, `onHandOnly`; sắp theo hạn dùng | `MASTER_VIEW` | IN-03 |
| PUT | `/lots/{id}` | Sửa ngày sản xuất, hạn dùng (không trước ngày sản xuất: `422 LOT_EXPIRY_MISMATCH`), trạng thái (`HOLD` loại lô khỏi phân bổ); ghi nhật ký `LOT` | `INVENTORY_ADJUST` | IN-03 |

#### 7.4.3. Nhập kho và trả hàng

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET / POST | `/inbound-orders` | Danh sách / tạo phiếu nhập kèm dòng | `INBOUND_VIEW` / `INBOUND_EDIT` | IN-01 |
| GET / PUT / DELETE | `/inbound-orders/{id}` | Xem / sửa / xóa (chỉ `DRAFT`) | `INBOUND_VIEW` / `INBOUND_EDIT` | IN-01 |
| POST | `/inbound-orders/{id}/confirm` | `DRAFT` → `CONFIRMED` | `INBOUND_EDIT` | IN-01 |
| POST | `/inbound-orders/{id}/cancel` | Hủy (khi chưa nhận hàng) | `INBOUND_EDIT` | IN-01 |
| POST | `/inbound-orders/{id}/close` | Đóng phiếu dù còn thiếu hàng → `COMPLETED` | `INBOUND_EDIT` | IN-02 |
| POST | `/inbound-orders/{id}/receipts` | Bắt đầu một lần nhận hàng (chọn cửa nhận) | `INBOUND_RECEIVE` | IN-02 |
| GET | `/inbound-orders/{id}/tasks` | Tác vụ cất hàng sinh ra từ phiếu | `INBOUND_VIEW` | IN-05 |
| GET | `/inbound/docks?warehouseId=` | Danh sách cửa nhận (vị trí thuộc khu `RECEIVING`) | `INBOUND_RECEIVE` | IN-02 |
| GET | `/receipts`, `/receipts/{id}` | Danh sách / chi tiết lần nhận | `INBOUND_VIEW` | IN-02 |
| POST | `/receipts/{id}/scan` | **Quét nhận một mặt hàng** (barcode, số lượng, lô, hạn dùng; `lpnCode` nhận vào pallet LPN, mục 8.26; `serials[]` một serial cho mỗi đơn vị nếu SKU quản lý serial, mục 8.25). Nhãn GS1-128 tự cung cấp lô, hạn dùng, số lượng nếu request không gửi | `INBOUND_RECEIVE` | IN-02, IN-03 |
| DELETE | `/receipts/{id}/lines/{lineId}` | Xóa dòng quét nhầm (khi lần nhận chưa hoàn tất) | `INBOUND_RECEIVE` | IN-02 |
| PUT | `/receipts/{id}/lines/{lineId}/qc` | Ghi kết quả QC: `PASSED`, `FAILED`, `QUARANTINE` | `INBOUND_QC` | IN-04 |
| POST | `/receipts/{id}/complete` | Hoàn tất lần nhận, **sinh tác vụ cất hàng** | `INBOUND_RECEIVE` | IN-02, IN-05 |
| GET | `/putaway/suggestions?warehouseId=&productId=&lotId=&status=&qty=` | Gợi ý 3 vị trí cất hàng theo luật cất hàng, mỗi vị trí kèm lý do và tên luật (mục 8.4) | `INBOUND_RECEIVE` | IN-05 |
| GET | `/receipts/{id}/labels?format=pdf\|zpl&lineId=&copies=` | In nhãn hàng 100 × 150 mm cho cả lần nhận hoặc một dòng (mục 8.16) | `INBOUND_VIEW` | IN-07 |
| GET | `/return-orders?warehouseId=&status=&outboundOrderId=&q=` | Danh sách phiếu trả hàng | `RETURN_VIEW` | IN-08 |
| GET | `/return-orders/shipped-orders?warehouseId=&q=` | Đơn đã giao để lập phiếu trả | `RETURN_EDIT` | IN-08 |
| GET | `/return-orders/returnable?outboundOrderId=&excludeReturnId=` | Số còn được trả theo dòng đơn và lô | `RETURN_EDIT` | IN-08 |
| POST / GET / PUT | `/return-orders`, `/return-orders/{id}` | Lập / xem / sửa (khi `REQUESTED`) | `RETURN_EDIT` / `RETURN_VIEW` | IN-08 |
| POST | `/return-orders/{id}/cancel` | Hủy khi chưa nhận | `RETURN_EDIT` | IN-08 |
| POST | `/return-orders/{id}/receive` | **Quét nhận:** `locationId`, `productId`, `lotNo`, `expiryDate`, `qty`, `serials[]` (SKU quản lý serial); trả về dòng và cảnh báo | `RETURN_EDIT` | IN-08 |
| POST | `/return-orders/{id}/lines/{lineId}/reset` | Hủy số đã nhận của một dòng | `RETURN_EDIT` | IN-08 |
| POST | `/return-orders/{id}/finish-receiving` | Xong nhận hàng → `RECEIVED` | `RETURN_EDIT` | IN-08 |
| POST | `/return-orders/{id}/lines/{lineId}/inspect` | Kết quả kiểm tra: `results[]` (`qty`, `condition`, `disposition`, `serials[]` khi chia dòng có serial thành nhiều phần), `note` | `RETURN_EDIT` | IN-08 |
| POST | `/return-orders/{id}/close` | Thực hiện xử lý: nhập lại kho / hủy / trả NCC (mục 8.17) | `RETURN_EDIT` | IN-08 |

#### 7.4.4. Tồn kho, kiểm kê, điều chỉnh

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET | `/inventory/balances` | Tồn chi tiết; lọc `warehouseId`, `productId`, `locationId`, `lotId`, `status`, `expiryBefore`, `availableOnly` | `INVENTORY_VIEW` | INV-01 |
| GET | `/inventory/summary` | Tồn gộp theo sản phẩm (thực tế, đã giữ, khả dụng, số vị trí) | `INVENTORY_VIEW` | INV-01 |
| GET | `/inventory/by-location/{locationId}` | Hàng đang nằm ở một vị trí (dùng khi quét vị trí trên PDA) | `INVENTORY_VIEW` | INV-01 |
| GET | `/inventory/transactions` | Sổ giao dịch; lọc `productId`, `locationId`, `txnType`, `refType`, `refId`, `fromDate`, `toDate`, `performedBy` | `INVENTORY_VIEW` | INV-02 |
| GET | `/serials` | Tra cứu serial: `q` (serial hoặc SKU, tìm một phần), `productId`, `status`, `warehouseId`; không có `warehouseId` thì tìm trong mọi kho người dùng được xem. Trả trạng thái, kho, lô, đơn xuất và khách hàng gần nhất | `INVENTORY_VIEW` | MD-03 |
| GET | `/serials/{id}` | Chi tiết một serial: phiếu nhận, thùng, phiếu trả gần nhất và toàn bộ lịch sử (`events[]`) | `INVENTORY_VIEW` | MD-03 |
| GET | `/lpns` | Danh sách LPN của kho: `warehouseId`, `q` (mã LPN, vị trí, SKU), `status` (mặc định bỏ LPN rỗng), `locationId`, `productId` | `INVENTORY_VIEW` | INV-01 |
| POST | `/lpns` | Tạo `count` mã LPN mới (tối đa 200) để in nhãn trước hoặc nút "Pallet mới" khi nhận hàng | `INBOUND_RECEIVE` hoặc `INVENTORY_MOVE` | IN-03 |
| GET | `/lpns/{id}`, `/lpns/by-code?warehouseId=&code=` | Một LPN: vị trí, trạng thái, hàng bên trong, tác vụ cất hàng đang chờ kèm vị trí gợi ý, cờ `receiving` | `INVENTORY_VIEW` hoặc `TASK_EXECUTE` | INV-01 |
| POST | `/lpns/{id}/move` | **Cất hoặc chuyển nguyên pallet** `{ toLocation, force }`: LPN có tác vụ cất hàng thì hoàn tất mọi tác vụ đó, ngược lại chuyển toàn bộ hàng bên trong | `INVENTORY_MOVE` hoặc `TASK_EXECUTE` | IN-05, INV-03 |
| POST | `/lpns/{id}/transfer` | **Gộp / tách pallet:** `toLpn`, `items[]` (`productId`, `lotId`, `qty`; bỏ trống = chuyển hết). Pallet nhận cùng vị trí hoặc nhãn chưa dùng; tồn kho không đổi (mục 8.26) | `INVENTORY_MOVE` hoặc `TASK_EXECUTE` | INV-03 |
| GET | `/lpns/labels?ids=&format=pdf\|zpl` | In nhãn pallet: PDF khổ A6 có mã LPN (Code 128), hàng bên trong và SSCC dạng GS1-128 `(00)` khi cấu hình mã doanh nghiệp GS1 (SSCC được cấp lúc in nếu chưa có); ZPL 100 × 50 mm | `INVENTORY_VIEW` hoặc `INBOUND_RECEIVE` | IN-03 |
| POST | `/inventory/moves` | Chuyển vị trí (từ, đến, sản phẩm, lô, số lượng) | `INVENTORY_MOVE` | INV-03 |
| POST | `/inventory/status-changes` | Đổi trạng thái tồn (ví dụ `AVAILABLE` → `QUARANTINE`) | `INVENTORY_ADJUST` | INV-05 |
| GET | `/inventory/alerts?warehouseId=&type=&days=` | Cảnh báo; `type=LOW_STOCK\|EXPIRING\|SLOW_MOVING`, `days` (mục 8.10) | `INVENTORY_VIEW` | INV-08 |
| GET / POST | `/cycle-counts` | Danh sách / lập phiếu kiểm kê (theo khu, vị trí, sản phẩm hoặc toàn kho) | `COUNT_VIEW` / `COUNT_MANAGE` | INV-06 |
| GET | `/cycle-counts/{id}` | Chi tiết kèm dòng, pallet đã quét (`lpns`) và serial sẽ đổi trạng thái (`serials`: `FOUND` / `MISSING`); kiểm mù thì ẩn `systemQty` và serial thất lạc với người đếm | `COUNT_VIEW` | INV-06 |
| POST | `/cycle-counts/{id}/start` | Chụp số tồn vào dòng, sinh tác vụ `COUNT` | `COUNT_MANAGE` | INV-06 |
| GET | `/cycle-counts/{id}/locations/{locationId}/lines` | Dòng của một vị trí cho màn hình đếm (kiểm mù thì không có số trên sổ) | `COUNT_EXECUTE` | INV-06 |
| POST | `/cycle-counts/{id}/count` | **Quét đếm:** `locationId`, `productId`, `lotId` hoặc `lotNo`, `qty`, `mode=SET\|ADD`; `serials[]` một serial mỗi đơn vị nếu SKU quản lý serial | `COUNT_EXECUTE` | INV-06 |
| POST | `/cycle-counts/{id}/lpns` | **Đếm pallet:** `locationId`, `lpnCode`, `intact` (nguyên pallet như nhãn) hoặc `items[]` (`productId`, lô, `qty`, `serials[]`); pallet sai vị trí được chuyển trên sổ; quét lại thay lần trước (mục 8.10) | `COUNT_EXECUTE` | INV-06 |
| POST | `/cycle-counts/{id}/locations/{locationId}/close` | **Xong vị trí:** dòng chưa đếm ghi 0, đóng tác vụ `COUNT` | `COUNT_EXECUTE` | INV-06 |
| POST | `/cycle-counts/{id}/recount` | Yêu cầu đếm lại `lineIds[]`; phiếu về `IN_PROGRESS`, sinh tác vụ mới | `COUNT_MANAGE` | INV-06 |
| POST | `/cycle-counts/{id}/cancel` | Hủy phiếu, hủy tác vụ đang mở | `COUNT_MANAGE` | INV-06 |
| POST | `/cycle-counts/{id}/submit` | Chuyển sang `REVIEW` khi mọi vị trí đã xong | `COUNT_MANAGE` | INV-06 |
| POST | `/cycle-counts/{id}/complete` | Hoàn tất, **sinh phiếu điều chỉnh** cho các dòng lệch | `COUNT_MANAGE` | INV-06, INV-07 |
| GET / POST | `/stock-adjustments` | Danh sách / tạo phiếu điều chỉnh | `INVENTORY_VIEW` / `INVENTORY_ADJUST` | INV-07 |
| GET / PUT / DELETE | `/stock-adjustments/{id}` | Xem / sửa / xóa (khi `DRAFT`) | `INVENTORY_VIEW` / `INVENTORY_ADJUST` | INV-07 |
| POST | `/stock-adjustments/{id}/submit` | Gửi duyệt | `INVENTORY_ADJUST` | INV-07 |
| POST | `/stock-adjustments/{id}/approve` | Duyệt, **ghi sổ tồn** | `ADJUST_APPROVE` | INV-07 |
| POST | `/stock-adjustments/{id}/reject` | Từ chối (bắt buộc lý do) | `ADJUST_APPROVE` | INV-07 |
| GET | `/transfers?warehouseId=&status=&q=` | Phiếu chuyển kho đi hoặc đến kho này | `INVENTORY_VIEW` | INV-04 |
| GET | `/transfers/destinations` | Các kho đang hoạt động có thể nhận hàng | `TRANSFER_CREATE` | INV-04 |
| GET | `/transfers/{id}` | Chi tiết: đơn xuất, phiếu nhập sinh ra; từng dòng đã xuất, đang vận chuyển, đã nhận, hao hụt | `INVENTORY_VIEW` | INV-04 |
| POST / PUT / DELETE | `/transfers`, `/transfers/{id}` | Tạo, sửa, xóa phiếu nháp | `TRANSFER_CREATE` | INV-04 |
| POST | `/transfers/{id}/confirm` | Xác nhận, tạo đơn xuất `TRANSFER` ở kho đi; phiếu nhập ở kho đến sinh khi giao (mục 8.21) | `TRANSFER_CREATE` | INV-04 |
| POST | `/transfers/{id}/cancel` | Hủy trước khi giao; hủy luôn đơn xuất | `TRANSFER_CREATE` | INV-04 |

#### 7.4.5. Xuất kho

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET / POST | `/outbound-orders` | Danh sách / tạo đơn xuất kèm dòng | `OUTBOUND_VIEW` / `OUTBOUND_EDIT` | OUT-01 |
| GET / PUT / DELETE | `/outbound-orders/{id}` | Xem / sửa / xóa (chỉ `DRAFT`) | `OUTBOUND_VIEW` / `OUTBOUND_EDIT` | OUT-01 |
| POST | `/outbound-orders/{id}/confirm` | `DRAFT` → `CONFIRMED` | `OUTBOUND_EDIT` | OUT-01 |
| POST | `/outbound-orders/{id}/allocate` | **Phân bổ và giữ tồn** theo luật phân bổ khớp (mục 8.5); `strategy` tùy chọn ghi đè xoay vòng; mỗi dòng kết quả có `ruleName` | `OUTBOUND_ALLOCATE` | OUT-02 |
| POST | `/outbound-orders/allocate` | Phân bổ nhiều đơn (`orderIds[]`), theo thứ tự ưu tiên | `OUTBOUND_ALLOCATE` | OUT-02 |
| POST | `/outbound-orders/{id}/deallocate` | Giải phóng tồn đã giữ (khi chưa soạn) | `OUTBOUND_ALLOCATE` | OUT-02 |
| GET | `/outbound-orders/{id}/reservations` | Các dòng giữ hàng của đơn (vị trí, lô, hạn dùng, trạng thái) | `OUTBOUND_VIEW` | OUT-02 |
| POST | `/outbound-orders/{id}/release` | Phát lệnh soạn riêng một đơn (đợt một đơn), sinh tác vụ `PICK` ngay | `WAVE_MANAGE` | OUT-03 |
| GET | `/outbound-orders/by-code?warehouseId=&code=` | Tìm đơn theo số đơn hoặc mã tham chiếu sàn TMĐT (bàn đóng gói quét từ danh sách soạn) | `OUTBOUND_VIEW` | OUT-06 |
| GET | `/outbound-orders/{id}/packing` | Màn hình đóng gói: đã soạn / đã đóng / còn phải đóng theo dòng, serial đã soạn chờ đóng (`pickedSerials`), các thùng | `OUTBOUND_VIEW` | OUT-06 |
| GET | `/outbound-orders/{id}/labels?format=pdf\|zpl` | Nhãn giao hàng mọi thùng của đơn | `OUTBOUND_VIEW` | OUT-06 |
| POST | `/outbound-orders/{id}/pallets` | **Đóng nguyên pallet:** `lpnCode` (LPN hoặc SSCC), `weightKg`; pallet đã lấy nguyên cho đơn thành một kiện đóng sẵn, số kiện = SSCC (mục 8.26) | `OUTBOUND_PACK` | OUT-06 |
| GET | `/outbound-orders/{id}/delivery-note` | **Phiếu giao hàng** (PDF A4): hàng đã đóng thùng theo dòng và lô, kèm serial, thùng, chuyến và mã vận đơn, ô ký giao / nhận (mục 8.8) | `OUTBOUND_VIEW` | OUT-06 |
| POST | `/outbound-orders/{id}/cancel` | Hủy đơn: giải phóng giữ tồn, hủy tác vụ, sinh tác vụ trả hàng đã soạn về kệ | `OUTBOUND_EDIT` | OUT-08 |
| GET / POST | `/waves` | Danh sách (`warehouseId`, `status`) / tạo đợt soạn từ `orderIds[]`, `pickMethod` = `DISCRETE` (mặc định) hoặc `BATCH` | `OUTBOUND_VIEW` / `WAVE_MANAGE` | OUT-03 |
| GET | `/waves/{id}` | Chi tiết đợt và tiến độ | `OUTBOUND_VIEW` | OUT-03 |
| POST | `/waves/{id}/release` | Phát hành: **sinh tác vụ `PICK`** đã sắp theo lộ trình | `WAVE_MANAGE` | OUT-03, OUT-04 |
| GET | `/waves/{id}/pick-list?format=pdf` | In danh sách soạn hàng; đợt soạn gộp in một dòng cho mỗi tác vụ gộp, cột đơn ghi `× n` | `OUTBOUND_VIEW` | OUT-04 |
| GET | `/waves/{id}/cart-labels` | In nhãn ngăn xe (PDF A6, mỗi đơn một nhãn: số ngăn, số đơn và mã vạch) của đợt soạn gộp hoặc theo cụm đã phát lệnh (mục 8.29) | `OUTBOUND_VIEW` | OUT-04 |
| GET | `/waves/{id}/sort` | Tường chia của đợt soạn gộp: mỗi đơn một ô (`slot`), số đã soạn, đã chia, còn chờ chia | `OUTBOUND_VIEW` | OUT-04 |
| POST | `/waves/{id}/sort` | Quét một món ở trạm chia `{ barcode, qty?, lotNo? }`; trả ô (đơn) cần bỏ vào, có thể chia sang nhiều ô nếu số lượng vượt nhu cầu ô đầu | `OUTBOUND_PACK` | OUT-04 |
| POST | `/waves/{id}/sort/{orderId}/remove` | **Lấy hàng ra khỏi ô** của đơn `{ barcode, qty? }`: trừ phần đã chia (chưa đóng gói), hàng trở lại chờ chia; trả `placements` với `qty` âm (mục 8.24) | `OUTBOUND_PACK` | OUT-06 |
| POST | `/outbound-orders/{id}/packages` | Mở thùng mới cho đơn | `OUTBOUND_PACK` | OUT-06 |
| POST | `/packages/{id}/scan` | **Quét hàng vào thùng** (barcode, số lượng, lô, `serials[]` cho SKU quản lý serial) | `OUTBOUND_PACK` | OUT-06 |
| DELETE | `/packages/{id}/items/{itemId}` | Bỏ hàng khỏi thùng (khi thùng chưa đóng) | `OUTBOUND_PACK` | OUT-06 |
| POST | `/packages/{id}/close` | Đóng thùng, nhập cân nặng | `OUTBOUND_PACK` | OUT-06 |
| POST | `/packages/{id}/reopen` | Mở lại thùng đã đóng (khi chưa lên chuyến) | `OUTBOUND_PACK` | OUT-06 |
| DELETE | `/packages/{id}` | Bỏ thùng rỗng, hoặc bỏ kiện pallet chưa lên chuyến (pallet về chờ đóng) | `OUTBOUND_PACK` | OUT-06 |
| GET | `/packages/{id}/label?format=pdf\|zpl` | In nhãn giao hàng của thùng (100 × 150 mm) | `OUTBOUND_VIEW` | OUT-06 |
| GET / POST | `/shipments` | Danh sách / tạo chuyến giao (đơn vị vận chuyển) | `SHIPMENT_VIEW` / `SHIPMENT_MANAGE` | OUT-07 |
| GET | `/shipments/{id}` | Chi tiết chuyến: đơn, thùng, tổng cân nặng | `SHIPMENT_VIEW` | OUT-07 |
| POST | `/shipments/{id}/packages` | Thêm thùng vào chuyến (`packageIds[]` hoặc `packageNos[]` quét từ nhãn) | `SHIPMENT_MANAGE` | OUT-07 |
| DELETE | `/shipments/{id}/packages/{packageId}` | Bỏ thùng khỏi chuyến | `SHIPMENT_MANAGE` | OUT-07 |
| PUT | `/shipments/{id}` | Cập nhật mã vận đơn | `SHIPMENT_MANAGE` | OUT-07 |
| POST | `/shipments/{id}/ship` | **Xác nhận xuất:** trừ tồn, ghi sổ, đơn → `SHIPPED` | `SHIPMENT_MANAGE` | OUT-07 |

#### 7.4.6. Tác vụ kho (dùng chủ yếu trên PDA)

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET | `/tasks` | Danh sách; lọc `warehouseId`, `taskType`, `status`, `assignedTo`, `zoneId`, `refType`, `refId` | `TASK_VIEW` | TSK-01 |
| GET | `/tasks/my` | Tác vụ đang giao cho tôi | `TASK_EXECUTE` | TSK-02 |
| POST | `/tasks/next?taskType=` | Nhận tác vụ tiếp theo phù hợp (ưu tiên, gần khu đang đứng) | `TASK_EXECUTE` | TSK-02 |
| POST | `/tasks/{id}/claim` | Tự nhận một tác vụ | `TASK_EXECUTE` | TSK-02 |
| POST | `/tasks/{id}/assign` | Quản lý giao cho nhân viên (`userId`) | `TASK_ASSIGN` | TSK-02 |
| POST | `/tasks/{id}/start` | Bắt đầu làm | `TASK_EXECUTE` | TSK-03 |
| POST | `/tasks/{id}/confirm` | **Xác nhận** sau khi quét vị trí, sản phẩm, lô, số lượng; làm từng phần được. Tác vụ `PICK` có `serialsRequired`: kèm `serials[]` một serial mỗi đơn vị (mục 8.25) | `TASK_EXECUTE` | TSK-03, IN-06, OUT-04 |
| POST | `/tasks/{id}/pick-lpn` | **Lấy nguyên pallet** trên tác vụ `PICK`: `version`, `scannedLocation`, `lpnCode`; soạn các tác vụ của đơn tại vị trí đó phủ đúng hàng trên pallet, pallet đi theo hàng tới khu đóng gói (mục 8.26) | `TASK_EXECUTE` | OUT-04 |
| POST | `/tasks/{id}/short` | Báo thiếu hàng ở vị trí (tác vụ `PICK`): hệ thống phân bổ lại hoặc báo quản lý; phần tìm thấy kèm `serials[]` như khi xác nhận | `TASK_EXECUTE` | OUT-05 |
| POST | `/tasks/{id}/release` | Trả tác vụ về hàng đợi | `TASK_EXECUTE` | TSK-02 |
| POST | `/tasks/{id}/cancel` | Hủy tác vụ (chưa làm phần nào); tác vụ `REPLENISH` trả lại hàng đã giữ ở nguồn; tác vụ soạn gộp thì **tách** ra các tác vụ của từng đơn (mục 8.24) | `TASK_ASSIGN` | TSK-01 |
| GET | `/tasks/replenishment?warehouseId=` | Mức tồn các vị trí cố định: tối thiểu, tối đa, khả dụng, đang mang tới, dưới mức tối thiểu hay không | `TASK_VIEW` | TSK-04 |
| POST | `/tasks/replenishment/generate?warehouseId=&locationId=` | Kiểm tra ngay và sinh tác vụ bổ sung (mục 8.11); trả `{checked, created[], shortfalls[]}` | `TASK_ASSIGN` | TSK-04 |

#### 7.4.7. Báo cáo và hệ thống

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET | `/dashboard/summary?warehouseId=` | Các chỉ số dashboard: tồn, lấp đầy vị trí, nhập / xuất trong ngày, đơn theo trạng thái, tác vụ mở, cảnh báo, việc chờ duyệt, xu hướng 14 ngày (mục 8.18) | `REPORT_VIEW` | RPT-01 |
| GET | `/reports` | Danh mục báo cáo (mã, tên, mô tả theo ngôn ngữ) | `REPORT_VIEW` | RPT-02 … 04 |
| GET | `/reports/stock-movement` | Nhập – xuất – tồn theo kỳ (`fromDate`, `toDate`, `groupBy=product\|category`) | `REPORT_VIEW` | RPT-02 |
| GET | `/reports/abc` | Phân loại ABC theo lượt soạn hàng (nhóm tính được, nhóm ghi đè) | `REPORT_VIEW` | RPT-03 |
| GET | `/reports/expiring` | Hàng sắp hết hạn (`days`, mặc định 30) | `REPORT_VIEW` | RPT-03 |
| GET | `/reports/slow-moving` | Hàng không soạn trong `days` ngày (mặc định 90) | `REPORT_VIEW` | RPT-03 |
| GET | `/reports/inventory-accuracy` | Độ chính xác tồn kho theo phiếu kiểm kê hoàn tất trong kỳ | `REPORT_VIEW` | RPT-04 |
| GET | `/reports/on-time-shipping` | Tỷ lệ giao đúng hạn và tỷ lệ đáp ứng theo khách hàng | `REPORT_VIEW` | RPT-04 |
| GET | `/reports/productivity` | Năng suất theo nhân viên, loại tác vụ | `REPORT_VIEW` | RPT-04, TSK-05 |
| GET | `/audit-logs` | Nhật ký, mới nhất trước; lọc `userId`, `action`, `entityType`, `entityId`, `fromDate`, `toDate`; mỗi dòng có nhãn thao tác, đối tượng, giá trị trước / sau, IP | `AUDIT_VIEW` | SYS-03 |
| GET | `/audit-logs/facets` | Các thao tác và loại đối tượng có trong nhật ký (cho bộ lọc) | `AUDIT_VIEW` | SYS-03 |
| GET | `/settings?warehouseId=` | Mọi khóa cấu hình: kiểu, mặc định, giới hạn, giá trị chung, giá trị riêng của kho, giá trị đang áp dụng | `SETTINGS_MANAGE` | SYS-04 |
| PUT | `/settings` | `{ warehouseId?, values: { khóa: giá trị \| null } }`; `null` xóa giá trị ở phạm vi đó | `SETTINGS_MANAGE` | SYS-04 |
| GET | `/lookups/enums` | Toàn bộ danh sách giá trị trạng thái và loại, kèm nhãn theo `Accept-Language` | đã đăng nhập | SYS-07 |

Mọi báo cáo nhận `warehouseId` (bắt buộc), `fromDate` / `toDate` (mặc định 30 ngày gần nhất, tính theo giờ Việt Nam, cả hai ngày đều được tính) và `format=json|xlsx|pdf` (RPT-05). Kết quả JSON có dạng bảng chung: `title`, `subtitle`, `columns[]` (`key`, `label`, `type` = `TEXT` / `CODE` / `QTY` / `INT` / `PERCENT` / `DATE` / `DATETIME` / `DECIMAL`), `rows[][]` và `summary[]`; nhãn đã dịch theo `Accept-Language`. File trả về với `Content-Disposition: attachment`, tên `<mã báo cáo>-<mã kho>-<yyyymmdd>.xlsx|pdf`. Kỳ sai (từ ngày sau đến ngày) → 409 `INVALID_STATE`; mã báo cáo không có → 404.

#### 7.4.8. Realtime (WebSocket / STOMP)

Kết nối `wss://<host>/ws` (STOMP 1.2, WebSocket thuần). Bắt tay HTTP không cần đăng nhập; access token gửi trong header `Authorization: Bearer …` của khung `CONNECT`, sai hoặc hết hạn thì server trả khung `ERROR` và đóng kết nối. Client chỉ nghe: khung `SEND` bị từ chối. Mỗi `SUBSCRIBE` được kiểm tra quyền; không đủ quyền thì server đóng phiên.

| Kênh | Điều kiện nghe | Nội dung | Mã CN |
|---|---|---|---|
| `/topic/warehouses/{id}/tasks` | Được vào kho `{id}`, có `TASK_VIEW` hoặc `TASK_EXECUTE` | `{"type":"TASKS_CHANGED","taskIds":[…]}` khi tác vụ được tạo hoặc đổi trạng thái / người làm; gộp một tin cho mỗi kho trong một giao dịch | SYS-05 |
| `/topic/warehouses/{id}/alerts` | Được vào kho, có `INVENTORY_VIEW` | `{"type":"ALERTS","counts":{"LOW_STOCK":n,"EXPIRING":n}}` từ job cảnh báo 07:00 | SYS-05 |
| `/user/queue/notifications` | Người đã đăng nhập (chỉ nhận của mình) | Thông báo riêng vừa lưu: `id`, `code`, `params`, `link`, `createdAt` (mục 8.22) | SYS-05 |

Tin chỉ gửi sau khi giao dịch commit; giao dịch rollback thì không gửi gì. Tin chỉ mang mã và id, màn hình tự tải lại dữ liệu. Mỗi backend giữ broker STOMP trong bộ nhớ cho các kết nối của nó; tin phát ra ở một backend đi qua kênh Redis `wms:realtime` tới mọi backend, mỗi backend giao cho kết nối của mình, nên chạy nhiều backend sau load balancer vẫn nhận đủ tin (mục 8.30).

| Method | Path | Mô tả | Quyền | Mã CN |
|---|---|---|---|---|
| GET | `/notifications?unreadOnly=&limit=` | Thông báo của người đang đăng nhập, mới nhất trước (tối đa 100), kèm `unread` | đăng nhập | SYS-05 |
| POST | `/notifications/{id}/read` | Đánh dấu đã đọc; thông báo của người khác trả 404. Trả `{"unread":n}` | đăng nhập | SYS-05 |
| POST | `/notifications/read-all` | Đánh dấu đã đọc hết | đăng nhập | SYS-05 |
| GET | `/push/public-key` | Khóa công khai VAPID của server, dùng khi trình duyệt đăng ký nhận đẩy | đăng nhập | SYS-05 |
| GET | `/push/subscriptions` | Các thiết bị đang nhận thông báo đẩy của chính mình | đăng nhập | SYS-05 |
| POST | `/push/subscriptions` | Đăng ký thiết bị này `{ endpoint, p256dh, auth, codes[] }`; cùng `endpoint` thì cập nhật (đổi loại thông báo, hoặc máy chuyển sang người khác) | đăng nhập | SYS-05 |
| DELETE | `/push/subscriptions?endpoint=`, `/push/subscriptions/{id}` | Bỏ một thiết bị (tắt trên máy này, đăng xuất, gỡ máy cũ) | đăng nhập | SYS-05 |
| POST | `/push/test` | Gửi thông báo thử tới mọi thiết bị của mình, kể cả khi đang mở trang | đăng nhập | SYS-05 |

#### 7.4.9. Tích hợp

Hệ thống bên ngoài gọi `/integrations/**` bằng header `X-API-Key` (mục 8.23). JWT của người dùng không gọi được các đường dẫn này (thiếu quyền `SCOPE_…`), và API key không gọi được API của màn hình. Mỗi client bị giới hạn số lần gọi mỗi phút (mục 8.23): mọi câu trả lời có `X-RateLimit-Limit`, `X-RateLimit-Remaining`; vượt giới hạn thì trả 429 `RATE_LIMITED` kèm `Retry-After` (giây). Hệ thống ngoài dùng mã nghiệp vụ, không dùng id: `warehouseCode`, `sku`, `supplierCode` / `customerCode` / `carrierCode`, `uomCode` (bỏ trống là đơn vị gốc). Kho mà client không được phép trả về như kho không tồn tại (`CODE_NOT_FOUND`).

| Method | Path | Mô tả | Scope | Mã CN |
|---|---|---|---|---|
| POST | `/integrations/inbound-orders` | Đẩy phiếu nhập `{ warehouseCode, externalRef, supplierCode?, orderType?, expectedDate?, note?, lines: [{ sku, uomCode?, qty, lotNo?, expiryDate? }] }`. Tạo mới đã xác nhận (201); gửi lại cùng nội dung trả 200 `changed: false`; khác nội dung khi kho đã xử lý: `EXTERNAL_REF_LOCKED` | `inbound:write` | SYS-06 |
| GET | `/integrations/inbound-orders/{externalRef}?warehouseCode=` | Trạng thái, từng dòng (dự kiến, đã nhận theo đơn vị gốc) và các lô thực nhận kèm kết quả QC | `inbound:write` | SYS-06 |
| POST | `/integrations/inbound-orders/{externalRef}/cancel?warehouseCode=` | Hủy khi chưa nhận gì | `inbound:write` | SYS-06 |
| POST | `/integrations/outbound-orders` | Đẩy đơn bán `{ warehouseCode, externalRef, customerCode?, carrierCode?, priority?, requiredDate?, shipTo: { name, phone, address }, note?, lines: [{ sku, uomCode?, qty }] }`, cùng quy tắc như phiếu nhập | `outbound:write` | SYS-06 |
| GET | `/integrations/outbound-orders/{externalRef}?warehouseCode=` | Trạng thái, số đã giao / thiếu từng dòng, lô đã giao, chuyến giao kèm đơn vị vận chuyển và mã vận đơn, `serials[]` (`lineNo`, `sku`, `lotNo`, `serialNo`, `packageNo`) của hàng quản lý serial đã đóng thùng | `outbound:write` | SYS-06 |
| POST | `/integrations/outbound-orders/{externalRef}/cancel?warehouseCode=` | Hủy như trên màn hình (mục 8.9); đơn đã giao thì không hủy được | `outbound:write` | SYS-06 |
| GET | `/integrations/inventory?warehouseCode=&sku=&updatedSince=&page=&size=` | Tồn theo sản phẩm: `onHand`, `reserved`, `available` (chỉ trạng thái `AVAILABLE`), `unavailable` (tạm giữ, cách ly, hỏng); `updatedSince` chỉ trả sản phẩm có biến động từ thời điểm đó, dùng cho đồng bộ tăng dần; tối đa 500 dòng / trang | `inventory:read` | SYS-06 |

Quản trị (JWT, quyền `INTEGRATION_MANAGE`):

| Method | Path | Mô tả | Mã CN |
|---|---|---|---|
| GET / POST | `/api-clients` | Danh sách; tạo client `{ code, name, scopes, warehouseIds, expiresAt?, rateLimitPerMinute? }` kèm tài khoản dịch vụ, trả key đầy đủ một lần duy nhất | SYS-06 |
| PUT | `/api-clients/{id}` | Sửa tên, scope, kho, hạn, giới hạn gọi riêng (`null` là theo cấu hình chung) | SYS-06 |
| GET | `/api-clients/defaults` | Giới hạn gọi mặc định đang áp dụng `{ rateLimitPerMinute }` | SYS-06 |
| POST | `/api-clients/{id}/rotate-key`, `/deactivate`, `/activate` | Đổi key (key cũ hết hiệu lực ngay), ngừng / bật lại | SYS-06 |
| GET / POST | `/webhooks?clientId=` | Danh sách kèm số lần gửi đang chờ, hết lượt thử, lần gửi được gần nhất; tạo webhook `{ clientId, url, events, description?, active }`, trả secret một lần | SYS-06 |
| PUT / DELETE | `/webhooks/{id}` | Sửa; xóa (xóa luôn các lần gửi) | SYS-06 |
| POST | `/webhooks/{id}/rotate-secret`, `/webhooks/{id}/test` | Đổi secret; xếp một sự kiện `ping` để gửi thử | SYS-06 |
| GET | `/webhooks/{id}/deliveries?status=&page=` | Nhật ký gửi: sự kiện, trạng thái, số lần, mã HTTP, lỗi, nội dung | SYS-06 |
| POST | `/webhook-deliveries/{id}/retry` | Gửi lại một lần gửi lỗi hoặc hết lượt thử, cùng mã sự kiện | SYS-06 |

Webhook gửi `POST` JSON `{ id, event, occurredAt, warehouseCode, data }` với header `X-WMS-Event`, `X-WMS-Event-Id`, `X-WMS-Delivery`, `X-WMS-Signature: t=<giây Unix>,v1=<hex HMAC-SHA256(secret, t + "." + body)>`.

| Sự kiện | Khi nào | `data` |
|---|---|---|
| `inbound.received` | Phiếu nhập chuyển `RECEIVED` (nhận đủ hoặc đóng phiếu) | Như `GET /integrations/inbound-orders/{externalRef}` |
| `outbound.shipped` | Xác nhận xuất chuyến giao có đơn | Như `GET /integrations/outbound-orders/{externalRef}`, gồm `serials[]` |
| `outbound.cancelled` | Đơn xuất bị hủy (màn hình, API, chuyển kho) | Như trên |
| `inventory.changed` | Mỗi giao dịch làm đổi tồn hoặc số giữ hàng, gộp một sự kiện cho mỗi kho | `{ items: [{ sku, onHand, reserved, available, unavailable, … }] }` — số tổng mới, không phải số chênh |
| `ping` | Bấm gửi thử | `{ message }` |

### 7.5. Ảnh hưởng dữ liệu của các API thay đổi tồn kho

Mọi API dưới đây chạy trong **một transaction** và đều đi qua `InventoryService`. Đây là danh sách duy nhất các chỗ được phép thay đổi `inventory_balances`.

| API | `inventory_balances` | `inventory_transactions` | Bảng khác |
|---|---|---|---|
| `POST /receipts/{id}/scan` | + `qty_on_hand` tại vị trí nhận (trạng thái `QUARANTINE` nếu SKU cần QC, ngược lại `AVAILABLE`) | `RECEIPT` | Thêm `receipt_lines`; tạo `lots` nếu chưa có; cộng `inbound_order_lines.received_qty`; phiếu → `RECEIVING` |
| `PUT /receipts/{id}/lines/{lineId}/qc` | Đổi trạng thái `QUARANTINE` → `AVAILABLE` hoặc `DAMAGED` | `STATUS_CHANGE` | `receipt_lines.qc_status` |
| `POST /receipts/{id}/complete` | — | — | Sinh `tasks` `PUTAWAY`; phiếu → `RECEIVED` nếu đủ hàng |
| `POST /tasks/{id}/confirm` (PUTAWAY, MOVE, REPLENISH) | − vị trí nguồn, + vị trí đích | `PUTAWAY` / `MOVE` | `tasks.done_qty`, trạng thái |
| `POST /inventory/moves` | − nguồn, + đích | `MOVE` | — |
| `POST /inventory/status-changes` | Chuyển giữa các dòng trạng thái | `STATUS_CHANGE` | — |
| `POST /outbound-orders/{id}/allocate` | + `qty_reserved` | — | Thêm `reservations`; `allocated_qty`; đơn → `ALLOCATED` |
| `POST /outbound-orders/{id}/deallocate` | − `qty_reserved` | — | `reservations` → `RELEASED` |
| `POST /tasks/{id}/confirm` (PICK) | − tại vị trí lưu trữ (cả `qty_on_hand` và `qty_reserved`), + tại khu đóng gói (`qty_on_hand` và `qty_reserved`) | `PICK` | `reservations` → `PICKED`, trỏ sang dòng tồn ở khu đóng gói; `picked_qty`; đơn → `PICKING` / `PICKED` |
| `POST /tasks/{id}/short` | − `qty_reserved` phần thiếu; dòng tồn chuyển `HOLD` chờ kiểm | `STATUS_CHANGE` | Phân bổ lại; sinh `cycle_counts` loại `SPOT` cho vị trí |
| `POST /shipments/{id}/ship` | − `qty_on_hand` và − `qty_reserved` tại khu đóng gói | `SHIP` | `shipped_qty`; đơn → `SHIPPED`; chuyến → `SHIPPED` |
| `POST /stock-adjustments/{id}/approve` | ± `qty_on_hand` theo `qty_diff` | `ADJUST_IN` / `ADJUST_OUT` | Phiếu → `APPROVED` |
| `POST /return-orders/{id}/receive` | + `QUARANTINE` tại vị trí nhận | `RETURN` | `received_qty`; phiếu → `RECEIVING` |
| `POST /return-orders/{id}/close` | Nhập lại: `QUARANTINE` → `AVAILABLE` / `DAMAGED`; hủy, trả NCC: − tồn | `STATUS_CHANGE` / `ADJUST_OUT` | Tác vụ `PUTAWAY` cho phần nhập lại; phiếu → `CLOSED` |

### 7.6. Mẫu request / response các API lõi

#### Đăng nhập

```http
POST /api/v1/auth/login
{ "username": "thukho01", "password": "••••••" }
```

```json
200 OK
Set-Cookie: refresh_token=...; HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth
{
  "accessToken": "eyJhbGciOi...",
  "expiresIn": 900,
  "user": {
    "id": 5, "username": "thukho01", "fullName": "Nguyễn Văn A", "locale": "vi",
    "roles": ["STOREKEEPER"],
    "permissions": ["INBOUND_VIEW", "INBOUND_RECEIVE", "INVENTORY_VIEW"],
    "warehouses": [{ "id": 1, "code": "HN01", "name": "Kho Hà Nội" }]
  }
}
```

#### Tạo phiếu nhập

```http
POST /api/v1/inbound-orders
{
  "warehouseId": 1,
  "supplierId": 7,
  "orderType": "PURCHASE",
  "externalRef": "PO-2026-0456",
  "expectedDate": "2026-12-12",
  "note": "Giao buổi sáng",
  "lines": [
    { "productId": 12, "uomId": 3, "expectedQty": 50, "lotNo": "L2611", "expiryDate": "2027-11-30" },
    { "productId": 15, "uomId": 1, "expectedQty": 200 }
  ]
}
```

```json
201 Created
Location: /api/v1/inbound-orders/31
{
  "id": 31, "orderNo": "PN-20261210-0003", "status": "DRAFT", "version": 0,
  "warehouse": { "id": 1, "code": "HN01", "name": "Kho Hà Nội" },
  "supplier": { "id": 7, "code": "NCC007", "name": "Công ty ABC" },
  "expectedDate": "2026-12-12",
  "lines": [
    { "id": 88, "lineNo": 1, "product": { "id": 12, "code": "SP-012", "name": "Sữa hộp 180ml" },
      "uom": { "id": 3, "code": "CTN", "name": "Thùng" }, "expectedQty": 50, "receivedQty": 0,
      "baseQty": 2400, "lotNo": "L2611", "expiryDate": "2027-11-30" }
  ],
  "allowedActions": ["edit", "confirm", "delete"]
}
```

#### Quét nhận hàng

```http
POST /api/v1/receipts/14/scan
Idempotency-Key: 6f1d2c9e-8a4b-4c1e-9b7a-2f3d5e6a7b8c
{
  "barcode": "8934567000123",
  "qty": 10,
  "lotNo": "L2611",
  "mfgDate": "2026-11-01",
  "expiryDate": "2027-11-30",
  "damagedQty": 0
}
```

```json
200 OK
{
  "receiptLine": {
    "id": 301,
    "product": { "id": 12, "code": "SP-012", "name": "Sữa hộp 180ml" },
    "uom": { "code": "CTN", "conversionFactor": 48 },
    "qty": 480, "lot": { "id": 77, "lotNo": "L2611", "expiryDate": "2027-11-30" },
    "location": { "id": 2, "code": "RCV-01" }, "qcStatus": "PENDING"
  },
  "orderLine": { "id": 88, "expectedQty": 2400, "receivedQty": 480, "remainingQty": 1920 },
  "warnings": []
}
```

Server tự tìm dòng phiếu theo sản phẩm. Barcode thuộc sản phẩm không có trong phiếu → `422 WRONG_PRODUCT`. Nhận vượt ngưỡng → `422 OVER_RECEIPT`. Nhận vượt nhưng dưới ngưỡng → vẫn nhận, kèm cảnh báo trong `warnings`.

#### Phân bổ tồn cho đơn xuất

```http
POST /api/v1/outbound-orders/58/allocate
{ "version": 2, "strategy": "FEFO", "allowPartial": true }
```

```json
200 OK
{
  "orderId": 58, "status": "ALLOCATED", "version": 3,
  "fullyAllocated": false,
  "lines": [
    { "lineId": 140, "product": { "id": 12, "code": "SP-012" }, "orderedQty": 120, "allocatedQty": 80,
      "shortQty": 40,
      "reservations": [
        { "id": 901, "location": { "code": "A-01-02-03" }, "lot": { "lotNo": "L2609", "expiryDate": "2027-09-30" }, "qty": 50 },
        { "id": 902, "location": { "code": "A-01-03-01" }, "lot": { "lotNo": "L2611", "expiryDate": "2027-11-30" }, "qty": 30 }
      ] }
  ]
}
```

Với `allowPartial=false`, thiếu hàng thì không giữ gì cả và trả `422 INSUFFICIENT_STOCK`.

#### Xác nhận tác vụ soạn hàng trên PDA

```http
POST /api/v1/tasks/2045/confirm
Idempotency-Key: 0b7e3a51-...
{
  "version": 1,
  "scannedLocation": "A-01-02-03",
  "scannedBarcode": "8934567000123",
  "lotNo": "L2609",
  "qty": 50,
  "force": false
}
```

```json
200 OK
{ "id": 2045, "taskNo": "TS-20261210-0112", "taskType": "PICK", "status": "DONE", "qty": 50, "doneQty": 50,
  "fromLocationCode": "A-01-02-03", "toLocationCode": "PACK-01", "lotNo": "L2609", "version": 3 }
```

Thứ tự kiểm tra: vị trí → barcode (barcode đơn vị, barcode thùng trong `product_uoms` hoặc GS1-128; lô trong GS1 được dùng nếu không gửi `lotNo`) → lô → số lượng. Sai thì `422 WRONG_LOCATION` / `WRONG_PRODUCT` / `WRONG_LOT`. `qty` nhỏ hơn số còn lại thì tác vụ giữ `IN_PROGRESS`. PDA gọi `POST /tasks/next?taskType=PICK` để lấy tác vụ tiếp theo.

#### Báo thiếu hàng

```http
POST /api/v1/tasks/2046/short
{ "version": 2, "pickedQty": 2 }
```

```json
200 OK
{ "taskId": 2046, "pickedQty": 2, "missingQty": 3, "heldQty": 3, "reallocatedQty": 3, "shortQty": 0, "newTaskIds": [2051] }
```

`heldQty`: số chuyển sang `HOLD` tại vị trí (tối đa phần còn khả dụng trên sổ). `reallocatedQty`: số tìm được ở vị trí khác, kèm tác vụ `PICK` mới. `shortQty`: phần không tìm được, cộng vào `short_qty` của dòng đơn.

#### Xác nhận giao hàng

```http
POST /api/v1/shipments/77/ship
{ "version": 4, "trackingNo": "GHN123456789" }
```

```json
200 OK
{
  "id": 77, "shipmentNo": "GH-20261210-0009", "status": "SHIPPED",
  "shippedAt": "2026-12-10T16:05:00+07:00",
  "orders": [{ "id": 58, "orderNo": "PX-20261210-0021", "status": "SHIPPED" }],
  "packageCount": 3
}
```

Có thùng chưa đóng, hoặc đơn trong chuyến chưa đóng gói đủ → `409 INVALID_STATE`.

#### Duyệt phiếu điều chỉnh

```http
POST /api/v1/stock-adjustments/12/approve
{ "version": 1, "note": "Khớp biên bản kiểm kê 10/12" }
```

```json
200 OK
{ "id": 12, "adjNo": "DC-20261210-0002", "status": "APPROVED", "approvedBy": { "id": 2, "name": "Trần Thị B" },
  "transactions": [{ "txnNo": "GD-20261210-1033", "txnType": "ADJUST_OUT", "qty": 3 }] }
```

Người tạo phiếu tự duyệt → `422 APPROVAL_SELF`.

### 7.7. Danh sách quyền (bảng `permissions`)

| Module | Quyền |
|---|---|
| Hệ thống | `USER_MANAGE`, `ROLE_MANAGE`, `AUDIT_VIEW`, `SETTINGS_MANAGE`, `WAREHOUSE_MANAGE`, `INTEGRATION_MANAGE` |
| Dữ liệu gốc | `MASTER_VIEW`, `MASTER_EDIT` |
| Nhập kho | `INBOUND_VIEW`, `INBOUND_EDIT`, `INBOUND_RECEIVE`, `INBOUND_QC`, `RETURN_VIEW`, `RETURN_EDIT` |
| Tồn kho | `INVENTORY_VIEW`, `INVENTORY_MOVE`, `INVENTORY_ADJUST`, `ADJUST_APPROVE`, `TRANSFER_CREATE`, `COUNT_VIEW`, `COUNT_MANAGE`, `COUNT_EXECUTE` |
| Xuất kho | `OUTBOUND_VIEW`, `OUTBOUND_EDIT`, `OUTBOUND_ALLOCATE`, `OUTBOUND_PACK`, `WAVE_MANAGE`, `SHIPMENT_VIEW`, `SHIPMENT_MANAGE` |
| Tác vụ | `TASK_VIEW`, `TASK_EXECUTE`, `TASK_ASSIGN` |
| Báo cáo | `REPORT_VIEW` |

**Gán quyền mặc định theo vai trò**

| Quyền | ADMIN | WH_MANAGER | STOREKEEPER | PICKER | ACCOUNTANT |
|---|:-:|:-:|:-:|:-:|:-:|
| `USER_MANAGE`, `ROLE_MANAGE`, `SETTINGS_MANAGE`, `INTEGRATION_MANAGE` | ✔ | | | | |
| `AUDIT_VIEW`, `WAREHOUSE_MANAGE` | ✔ | ✔ | | | |
| `MASTER_VIEW` | ✔ | ✔ | ✔ | ✔ | ✔ |
| `MASTER_EDIT` | ✔ | ✔ | ✔ | | |
| `INBOUND_VIEW`, `INBOUND_EDIT`, `INBOUND_RECEIVE`, `INBOUND_QC` | ✔ | ✔ | ✔ | | |
| `RETURN_VIEW`, `RETURN_EDIT` | ✔ | ✔ | ✔ | | |
| `INVENTORY_VIEW` | ✔ | ✔ | ✔ | ✔ | ✔ |
| `INVENTORY_MOVE` | ✔ | ✔ | ✔ | ✔ | |
| `INVENTORY_ADJUST`, `TRANSFER_CREATE`, `COUNT_MANAGE` | ✔ | ✔ | ✔ | | |
| `ADJUST_APPROVE`, `WAVE_MANAGE`, `TASK_ASSIGN` | ✔ | ✔ | | | |
| `COUNT_VIEW`, `COUNT_EXECUTE` | ✔ | ✔ | ✔ | ✔ | |
| `OUTBOUND_VIEW`, `OUTBOUND_EDIT`, `OUTBOUND_ALLOCATE`, `SHIPMENT_VIEW`, `SHIPMENT_MANAGE` | ✔ | ✔ | ✔ | | |
| `OUTBOUND_PACK` | ✔ | ✔ | ✔ | ✔ | |
| `TASK_VIEW`, `TASK_EXECUTE` | ✔ | ✔ | ✔ | ✔ | |
| `REPORT_VIEW` | ✔ | ✔ | ✔ | | ✔ |

