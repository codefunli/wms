## 9. Thiết kế giao diện

### 9.1. Nguyên tắc

| Nguyên tắc | Nội dung |
|---|---|
| Hai ứng dụng trong một dự án | **Web quản trị** (`/…`, desktop, chuột + bàn phím) cho quản lý, thủ kho, kế toán. **PDA** (`/pda/…`, điện thoại hoặc máy quét Android) cho nhân viên làm việc ngoài kho. Cùng một dự án Next.js, cùng client API, khác layout |
| Quét mã là thao tác chính | Mọi màn hình có ô quét đều tự lấy focus. Máy quét cầm tay gõ như bàn phím rồi gửi Enter; camera là phương án dự phòng |
| Giao diện theo quyền | Menu, nút và cột chỉ hiện khi người dùng có quyền tương ứng (`/auth/me`). Nút hành động trên chứng từ lấy từ `allowedActions` trong response, frontend **không tự suy luận** trạng thái nào được làm gì |
| Luôn biết đang ở kho nào | Bộ chọn kho cố định trên thanh trên cùng. Mọi request đọc dữ liệu đều gửi `warehouseId` của kho đang chọn; đổi kho thì xóa cache truy vấn |
| Không mất việc đang làm | Form dài lưu nháp tạm trong `sessionStorage`; rời trang khi còn thay đổi chưa lưu thì hỏi lại |
| Song ngữ Việt – Anh | Mọi chữ trên giao diện có bản tiếng Việt và tiếng Anh. Người dùng đổi ngôn ngữ ở thanh trên cùng (web) hoặc menu (PDA). Số và ngày định dạng theo ngôn ngữ đang chọn; giờ theo múi giờ của kho (mục 9.9) |

### 9.2. Sơ đồ màn hình

```mermaid
flowchart LR
  LOGIN["/login"] -- "PICKER" --> PDA["/pda<br/>PDA home"]
  LOGIN -- "other roles" --> DASH["/dashboard"]
  DASH --> IN["Inbound<br/>/inbound/orders<br/>/inbound/receipts<br/>/inbound/returns"]
  DASH --> OUT["Outbound<br/>/outbound/orders<br/>/outbound/waves<br/>/outbound/packing<br/>/outbound/shipments"]
  DASH --> INV["Inventory<br/>/inventory/stock<br/>/inventory/transactions<br/>/inventory/serials<br/>/inventory/lpns<br/>/inventory/counts<br/>/inventory/adjustments<br/>/inventory/transfers"]
  DASH --> TSK["Tasks<br/>/tasks"]
  DASH --> MD["Master data<br/>/master/products<br/>/master/locations<br/>/master/partners<br/>/master/warehouses"]
  DASH --> SYS["System and reports<br/>/system/users, roles<br/>/system/settings<br/>/system/audit-logs<br/>/reports/*"]
  PDA --> PR["Receiving<br/>/pda/receive/[receiptId]"]
  PDA --> PT["Putaway, picking,<br/>replenishment<br/>/pda/tasks/[id]"]
  PDA --> PO["Packing, counting,<br/>moves, lookup<br/>/pda/pack, /pda/count,<br/>/pda/move, /pda/lookup"]
```

Sau khi đăng nhập, người dùng có vai trò `PICKER` được đưa thẳng tới `/pda`; các vai trò khác tới `/dashboard`. Trên thiết bị màn hình nhỏ, trang đăng nhập gợi ý chuyển sang `/pda`.

**Danh sách màn hình web quản trị**

