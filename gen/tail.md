## 12. Các hạng mục còn mở

| # | Hạng mục | Ghi chú |
|---|---|---|
| 1 | Module xuất kho: đơn xuất, phân bổ tồn, sóng soạn hàng, tác vụ soạn, đóng gói, giao hàng (mục 8.5 trở đi) | **Đã xong** ở bản 0.12; kiểm đột xuất khi báo thiếu hàng xong ở 0.14. Còn thiếu: soạn gộp nhiều đơn rồi chia (batch picking) |
| 2 | Lưu refresh token và API key tích hợp | Cần bảng `refresh_tokens`, `api_clients`, `webhooks` (chưa có trong ERD) |
| 3 | ~~Cấu hình vị trí soạn hàng cố định~~ | Đã làm ở 0.13: bảng `pick_faces`, dùng cho luật cất hàng `FIXED_LOCATION` (mục 8.4, 8.11) |
| 4 | Quản lý serial từng sản phẩm | Cờ `track_serial` đã có; bảng `serial_numbers` để giai đoạn sau |
| 5 | Quản lý pallet / LPN | Chưa có bảng riêng |
| 6 | Phân loại ABC dùng cho gợi ý vị trí | **Đã xong** ở bản 0.11: bảng `product_abc`, job đêm, ghi đè (mục 8.4) |
| 7 | Chạy thử script DDL trên PostgreSQL 15+ | **Đã xong**: Flyway chạy V1 trên PostgreSQL 16.4, Hibernate kiểm tra khớp 38 bảng |
| 8 | Wireframe các màn hình còn lại | Mục 9 có 4 màn hình web theo 3 mẫu trang và 3 màn hình PDA; các màn hình khác dựng theo mẫu khi code |
| 9 | Mã PIN mở khóa PDA | Giai đoạn 3 (mục 9.6) |
| 10 | Người duyệt bản dịch tiếng Anh | Cần chỉ định người chịu trách nhiệm thuật ngữ tiếng Anh (ví dụ "phiếu nhập" là *inbound order* hay *receipt*) |
| 11 | Nhãn có dấu tiếng Việt trên máy in Zebra | Cần nạp font TTF có dấu vào máy in rồi đặt `wms.labels.zpl-font`; hiện ZPL in không dấu (mục 8.16) |
| 12 | In thẳng ra máy in nhãn mạng | Hiện tải file ZPL; giai đoạn sau gửi qua cổng 9100 hoặc phần mềm in trung gian |

## 13. Lịch sử thay đổi

