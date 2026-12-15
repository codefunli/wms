# Tài liệu thiết kế hệ thống quản lý kho (WMS)

| | |
|---|---|
| **Phiên bản** | 0.41 |
| **Cập nhật** | 15/12/2026 |
| **Công nghệ** | Backend Spring Boot 3 (Java 21) · Frontend Next.js 15 · PostgreSQL 15+ |
| **Trạng thái** | Đang triển khai. Đã xong: thiết kế, khung dự án, dữ liệu gốc, InventoryService, nhập kho (API và giao diện web + PDA), phân loại ABC, in nhãn GS1-128, chống gửi trùng, xuất kho (phân bổ, đợt soạn, soạn hàng, đóng gói, giao hàng; giao diện web + PDA). Tiếp theo: tồn kho, kiểm kê và điều chỉnh |

## Mục lục

1. [Tổng quan](#1-tổng-quan)
2. [Vai trò người dùng](#2-vai-trò-người-dùng)
3. [Đặc tả chức năng](#3-đặc-tả-chức-năng)
4. [Lộ trình triển khai](#4-lộ-trình-triển-khai)
5. [Kiến trúc kỹ thuật](#5-kiến-trúc-kỹ-thuật)
6. [Thiết kế cơ sở dữ liệu](#6-thiết-kế-cơ-sở-dữ-liệu)
7. [Thiết kế API](#7-thiết-kế-api)
8. [Quy tắc nghiệp vụ](#8-quy-tắc-nghiệp-vụ)
9. [Thiết kế giao diện](#9-thiết-kế-giao-diện)
10. [Phụ lục A: Sơ đồ ERD (Mermaid)](#10-phụ-lục-a-sơ-đồ-erd-mermaid)
11. [Phụ lục B: Script DDL PostgreSQL](#11-phụ-lục-b-script-ddl-postgresql)
12. [Các hạng mục còn mở](#12-các-hạng-mục-còn-mở)
13. [Lịch sử thay đổi](#13-lịch-sử-thay-đổi)

---

## 1. Tổng quan

### 1.1. Mục tiêu

Hệ thống quản lý toàn bộ vòng đời hàng hóa trong kho: nhận hàng, cất hàng, lưu trữ, soạn hàng, đóng gói và giao hàng, cùng với kiểm kê và điều chỉnh tồn. Hệ thống cần đạt các mục tiêu sau:

- Số tồn **chính xác theo từng vị trí, lô và hạn dùng**, truy vết được mọi biến động.
- Giảm sai sót bằng cách **quét barcode ở mọi bước nghiệp vụ**.
- Hỗ trợ nhiều kho, phân quyền theo vai trò và theo kho.
- Mở rộng được để tích hợp ERP, sàn TMĐT và đơn vị vận chuyển.

### 1.2. Phạm vi

| Trong phạm vi | Ngoài phạm vi (giai đoạn đầu) |
|---|---|
| Dữ liệu gốc, nhập kho, tồn kho, xuất kho, trả hàng, kiểm kê, tác vụ kho, báo cáo, phân quyền | Kế toán và giá vốn, mua hàng và bán hàng (do ERP đảm nhận), quản lý vận tải (TMS), tự động hóa băng chuyền hoặc robot |

### 1.3. Thuật ngữ

| Thuật ngữ | Ý nghĩa |
|---|---|
| SKU | Mã định danh một sản phẩm |
| ASN / PO | Phiếu báo hàng sắp về / đơn mua hàng: chứng từ dự kiến nhập |
| SO | Đơn xuất kho (đơn bán hoặc đơn chuyển kho) |
| Putaway | Cất hàng từ khu nhận vào vị trí lưu trữ |
| Picking | Lấy hàng từ vị trí lưu trữ để xuất |
| Wave | Đợt soạn hàng gom nhiều đơn cùng lúc |
| FIFO / FEFO / LIFO | Nhập trước xuất trước / Hết hạn trước xuất trước / Nhập sau xuất trước |
| Cycle count | Kiểm kê xoay vòng từng phần kho, không cần dừng kho |
| LPN / SSCC | Mã định danh pallet hoặc thùng hàng |
| RMA | Quy trình khách trả hàng |
| QC | Kiểm tra chất lượng khi nhận hàng |

---

## 2. Vai trò người dùng

| Vai trò | Mã | Quyền hạn chính |
|---|---|---|
| Quản trị hệ thống | `ADMIN` | Quản lý người dùng, vai trò, cấu hình; xem toàn bộ |
| Quản lý kho | `WH_MANAGER` | Duyệt điều chỉnh tồn, lập kế hoạch kiểm kê, phát hành đợt soạn hàng, xem báo cáo |
| Thủ kho | `STOREKEEPER` | Tạo phiếu nhập và xuất, nhận hàng, QC, giao hàng |
| Nhân viên kho | `PICKER` | Thực hiện tác vụ trên PDA: cất hàng, soạn hàng, đóng gói, kiểm đếm |
| Kế toán | `ACCOUNTANT` | Xem tồn kho và báo cáo nhập – xuất – tồn (chỉ đọc) |

Ngoài vai trò, người dùng còn bị giới hạn **theo kho** (bảng `user_warehouses`): chỉ thấy và thao tác dữ liệu của những kho được gán.

---

## 3. Đặc tả chức năng

### 3.1. Dữ liệu gốc (Master Data)

| Mã | Chức năng | Mô tả |
|---|---|---|
| MD-01 | Quản lý sản phẩm | Mã SKU, tên, barcode, danh mục, kích thước, trọng lượng, ảnh, tồn tối thiểu và tối đa |
| MD-02 | Đơn vị tính và quy đổi | Đơn vị cơ sở và các đơn vị quy đổi (1 thùng = 24 cái), mỗi đơn vị có barcode riêng |
| MD-03 | Cấu hình theo dõi | Bật hoặc tắt quản lý lô, hạn dùng, serial cho từng SKU |
| MD-04 | Danh mục sản phẩm | Cây danh mục nhiều cấp |
| MD-05 | Kho và vị trí | Kho → Khu → Dãy → Kệ → Tầng → Ô; sức chứa; loại khu (nhận hàng, lưu trữ, soạn hàng, xuất hàng, cách ly, hàng lỗi); thứ tự đi soạn hàng |
| MD-06 | Đối tác | Nhà cung cấp, khách hàng, đơn vị vận chuyển |
| MD-07 | Nhập dữ liệu hàng loạt | Import sản phẩm và vị trí từ Excel |

### 3.2. Nhập kho (Inbound)

| Mã | Chức năng | Mô tả |
|---|---|---|
| IN-01 | Tạo phiếu dự kiến nhập | Nhập tay hoặc nhận từ ERP; gồm NCC, ngày dự kiến, danh sách hàng |
| IN-02 | Nhận hàng | Quét barcode, đối chiếu số lượng với phiếu, ghi nhận thiếu, thừa, hỏng; nhận được nhiều lần cho một phiếu |
| IN-03 | Ghi lô và hạn dùng | Nhập số lô, ngày sản xuất, hạn dùng khi nhận (với SKU có theo dõi) |
| IN-04 | Kiểm tra chất lượng | Đạt → khả dụng; Không đạt → hàng lỗi; Chờ → cách ly |
| IN-05 | Gợi ý vị trí cất hàng | Theo quy tắc: cùng SKU, gần khu soạn hàng, còn sức chứa |
| IN-06 | Thực hiện cất hàng | Nhân viên quét vị trí đích để xác nhận; được phép đổi sang vị trí khác |
| IN-07 | In nhãn | Nhãn sản phẩm, nhãn pallet |
| IN-08 | Trả hàng (RMA) | Nhận hàng khách trả, kiểm tra, quyết định nhập lại kho, hủy hoặc trả NCC |

### 3.3. Tồn kho (Inventory)

| Mã | Chức năng | Mô tả |
|---|---|---|
| INV-01 | Tra cứu tồn | Theo SKU, vị trí, lô, hạn dùng, trạng thái; hiển thị tồn thực tế, đã giữ và khả dụng |
| INV-02 | Sổ giao dịch | Lịch sử mọi biến động; lọc theo SKU, vị trí, chứng từ, người thực hiện |
| INV-03 | Chuyển vị trí | Chuyển hàng giữa các vị trí trong kho |
| INV-04 | Chuyển kho | Phiếu chuyển kho sinh đơn xuất ở kho đi; khi giao sinh phiếu nhập ở kho đến theo đúng lô đã xuất; theo dõi hàng đang vận chuyển và hao hụt |
| INV-05 | Đổi trạng thái tồn | Khả dụng ↔ cách ly / giữ / hỏng |
| INV-06 | Kiểm kê | Toàn bộ, xoay vòng hoặc đột xuất; hỗ trợ kiểm mù; đếm lại khi lệch |
| INV-07 | Điều chỉnh tồn | Tạo phiếu điều chỉnh theo lý do, cần duyệt trước khi ghi sổ |
| INV-08 | Cảnh báo | Dưới mức tối thiểu, sắp hết hạn, hàng tồn lâu không xuất |

### 3.4. Xuất kho (Outbound)

| Mã | Chức năng | Mô tả |
|---|---|---|
| OUT-01 | Tạo đơn xuất | Nhập tay hoặc nhận từ ERP / sàn TMĐT; có độ ưu tiên và ngày cần giao |
| OUT-02 | Phân bổ và giữ tồn | Tự động chọn tồn theo FIFO / FEFO / LIFO; giữ tồn để đơn khác không lấy |
| OUT-03 | Lập đợt soạn hàng | Gom đơn theo ngày, đơn vị vận chuyển, độ ưu tiên |
| OUT-04 | Soạn hàng | Theo đơn, theo đợt hoặc gộp đơn; danh sách sắp theo lộ trình đi; quét vị trí và sản phẩm để xác nhận |
| OUT-05 | Xử lý thiếu hàng | Báo thiếu khi soạn, phân bổ lại sang vị trí khác |
| OUT-06 | Đóng gói | Quét kiểm tra, chia thùng, cân, in phiếu đóng gói |
| OUT-07 | Giao hàng | Gán đơn vị vận chuyển, mã vận đơn, xác nhận đã xuất (trừ tồn) |
| OUT-08 | Hủy đơn | Giải phóng tồn đã giữ; trả hàng đã soạn về vị trí |

### 3.5. Tác vụ kho (Task Management)

| Mã | Chức năng | Mô tả |
|---|---|---|
| TSK-01 | Hàng đợi tác vụ | Tác vụ cất hàng, soạn hàng, chuyển, bổ sung hàng, kiểm đếm, sinh tự động từ chứng từ |
| TSK-02 | Giao việc | Tự động theo khu hoặc ca, hoặc quản lý giao tay; nhân viên tự nhận việc |
| TSK-03 | Màn hình PDA | Giao diện mobile, nút lớn, quét bằng camera hoặc máy quét |
| TSK-04 | Bổ sung hàng | Tự sinh tác vụ chuyển hàng từ khu lưu trữ sang khu soạn hàng khi xuống dưới ngưỡng |
| TSK-05 | Năng suất | Số tác vụ và thời gian xử lý theo nhân viên |

### 3.6. Báo cáo và Dashboard

| Mã | Chức năng | Mô tả |
|---|---|---|
| RPT-01 | Dashboard | Tồn hiện tại, đơn chờ xử lý, phiếu nhập trong ngày, tỷ lệ lấp đầy kho |
| RPT-02 | Nhập – xuất – tồn | Theo kỳ, theo kho, theo SKU |
| RPT-03 | Phân tích tồn | Phân loại ABC, hàng chậm luân chuyển, hàng sắp hết hạn |
| RPT-04 | Hiệu suất | Tỷ lệ giao đúng hạn, độ chính xác tồn kho sau kiểm kê, năng suất nhân viên |
| RPT-05 | Xuất file | Excel, PDF |

### 3.7. Hệ thống

| Mã | Chức năng | Mô tả |
|---|---|---|
| SYS-01 | Đăng nhập | JWT (access token + refresh token), khóa tài khoản |
| SYS-02 | Phân quyền | Vai trò → quyền chi tiết; giới hạn theo kho |
| SYS-03 | Nhật ký thao tác | Ai làm gì, lúc nào, giá trị trước và sau |
| SYS-04 | Cấu hình | Chiến lược xuất mặc định, quy tắc cất hàng, mẫu nhãn in, đánh số chứng từ |
| SYS-05 | Thông báo realtime | WebSocket: tác vụ mới, cảnh báo tồn |
| SYS-06 | Tích hợp | REST API, webhook cho ERP, sàn TMĐT, đơn vị vận chuyển |
| SYS-07 | Đa ngôn ngữ | Giao diện, nhãn trạng thái, thông báo lỗi, phiếu in và file Excel bằng tiếng Việt và tiếng Anh; mỗi người dùng tự chọn ngôn ngữ |

### 3.8. Vòng đời trạng thái chứng từ

| Chứng từ | Các trạng thái |
|---|---|
| Phiếu nhập | `DRAFT` → `CONFIRMED` → `RECEIVING` → `RECEIVED` → `COMPLETED` (hoặc `CANCELLED`) |
| Đơn xuất | `DRAFT` → `CONFIRMED` → `ALLOCATED` → `PICKING` → `PICKED` → `PACKED` → `SHIPPED` (hoặc `CANCELLED`) |
| Tác vụ | `PENDING` → `ASSIGNED` → `IN_PROGRESS` → `DONE` (hoặc `CANCELLED`) |
| Kiểm kê | `DRAFT` → `IN_PROGRESS` → `REVIEW` → `COMPLETED` (hoặc `CANCELLED`) |
| Điều chỉnh tồn | `DRAFT` → `PENDING_APPROVAL` → `APPROVED` / `REJECTED` |
| Trả hàng | `REQUESTED` → `RECEIVING` → `RECEIVED` → `INSPECTED` → `CLOSED`; hủy khi `REQUESTED` → `CANCELLED` (mục 8.17) |

**Phiếu nhập**

```mermaid
stateDiagram-v2
  direction LR
  [*] --> DRAFT
  DRAFT --> CONFIRMED: confirm
  DRAFT --> CANCELLED: cancel
  CONFIRMED --> RECEIVING: first line scanned
  CONFIRMED --> CANCELLED: cancel
  RECEIVING --> RECEIVED: all lines received
  RECEIVING --> COMPLETED: close (accept shortage)
  RECEIVED --> COMPLETED: putaway done
  COMPLETED --> [*]
  CANCELLED --> [*]
```

**Đơn xuất**

```mermaid
stateDiagram-v2
  direction LR
  [*] --> DRAFT
  DRAFT --> CONFIRMED: confirm
  CONFIRMED --> ALLOCATED: allocate
  ALLOCATED --> CONFIRMED: deallocate
  ALLOCATED --> PICKING: wave released
  PICKING --> PICKED: all picked
  PICKED --> PACKED: all packed
  PACKED --> SHIPPED: ship
  DRAFT --> CANCELLED: cancel
  CONFIRMED --> CANCELLED: cancel
  ALLOCATED --> CANCELLED: cancel
  PICKING --> CANCELLED: cancel (return-to-shelf tasks)
  SHIPPED --> [*]
  CANCELLED --> [*]
```

**Tác vụ kho**

```mermaid
stateDiagram-v2
  direction LR
  [*] --> PENDING
  PENDING --> ASSIGNED: assign / claim / next
  ASSIGNED --> PENDING: release
  ASSIGNED --> IN_PROGRESS: start
  IN_PROGRESS --> IN_PROGRESS: partial confirm
  IN_PROGRESS --> DONE: confirm full qty
  IN_PROGRESS --> DONE: short pick
  PENDING --> CANCELLED: cancel
  ASSIGNED --> CANCELLED: cancel
  DONE --> [*]
  CANCELLED --> [*]
```

---

## 4. Lộ trình triển khai

| Giai đoạn | Phạm vi | Kết quả |
|---|---|---|
| **1. MVP** (6–8 tuần) | SYS-01, SYS-02, SYS-07, MD-01…MD-06, IN-01, IN-02, IN-06, INV-01…INV-03, OUT-01, OUT-02, OUT-04, OUT-07, RPT-01 | Nhập, xuất và xem tồn chính xác |
| **2. Vận hành** | IN-03…IN-05, IN-07, OUT-03, OUT-05, OUT-06, TSK-01…TSK-03 | Dùng được ngoài sàn kho với PDA |
| **3. Kiểm soát** | INV-04…INV-08, IN-08, OUT-08, TSK-04, TSK-05, RPT-02…RPT-05, SYS-03, SYS-04 | Quản lý chặt chẽ, nhiều kho |
| **4. Mở rộng** | SYS-05, SYS-06, MD-07, tối ưu lộ trình soạn hàng, phân tích dữ liệu | Kết nối hệ sinh thái |

---

## 5. Kiến trúc kỹ thuật

### 5.1. Tổng thể

```mermaid
flowchart TB
  subgraph FE["Frontend – Next.js 15"]
    WEB["Admin web<br/>(desktop)"]
    PDA["PDA app<br/>(mobile, scanning)"]
  end
  EXT["ERP / marketplaces /<br/>carriers"]
  subgraph BE["Backend – Spring Boot 3 (modular monolith)"]
    SEC["Spring Security + JWT"]
    subgraph MODS["Business modules"]
      AUTH[auth]
      MD[masterdata]
      IN[inbound]
      OUT[outbound]
      TSK[task]
      RPT[report]
    end
    INV["inventory<br/>InventoryService<br/>(only writer of stock)"]
  end
  PG[("PostgreSQL 15+")]
  RD[("Redis<br/>cache, locks,<br/>Idempotency-Key")]
  MQ[["RabbitMQ / Kafka<br/>(phase 4)"]]

  WEB -- "REST /api/v1" --> SEC
  PDA -- "REST /api/v1" --> SEC
  WEB <-. "WebSocket (STOMP)" .-> BE
  PDA <-. "WebSocket (STOMP)" .-> BE
  EXT -- "API key, webhook" --> SEC
  SEC --> MODS
  IN -- "receive, putaway" --> INV
  OUT -- "reserve, pick, ship" --> INV
  TSK -- "confirm task" --> INV
  MODS --> PG
  INV -- "balances + transactions<br/>in one transaction" --> PG
  BE --> RD
  BE -.-> MQ
```

### 5.2. Backend (Spring Boot 3, Java 21)

- **Modular monolith:** mỗi module là một package riêng (`auth`, `masterdata`, `inbound`, `inventory`, `outbound`, `task`, `report`). Các module gọi nhau qua service interface, không truy cập thẳng repository của module khác. Chỉ tách microservice khi có nhu cầu thật.
- Spring Data JPA + PostgreSQL; **Flyway** quản lý migration.
- Spring Security + JWT; `@PreAuthorize` kiểm tra quyền chi tiết.
- **Toàn bộ thay đổi tồn kho đi qua một service duy nhất** (`InventoryService`): cập nhật `inventory_balances` và ghi `inventory_transactions` trong cùng một transaction.
- Optimistic lock (`@Version`) cho bảng tồn; `SELECT … FOR UPDATE SKIP LOCKED` khi phân bổ tồn.
- Redis: cache dữ liệu gốc, khóa phân tán, `Idempotency-Key`. Số chứng từ sinh bằng bảng `document_sequences` (mục 8.14).
- OpenAPI / Swagger để sinh client TypeScript cho frontend.
- Đa ngôn ngữ: Spring `MessageSource` với `messages_vi.properties` và `messages_en.properties`; ngôn ngữ của mỗi request lấy từ header `Accept-Language` (mục 9.9).
- MapStruct cho DTO, Bean Validation cho dữ liệu vào, xử lý lỗi tập trung theo chuẩn RFC 7807 (Problem Details).

### 5.3. Frontend (Next.js 15, App Router, TypeScript)

- Giao diện: shadcn/ui + Tailwind CSS; bảng dữ liệu: TanStack Table; gọi API: TanStack Query.
- Form: React Hook Form + Zod.
- Đa ngôn ngữ: `next-intl`, file `messages/vi.json` và `messages/en.json`, không đưa mã ngôn ngữ vào URL (mục 9.9).
- Hai nhóm giao diện: **web quản trị** (desktop) và **màn hình tác nghiệp PDA** (mobile, nút lớn, tập trung quét mã).
- Quét barcode: `html5-qrcode` hoặc ZXing (camera); máy quét cầm tay hoạt động như bàn phím.

---

### 5.4. Cấu trúc mã nguồn

Mã nguồn nằm trong một repository, thư mục `C:workspacewms`:

```text
wms/
├─ backend/                  # Spring Boot 3.5, Java 21, Maven
│  └─ src/main/java/com/wms/
│     ├─ common/             # BaseEntity, error handling (RFC 7807), locale, paging
│     ├─ auth/               # users, roles, JWT, /auth endpoints
│     ├─ masterdata/ inbound/ inventory/ outbound/ task/ system/
│     │  ├─ domain/          # JPA entities + enums (generated from the ERD)
│     │  ├─ repository/      # Spring Data repositories (generated)
│     │  ├─ service/         # business logic (hand-written)
│     │  └─ web/             # controllers + DTOs (hand-written)
│     └─ resources/
│        ├─ db/migration/    # Flyway: V1 schema, V2 roles + permissions
│        └─ messages_vi/en.properties
├─ web/                      # Next.js 15, next-intl, TanStack Query, Tailwind
│  ├─ messages/vi.json, en.json
│  └─ src/app, src/components, src/i18n, src/lib
├─ gen/                      # generators: design doc, entities, messages
├─ docs/                     # generated design doc, DDL, wireframes
├─ deploy/                   # docker-compose.yml (whole system) + nginx.conf (load balancer)
└─ docker-compose.yml        # PostgreSQL 16 + Redis 7 for development
```

**Sinh mã từ ERD.** Entity, enum và repository không viết tay mà sinh từ lược đồ bảng trong `gen/page.html` (cùng nguồn với ERD và script DDL):

```mermaid
flowchart LR
  S["Table schema<br/>gen/page.html"] --> D["node gen/build.js"]
  S --> E["node gen/entities.js"]
  D --> DDL["docs/V1__init_schema.sql<br/>→ Flyway V1"]
  D --> DOC["Design doc<br/>HTML + Markdown"]
  E --> J["JPA entities, enums,<br/>repositories"]
  J --> M["node gen/messages.js"]
  M --> P["messages_vi / en<br/>.properties"]
  DDL --> V{"Hibernate<br/>ddl-auto=validate"}
  J --> V
```

Khi khởi động, Hibernate kiểm tra từng entity khớp với bảng do Flyway tạo; lệch là ứng dụng không chạy, nên ERD, DDL và code luôn đồng bộ. Khóa ngoại được ánh xạ thành cột id (`Long`), không dùng `@ManyToOne` giữa các module, để ranh giới module rõ ràng.

**Tình trạng triển khai**

| Phần | Đã có | Test |
|---|---|---|
| Đăng nhập, phân quyền, phạm vi kho | `/auth/login`, `/auth/me`, `/auth/me/preferences`; quyền trong JWT; kiểm tra kho được gán | Có |
| Dữ liệu gốc | Sản phẩm, đơn vị quy đổi, đơn vị tính, danh mục (cây, chặn vòng lặp), đối tác, kho, khu, vị trí (sinh hàng loạt, quét mã, khóa/mở) | Có |
| Tồn kho | `InventoryService` (nhận, xuất, chuyển, đổi trạng thái, giữ, nhả); tra cứu tồn, tồn theo sản phẩm, theo vị trí, sổ giao dịch; chuyển vị trí và đổi trạng thái qua API | Có, gồm chạy song song |
| Nhập kho | Phiếu nhập (tạo, sửa, xóa khi `DRAFT`, xác nhận, hủy, đóng khi thiếu hàng); lần nhận tại cửa nhận; quét nhận theo mã sản phẩm, mã đơn vị hoặc SKU, tự quy đổi về đơn vị gốc; tạo lô, kiểm tra hạn dùng, ngưỡng nhận vượt, hàng hỏng; xóa dòng quét nhầm; QC; hoàn tất sinh tác vụ cất hàng; gợi ý vị trí cất hàng theo phân loại ABC (mục 8.4); quét nhãn GS1-128 tự điền lô, hạn dùng, số lượng; in nhãn hàng PDF/ZPL (mục 8.16) | Có, cả luồng qua API |
| Tác vụ | Hàng đợi tác vụ: danh sách, của tôi, nhận tác vụ tiếp theo (`SKIP LOCKED`), tự nhận, giao, bắt đầu, trả lại, hủy; xác nhận cất hàng hoặc chuyển vị trí (làm từng phần, kiểm tra khu theo trạng thái tồn, sức chứa, quản lý được bỏ qua bằng `force`) | Có |
| Phân loại ABC | Job đêm 01:30 tính theo lượt soạn 90 ngày; xem, tính lại, ghi đè từng sản phẩm (mục 8.4) | Có |
| Nhãn và mã vạch | Nhãn hàng 100×150 mm theo lần nhận, nhãn vị trí 100×50 mm; PDF (font có dấu tiếng Việt) và ZPL cho máy in Zebra; giải mã GS1-128 (mục 8.16) | Có |
| Chống gửi trùng | Header `Idempotency-Key` cho mọi `POST`/`PUT`/`DELETE`, lưu Redis (mục 8.15) | Có |
| Xuất kho, kiểm kê, điều chỉnh tồn | Chưa | — |
| Giao diện web | Đăng nhập, dashboard tạm, sản phẩm; nhập kho: danh sách phiếu (lọc theo trạng thái, tiến độ), tạo/sửa phiếu, chi tiết phiếu (dòng, lần nhận, QC, tác vụ cất, in nhãn), hàng chờ QC; điều phối tác vụ; phân loại ABC; chọn kho làm việc | Build + lint + chạy thử trình duyệt |
| Giao diện PDA (`/pda`) | Trang chính dạng ô lớn, nhận tác vụ tiếp theo; nhận hàng (chọn phiếu, cửa nhận, quét, sửa số lượng/lô/hạn, xóa lần quét, hoàn tất, in nhãn); cất hàng theo 3 bước quét hàng → quét vị trí → xác nhận số lượng | Build + lint + chạy thử trình duyệt |

**Chạy ở máy dev**

| Bước | Lệnh |
|---|---|
| Hạ tầng | `docker compose up -d` (cổng lấy từ `.env`, mẫu ở `.env.example`) |
| Backend | `cd backend && mvn spring-boot:run`; lần đầu tạo tài khoản `admin` từ `WMS_ADMIN_PASSWORD` |
| Frontend | `cd web && npm run dev`; `/api` được chuyển tiếp sang backend theo `API_URL` |
| Test backend | `mvn test`: chạy trên PostgreSQL 16 nhúng (không cần Docker), gồm Flyway + kiểm tra entity |

**Chạy cả hệ thống trên Docker** (mục 8.31): `docker compose -f deploy/docker-compose.yml --env-file .env up -d --build` dựng PostgreSQL, Redis, 2 backend, web và nginx; mở `http://localhost:8000`.
| Kiểm tra bản dịch | `npm run i18n:check`: `vi.json` và `en.json` phải có cùng bộ khóa |
| Dữ liệu mẫu | `node scripts/seed-demo.mjs`: tạo kho `HN01`, các khu, vị trí, sản phẩm có mã thùng, một phiếu nhập đã xác nhận (chạy lại được) |

## 6. Thiết kế cơ sở dữ liệu

Bản ERD tương tác (bấm vào bảng để xem quan hệ): https://claude.ai/artifact/Y1ptkHB5RvaAZ67AMqY6nK

Tổng cộng **38 bảng** chia thành 5 module.

### 6.1. Quy ước thiết kế

| Quy ước | Nội dung |
|---|---|
| Cột chung (BaseEntity) | Mọi bảng có `id bigint identity`, `created_at`, `created_by`, `updated_at`, `updated_by`, điền tự động bằng JPA Auditing. Các cột này không lặp lại trong đặc tả bên dưới. Bảng nối nhiều–nhiều dùng khóa chính kép. |
| Đơn vị số lượng | Tồn kho, giao dịch và giữ hàng lưu theo đơn vị cơ sở (`products.base_uom_id`), kiểu `numeric(18,3)`. Dòng chứng từ giữ thêm `uom_id` mà người dùng nhập; quy đổi qua `product_uoms.conversion_factor`. |
| Thao tác đồng thời | `inventory_balances.version` dùng cho `@Version`. Khi phân bổ tồn dùng `SELECT … FOR UPDATE SKIP LOCKED`. |
| Sổ giao dịch chỉ thêm | Không UPDATE / DELETE `inventory_transactions`. Sửa sai bằng giao dịch ngược. Job đối soát hằng đêm: tổng giao dịch phải bằng `qty_on_hand`. |
| Trạng thái | `varchar(20)` + `@Enumerated(EnumType.STRING)`. |
| Tham chiếu đa hình | `ref_type` + `ref_id` trong `tasks` và `inventory_transactions` trỏ về chứng từ gốc. |
| Lô có thể rỗng | `lot_id = NULL` với SKU không quản lý lô; ràng buộc duy nhất dùng `NULLS NOT DISTINCT` (PostgreSQL 15+). |
| Xóa mềm | Dữ liệu gốc dùng `is_active` / `status` thay vì xóa. |
| Đặt tên | Bảng số nhiều, `snake_case`; khóa ngoại `<bảng>_id`; ràng buộc `uq_…`, index `ix_…`. |

### 6.2. Luồng dữ liệu chính

**Dòng hàng qua kho và các giao dịch ghi sổ**

```mermaid
flowchart LR
  NCC(["Supplier"]) -- "RECEIPT" --> RCV["Receiving area<br/>(RECEIVING)"]
  RCV -- "QC failed" --> QA["Quarantine / damage area"]
  RCV -- "PUTAWAY" --> STO["Storage location<br/>(STORAGE)"]
  STO -- "REPLENISH" --> PCK["Pick face<br/>(PICKING)"]
  STO -- "PICK" --> PACK["Packing area<br/>(STAGING)"]
  PCK -- "PICK" --> PACK
  PACK -- "SHIP" --> KH(["Customer"])
  KH -- "RETURN" --> QA
  QA -- "restock" --> STO
```

**Nhập kho**

```mermaid
sequenceDiagram
  autonumber
  actor TK as Storekeeper (PDA)
  actor NV as Warehouse worker (PDA)
  participant API as inbound API
  participant INV as InventoryService
  participant DB as PostgreSQL
  TK->>API: POST /receipts/{id}/scan (barcode, qty, lot, expiry)
  API->>DB: find product by barcode, order line, find/create lot
  API->>INV: receive(location=RCV, qty, lot)
  INV->>DB: + inventory_balances.qty_on_hand
  INV->>DB: INSERT inventory_transactions (RECEIPT)
  API->>DB: INSERT receipt_lines, + received_qty
  API-->>TK: received line + remaining qty
  TK->>API: POST /receipts/{id}/complete
  API->>DB: create PUTAWAY tasks (suggested locations)
  NV->>API: POST /tasks/{id}/confirm (scan target location)
  API->>INV: move(RCV → shelf)
  INV->>DB: − source, + target, INSERT transaction (PUTAWAY)
```

1. Tạo `inbound_orders` + `inbound_order_lines`.
2. Nhận hàng: tạo `receipts` + `receipt_lines`, tạo hoặc tìm `lots`, cộng tồn tại vị trí nhận hàng, ghi giao dịch `RECEIPT`, cập nhật `received_qty`.
3. Sinh `tasks` loại `PUTAWAY` với vị trí gợi ý.
4. Cất hàng xong: chuyển tồn sang vị trí lưu trữ, ghi giao dịch `PUTAWAY`.

**Xuất kho**

```mermaid
sequenceDiagram
  autonumber
  actor TK as Storekeeper
  participant API as outbound API
  participant INV as InventoryService
  participant DB as PostgreSQL
  actor NV as Warehouse worker (PDA)
  TK->>API: POST /outbound-orders/{id}/allocate (FEFO)
  API->>DB: SELECT balances ... FOR UPDATE SKIP LOCKED
  API->>INV: reserve()
  INV->>DB: + qty_reserved, INSERT reservations
  TK->>API: POST /waves/{id}/release
  API->>DB: create PICK tasks ordered by pick_sequence
  NV->>API: POST /tasks/{id}/confirm (scan location, product, lot)
  API->>INV: pick(shelf → packing area)
  INV->>DB: move on_hand + reserved, INSERT transaction (PICK)
  NV->>API: POST /packages/{id}/scan, /close
  TK->>API: POST /shipments/{id}/ship
  API->>INV: ship()
  INV->>DB: − on_hand, − reserved, INSERT transaction (SHIP)
  API-->>TK: order SHIPPED
```

1. Tạo `outbound_orders` + `outbound_order_lines`.
2. Phân bổ: chọn dòng `inventory_balances` theo FEFO/FIFO, tạo `reservations`, tăng `qty_reserved`.
3. Gom vào `waves`, sinh `tasks` loại `PICK` (mỗi task gắn một reservation).
4. Soạn hàng: chuyển tồn sang khu đóng gói, ghi giao dịch `PICK`.
5. Đóng gói: tạo `packages` + `package_items`.
6. Giao hàng: gán `packages` vào `shipments`, trừ `qty_on_hand` và `qty_reserved`, ghi giao dịch `SHIP`.

**Kiểm soát**

```mermaid
flowchart LR
  A["Create stock count<br/>cycle_counts DRAFT"] --> B["start: snapshot system_qty<br/>create COUNT tasks"]
  B --> C["Worker scans and counts<br/>counted_qty"]
  C --> D{"Difference?"}
  D -- "large" --> E["recount"] --> C
  D -- "none" --> G["complete"]
  D -- "accepted" --> F["Create stock_adjustments<br/>PENDING_APPROVAL"]
  F --> H{"Manager approves?"}
  H -- "approve" --> I["Post ADJUST_IN / ADJUST_OUT"]
  H -- "reject" --> J["Close, stock unchanged"]
```

1. Tạo `cycle_counts`, chụp số tồn hiện tại vào `cycle_count_lines.system_qty`.
2. Nhân viên đếm, ghi `counted_qty`; dòng lệch có thể yêu cầu đếm lại.
3. Chênh lệch sinh `stock_adjustments`, quản lý duyệt, ghi giao dịch `ADJUST_IN` hoặc `ADJUST_OUT`.

### 6.3. Danh sách bảng

| Module | Bảng |
|---|---|
| Dữ liệu gốc | `categories`, `uoms`, `products`, `product_uoms`, `partners`, `warehouses`, `zones`, `locations`, `lots` |
| Tồn kho & kiểm kê | `inventory_balances`, `inventory_transactions`, `cycle_counts`, `cycle_count_lines`, `stock_adjustments`, `stock_adjustment_lines` |
| Nhập kho & trả hàng | `inbound_orders`, `inbound_order_lines`, `receipts`, `receipt_lines`, `return_orders`, `return_order_lines`, `return_line_results` |
| Xuất kho | `waves`, `outbound_orders`, `outbound_order_lines`, `reservations`, `shipments`, `packages`, `package_items` |
| Tác vụ & hệ thống | `tasks`, `users`, `roles`, `permissions`, `role_permissions`, `user_roles`, `user_warehouses`, `settings`, `document_sequences`, `audit_logs` |