| Route | Màn hình | Quyền xem | API chính | Mã CN |
|---|---|---|---|---|
| `/dashboard` | Dashboard | `REPORT_VIEW` | `GET /dashboard/summary`, `/inventory/alerts` | RPT-01 |
| `/inbound/orders` | Danh sách phiếu nhập | `INBOUND_VIEW` | `GET /inbound-orders` | IN-01 |
| `/inbound/orders/new`, `/[id]/edit` | Tạo / sửa phiếu nhập | `INBOUND_EDIT` | `POST`, `PUT /inbound-orders` | IN-01 |
| `/inbound/orders/[id]` | Chi tiết phiếu nhập: dòng hàng, lần nhận, tác vụ cất hàng, lịch sử | `INBOUND_VIEW` | `GET /inbound-orders/{id}`, `/receipts`, `/tasks?refType=RECEIPT` | IN-01…IN-07 |
| `/inbound/receipts` | Các lần nhận hàng, ghi kết quả QC | `INBOUND_VIEW` | `GET /receipts`, `PUT …/qc` | IN-02, IN-04 |
| `/inbound/returns`, `/[id]` | Trả hàng | `RETURN_VIEW` | `/return-orders` | IN-08 |
| `/outbound/orders` | Danh sách đơn xuất, phân bổ hàng loạt, tạo đợt soạn | `OUTBOUND_VIEW` | `GET /outbound-orders`, `POST /outbound-orders/allocate`, `POST /waves` | OUT-01…OUT-03 |
| `/outbound/orders/[id]` | Chi tiết đơn: dòng, reservation, tác vụ soạn, thùng, lịch sử | `OUTBOUND_VIEW` | `GET /outbound-orders/{id}` | OUT-01…OUT-08 |
| `/outbound/waves`, `/[id]` | Đợt soạn hàng, cách soạn (từng đơn / gộp rồi chia), tiến độ, in danh sách soạn; đợt gộp hiện tác vụ gộp kèm số đơn | `OUTBOUND_VIEW` | `/waves` | OUT-03, OUT-04 |
| `/outbound/waves/[id]/sort` | Trạm chia hàng của đợt soạn gộp: ô quét hàng và số lượng mỗi lần quét, số ô cần bỏ vào hiển thị cỡ lớn, lưới ô theo đơn (đã chia / đã soạn, xanh khi đủ, liên kết sang đóng gói) | `OUTBOUND_PACK` | `GET`, `POST /waves/{id}/sort` | OUT-04 |
| `/outbound/packing` | Bàn đóng gói (màn hình lớn có máy quét) | `OUTBOUND_PACK` | `/packages` | OUT-06 |
| `/outbound/shipments`, `/[id]` | Chuyến giao, quét thùng lên xe, xác nhận giao | `SHIPMENT_VIEW` | `/shipments` | OUT-07 |
| `/inventory/stock` | Tra cứu tồn theo sản phẩm / vị trí / lô | `INVENTORY_VIEW` | `GET /inventory/summary`, `/inventory/balances` | INV-01 |
| `/inventory/transactions` | Sổ giao dịch | `INVENTORY_VIEW` | `GET /inventory/transactions` | INV-02 |
| `/inventory/serials` | Tra cứu serial: ô quét serial hoặc SKU (tìm trong mọi kho được xem), lọc trạng thái; bấm một dòng mở lịch sử của serial (nhận, đóng gói, giao, trả) với liên kết sang chuyến giao, phiếu trả | `INVENTORY_VIEW` | `GET /serials`, `GET /serials/{id}` | MD-03 |
| `/inventory/lpns` | Pallet (LPN): tìm theo mã LPN, vị trí, SKU, lọc trạng thái; in loạt nhãn LPN mới; bấm một dòng xem hàng bên trong, tác vụ cất hàng đang chờ, cất hoặc chuyển nguyên pallet, in lại nhãn | `INVENTORY_VIEW` (chuyển: `INVENTORY_MOVE`) | `/lpns` | INV-01, INV-03 |
| `/pda/lpn` | PDA: quét nhãn LPN, xem hàng và vị trí gợi ý, quét vị trí đến để cất hoặc chuyển cả pallet. Màn nhận hàng có thanh "Pallet" (quét LPN hoặc tạo pallet mới và in nhãn); danh sách cất hàng gom tác vụ theo LPN | `TASK_EXECUTE` hoặc `INVENTORY_MOVE` | `/lpns` | IN-05 |
| `/inventory/counts`, `/[id]` | Kiểm kê: lập phiếu, theo dõi, duyệt chênh lệch; pallet đã quét và serial tìm thấy / thất lạc | `COUNT_VIEW` | `/cycle-counts` | INV-06 |
| `/inventory/adjustments`, `/[id]` | Phiếu điều chỉnh, duyệt | `INVENTORY_VIEW` | `/stock-adjustments` | INV-07 |
| `/inventory/transfers`, `/new`, `/[id]` | Chuyển kho: danh sách chuyển đi / chuyển đến, form có tồn khả dụng ở kho đi, chi tiết 4 bước với liên kết đơn xuất và phiếu nhập, số đang vận chuyển và hao hụt | `INVENTORY_VIEW` (tạo: `TRANSFER_CREATE`) | `/transfers` | INV-04 |
| `/tasks` | Điều phối tác vụ (bảng theo khu và nhân viên, cập nhật realtime) | `TASK_VIEW` | `GET /tasks`, WebSocket `/topic/warehouses/{id}/tasks` | TSK-01, TSK-02 |
| `/tasks/replenishment` | Bổ sung hàng: thanh mức tồn từng vị trí cố định (khả dụng, đang mang tới, vạch tối thiểu), lọc vị trí dưới mức, nút kiểm tra ngay kèm danh sách tác vụ vừa tạo và vị trí thiếu hàng | `TASK_VIEW` (tạo: `TASK_ASSIGN`) | `/tasks/replenishment` | TSK-04 |
| `/pda/replenish`, `/pda/replenish/[id]` | PDA: hàng đợi bổ sung (gấp trước), 4 bước quét nguồn → hàng → vị trí cố định → số lượng | `TASK_EXECUTE` | `/tasks/{id}/confirm` | TSK-03, TSK-04 |
| `/master/products` | Sản phẩm: lọc theo danh mục, trạng thái; hộp sửa có thẻ thông tin chung (cờ lô / hạn / serial / QC, kích thước, tồn min–max) và thẻ đơn vị quy đổi; nhập Excel | `MASTER_VIEW` (sửa: `MASTER_EDIT`) | `/products`, `/products/{id}/uoms`, `/products/import` | MD-01…MD-03, MD-07 |
| `/master/catalogs` | Cây danh mục và đơn vị tính | `MASTER_VIEW` | `/categories`, `/uoms` | MD-02, MD-04 |
| `/master/lots` | Lô: tìm theo số lô / SKU, lọc hết hạn trước ngày, còn tồn; sửa ngày, tạm giữ | `MASTER_VIEW` (sửa: `INVENTORY_ADJUST`) | `/lots` | IN-03 |
| `/master/locations` | Vị trí của kho đang làm việc: lọc khu, trạng thái; sinh hàng loạt có xem trước số mã; khóa / mở; chọn nhiều để in nhãn PDF / ZPL; nhập Excel | `MASTER_VIEW` (sửa: `WAREHOUSE_MANAGE`) | `/locations`, `/locations/bulk`, `/locations/labels`, `/locations/import` | MD-05, MD-07 |
| `/master/partners` | Đối tác | `MASTER_VIEW` | `/partners` | MD-06 |
| `/master/warehouses` | Kho (trái) và các khu của kho đang chọn (phải), loại khu có giải thích | `WAREHOUSE_MANAGE` | `/warehouses`, `/warehouses/{id}/zones` | MD-05 |
| `/reports/*` | Báo cáo nhập – xuất – tồn, ABC, hết hạn, chậm luân chuyển, năng suất | `REPORT_VIEW` | `/reports/*` | RPT-02…RPT-05 |
| `/system/users`, `/system/roles`, `/system/settings`, `/system/audit` | Quản trị hệ thống: người dùng, vai trò và ma trận quyền, cấu hình theo phạm vi, nhật ký | `USER_MANAGE`, `ROLE_MANAGE`, `SETTINGS_MANAGE`, `AUDIT_VIEW` | `/users`, `/roles`, `/permissions`, `/settings`, `/audit-logs` | SYS-01…SYS-04 |
| `/system/integrations` | Tích hợp, 2 tab. API client: mã, tên, phần đầu key, scope, kho, giới hạn gọi mỗi phút (riêng hoặc mặc định), dùng lần cuối; thêm / sửa, đổi key, ngừng dùng; key mới hiện một lần kèm nút sao chép. Webhook: địa chỉ, sự kiện, tình trạng gửi (lần gửi được gần nhất, số đang chờ, số hết lượt thử); gửi thử, đổi secret, xóa; nhật ký gửi lọc theo trạng thái, bấm dòng để xem nội dung, gửi lại; hướng dẫn kiểm tra chữ ký | `INTEGRATION_MANAGE` | `/api-clients`, `/webhooks`, `/webhook-deliveries` | SYS-06 |
| `/account/password` | Đổi mật khẩu; bắt buộc sau khi đăng nhập bằng mật khẩu tạm | đã đăng nhập | `/auth/me/password` | SYS-01 |
| `/account/notifications` | Thông báo đẩy: bật/tắt trên máy này, chọn loại thông báo máy này nhận, gửi thử, gỡ thiết bị khác. Mở từ chuông thông báo; trên PDA là `/pda/notifications` (link ở chân màn hình) | đã đăng nhập | `/push/*` | SYS-05 |