| Phiên bản | Ngày | Nội dung |
|---|---|---|
| 0.1 | 10/12/2026 | Phạm vi chức năng, lộ trình, kiến trúc kỹ thuật |
| 0.2 | 10/12/2026 | Thiết kế cơ sở dữ liệu: 36 bảng, ERD, DDL PostgreSQL |
| 0.3 | 10/12/2026 | Thiết kế API: quy ước, mã lỗi, hơn 110 endpoint, ảnh hưởng dữ liệu của các API thay đổi tồn, mẫu request/response, ma trận quyền |
| 0.4 | 10/12/2026 | Gộp toàn bộ tài liệu vào trang web cùng ERD tương tác; thêm sơ đồ kiến trúc, dòng hàng qua kho, luồng nhập, xuất, kiểm kê và vòng đời trạng thái phiếu nhập, đơn xuất, tác vụ |
| 0.5 | 10/12/2026 | Quy tắc nghiệp vụ (mục 8): InventoryService, nhận hàng và QC, gợi ý vị trí cất hàng, phân bổ FEFO/FIFO, soạn hàng và báo thiếu, đóng gói, hủy đơn, kiểm kê, bổ sung hàng, job định kỳ và truy vấn đối soát, cấu hình, đánh số chứng từ, chống gửi trùng. ERD thêm bảng `settings`, `document_sequences`, cột `products.requires_qc`, trạng thái reservation `SHIPPED` (38 bảng). Thêm 3 mã lỗi. Comment trong mã nguồn chuyển sang tiếng Anh |
| 0.6 | 10/12/2026 | Thiết kế giao diện (mục 9): nguyên tắc, sơ đồ màn hình và bảng route Next.js, 3 mẫu trang, quy ước thành phần và màu trạng thái, wireframe dashboard, danh sách đơn xuất, chi tiết phiếu nhập, tra cứu tồn, 3 màn hình PDA, luồng màn hình soạn hàng, cấu trúc dự án Next.js, xác thực và realtime phía frontend |
| 0.7 | 10/12/2026 | Đa ngôn ngữ tiếng Việt – tiếng Anh từ MVP (SYS-07, mục 9.9): phạm vi dịch, cách chọn ngôn ngữ, định dạng, quy ước khóa dịch, kiểm soát chất lượng; thêm cột `users.locale`, endpoint `PUT /auth/me/preferences`, quy ước `Accept-Language`. Chữ trong mọi sơ đồ, ERD và wireframe chuyển sang tiếng Anh; phần mô tả giữ tiếng Việt |
| 0.8 | 10/12/2026 | Dựng khung dự án (mục 5.4): backend Spring Boot với entity sinh từ ERD, Flyway V1–V2, đăng nhập JWT, lỗi RFC 7807 song ngữ, API sản phẩm, `/lookups/enums`; frontend Next.js với next-intl vi/en, đăng nhập, danh sách sản phẩm; Docker Compose. Script DDL đã chạy thật trên PostgreSQL 16 |
| 0.9 | 11/12/2026 | Triển khai API dữ liệu gốc (kho, khu, vị trí sinh hàng loạt, đối tác, đơn vị tính, danh mục, đơn vị quy đổi) và `InventoryService` với khóa theo thứ tự id, tự thử lại khi tranh chấp, phạm vi kho; API tra cứu tồn và sổ giao dịch. Bổ sung mã lỗi `IN_USE`, `INVALID_QUANTITY`, `BULK_LIMIT_EXCEEDED`, `INVALID_CREDENTIALS`, `ACCOUNT_LOCKED`, `UNSUPPORTED_LOCALE`, `MALFORMED_REQUEST`; thêm bảng tình trạng triển khai ở mục 5.4 |
| 0.10 | 11/12/2026 | Triển khai module nhập kho (phiếu nhập, quét nhận, tạo lô, QC, hoàn tất lần nhận) và hàng đợi tác vụ với xác nhận cất hàng; gợi ý vị trí cất hàng theo mục 8.4. Lược đồ: thêm cột `version` (khóa lạc quan) cho các bảng chứng từ và `tasks`, thêm `tasks.stock_status` (Flyway V3); phụ lục B nay là lược đồ đầy đủ `docs/schema.sql`. Bổ sung mã lỗi dùng thật: `WRONG_PRODUCT`, `OVER_RECEIPT`, `EXPIRY_REQUIRED`, `LOT_EXPIRY_MISMATCH`, `LOCATION_FULL` |
| 0.11 | 12/12/2026 | Xếp chỗ theo phân loại ABC: bảng `product_abc` (Flyway V4), job đêm 01:30, màn hình xem / tính lại / ghi đè; gợi ý vị trí trả kèm lý do (mục 8.4). Nhãn và mã vạch GS1-128: giải mã khi quét, nhãn hàng và nhãn vị trí PDF / ZPL (mục 8.16). Chống gửi trùng bằng `Idempotency-Key` lưu Redis (mục 8.15), thêm mã lỗi `IDEMPOTENCY_KEY_INVALID`. API mới: `/barcodes/resolve`, `/abc-classifications`, `/inbound/docks`, `/inbound-orders/{id}/tasks`, `/receipts/{id}/labels`, `/locations/labels`. Giao diện web nhập kho, điều phối tác vụ và giao diện PDA nhận hàng, cất hàng |
| 0.14 | 12/12/2026 | Tồn kho, kiểm kê và điều chỉnh: tra cứu tồn theo sản phẩm / vị trí, sổ giao dịch, cảnh báo sắp hết hàng / sắp hết hạn / chậm luân chuyển; phiếu kiểm kê `FULL` / `CYCLE` (theo ABC, ưu tiên vị trí lâu chưa kiểm) / `SPOT`, kiểm mù, tác vụ `COUNT` theo vị trí, đếm trên PDA, chênh lệch tính cả biến động sau khi chụp số, đếm lại, tự duyệt chênh lệch nhỏ, khóa vị trí đang kiểm; phiếu điều chỉnh có duyệt hai người (`APPROVAL_SELF`); kiểm đột xuất tự động sau khi báo thiếu, nhả `HOLD` khi đếm thấy hàng. Flyway V7 (phạm vi kiểm kê, `started_at`, `recount_no`, `reject_reason`). Giao diện web và PDA (mục 8.7, 8.10, 8.13) |
| 0.13 | 12/12/2026 | Chiến lược cất hàng và phân bổ cấu hình được, như các WMS thương mại: bảng `putaway_rules` (5 phương pháp, điều kiện theo SP / danh mục / ABC / trạng thái, giới hạn khu và % lấp đầy, tràn sang luật sau), `pick_faces` (vị trí cố định), `allocation_rules` (theo khách / SP / danh mục / loại đơn; FEFO / FIFO / LIFO, 4 thứ tự vị trí, khu lấy hàng, hạn dùng còn lại theo ngày và %, một lô mỗi dòng). Thử luật cất hàng và xem trước phân bổ. Flyway V6. Giao diện *Chiến lược kho* (mục 8.4, 8.5, 8.11) |
| 0.12 | 12/12/2026 | Xuất kho: đơn xuất, phân bổ FEFO / FIFO / LIFO có khóa `SKIP LOCKED` và ngưỡng hạn dùng, phân bổ nhiều đơn, đợt soạn và lộ trình rắn bò, tác vụ `PICK` kiểm tra vị trí / sản phẩm / lô, đổi lô, báo thiếu hàng (khóa `HOLD` và phân bổ lại), giữ hàng đi theo hàng, đóng gói theo thùng, chuyến giao và xác nhận xuất, hủy đơn sinh tác vụ `MOVE` (mục 8.5–8.9). Flyway V5: `outbound_orders.note`, `outbound_order_lines.short_qty`, `version` cho `waves` và `shipments`. In danh sách soạn và nhãn giao hàng PDF / ZPL. Giao diện web: đơn xuất, đợt soạn, bàn đóng gói, chuyến giao; PDA soạn hàng |