### 9.3. Bố cục và ba mẫu trang

Mọi trang web quản trị dùng chung **khung**: thanh trên cùng (logo, bộ chọn kho, ô tìm kiếm toàn cục `Ctrl+K`, thông báo, tài khoản), thanh menu bên trái thu gọn được, vùng nội dung có breadcrumb và tiêu đề. Phần lớn màn hình thuộc một trong ba mẫu sau, nên chỉ cần làm kỹ ba mẫu này:

| Mẫu | Dùng cho | Cấu trúc |
|---|---|---|
| **Danh sách** | Phiếu nhập, đơn xuất, sản phẩm, tác vụ… | Tab theo trạng thái (kèm số lượng) → thanh lọc → thanh thao tác hàng loạt (hiện khi chọn dòng) → bảng → phân trang. Bộ lọc, tab, trang, sắp xếp đều nằm trên URL để gửi link và quay lại không mất |
| **Chi tiết chứng từ** | Phiếu nhập, đơn xuất, kiểm kê, điều chỉnh, chuyến giao | Số chứng từ + nhãn trạng thái + các nút theo `allowedActions` → khối thông tin chung → tab (dòng hàng, chứng từ con, tác vụ, lịch sử từ audit log) |
| **Form** | Tạo / sửa chứng từ và dữ liệu gốc | Một cột thông tin chung; bảng dòng hàng sửa trực tiếp (thêm dòng bằng quét barcode hoặc tìm sản phẩm); nút Lưu nháp và Lưu + Xác nhận ở chân trang, cố định khi cuộn |

### 9.4. Quy ước thành phần

| Thành phần | Quy ước |
|---|---|
| Nhãn trạng thái | Màu theo nhóm, giống nhau ở mọi chứng từ (bảng bên dưới) |
| Bảng | Phân trang phía server; cột số căn phải; cột mã chứng từ là link; giữ độ rộng và cột ẩn/hiện theo người dùng (`localStorage`); không quá 9 cột, phần còn lại vào trang chi tiết |
| Số lượng | Hiển thị theo đơn vị cơ sở, thêm quy đổi khi có đơn vị lớn hơn: "50 cái (= 1 thùng + 2 cái)" |
| Form | React Hook Form + Zod. Lỗi từ API (`errors[].field`) gắn đúng vào ô tương ứng; lỗi chung hiện ở đầu form |
| Xác nhận | Hành động không hoàn tác được (xác nhận giao, duyệt điều chỉnh, hủy đơn) mở hộp thoại nêu rõ hậu quả; hủy và từ chối bắt buộc nhập lý do |
| Phản hồi | Thành công: toast 3 giây. `409 VERSION_CONFLICT`: hộp thoại "Dữ liệu đã thay đổi" kèm nút Tải lại. `403`: trang "Không có quyền". Lỗi mạng: thanh báo trên đầu trang kèm nút Thử lại |
| Trạng thái trống và đang tải | Bảng trống có câu hướng dẫn và nút hành động chính; đang tải dùng khung xương (skeleton) đúng hình bảng, không dùng vòng quay giữa trang |
| Phím tắt | `Ctrl+K` tìm kiếm; `/` focus ô lọc; `N` tạo mới trên trang danh sách; `Ctrl+Enter` lưu form |
| In | Nhãn, phiếu đóng gói, danh sách soạn hàng là PDF do backend sinh, mở trong tab mới |

**Màu nhãn trạng thái**

| Nhóm | Màu | Trạng thái |
|---|---|---|
| Chưa bắt đầu | Xám | `DRAFT`, `PENDING`, `PLANNED` |
| Đã sẵn sàng | Xanh dương | `CONFIRMED`, `ALLOCATED`, `ASSIGNED`, `RELEASED`, `PENDING_APPROVAL` |
| Đang làm | Vàng cam | `RECEIVING`, `PICKING`, `IN_PROGRESS`, `PACKING`, `REVIEW`, `QUARANTINE`, `HOLD` |
| Hoàn tất | Xanh lá | `RECEIVED`, `PICKED`, `PACKED`, `SHIPPED`, `DELIVERED`, `COMPLETED`, `DONE`, `APPROVED`, `AVAILABLE` |
| Lỗi / dừng | Đỏ | `CANCELLED`, `REJECTED`, `DAMAGED`, `EXPIRED`, `BLOCKED`, thiếu hàng |

### 9.5. Wireframe web quản trị

Wireframe vẽ ở giao diện tiếng Anh (nhãn trên hình là khóa dịch hiển thị bằng tiếng Anh); tên khách hàng, sản phẩm, ghi chú là dữ liệu mẫu nên giữ nguyên. Các số vàng trên hình tương ứng với chú thích bên dưới mỗi hình.

![Dashboard](wireframes/dashboard.svg)

1. Bốn chỉ số chính, bấm vào mỗi thẻ để tới danh sách đã lọc sẵn.
2. Biểu đồ nhập – xuất và cột cảnh báo; mỗi cảnh báo là link tới danh sách tương ứng. Dữ liệu làm mới mỗi 60 giây và khi có sự kiện WebSocket.

![Danh sách đơn xuất](wireframes/outbound-list.svg)

1. Tab trạng thái có số lượng, lưu trên URL (`?status=ALLOCATED`).
2. Thanh lọc; nút Excel xuất đúng bộ lọc đang áp dụng.
3. Thanh thao tác hàng loạt chỉ hiện khi đã chọn dòng; nút **Create pick wave** gọi `POST /waves` với các đơn đã chọn và cách soạn chọn cạnh nút (từng đơn hoặc gộp rồi chia).
4. Dòng tô vàng: đơn phân bổ chưa đủ hàng, cột Phân bổ ghi rõ số thiếu.

![Chi tiết phiếu nhập](wireframes/inbound-detail.svg)

1. Số chứng từ, nhãn trạng thái, các nút theo `allowedActions`.
2. Thông tin chung; sửa được khi phiếu còn `DRAFT`.
3. Tab: dòng hàng, các lần nhận, tác vụ cất hàng sinh ra, lịch sử thao tác.
4. Tiến độ nhận từng dòng; cột QC cho biết dòng nào còn hàng chờ kiểm tra.
5. Bấm một dòng để xem các lần quét của dòng đó và ghi kết quả QC.

![Tra cứu tồn kho](wireframes/inventory.svg)

1. Bộ lọc; mặc định chỉ hiện tồn khả dụng của kho đang chọn.
2. Đổi góc nhìn: theo sản phẩm (gộp), theo vị trí, theo lô.
3. Dòng sản phẩm mở ra các dòng con vị trí – lô – trạng thái, có cột thực tế, đã giữ, khả dụng.
4. Thao tác nhanh trên dòng tồn đang chọn, hiện theo quyền.

### 9.6. Ứng dụng PDA

| Quy tắc | Nội dung |
|---|---|
| Kích thước | Thiết kế cho màn hình rộng 360px. Nút và ô bấm cao tối thiểu 48px, chữ tối thiểu 16px, một cột |
| Một việc mỗi màn hình | Mỗi bước chỉ hỏi một thứ: quét vị trí → quét sản phẩm → nhập số lượng. Thông tin cần đọc từ xa (mã vị trí) chữ rất lớn |
| Ô quét | Luôn giữ focus (lấy lại focus sau mỗi lần bấm nút). Nhận Enter từ máy quét để gửi. Có nút mở camera. Bàn phím ảo chỉ bật khi người dùng chạm vào ô số lượng |
| Phản hồi | Quét đúng: tiếng bíp ngắn + rung nhẹ + viền xanh. Quét sai: tiếng báo lỗi + rung dài + thông báo đỏ nêu rõ cần quét gì. Không dùng hộp thoại phải bấm đóng cho lỗi quét |
| Mất mạng | Không làm việc ngoại tuyến ở giai đoạn 2. Khi request lỗi mạng, màn hình giữ nguyên dữ liệu đã nhập và tự thử lại với **cùng `Idempotency-Key`**, nên không bị ghi trùng |
| Đăng nhập | Phiên dài theo ca (refresh token 12 giờ trên PDA, cấu hình `auth.pdaRefreshTtlHours`); nút Đăng xuất ở chân màn hình PDA cho máy dùng chung. Màn hình khóa sau `auth.pdaLockMinutes` phút không dùng (mặc định 10) hoặc khi bấm 🔒 ở đầu màn hình, mở lại bằng mã PIN 4–6 số trên bàn phím số lớn; người chưa đặt PIN thì bị đăng xuất. Trang `/pda/pin` đặt, đổi, bỏ PIN (mục 8.27) |

**Luồng màn hình soạn hàng**

```mermaid
stateDiagram-v2
  direction LR
  [*] --> ScanLocation: get task (next / claim)
  ScanLocation --> ScanProduct: correct bin scanned
  ScanLocation --> ScanLocation: wrong bin (WRONG_LOCATION)
  ScanProduct --> EnterQty: correct product and lot
  ScanProduct --> ScanProduct: wrong product / lot
  ScanProduct --> LotSwap: other lot, substitution allowed
  LotSwap --> EnterQty: confirm lot swap
  EnterQty --> Confirm: enter quantity
  EnterQty --> Short: report short
  Confirm --> ScanLocation: more tasks (response carries next task)
  Confirm --> [*]: no more tasks
  Short --> ScanLocation: next task
```

![Màn hình PDA](wireframes/pda.svg)

- **Trang chính:** các ô chức năng kèm số tác vụ đang chờ; nút lớn **Get next task** gọi `POST /tasks/next`.
- **Soạn hàng:** ba bước đánh số, bước đã xong có dấu ✓; số lượng hiện cả quy đổi thùng; nút **Short pick** và **Confirm** ở vùng ngón cái.
- **Nhận hàng:** ô quét ở trên cùng, khung xanh hiện mặt hàng vừa quét để sửa số lượng, lô, hạn dùng trước khi ghi nhận; bên dưới là danh sách còn phải nhận.

### 9.7. Cấu trúc dự án Next.js

```text
web/
├─ src/
│  ├─ app/
│  │  ├─ (auth)/login/page.tsx
│  │  ├─ (admin)/                    # desktop shell: top bar + sidebar
│  │  │  ├─ layout.tsx
│  │  │  ├─ dashboard/page.tsx
│  │  │  ├─ inbound/orders/page.tsx
│  │  │  ├─ inbound/orders/[id]/page.tsx
│  │  │  ├─ outbound/…  inventory/…  master/…  system/…  reports/…
│  │  ├─ pda/                        # mobile shell: big targets, scan-first
│  │  │  ├─ layout.tsx
│  │  │  ├─ page.tsx
│  │  │  ├─ tasks/[id]/page.tsx
│  │  │  └─ receive/[receiptId]/page.tsx
│  │  └─ api/auth/[...]/route.ts     # refresh-token cookie proxy
│  ├─ components/
│  │  ├─ ui/                         # shadcn/ui primitives
│  │  ├─ data-table/                 # server-paginated table, URL-synced filters
│  │  ├─ document/                   # header, status badge, action bar from allowedActions
│  │  └─ scan/                       # ScanInput, camera scanner, beep/vibrate feedback
│  ├─ i18n/                         # next-intl config, locale resolution, formatters
│  ├─ lib/
│  │  ├─ api/                        # generated OpenAPI client + fetch wrapper
│  │  ├─ auth/                       # session, permissions, <Can permission="…">
│  │  ├─ query/                      # TanStack Query keys and hooks per module
│  │  ├─ ws/                         # STOMP client, cache invalidation on events
│  │  └─ format/                     # vi-VN number, date and quantity formatting
│  └─ middleware.ts                  # redirects unauthenticated users to /login
├─ messages/
│  ├─ vi.json                       # Vietnamese UI strings (default)
│  └─ en.json                       # English UI strings, same keys as vi.json
├─ openapi-ts.config.ts
└─ package.json
```

### 9.8. Dữ liệu, xác thực và realtime phía frontend

| Chủ đề | Cách làm |
|---|---|
| Client API | Sinh kiểu TypeScript từ `/v3/api-docs` (`openapi-typescript`) và gọi bằng `openapi-fetch`. Chạy lại khi API đổi, để lỗi kiểu lộ ra lúc build |
| Access token | Chỉ giữ trong bộ nhớ (không `localStorage` / `sessionStorage`); hồ sơ người dùng (tên, quyền, kho) để trong `sessionStorage` để màn hình đọc ngay. Tải lại trang hoặc mở tab mới: gọi `/auth/refresh` bằng cookie để lấy access token. Nhận `401`: gọi `/auth/refresh` một lần (nhiều request cùng lúc dùng chung một lần gọi) rồi gửi lại; refresh thất bại thì về trang đăng nhập |
| Bảo vệ route | `middleware.ts` kiểm tra cookie phiên; component `<Can permission="…">` ẩn phần tử theo quyền; trang thiếu quyền hiện 403 |
| Cache | TanStack Query, khóa dạng `['outbound-orders', warehouseId, filters]`. Sau mỗi hành động thành công, làm mới các khóa liên quan (ví dụ ship → đơn, chuyến giao, tồn) |
| Realtime | STOMP qua WebSocket (client tự viết trong `lib/stomp.ts`, không thêm thư viện), một kết nối cho mỗi tab, đi qua `/ws` của Next (rewrite tới backend). Nghe kênh tác vụ và cảnh báo của kho đang chọn; đổi kho thì đổi kênh. Tin chỉ dùng để làm mới cache TanStack Query, không sửa dữ liệu trực tiếp trên màn hình. Mất kết nối thì tự nối lại sau 1, 2, 4… tối đa 30 giây, mỗi lần lấy access token mới. Đang kết nối thì polling của màn hình tác vụ, PDA và đợt soạn giãn ra 5 phút; mất kết nối thì quay lại 15–20 giây |
| Chuông thông báo | Trên thanh trên cùng của web: số chưa đọc, 15 thông báo gần nhất, bấm để mở chứng từ và đánh dấu đã đọc, nút đọc hết; chấm xanh / xám cho biết đang có kết nối trực tiếp. Thông báo mới hiện thêm thẻ nổi ở góc dưới 8 giây, trên cả web và PDA |
| Đa ngôn ngữ | Tiếng Việt và tiếng Anh ngay từ MVP, chi tiết ở mục 9.9 |

### 9.9. Đa ngôn ngữ (tiếng Việt, tiếng Anh)

**Phạm vi dịch**

| Nội dung | Có dịch? | Nơi xử lý |
|---|---|---|
| Chữ trên giao diện (menu, nhãn, nút, thông báo, trang trống) | Có | Frontend, `messages/vi.json` và `messages/en.json` |
| Nhãn trạng thái và loại (`DRAFT` → "Nháp" / "Draft") | Có | Backend, `/lookups/enums` theo `Accept-Language` |
| Thông báo lỗi từ API (`title`, `detail`, `errors[].message`) | Có | Backend, `messages_vi.properties` / `messages_en.properties`; frontend hiển thị nguyên văn |
| Phiếu in PDF, nhãn, tiêu đề cột Excel | Có | Backend, theo ngôn ngữ của người yêu cầu |
| Thông báo realtime (WebSocket) | Có | Backend gửi `code` + tham số; frontend tự dịch theo ngôn ngữ đang chọn |
| Dữ liệu gốc (tên sản phẩm, đối tác, kho, vị trí) | **Không** | Một ngôn ngữ, nhập sao hiện vậy |
| Nội dung người dùng gõ (ghi chú, lý do) | **Không** | Giữ nguyên |
| Mã lỗi, giá trị enum, khóa cấu hình, số chứng từ | **Không** | Cố định, dùng để lập trình và tra cứu |

**Chọn ngôn ngữ**

```mermaid
flowchart LR
  A["Request"] --> B{"Logged in and<br/>users.locale set?"}
  B -- "yes" --> L["Use users.locale"]
  B -- "no" --> C{"NEXT_LOCALE<br/>cookie?"}
  C -- "yes" --> K["Use cookie value"]
  C -- "no" --> D{"Browser<br/>Accept-Language?"}
  D -- "starts with en" --> EN["en"]
  D -- "other / none" --> VI["vi (default)"]
  L --> S["Render UI and send<br/>Accept-Language to API"]
  K --> S
  EN --> S
  VI --> S
```

Đổi ngôn ngữ trên giao diện: gọi `PUT /auth/me/preferences`, ghi cookie `NEXT_LOCALE`, làm mới các truy vấn có nhãn từ server (`/lookups/enums`, dashboard). Không đưa mã ngôn ngữ vào URL vì đây là ứng dụng nội bộ, không cần SEO, và link gửi cho nhau phải mở được ở ngôn ngữ của người nhận.

**Định dạng theo ngôn ngữ**

| | Tiếng Việt (`vi-VN`) | Tiếng Anh (`en-GB`) |
|---|---|---|
| Số | `1.234,5` | `1,234.5` |
| Ngày | `10/12/2026` | `10 Dec 2026` (ghi tên tháng để không nhầm ngày/tháng) |
| Ngày giờ | `10/12/2026 14:05` | `10 Dec 2026, 14:05` |
| Số lượng có quy đổi | `50 cái (= 1 thùng + 2 cái)` | `50 pcs (= 1 ctn + 2 pcs)` (tên đơn vị lấy từ `uoms.name` theo khóa dịch `uom.<code>`) |

**Quy ước khóa dịch**

| Quy ước | Ví dụ |
|---|---|
| Khóa theo module, chấm phân cấp, `camelCase` | `inbound.order.title`, `outbound.wave.create` |
| Nhãn trạng thái dùng chung một nhánh | `status.DRAFT`, `status.ALLOCATED` |
| Mã lỗi API là khóa ở backend | `error.INSUFFICIENT_STOCK=SKU {0} cần {1}, khả dụng {2}` |
| Tham số theo cú pháp ICU, hỗ trợ số nhiều cho tiếng Anh | `{count, plural, one {# order} other {# orders}}` |
| Không ghép câu từ nhiều mảnh | Viết cả câu trong một khóa, để mỗi ngôn ngữ tự sắp thứ tự từ |

**Kiểm soát chất lượng**

1. Script CI so sánh khóa giữa `vi.json` và `en.json` (và giữa hai file `.properties`): thiếu khóa ở bất kỳ bên nào thì build lỗi.
2. Thiếu bản dịch lúc chạy thì hiện bản tiếng Việt và ghi cảnh báo vào log, không hiện khóa thô cho người dùng.
3. Kiểm tra giao diện ở cả hai ngôn ngữ, vì tiếng Anh và tiếng Việt dài ngắn khác nhau: nút và cột bảng không được cắt chữ.

