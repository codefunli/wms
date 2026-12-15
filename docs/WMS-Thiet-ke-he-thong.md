# Tài liệu thiết kế hệ thống quản lý kho (WMS)

| | |
|---|---|
| **Phiên bản** | 0.42 |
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

### 6.4. Nhập kho & trả hàng (7 bảng)

#### `inbound_orders`

Phiếu dự kiến nhập (ASN / PO).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `order_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng; mọi dòng là sản phẩm của chủ hàng này |
| `supplier_id` | bigint | FK → `partners` |  |
| `order_type` | varchar(20) | NOT NULL; `default 'PURCHASE'` | PURCHASE, TRANSFER, CUSTOMER_RETURN |
| `external_ref` | varchar(64) |  | Số PO bên ERP |
| `expected_date` | date |  |  |
| `status` | varchar(20) | NOT NULL; `default 'DRAFT'` | DRAFT, CONFIRMED, RECEIVING, RECEIVED, COMPLETED, CANCELLED |
| `note` | text |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(status, expected_date)`

#### `inbound_order_lines`

Dòng hàng dự kiến nhập.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `inbound_order_id` | bigint | NOT NULL, FK → `inbound_orders` |  |
| `line_no` | integer | NOT NULL |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `uom_id` | bigint | NOT NULL, FK → `uoms` | Đơn vị trên chứng từ |
| `expected_qty` | numeric(18,3) | NOT NULL |  |
| `received_qty` | numeric(18,3) | NOT NULL; `default 0` | Cộng dồn từ receipt_lines |
| `lot_no` | varchar(64) |  | Lô dự kiến, nếu NCC báo trước |
| `expiry_date` | date |  |  |

Duy nhất: `(inbound_order_id, line_no)`

#### `receipts`

Một lần nhận hàng thực tế; một phiếu nhập có thể nhận nhiều lần.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `receipt_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `inbound_order_id` | bigint | NOT NULL, FK → `inbound_orders` |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `dock_location_id` | bigint | FK → `locations` | Cửa hoặc khu nhận hàng |
| `status` | varchar(20) | NOT NULL; `default 'IN_PROGRESS'` | IN_PROGRESS, COMPLETED |
| `received_by` | bigint | FK → `users` |  |
| `received_at` | timestamptz |  |  |

Index: `(inbound_order_id)`

#### `receipt_lines`

Hàng đã quét nhận, kèm kết quả QC.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `receipt_id` | bigint | NOT NULL, FK → `receipts` |  |
| `inbound_order_line_id` | bigint | NOT NULL, FK → `inbound_order_lines` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` | Tạo hoặc tìm lô khi nhận |
| `location_id` | bigint | NOT NULL, FK → `locations` | Vị trí đặt hàng tạm |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` | Theo đơn vị cơ sở |
| `damaged_qty` | numeric(18,3) | NOT NULL; `default 0` |  |
| `qc_status` | varchar(20) | NOT NULL; `default 'PENDING'` | PENDING, PASSED, FAILED, QUARANTINE |
| `lpn_id` | bigint | FK → `lpns` | Pallet / thùng LPN nhận hàng vào |

Index: `(receipt_id)` · Index: `(lpn_id)`

#### `return_orders`

Khách trả hàng (RMA).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `return_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng; mọi dòng là sản phẩm của chủ hàng này |
| `outbound_order_id` | bigint | FK → `outbound_orders` | Đơn xuất gốc |
| `customer_id` | bigint | FK → `partners` |  |
| `external_ref` | varchar(50) |  | Số RMA của khách / ERP |
| `reason` | varchar(255) |  | Lý do khách trả |
| `status` | varchar(20) | NOT NULL; `default 'REQUESTED'` | REQUESTED, RECEIVING, RECEIVED, INSPECTED, CLOSED, CANCELLED |
| `receive_location_id` | bigint | FK → `locations` | Vị trí nhận hàng trả (khu nhận hoặc cách ly) |
| `received_by` | bigint | FK → `users` |  |
| `received_at` | timestamptz |  |  |
| `closed_at` | timestamptz |  |  |
| `note` | text |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(outbound_order_id)`

#### `return_order_lines`

Dòng hàng trả: số khách báo và số thực nhận.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `return_order_id` | bigint | NOT NULL, FK → `return_orders` |  |
| `outbound_order_line_id` | bigint | FK → `outbound_order_lines` | Dòng đơn xuất gốc |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty >= 0)` | Số khách báo trả; 0 nếu hàng không có trong yêu cầu |
| `received_qty` | numeric(18,3) | NOT NULL; `default 0` | Số thực nhận (đơn vị cơ sở) |
| `location_id` | bigint | FK → `locations` | Vị trí đang giữ hàng trả |
| `inspected_by` | bigint | FK → `users` |  |
| `inspected_at` | timestamptz |  |  |
| `note` | varchar(255) |  |  |

Index: `(return_order_id)`

#### `return_line_results`

Kết quả kiểm tra hàng trả: một dòng có thể tách thành nhiều phần với tình trạng và cách xử lý khác nhau.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `return_order_line_id` | bigint | NOT NULL, FK → `return_order_lines` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` |  |
| `condition` | varchar(20) | NOT NULL | GOOD, DAMAGED |
| `disposition` | varchar(20) | NOT NULL | RESTOCK, SCRAP, RETURN_TO_VENDOR |
| `task_id` | bigint | FK → `tasks` | Tác vụ cất hàng khi nhập lại kho |

Index: `(return_order_line_id)`

### 6.5. Dữ liệu gốc (10 bảng)

#### `categories`

Danh mục sản phẩm, hỗ trợ cây nhiều cấp.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(50) | NOT NULL, UNIQUE |  |
| `name` | varchar(150) | NOT NULL |  |
| `parent_id` | bigint | FK → `categories` | Danh mục cha, NULL nếu là gốc |

#### `uoms`

Đơn vị tính.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(20) | NOT NULL, UNIQUE | PCS, BOX, CTN, KG… |
| `name` | varchar(100) | NOT NULL |  |

#### `owners`

Chủ hàng (client) của kho dịch vụ 3PL: mỗi sản phẩm, nhà cung cấp, khách hàng và chứng từ thuộc một chủ hàng; hàng của nhiều chủ hàng có thể nằm chung một ô (mục 8.32).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(30) | NOT NULL, UNIQUE | Mã chủ hàng, ví dụ ACME |
| `name` | varchar(255) | NOT NULL |  |
| `tax_code` | varchar(20) |  |  |
| `phone` | varchar(20) |  |  |
| `email` | varchar(150) |  |  |
| `address` | text |  |  |
| `note` | text |  |  |
| `is_active` | boolean | NOT NULL; `default true` |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `products`

Sản phẩm (SKU) và cờ quản lý lô, hạn dùng, serial. SKU và mã vạch duy nhất trong phạm vi một chủ hàng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng sở hữu sản phẩm; tồn của sản phẩm là tồn của chủ hàng này |
| `sku` | varchar(64) | NOT NULL | Mã nội bộ, duy nhất theo chủ hàng |
| `name` | varchar(255) | NOT NULL |  |
| `category_id` | bigint | FK → `categories` |  |
| `base_uom_id` | bigint | NOT NULL, FK → `uoms` | Đơn vị cơ sở dùng để lưu tồn |
| `barcode` | varchar(64) |  | Mã vạch của đơn vị cơ sở |
| `track_lot` | boolean | NOT NULL; `default false` |  |
| `track_expiry` | boolean | NOT NULL; `default false` | Bật thì xuất theo FEFO |
| `track_serial` | boolean | NOT NULL; `default false` |  |
| `requires_qc` | boolean | NOT NULL; `default false` | Bật thì hàng nhận về vào trạng thái QUARANTINE chờ QC |
| `shelf_life_days` | integer |  | Hạn dùng mặc định |
| `length_cm` | numeric(10,2) |  |  |
| `width_cm` | numeric(10,2) |  |  |
| `height_cm` | numeric(10,2) |  |  |
| `weight_kg` | numeric(10,3) |  |  |
| `min_stock` | numeric(18,3) |  | Ngưỡng cảnh báo sắp hết hàng |
| `max_stock` | numeric(18,3) |  |  |
| `image_url` | varchar(500) |  |  |
| `is_active` | boolean | NOT NULL; `default true` |  |

Duy nhất: `(owner_id, sku)` · Duy nhất: `(owner_id, barcode)` · Index: `(category_id)` · Index: `(barcode)`

#### `product_uoms`

Quy đổi đơn vị: 1 thùng = 24 cái.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `uom_id` | bigint | NOT NULL, FK → `uoms` |  |
| `conversion_factor` | numeric(18,6) | NOT NULL; `check (conversion_factor > 0)` | Số đơn vị cơ sở trong 1 đơn vị này |
| `barcode` | varchar(64) | UNIQUE | Mã vạch thùng hoặc hộp |

Duy nhất: `(product_id, uom_id)`

#### `partners`

Nhà cung cấp, khách hàng và đơn vị vận chuyển gộp chung một bảng. Nhà cung cấp và khách hàng thuộc một chủ hàng; đơn vị vận chuyển dùng chung (owner_id NULL).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `owner_id` | bigint | FK → `owners` | Chủ hàng; NULL với đơn vị vận chuyển |
| `code` | varchar(50) | NOT NULL | Duy nhất theo chủ hàng |
| `name` | varchar(255) | NOT NULL |  |
| `type` | varchar(20) | NOT NULL | SUPPLIER, CUSTOMER, CARRIER |
| `tax_code` | varchar(20) |  |  |
| `phone` | varchar(20) |  |  |
| `email` | varchar(150) |  |  |
| `address` | text |  |  |
| `is_active` | boolean | NOT NULL; `default true` |  |

Duy nhất: `(owner_id, code)` NULLS NOT DISTINCT · Index: `(type)`

#### `warehouses`

Kho vật lý.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(20) | NOT NULL, UNIQUE |  |
| `name` | varchar(150) | NOT NULL |  |
| `address` | text |  |  |
| `is_active` | boolean | NOT NULL; `default true` |  |

#### `zones`

Khu trong kho.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `code` | varchar(20) | NOT NULL |  |
| `name` | varchar(100) |  |  |
| `zone_type` | varchar(20) | NOT NULL | RECEIVING, STORAGE, PICKING, STAGING, SHIPPING, QUARANTINE, DAMAGE |

Duy nhất: `(warehouse_id, code)`

#### `locations`

Vị trí lưu hàng (bin): Dãy, Kệ, Tầng, Ô.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` | Lưu thừa để truy vấn nhanh |
| `zone_id` | bigint | NOT NULL, FK → `zones` |  |
| `code` | varchar(50) | NOT NULL | Ví dụ A-01-02-03 |
| `aisle` | varchar(10) |  | Dãy |
| `rack` | varchar(10) |  | Kệ |
| `level` | varchar(10) |  | Tầng |
| `bin` | varchar(10) |  | Ô |
| `location_type` | varchar(20) | NOT NULL; `default 'BIN'` | BIN, PALLET, FLOOR, DOCK |
| `max_weight_kg` | numeric(10,2) |  |  |
| `max_volume_m3` | numeric(10,4) |  |  |
| `pick_sequence` | integer |  | Thứ tự đi để soạn hàng |
| `status` | varchar(20) | NOT NULL; `default 'AVAILABLE'` | AVAILABLE, BLOCKED |

Duy nhất: `(warehouse_id, code)` · Index: `(zone_id)`

#### `lots`

Lô hàng với ngày sản xuất và hạn dùng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_no` | varchar(64) | NOT NULL |  |
| `mfg_date` | date |  |  |
| `expiry_date` | date |  | Dùng cho FEFO và cảnh báo sắp hết hạn |
| `supplier_id` | bigint | FK → `partners` |  |
| `status` | varchar(20) | NOT NULL; `default 'ACTIVE'` | ACTIVE, HOLD, EXPIRED |

Duy nhất: `(product_id, lot_no)` · Index: `(expiry_date)`

### 6.6. Tồn kho & kiểm kê (17 bảng)

#### `inventory_balances`

Số tồn hiện tại theo vị trí + sản phẩm + lô + trạng thái. Đây là bảng nóng nhất hệ thống.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` | NULL nếu không quản lý lô |
| `status` | varchar(20) | NOT NULL; `default 'AVAILABLE'` | AVAILABLE, QUARANTINE, DAMAGED, HOLD |
| `qty_on_hand` | numeric(18,3) | NOT NULL; `default 0 check (qty_on_hand >= 0)` | Tồn thực tế |
| `qty_reserved` | numeric(18,3) | NOT NULL; `default 0 check (qty_reserved >= 0)` | Đã giữ cho đơn xuất |
| `qty_available` | numeric(18,3) | `generated always as (qty_on_hand - qty_reserved) stored` | Cột tính sẵn: on_hand − reserved |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Duy nhất: `(location_id, product_id, lot_id, status)` NULLS NOT DISTINCT · Index: `(product_id, warehouse_id)` · Index: `(lot_id)`

#### `inventory_transactions`

Sổ ghi chép mọi biến động tồn kho; chỉ INSERT.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `txn_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `txn_type` | varchar(30) | NOT NULL | RECEIPT, PUTAWAY, MOVE, PICK, SHIP, ADJUST_IN, ADJUST_OUT, RETURN, STATUS_CHANGE |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `from_location_id` | bigint | FK → `locations` | NULL khi là nhập mới |
| `to_location_id` | bigint | FK → `locations` | NULL khi là xuất ra ngoài |
| `from_status` | varchar(20) |  |  |
| `to_status` | varchar(20) |  |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` | Luôn dương, theo đơn vị cơ sở |
| `ref_type` | varchar(30) |  | RECEIPT, OUTBOUND, TASK, ADJUSTMENT, RETURN |
| `ref_id` | bigint |  | Id chứng từ gốc |
| `ref_line_id` | bigint |  |  |
| `reason_code` | varchar(50) |  |  |
| `performed_by` | bigint | NOT NULL, FK → `users` |  |
| `performed_at` | timestamptz | NOT NULL; `default now()` |  |

Index: `(product_id, performed_at)` · Index: `(ref_type, ref_id)` · Index: `(from_location_id)` · Index: `(to_location_id)`

#### `product_abc`

Phân loại ABC theo tần suất soạn hàng của từng sản phẩm trong từng kho; job hằng đêm tính lại, quản lý được ghi đè.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `abc_class` | char(1) | NOT NULL | A, B, C — kết quả tính gần nhất |
| `override_class` | char(1) |  | A, B, C — quản lý ghi đè, ưu tiên hơn abc_class |
| `pick_lines` | integer | NOT NULL; `default 0` | Số dòng soạn trong kỳ |
| `pick_qty` | numeric(18,3) | NOT NULL; `default 0` | Tổng số lượng soạn trong kỳ (đơn vị gốc) |
| `cumulative_percent` | numeric(7,3) | NOT NULL; `default 0` | Tỷ trọng cộng dồn khi xếp hạng giảm dần |
| `calculated_at` | timestamptz | NOT NULL |  |

Duy nhất: `(warehouse_id, product_id)`

#### `pick_faces`

Vị trí cố định (pick face / home location) của sản phẩm: chiến lược cất hàng FIXED_LOCATION ưu tiên các vị trí này; min, max dùng cho bổ sung hàng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` |  |
| `min_qty` | numeric(18,3) |  | Dưới mức này thì sinh tác vụ bổ sung hàng (đơn vị gốc) |
| `max_qty` | numeric(18,3) |  | Sức chứa tối đa của vị trí cho sản phẩm này (đơn vị gốc) |
| `priority` | integer | NOT NULL; `default 1` | Nhiều vị trí cố định: số nhỏ dùng trước |

Duy nhất: `(location_id, product_id)` · Index: `(product_id)`

#### `putaway_rules`

Luật cất hàng (putaway strategy): xét theo seq tăng dần, luật đầu tiên khớp điều kiện cho danh sách vị trí gợi ý; luật sau dùng khi luật trước không còn chỗ.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `seq` | integer | NOT NULL | Thứ tự xét, nhỏ trước |
| `name` | varchar(100) | NOT NULL |  |
| `product_id` | bigint | FK → `products` | Điều kiện: đúng sản phẩm (NULL = mọi sản phẩm) |
| `category_id` | bigint | FK → `categories` | Điều kiện: thuộc danh mục hoặc danh mục con |
| `abc_class` | char(1) |  | A, B, C — điều kiện theo phân loại ABC |
| `stock_status` | varchar(20) |  | Điều kiện: AVAILABLE, QUARANTINE, DAMAGED, HOLD (NULL = mọi trạng thái) |
| `target_zone_id` | bigint | FK → `zones` | Chỉ tìm trong khu này (NULL = mọi khu hợp với trạng thái hàng) |
| `method` | varchar(20) | NOT NULL | FIXED_LOCATION, CONSOLIDATE, EMPTY_LOCATION, NEXT_AVAILABLE, ABC_SLOTTING |
| `max_fill_percent` | integer |  | Không lấp vị trí quá % sức chứa (NULL = 100) |
| `allow_mixed_products` | boolean |  | NULL = theo cài đặt kho |
| `allow_mixed_lots` | boolean |  | NULL = theo cài đặt kho |
| `is_active` | boolean | NOT NULL; `default true` |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(warehouse_id)`

#### `cycle_counts`

Phiếu kiểm kê: toàn bộ, xoay vòng hoặc đột xuất.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `count_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `owner_id` | bigint | FK → `owners` | Chỉ đếm hàng của chủ hàng này; NULL là mọi chủ hàng |
| `count_type` | varchar(20) | NOT NULL | FULL, CYCLE, SPOT |
| `blind` | boolean | NOT NULL; `default true` | Kiểm mù: không hiện số trên hệ thống |
| `status` | varchar(20) | NOT NULL; `default 'DRAFT'` | DRAFT, IN_PROGRESS, REVIEW, COMPLETED, CANCELLED |
| `zone_id` | bigint | FK → `zones` | Phạm vi: chỉ một khu |
| `location_id` | bigint | FK → `locations` | Phạm vi: một vị trí (kiểm đột xuất) |
| `product_id` | bigint | FK → `products` | Phạm vi: một sản phẩm |
| `abc_class` | char(1) |  | A, B, C — phạm vi kiểm xoay vòng theo nhóm ABC |
| `max_locations` | integer |  | Kiểm xoay vòng: số vị trí tối đa, ưu tiên vị trí lâu chưa kiểm nhất |
| `scheduled_date` | date |  |  |
| `started_at` | timestamptz |  | Thời điểm chụp số tồn |
| `completed_at` | timestamptz |  |  |
| `note` | text |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `cycle_count_lines`

Dòng kiểm kê theo vị trí, sản phẩm và lô.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `cycle_count_id` | bigint | NOT NULL, FK → `cycle_counts` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `system_qty` | numeric(18,3) | NOT NULL | Chụp lại số tồn lúc bắt đầu kiểm |
| `counted_qty` | numeric(18,3) |  |  |
| `diff_qty` | numeric(18,3) |  | counted − system |
| `status` | varchar(20) | NOT NULL; `default 'PENDING'` | PENDING, COUNTED, RECOUNT |
| `recount_no` | integer | NOT NULL; `default 0` | Số lần đã đếm lại |
| `counted_by` | bigint | FK → `users` |  |
| `counted_at` | timestamptz |  |  |

Index: `(cycle_count_id)` · Index: `(location_id)`

#### `cycle_count_serials`

Serial quét được khi kiểm kê sản phẩm quản lý serial; số đếm của dòng là số serial.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `cycle_count_id` | bigint | NOT NULL, FK → `cycle_counts` |  |
| `line_id` | bigint | NOT NULL, FK → `cycle_count_lines` | Dòng kiểm kê (vị trí, sản phẩm, lô) nơi quét |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `serial_no` | varchar(64) | NOT NULL |  |
| `serial_id` | bigint | FK → `serial_numbers` | Trống là serial hệ thống chưa biết |
| `found_status` | varchar(20) |  | Trạng thái serial trên hệ thống lúc quét; khác IN_STOCK là bất thường |
| `found_warehouse_id` | bigint | FK → `warehouses` |  |
| `lpn_id` | bigint | FK → `lpns` | Quét khi đếm nội dung một pallet |

Duy nhất: `(cycle_count_id, product_id, serial_no)` · Index: `(line_id)`

#### `cycle_count_lpns`

Pallet (LPN) quét được khi kiểm kê: ở đâu, đủ như nhãn hay đếm lại từng mã.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `cycle_count_id` | bigint | NOT NULL, FK → `cycle_counts` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` | Vị trí nơi quét thấy pallet |
| `lpn_id` | bigint | NOT NULL, FK → `lpns` |  |
| `book_location_id` | bigint | FK → `locations` | Vị trí trên sổ lúc quét |
| `book_status` | varchar(20) | NOT NULL | Trạng thái LPN lúc quét |
| `intact` | boolean | NOT NULL | Xác nhận nguyên pallet như nhãn, không mở ra đếm |
| `matches` | boolean | NOT NULL | Nội dung đếm được trùng nội dung trên sổ lúc quét |
| `book_contents` | jsonb | NOT NULL | Nội dung trên sổ lúc quét: [{productId, lotId, qty}] |
| `counted` | jsonb | NOT NULL | Nội dung đếm được: [{productId, lotId, qty}] |
| `counted_by` | bigint | FK → `users` |  |
| `counted_at` | timestamptz | NOT NULL |  |

Duy nhất: `(cycle_count_id, lpn_id)`

#### `stock_adjustments`

Phiếu điều chỉnh tồn; cần duyệt trước khi ghi sổ.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `adj_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng; mọi dòng là sản phẩm của chủ hàng này |
| `reason_code` | varchar(30) | NOT NULL | COUNT_DIFF, DAMAGE, LOSS, FOUND, EXPIRED, DATA_ERROR — lý do điều chỉnh |
| `cycle_count_id` | bigint | FK → `cycle_counts` | Nếu phát sinh từ kiểm kê |
| `status` | varchar(20) | NOT NULL; `default 'DRAFT'` | DRAFT, PENDING_APPROVAL, APPROVED, REJECTED |
| `approved_by` | bigint | FK → `users` |  |
| `approved_at` | timestamptz |  |  |
| `reject_reason` | varchar(255) |  | Lý do từ chối |
| `note` | text |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `stock_adjustment_lines`

Dòng điều chỉnh.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `adjustment_id` | bigint | NOT NULL, FK → `stock_adjustments` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `status` | varchar(20) | NOT NULL; `default 'AVAILABLE'` | Trạng thái tồn bị điều chỉnh |
| `qty_before` | numeric(18,3) | NOT NULL |  |
| `qty_after` | numeric(18,3) | NOT NULL |  |
| `qty_diff` | numeric(18,3) | NOT NULL | Dương: ADJUST_IN, âm: ADJUST_OUT |

Index: `(adjustment_id)`

#### `transfer_orders`

Phiếu chuyển kho: xác nhận thì sinh đơn xuất ở kho đi; xuất giao thì sinh phiếu nhập ở kho đến theo đúng lô đã xuất.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `transfer_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `from_warehouse_id` | bigint | NOT NULL, FK → `warehouses` | Kho đi |
| `to_warehouse_id` | bigint | NOT NULL, FK → `warehouses` | Kho đến, khác kho đi |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng; mọi dòng là sản phẩm của chủ hàng này |
| `outbound_order_id` | bigint | FK → `outbound_orders` | Đơn xuất (loại TRANSFER) ở kho đi, sinh khi xác nhận |
| `inbound_order_id` | bigint | FK → `inbound_orders` | Phiếu nhập (loại TRANSFER) ở kho đến, sinh khi xuất giao |
| `status` | varchar(20) | NOT NULL; `default 'DRAFT'` | DRAFT, CONFIRMED, IN_TRANSIT, COMPLETED, CANCELLED |
| `required_date` | date |  | Ngày cần hàng ở kho đến |
| `shipped_at` | timestamptz |  |  |
| `received_at` | timestamptz |  |  |
| `note` | text |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(from_warehouse_id, status)` · Index: `(to_warehouse_id, status)`

#### `transfer_order_lines`

Dòng hàng chuyển kho.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `transfer_order_id` | bigint | NOT NULL, FK → `transfer_orders` |  |
| `line_no` | integer | NOT NULL |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `uom_id` | bigint | NOT NULL, FK → `uoms` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` | Số lượng theo đơn vị trên chứng từ |

Duy nhất: `(transfer_order_id, line_no)`

#### `lpns`

Pallet hoặc thùng có mã LPN (license plate): di chuyển cả khối bằng một lần quét.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `lpn_no` | varchar(30) | NOT NULL, UNIQUE | Mã in trên nhãn, LP-yyyyMMdd-nnnn |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `location_id` | bigint | FK → `locations` | Vị trí đang đặt; NULL khi chưa dùng hoặc đã rỗng |
| `sscc` | varchar(18) |  | Mã SSCC-18 (GS1), sinh khi cấu hình có mã doanh nghiệp GS1; duy nhất |
| `status` | varchar(20) | NOT NULL | NEW (đã in nhãn, chưa dùng), ACTIVE (đang chứa hàng), EMPTY, SHIPPED (đã giao nguyên pallet) |
| `outbound_order_id` | bigint | FK → `outbound_orders` | Đơn xuất đã lấy nguyên pallet này (mục 8.26) |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(warehouse_id, status)` · Index: `(location_id)`

#### `lpn_contents`

Hàng trong một LPN theo sản phẩm, lô; là lớp theo dõi bên trên tồn theo vị trí.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `lpn_id` | bigint | NOT NULL, FK → `lpns` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` | Theo đơn vị cơ sở |

Duy nhất: `(lpn_id, product_id, lot_id)` · Index: `(product_id)`

#### `serial_numbers`

Số serial của từng đơn vị hàng (sản phẩm bật track_serial): ghi nhận khi nhận, đóng gói, giao và trả.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `serial_no` | varchar(64) | NOT NULL | Viết hoa, bỏ khoảng trắng hai đầu |
| `status` | varchar(20) | NOT NULL | IN_STOCK, PICKED, PACKED, SHIPPED, IN_RETURN, SCRAPPED, RETURNED_TO_VENDOR, MISSING |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` | Kho đang giữ, hoặc kho đã giao đi |
| `lot_id` | bigint | FK → `lots` |  |
| `receipt_line_id` | bigint | FK → `receipt_lines` | Lần nhận gần nhất |
| `package_id` | bigint | FK → `packages` | Thùng đang chứa hoặc đã giao |
| `outbound_order_line_id` | bigint | FK → `outbound_order_lines` | Dòng đơn đã soạn, đã đóng gói hoặc đã giao |
| `return_order_line_id` | bigint | FK → `return_order_lines` | Lần trả gần nhất |
| `return_line_result_id` | bigint | FK → `return_line_results` | Kết quả kiểm tra hàng trả áp cho serial này |
| `received_at` | timestamptz |  | Lần nhận gần nhất |
| `shipped_at` | timestamptz |  | Lần giao gần nhất |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Duy nhất: `(product_id, serial_no)` · Index: `(status, warehouse_id)` · Index: `(outbound_order_line_id)` · Index: `(package_id)` · Index: `(receipt_line_id)` · Index: `(return_order_line_id)`

#### `serial_events`

Nhật ký từng serial (nhận, đóng gói, giao, trả…); chỉ INSERT.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `serial_id` | bigint | NOT NULL, FK → `serial_numbers` |  |
| `event` | varchar(20) | NOT NULL | RECEIVED, RECEIPT_REVERSED, PICKED, UNPICKED, PACKED, UNPACKED, SHIPPED, RETURNED, RETURN_REVERSED, RESTOCKED, SCRAPPED, RETURNED_TO_VENDOR, COUNT_FOUND, COUNT_MISSING |
| `from_status` | varchar(20) |  | Trạng thái trước sự kiện |
| `to_status` | varchar(20) |  | Trạng thái sau sự kiện |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `ref_type` | varchar(30) |  | RECEIPT, TASK, PACKAGE, SHIPMENT, RETURN_ORDER, OUTBOUND_ORDER, CYCLE_COUNT |
| `ref_id` | bigint |  |  |
| `ref_no` | varchar(30) |  | Số chứng từ để hiển thị |

Index: `(serial_id)`

### 6.7. Xuất kho (8 bảng)

#### `waves`

Đợt soạn hàng gom nhiều đơn.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `wave_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `status` | varchar(20) | NOT NULL; `default 'PLANNED'` | PLANNED, RELEASED, COMPLETED, CANCELLED |
| `pick_method` | varchar(20) | NOT NULL; `default 'DISCRETE'` | DISCRETE, BATCH, CLUSTER — soạn từng đơn, soạn gộp rồi chia, hoặc soạn theo cụm vào xe nhiều ngăn (mục 8.29) |
| `released_at` | timestamptz |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `outbound_orders`

Đơn xuất kho (SO).

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `order_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `owner_id` | bigint | NOT NULL, FK → `owners` | Chủ hàng; mọi dòng là sản phẩm của chủ hàng này |
| `customer_id` | bigint | FK → `partners` |  |
| `carrier_id` | bigint | FK → `partners` |  |
| `wave_id` | bigint | FK → `waves` |  |
| `sort_slot` | integer |  | Ô chia hàng của đơn trong đợt soạn gộp (1, 2, …) |
| `order_type` | varchar(20) | NOT NULL; `default 'SALES'` | SALES, TRANSFER, RETURN_TO_VENDOR |
| `external_ref` | varchar(64) |  | Mã đơn trên sàn hoặc ERP |
| `priority` | smallint | NOT NULL; `default 5` | 1 là gấp nhất |
| `required_date` | date |  |  |
| `ship_to_name` | varchar(150) |  |  |
| `ship_to_phone` | varchar(20) |  |  |
| `ship_to_address` | text |  |  |
| `note` | text |  |  |
| `status` | varchar(20) | NOT NULL; `default 'DRAFT'` | DRAFT, CONFIRMED, ALLOCATED, PICKING, PICKED, PACKED, SHIPPED, CANCELLED |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(status, required_date)` · Index: `(wave_id)`

#### `outbound_order_lines`

Dòng hàng của đơn xuất, theo dõi số lượng qua từng bước.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `outbound_order_id` | bigint | NOT NULL, FK → `outbound_orders` |  |
| `line_no` | integer | NOT NULL |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `uom_id` | bigint | NOT NULL, FK → `uoms` |  |
| `ordered_qty` | numeric(18,3) | NOT NULL |  |
| `allocated_qty` | numeric(18,3) | NOT NULL; `default 0` |  |
| `picked_qty` | numeric(18,3) | NOT NULL; `default 0` |  |
| `sorted_qty` | numeric(18,3) | NOT NULL; `default 0` | Số đã chia vào ô của đơn (đợt soạn gộp) |
| `shipped_qty` | numeric(18,3) | NOT NULL; `default 0` |  |
| `short_qty` | numeric(18,3) | NOT NULL; `default 0` | Số không giao được (thiếu hàng khi soạn hoặc giao một phần) |

Duy nhất: `(outbound_order_id, line_no)`

#### `reservations`

Giữ tồn: dòng đơn xuất nào đang giữ bao nhiêu ở dòng tồn nào.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `outbound_order_line_id` | bigint | NOT NULL, FK → `outbound_order_lines` |  |
| `inventory_balance_id` | bigint | NOT NULL, FK → `inventory_balances` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `location_id` | bigint | NOT NULL, FK → `locations` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` |  |
| `status` | varchar(20) | NOT NULL; `default 'ACTIVE'` | ACTIVE, PICKED, SHIPPED, RELEASED |

Index: `(outbound_order_line_id)` · Index: `(inventory_balance_id)` · Index: `(status)`

#### `allocation_rules`

Luật phân bổ (allocation strategy): luật đầu tiên (theo seq) khớp khách hàng, sản phẩm, danh mục, loại đơn quyết định cách xoay vòng lô, ngưỡng hạn dùng và thứ tự chọn vị trí.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `seq` | integer | NOT NULL | Thứ tự xét, nhỏ trước |
| `name` | varchar(100) | NOT NULL |  |
| `customer_id` | bigint | FK → `partners` | Điều kiện: đúng khách hàng |
| `product_id` | bigint | FK → `products` | Điều kiện: đúng sản phẩm |
| `category_id` | bigint | FK → `categories` | Điều kiện: thuộc danh mục hoặc danh mục con |
| `order_type` | varchar(20) |  | SALES, TRANSFER, RETURN_TO_VENDOR — điều kiện theo loại đơn |
| `rotation` | varchar(10) | NOT NULL | FEFO, FIFO, LIFO |
| `location_order` | varchar(20) | NOT NULL; `default 'PICK_FACE_FIRST'` | PICK_FACE_FIRST, FEWEST_PICKS, CLEAN_UP, WALK_PATH |
| `source_zone_id` | bigint | FK → `zones` | Chỉ lấy hàng từ khu này |
| `min_shelf_life_days` | integer |  | Hạn dùng còn lại tối thiểu (ngày); NULL = theo cài đặt |
| `min_shelf_life_percent` | integer |  | Hạn dùng còn lại tối thiểu theo % hạn dùng của sản phẩm |
| `single_lot` | boolean | NOT NULL; `default false` | Mỗi dòng đơn chỉ lấy từ một lô |
| `is_active` | boolean | NOT NULL; `default true` |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(warehouse_id)`

#### `shipments`

Chuyến giao cho đơn vị vận chuyển.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `shipment_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `carrier_id` | bigint | FK → `partners` |  |
| `tracking_no` | varchar(100) |  | Mã vận đơn |
| `status` | varchar(20) | NOT NULL; `default 'PACKING'` | PACKING, READY, SHIPPED, DELIVERED |
| `shipped_by` | bigint | FK → `users` |  |
| `shipped_at` | timestamptz |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `packages`

Thùng đã đóng gói.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `package_no` | varchar(40) | NOT NULL, UNIQUE | Mã thùng / SSCC |
| `shipment_id` | bigint | FK → `shipments` | Gán khi xếp lên chuyến |
| `outbound_order_id` | bigint | NOT NULL, FK → `outbound_orders` |  |
| `lpn_id` | bigint | FK → `lpns` | Kiện là một pallet giao nguyên (mục 8.26) |
| `weight_kg` | numeric(10,3) |  |  |
| `packed_by` | bigint | FK → `users` |  |
| `packed_at` | timestamptz |  |  |

Index: `(outbound_order_id)` · Index: `(shipment_id)`

#### `package_items`

Hàng nằm trong từng thùng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `package_id` | bigint | NOT NULL, FK → `packages` |  |
| `outbound_order_line_id` | bigint | NOT NULL, FK → `outbound_order_lines` |  |
| `product_id` | bigint | NOT NULL, FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `qty` | numeric(18,3) | NOT NULL; `check (qty > 0)` |  |

Index: `(package_id)`

### 6.8. Tác vụ & hệ thống (18 bảng)

#### `tasks`

Hàng đợi công việc cho nhân viên kho, dùng trên màn hình PDA.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `task_no` | varchar(30) | NOT NULL, UNIQUE |  |
| `warehouse_id` | bigint | NOT NULL, FK → `warehouses` |  |
| `task_type` | varchar(20) | NOT NULL | PUTAWAY, PICK, MOVE, REPLENISH, COUNT |
| `status` | varchar(20) | NOT NULL; `default 'PENDING'` | PENDING, ASSIGNED, IN_PROGRESS, DONE, CANCELLED |
| `priority` | smallint | NOT NULL; `default 5` |  |
| `product_id` | bigint | FK → `products` |  |
| `lot_id` | bigint | FK → `lots` |  |
| `from_location_id` | bigint | FK → `locations` |  |
| `to_location_id` | bigint | FK → `locations` | Vị trí gợi ý (putaway) hoặc khu đóng gói |
| `qty` | numeric(18,3) | NOT NULL |  |
| `done_qty` | numeric(18,3) | NOT NULL; `default 0` |  |
| `reservation_id` | bigint | FK → `reservations` | Với task PICK |
| `parent_task_id` | bigint | FK → `tasks` | Tác vụ soạn gộp chứa tác vụ này; tác vụ con không giao riêng |
| `lpn_id` | bigint | FK → `lpns` | Tác vụ cất hàng của một LPN: quét LPN thì làm cùng lúc mọi tác vụ của nó |
| `ref_type` | varchar(30) |  | RECEIPT, OUTBOUND, WAVE, COUNT |
| `ref_id` | bigint |  |  |
| `assigned_to` | bigint | FK → `users` |  |
| `started_at` | timestamptz |  |  |
| `completed_at` | timestamptz |  |  |
| `stock_status` | varchar(20) |  | AVAILABLE, QUARANTINE, DAMAGED, HOLD — trạng thái tồn của hàng cần chuyển |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(warehouse_id, status, task_type)` · Index: `(assigned_to, status)` · Index: `(ref_type, ref_id)` · Index: `(reservation_id)` · Index: `(parent_task_id)` · Index: `(lpn_id)`

#### `users`

Tài khoản người dùng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `username` | varchar(50) | NOT NULL, UNIQUE |  |
| `password_hash` | varchar(255) | NOT NULL | BCrypt |
| `full_name` | varchar(150) | NOT NULL |  |
| `email` | varchar(150) | UNIQUE |  |
| `phone` | varchar(20) |  |  |
| `status` | varchar(20) | NOT NULL; `default 'ACTIVE'` | ACTIVE, LOCKED |
| `locale` | varchar(5) | NOT NULL; `default 'vi'` | Ngôn ngữ giao diện: vi, en |
| `last_login_at` | timestamptz |  |  |
| `failed_login_count` | integer | NOT NULL; `default 0` | Số lần sai mật khẩu liên tiếp; đạt auth.maxFailedLogins thì khóa |
| `must_change_password` | boolean | NOT NULL; `default false` | Bắt đổi mật khẩu ở lần đăng nhập tới (tài khoản mới, mật khẩu vừa đặt lại) |
| `password_changed_at` | timestamptz |  |  |
| `tokens_revoked_at` | timestamptz |  | Token cấp trước thời điểm này bị từ chối (khóa, đặt lại mật khẩu, đổi vai trò hoặc kho) |
| `pin_hash` | varchar(255) |  | BCrypt của mã PIN mở khóa PDA (4–6 số); trống là chưa đặt PIN, PDA để lâu sẽ tự đăng xuất |
| `pin_set_at` | timestamptz |  |  |
| `is_service` | boolean | NOT NULL; `default false` | Tài khoản dịch vụ của một API client: không đăng nhập được, không hiện trong quản trị người dùng |
| `owner_id` | bigint | FK → `owners` | Tài khoản chủ hàng (mục 8.33): chỉ dùng cổng chủ hàng, chỉ thấy dữ liệu của chủ hàng này; NULL là nhân viên kho |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `api_clients`

Hệ thống bên ngoài (ERP, sàn TMĐT, đơn vị vận chuyển) gọi API tích hợp bằng API key. Mỗi client có một tài khoản dịch vụ trong users; kho được phép lấy từ user_warehouses của tài khoản đó.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(30) | NOT NULL, UNIQUE | Mã client, ví dụ ERP, SHOPEE |
| `name` | varchar(150) | NOT NULL |  |
| `user_id` | bigint | NOT NULL, UNIQUE, FK → `users` | Tài khoản dịch vụ (is_service = true): người tạo chứng từ và người thao tác trong nhật ký |
| `owner_id` | bigint | FK → `owners` | Chủ hàng của client: đơn và tồn chỉ của chủ hàng này; NULL là client của kho, phải ghi chủ hàng trong từng đơn |
| `key_prefix` | varchar(16) | NOT NULL | Phần đầu của key để nhận ra trên màn hình, ví dụ wms_7KQ2M4XA |
| `key_hash` | char(64) | NOT NULL, UNIQUE | SHA-256 của cả key; key gốc chỉ hiện một lần khi tạo hoặc đổi |
| `scopes` | varchar(200) | NOT NULL | Danh sách quyền, cách nhau bằng dấu phẩy: inbound:write, outbound:write, inventory:read |
| `is_active` | boolean | NOT NULL; `default true` |  |
| `rate_limit_per_minute` | integer |  | Số lần gọi tối đa mỗi phút; để trống là theo cấu hình integration.rateLimitPerMinute |
| `expires_at` | timestamptz |  | Hết hạn key, để trống là không hết hạn |
| `last_used_at` | timestamptz |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `webhooks`

Địa chỉ nhận sự kiện của một API client; nội dung ký HMAC-SHA256 bằng secret riêng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `client_id` | bigint | NOT NULL, FK → `api_clients` | Chỉ nhận sự kiện của các kho mà client được phép |
| `url` | varchar(500) | NOT NULL | HTTPS |
| `events` | varchar(200) | NOT NULL | inbound.received, outbound.shipped, outbound.cancelled, inventory.changed — cách nhau bằng dấu phẩy |
| `secret` | varchar(80) | NOT NULL | Khóa ký; phải giữ bản gốc để ký nên lưu nguyên, chỉ trả ra khi tạo hoặc đổi |
| `description` | varchar(255) |  |  |
| `is_active` | boolean | NOT NULL; `default true` |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

Index: `(client_id)`

#### `webhook_deliveries`

Hàng đợi gửi webhook (outbox): ghi trong cùng giao dịch với sự kiện, job gửi và thử lại.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `webhook_id` | bigint | NOT NULL, FK → `webhooks` |  |
| `event` | varchar(40) | NOT NULL | Tên sự kiện; ping khi bấm gửi thử |
| `event_id` | uuid | NOT NULL | Mã sự kiện, giống nhau ở mọi lần thử; bên nhận dùng để bỏ trùng |
| `warehouse_id` | bigint | FK → `warehouses` |  |
| `payload` | jsonb | NOT NULL | Nội dung gửi đi |
| `status` | varchar(20) | NOT NULL; `default 'PENDING'` | PENDING, SUCCEEDED, FAILED (sẽ thử lại), DEAD (hết lượt thử) |
| `attempts` | integer | NOT NULL; `default 0` | Số lần đã gửi |
| `next_attempt_at` | timestamptz | NOT NULL; `default now()` | Lần gửi tới |
| `last_attempt_at` | timestamptz |  |  |
| `response_code` | integer |  | Mã HTTP của lần gửi cuối |
| `last_error` | varchar(500) |  |  |

Index: `(status, next_attempt_at)` · Index: `(webhook_id, id)`

#### `notifications`

Thông báo riêng cho từng người dùng (chuông trên thanh trên cùng); đẩy qua WebSocket khi tạo.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `user_id` | bigint | NOT NULL, FK → `users` | Người nhận |
| `warehouse_id` | bigint | FK → `warehouses` | Kho liên quan, nếu có |
| `code` | varchar(50) | NOT NULL | TASK_ASSIGNED, ADJUSTMENT_PENDING, ADJUSTMENT_APPROVED, ADJUSTMENT_REJECTED, TRANSFER_IN_TRANSIT, STOCK_ALERTS — frontend dịch theo ngôn ngữ đang chọn |
| `params` | jsonb |  | Tham số của thông báo (số chứng từ, lý do…) |
| `link` | varchar(255) |  | Đường dẫn trên web để mở chứng từ |
| `read_at` | timestamptz |  |  |

Index: `(user_id, read_at)`

#### `push_subscriptions`

Thiết bị nhận thông báo đẩy (Web Push) của người dùng: mỗi trình duyệt hoặc PDA đã bật thông báo là một dòng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `user_id` | bigint | NOT NULL, FK → `users` |  |
| `endpoint` | varchar(1000) | NOT NULL, UNIQUE | Địa chỉ dịch vụ đẩy của trình duyệt (FCM, Mozilla, Microsoft, Apple) |
| `p256dh` | varchar(200) | NOT NULL | Khóa công khai của trình duyệt để mã hóa nội dung |
| `auth` | varchar(100) | NOT NULL | Bí mật xác thực của trình duyệt |
| `codes` | varchar(300) |  | Mã thông báo gửi tới máy này, cách nhau bằng dấu phẩy; trống là tất cả |
| `user_agent` | varchar(255) |  | Tên trình duyệt, máy, để người dùng nhận ra |
| `last_success_at` | timestamptz |  |  |
| `failure_count` | integer | NOT NULL; `default 0` | Số lần gửi lỗi liên tiếp; dịch vụ đẩy báo đăng ký hết hạn (404, 410) thì xóa dòng |

Index: `(user_id)`

#### `push_vapid_keys`

Cặp khóa VAPID của server ký mọi thông báo đẩy; tạo một lần (hoặc lấy từ cấu hình). Đổi khóa thì mọi đăng ký cũ hết dùng được.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `public_key` | varchar(100) | NOT NULL | Khóa công khai P-256 (base64url, 65 byte) |
| `private_key` | varchar(100) | NOT NULL | Khóa bí mật (base64url, 32 byte) |

#### `scheduled_locks`

Khóa job định kỳ: khi chạy nhiều backend, mỗi job theo giờ chỉ chạy trên một máy (mục 8.30). Không có cột audit.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `name` | varchar(80) | PK | Tên job: abc, stockAlerts, refreshTokenCleanUp, webhookCleanUp |
| `locked_until` | timestamptz | NOT NULL | Máy khác không chạy job này trước thời điểm này |
| `locked_at` | timestamptz | NOT NULL | Lúc máy giữ khóa bắt đầu chạy |
| `locked_by` | varchar(160) | NOT NULL | Máy đang hoặc vừa chạy (tiến trình, mã ngẫu nhiên) |

#### `refresh_tokens`

Refresh token của từng phiên đăng nhập; chỉ lưu mã băm, xoay vòng mỗi lần làm mới.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `user_id` | bigint | NOT NULL, FK → `users` |  |
| `token_hash` | char(64) | NOT NULL, UNIQUE | SHA-256 của token; token gốc chỉ nằm trong cookie HttpOnly |
| `family_id` | uuid | NOT NULL | Chuỗi token sinh ra từ một lần đăng nhập; dùng lại token cũ thì thu hồi cả chuỗi |
| `client` | varchar(10) | NOT NULL; `default 'WEB'` | WEB, PDA — quyết định thời hạn |
| `expires_at` | timestamptz | NOT NULL |  |
| `last_used_at` | timestamptz |  |  |
| `revoked_at` | timestamptz |  |  |
| `revoke_reason` | varchar(20) |  | ROTATED, LOGOUT, REUSE, REVOKED, PIN_FAILED |
| `locked_at` | timestamptz |  | Phiên đang khóa (PDA để lâu hoặc bấm khóa): từ chối làm mới cho tới khi mở bằng PIN |
| `pin_failures` | smallint | NOT NULL; `default 0` | Số lần nhập sai PIN liên tiếp của phiên; đạt auth.maxPinAttempts thì thu hồi phiên |
| `user_agent` | varchar(255) |  |  |
| `ip` | varchar(45) |  |  |

Index: `(user_id)` · Index: `(family_id)`

#### `roles`

Vai trò.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(50) | NOT NULL, UNIQUE | ADMIN, WH_MANAGER, STOREKEEPER, PICKER, ACCOUNTANT |
| `name` | varchar(100) | NOT NULL |  |
| `description` | varchar(255) |  |  |
| `version` | bigint | NOT NULL; `default 0` | @Version (optimistic lock) |

#### `permissions`

Quyền chi tiết, kiểm tra bằng @PreAuthorize.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `code` | varchar(100) | NOT NULL, UNIQUE | Ví dụ INBOUND_RECEIVE, STOCK_ADJUST_APPROVE |
| `name` | varchar(150) | NOT NULL |  |
| `module` | varchar(50) | NOT NULL |  |

#### `role_permissions`

Vai trò có những quyền nào.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `role_id` | bigint | PK, FK → `roles` |  |
| `permission_id` | bigint | PK, FK → `permissions` |  |

#### `user_roles`

Người dùng có những vai trò nào.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `user_id` | bigint | PK, FK → `users` |  |
| `role_id` | bigint | PK, FK → `roles` |  |

#### `user_warehouses`

Người dùng được thao tác ở kho nào.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `user_id` | bigint | PK, FK → `users` |  |
| `warehouse_id` | bigint | PK, FK → `warehouses` |  |

#### `settings`

Cấu hình hệ thống; dòng có warehouse_id ghi đè giá trị chung cho một kho, dòng có owner_id ghi đè cho một chủ hàng.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `setting_key` | varchar(100) | NOT NULL | Ví dụ inbound.overReceiptPercent (danh sách ở mục 8.13) |
| `warehouse_id` | bigint | FK → `warehouses` | NULL là giá trị chung |
| `owner_id` | bigint | FK → `owners` | Dòng riêng của một chủ hàng (mục 8.32); NULL là giá trị của kho hoặc chung |
| `value` | jsonb | NOT NULL |  |
| `description` | varchar(255) |  |  |

Duy nhất: `(setting_key, warehouse_id, owner_id)` NULLS NOT DISTINCT

#### `document_sequences`

Bộ đếm sinh số chứng từ theo tiền tố và ngày.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `prefix` | varchar(10) | PK | PN, PX, NH, KK, DC, TS, DS, GH, TH, GD |
| `seq_date` | date | PK |  |
| `last_value` | integer | NOT NULL; `default 0` |  |

#### `audit_logs`

Nhật ký thao tác: ai làm gì, lúc nào.

| Cột | Kiểu | Ràng buộc | Ghi chú |
|---|---|---|---|
| `id` | bigint | PK |  |
| `user_id` | bigint | FK → `users` |  |
| `action` | varchar(50) | NOT NULL | CREATE, UPDATE, DELETE, APPROVE, LOGIN… |
| `entity_type` | varchar(50) | NOT NULL |  |
| `entity_id` | bigint |  |  |
| `old_value` | jsonb |  |  |
| `new_value` | jsonb |  |  |
| `ip_address` | varchar(45) |  |  |

Index: `(entity_type, entity_id)` · Index: `(user_id)` · Index: `(created_at desc)`

---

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

---

## 8. Quy tắc nghiệp vụ

Mục này mô tả cách hệ thống ra quyết định ở những chỗ dễ sai nhất. Các giá trị trong ngoặc nhọn như `{inbound.overReceiptPercent}` là khóa cấu hình trong bảng `settings` (danh sách đầy đủ ở mục 8.13). Mã giả viết theo phong cách Java; comment trong mã viết bằng tiếng Anh.

### 8.1. Nguyên tắc chung của InventoryService

`InventoryService` là **nơi duy nhất** được thay đổi `inventory_balances`. Mọi module khác gọi qua các hàm của nó.

| Nguyên tắc | Nội dung |
|---|---|
| Một transaction | Cập nhật tồn, ghi sổ giao dịch và cập nhật chứng từ nằm trong cùng một `@Transactional`. Lỗi ở bất kỳ bước nào thì hoàn tác toàn bộ |
| Khóa theo thứ tự cố định | Khi một thao tác chạm nhiều dòng tồn (chuyển vị trí, soạn hàng), khóa các dòng theo thứ tự `id` tăng dần bằng `PESSIMISTIC_WRITE`, để hai thao tác ngược chiều không gây deadlock |
| `@Version` là lớp bảo vệ thứ hai | Dòng tồn đã đọc (không khóa) trước đó trong cùng transaction mà bị người khác sửa thì Hibernate báo lệch version khi khóa. Lớp `TxRetry` chạy lại cả transaction tối đa 3 lần (cả khi PostgreSQL báo deadlock), rồi mới trả `409 VERSION_CONFLICT` |
| Tạo dòng tồn an toàn khi chạy song song | Dòng mới được tạo bằng `INSERT … ON CONFLICT DO NOTHING` trên ràng buộc `NULLS NOT DISTINCT`, nên hai người cùng nhận hàng vào một tổ hợp mới vẫn chỉ ra một dòng |
| Phạm vi kho | Mọi thao tác kiểm tra người dùng được gán vào kho (`user_warehouses`, ADMIN được mọi kho); sai thì `403 WAREHOUSE_FORBIDDEN`. Truy vấn tồn không ghi `warehouseId` thì chỉ trả các kho được gán |
| Không bao giờ âm | `qty_on_hand ≥ 0`, `qty_reserved ≥ 0` và `qty_reserved ≤ qty_on_hand`. Vi phạm thì trả `422 INSUFFICIENT_STOCK` |
| Tạo dòng tồn khi cần | Cộng tồn vào tổ hợp (vị trí, sản phẩm, lô, trạng thái) chưa có thì tạo dòng mới. Dòng về 0 vẫn giữ lại để truy vết; job dọn dẹp hằng tháng xóa dòng bằng 0 không còn tham chiếu |
| Một giao dịch cho mỗi biến động | Mỗi lần thay đổi `qty_on_hand` hoặc trạng thái tồn sinh đúng một dòng `inventory_transactions`. Giữ hoặc nhả tồn (`qty_reserved`) không ghi sổ |

```java
public interface InventoryService {

    /** Adds stock at a location (receiving, returns, positive adjustments). */
    InventoryTransaction receive(StockKey key, BigDecimal qty, DocRef ref);

    /** Moves stock between locations and/or statuses; reserved qty moves with it when requested. */
    InventoryTransaction move(StockKey from, StockKey to, BigDecimal qty, boolean carryReservation, TxnType type, DocRef ref);

    /** Removes stock from a location (shipping, negative adjustments, scrap). */
    InventoryTransaction issue(StockKey key, BigDecimal qty, boolean consumeReservation, TxnType type, DocRef ref);

    /** Reserves available stock on a specific balance row; no ledger entry. */
    void reserve(long balanceId, BigDecimal qty);

    /** Releases previously reserved stock; no ledger entry. */
    void release(long balanceId, BigDecimal qty);
}

// StockKey = (warehouseId, locationId, productId, lotId nullable, status)
// DocRef   = (refType, refId, refLineId, reasonCode)
```

### 8.2. Quy đổi đơn vị và làm tròn

1. Số lượng cơ sở = số lượng nhập × `conversion_factor` của đơn vị đã chọn (đơn vị cơ sở có hệ số 1).
2. Kết quả phải có **tối đa 3 chữ số thập phân**. Nếu nhiều hơn thì từ chối với `VALIDATION_ERROR`, **không tự làm tròn**.
3. Đơn vị đếm được (`PCS`, `BOX`, `CTN`…) phải cho ra số nguyên. Chỉ đơn vị đo lường (`KG`, `L`, `M`) mới được có phần thập phân.
4. Trên giao diện, số lượng luôn hiển thị theo cả hai đơn vị khi khác nhau, ví dụ "5 thùng (120 cái)".

### 8.3. Nhận hàng và QC

```mermaid
flowchart TD
  S["Scan barcode"] --> P{"Barcode matches<br/>a product?"}
  P -- "no" --> E1["BARCODE_NOT_FOUND"]
  P -- "yes" --> L{"Product on<br/>the order?"}
  L -- "no" --> E2["WRONG_PRODUCT"]
  L -- "yes" --> T{"track_lot / track_expiry<br/>data complete?"}
  T -- "missing" --> E3["LOT_REQUIRED /<br/>EXPIRY_REQUIRED"]
  T -- "complete" --> O{"Total received above<br/>expected?"}
  O -- "beyond tolerance" --> E4["OVER_RECEIPT"]
  O -- "within tolerance" --> SL{"Remaining shelf life ≥<br/>minShelfLifePercent?"}
  SL -- "no" --> Q["Receive as QUARANTINE<br/>+ warning"]
  SL -- "yes" --> QC{"requires_qc?"}
  QC -- "yes" --> Q
  QC -- "no" --> A["Receive as AVAILABLE"]
  Q --> R["Post RECEIPT,<br/>add to received_qty"]
  A --> R
```

| Quy tắc | Chi tiết |
|---|---|
| Ngưỡng nhận vượt | Cho phép tổng nhận tới `expected_qty × (1 + {inbound.overReceiptPercent}/100)`. Mặc định 0%: không được nhận vượt |
| Tìm dòng phiếu | Theo sản phẩm. Nếu phiếu có nhiều dòng cùng sản phẩm, ưu tiên dòng khớp số lô, sau đó dòng còn thiếu nhiều nhất |
| Lô | Tìm theo `(product_id, lot_no)`. Chưa có thì tạo mới. Đã có mà hạn dùng khác thì báo lỗi `LOT_EXPIRY_MISMATCH` (không ghi đè hạn dùng của lô cũ) |
| Hạn dùng tối thiểu khi nhận | Hạn còn lại / tổng hạn (`shelf_life_days`) phải ≥ `{inbound.minShelfLifePercent}` (mặc định 70%). Không đạt thì vẫn nhận nhưng vào `QUARANTINE` để quản lý quyết định |
| Hàng hỏng khi nhận | `damaged_qty` được nhận vào trạng thái `DAMAGED` tại khu hàng lỗi, không tính vào hàng khả dụng |
| Trạng thái phiếu | Dòng đầu tiên được nhận: `CONFIRMED` → `RECEIVING`. Mọi dòng đủ số: → `RECEIVED`. `close` khi còn thiếu: → `COMPLETED`, ghi nhận phần thiếu |
| QC | Đạt: `QUARANTINE` → `AVAILABLE`. Không đạt: → `DAMAGED`. Mỗi lần đổi ghi một giao dịch `STATUS_CHANGE`. Dòng có tác vụ cất hàng chưa xong thì phải xong tác vụ trước |
| Sản phẩm chỉ theo dõi hạn dùng | Không bắt nhập số lô: hệ thống tạo lô tên `EXP-yyyyMMdd` theo hạn dùng, vì tồn kho chỉ mang hạn dùng qua lô |
| Tác vụ cất hàng | Hoàn tất lần nhận sinh một tác vụ `PUTAWAY` cho mỗi dòng nhận và mỗi trạng thái tồn (phần tốt, phần hỏng), `ref_type = RECEIPT_LINE`; tác vụ mang `stock_status` để cất đúng khu. Tác vụ cuối cùng xong → phiếu `RECEIVED` → `COMPLETED` |

### 8.4. Gợi ý vị trí cất hàng (putaway)

Hệ thống trả về 3 vị trí gợi ý (PDA) hoặc 1 vị trí đích (tác vụ `PUTAWAY`). Nhân viên được cất vào vị trí khác, nhưng vị trí đó vẫn phải qua bước kiểm tra sức chứa.

**Chiến lược cất hàng (bảng `putaway_rules`).** Giống Manhattan, Blue Yonder hay SAP EWM, quản lý kho cấu hình *luật cất hàng* thay vì sửa code. Mỗi luật gồm:

| Phần | Cột | Ý nghĩa |
|---|---|---|
| Thứ tự | `seq` | Luật được thử theo `seq` tăng dần |
| Điều kiện | `product_id`, `category_id`, `abc_class`, `stock_status` | Để trống = mọi giá trị. Danh mục khớp cả danh mục con (cây danh mục) |
| Cách xử lý | `method`, `target_zone_id` | Phương pháp tìm vị trí, giới hạn trong một khu (tùy chọn) |
| Tùy chọn | `max_fill_percent`, `allow_mixed_products`, `allow_mixed_lots` | Ghi đè cài đặt kho cho riêng luật này; để trống = theo `settings` |

| Phương pháp | Vị trí được chọn | Thứ tự |
|---|---|---|
| `FIXED_LOCATION` | Vị trí cố định của sản phẩm (bảng `pick_faces`), không vượt `max_qty` | `priority` tăng dần |
| `CONSOLIDATE` | Vị trí đang chứa cùng sản phẩm | Cùng lô trước, rồi theo lộ trình |
| `EMPTY_LOCATION` | Vị trí trống | Theo lộ trình đi |
| `NEXT_AVAILABLE` | Vị trí bất kỳ còn đủ chỗ | Theo lộ trình đi |
| `ABC_SLOTTING` | Mọi vị trí hợp lệ | Bảng điểm và slotting ABC bên dưới |

Cách kết hợp: **mọi** luật khớp đều đóng góp vị trí theo thứ tự `seq`; luật sau đóng vai trò *tràn* (overflow) khi luật trước hết chỗ. Ví dụ: (10) nước suối → vị trí cố định; (20) gộp với hàng cùng mã, lấp tối đa 90%; (30) vị trí trống ở khu `STO`. Luật có `target_zone_id` không hợp với trạng thái hàng (ví dụ hàng `DAMAGED` vào khu `STORAGE`) bị từ chối khi lưu (`409 INVALID_STATE`). **Không có luật nào khớp** → dùng mặc định là bảng điểm bên dưới (tương đương một luật `ABC_SLOTTING` không điều kiện). Mỗi gợi ý trả về `rule` (tên luật đã tìm ra nó) cùng danh sách lý do.

Màn hình *Dữ liệu gốc → Chiến lược kho* có nút **Thử luật**: chọn sản phẩm, số lượng, trạng thái → xem các luật khớp và 10 vị trí sẽ được gợi ý.

```mermaid
flowchart LR
  A["Goods to put away<br/>(product, lot, qty, status)"] --> B{"Stock status?"}
  B -- "QUARANTINE / DAMAGED" --> Z["Only QUARANTINE /<br/>DAMAGE zones"]
  B -- "AVAILABLE" --> C["Candidates: STORAGE and<br/>PICKING zones, AVAILABLE bins"]
  C --> D["Drop bins without enough<br/>capacity (weight, volume)"]
  Z --> D
  D --> E["Score"]
  E --> F["Top 3 locations"]
```

**Bảng điểm** (cộng dồn, chọn điểm cao nhất):

| Điều kiện | Điểm |
|---|---|
| Vị trí đang chứa **cùng sản phẩm, cùng lô** | +100 |
| Vị trí đang chứa cùng sản phẩm, khác lô (chỉ khi `{putaway.allowMixedLots}` = true) | +60 |
| Vị trí trống | +40 |
| Vị trí đang chứa **sản phẩm khác** | loại, trừ khi `{putaway.allowMixedProducts}` = true (khi đó +10) |
| Vị trí thuộc khu `PICKING` và tồn khả dụng ở khu soạn hàng của sản phẩm đang dưới `min_stock` | +30 |
| Sau khi cất, vị trí được lấp đầy ≥ 80% (dùng chỗ hiệu quả) | +10 |
| Vị trí hợp nhóm ABC của sản phẩm (xem dưới) | +0…10 |

**Kiểm tra sức chứa:**

```text
// Pseudo-code: capacity check for one candidate location
incomingWeight = qtyBase * product.weightKg
incomingVolume = qtyBase * product.lengthCm * product.widthCm * product.heightCm / 1_000_000
currentWeight  = sum(balance.qtyOnHand * p.weightKg)  over balances at location
currentVolume  = sum(balance.qtyOnHand * p.volumeM3)  over balances at location
// Missing dimensions or missing location limits mean "no limit"
fits = (location.maxWeightKg == null || currentWeight + incomingWeight <= location.maxWeightKg)
    && (location.maxVolumeM3 == null || currentVolume + incomingVolume <= location.maxVolumeM3)
```

Cất vào vị trí không đủ sức chứa → `422 LOCATION_FULL`. Quản lý kho được phép bỏ qua cảnh báo này (cờ `force=true`, ghi vào audit log).

**Xếp chỗ theo phân loại ABC (slotting).** Giống các WMS thương mại, hàng bán chạy được để gần cửa xuất để giảm quãng đường soạn hàng.

1. **Tính nhóm** (bảng `product_abc`, job 01:30 hằng đêm hoặc nút *Tính lại ngay*): đếm lượt soạn của từng sản phẩm trong kho trong `{abc.periodDays}` ngày (mặc định 90), theo số dòng giao dịch `PICK` (`{abc.basis}` = `LINES`) hoặc theo số lượng (`QTY`). Xếp giảm dần, cộng dồn tỷ lệ. Tỷ lệ cộng dồn **trước** sản phẩm đó < `{abc.aPercent}` (80) → **A**; < `{abc.bPercent}` (95) → **B**; còn lại và sản phẩm không có lượt soạn → **C**.
2. **Ghi đè**: quản lý chọn nhóm cố định cho từng sản phẩm (`override_class`), ví dụ hàng mới ra mắt chưa có lịch sử. Nhóm áp dụng = nhóm ghi đè nếu có, không thì nhóm tính được.
3. **Chấm điểm vị trí**: vị trí của tuyến đi được quy về `p` từ 0 (đầu tuyến, `pick_sequence` nhỏ nhất) đến 1 (cuối tuyến).

```mermaid
flowchart LR
  P["PICK ledger lines<br/>last 90 days"] --> R["Rank products,<br/>cumulative share"]
  R --> A["A: first 80%"]
  R --> B["B: up to 95%"]
  R --> C["C: rest / no picks"]
  O["Manager override"] --> E["Effective class"]
  A --> E
  B --> E
  C --> E
  E --> S["Slot score<br/>A: 1-p · B: 1-abs(2p-1) · C: p"]
```

| Nhóm áp dụng | Vị trí được ưu tiên | Điểm (0…10) |
|---|---|---|
| A | Đầu tuyến đi | `round(10 × (1 − p))` |
| B | Giữa tuyến | `round(10 × (1 − abs(2p − 1)))` |
| C | Cuối tuyến, tầng cao | `round(10 × p)` |
| Chưa phân loại | Gần trước | `round(10 × (1 − p))` |

Mỗi gợi ý trả về danh sách lý do để nhân viên hiểu vì sao vị trí được chọn: `FIXED`, `SAME_LOT`, `SAME_PRODUCT`, `EMPTY`, `MIXED_PRODUCT`, `PICK_FACE_LOW`, `GOOD_FILL`, `SLOT_A` / `SLOT_B` / `SLOT_C` hoặc `NEAR`. Màn hình PDA hiển thị các lý do này khi nhân viên bấm *Xem vị trí khác*.

### 8.5. Phân bổ tồn cho đơn xuất (allocation)

```mermaid
flowchart TD
  A["Order line needs N"] --> B["Candidates:<br/>AVAILABLE stock, AVAILABLE bin,<br/>PICKING / STORAGE zone,<br/>ACTIVE lot, enough shelf life"]
  B --> C["Sort by strategy<br/>FEFO / FIFO / LIFO"]
  C --> D["Lock one by one<br/>FOR UPDATE SKIP LOCKED"]
  D --> E["Reserve min(needed, available)<br/>on each balance row"]
  E --> F{"N reached?"}
  F -- "yes" --> G["Order → ALLOCATED"]
  F -- "short, 1st pass" --> H["Retry waiting for locks<br/>(lock_timeout 3s)"]
  H --> F2{"N reached?"}
  F2 -- "yes" --> G
  F2 -- "short" --> I{"allowPartial?"}
  I -- "yes" --> J["Keep what was reserved,<br/>report shortQty"]
  I -- "no" --> K["Roll back, return<br/>INSUFFICIENT_STOCK"]
```

**Chiến lược phân bổ (bảng `allocation_rules`).** Với mỗi dòng đơn, hệ thống lấy **luật đầu tiên** (theo `seq`) đang bật mà mọi điều kiện khác rỗng đều khớp: khách hàng (`customer_id`), sản phẩm, danh mục (gồm danh mục cha), loại đơn (`order_type`).

| Phần | Cột | Ý nghĩa |
|---|---|---|
| Xoay vòng | `rotation` | `FEFO` / `FIFO` / `LIFO` |
| Thứ tự vị trí | `location_order` | Thứ tự giữa các dòng tồn cùng mức xoay vòng (bảng dưới) |
| Khu lấy hàng | `source_zone_id` | Chỉ lấy từ một khu `PICKING` / `STORAGE` (tùy chọn) |
| Hạn dùng còn lại | `min_shelf_life_days`, `min_shelf_life_percent` | Lấy ngưỡng **khắt khe hơn**; % tính trên `products.shelf_life_days` (ví dụ quy tắc 2/3 của siêu thị: 67%) |
| Một lô | `single_lot` | Mỗi dòng đơn chỉ lấy từ một lô: lô đầu tiên đủ cả số cần, không có thì lô đầu tiên (phân bổ một phần). Dòng đã giữ một lô thì các lần phân bổ sau dùng tiếp lô đó |

**Chọn chiến lược:**

| Điều kiện | Xoay vòng | Các tham số khác |
|---|---|---|
| Request có `strategy` | Dùng giá trị trong request (ghi đè luật) | Theo luật khớp nếu có |
| Có luật khớp | `rotation` của luật | Theo luật |
| Không có luật, sản phẩm có `track_expiry` | `FEFO` | Mặc định |
| Không có luật | `{outbound.defaultStrategy}` (mặc định `FIFO`) | Mặc định: `PICK_FACE_FIRST`, hạn còn ≥ `{outbound.minRemainingShelfLifeDays}` |

**Thứ tự ưu tiên khi sắp ứng viên:**

1. **Xoay vòng.** FEFO: `lots.expiry_date` tăng dần (lô không có hạn xếp cuối), rồi ngày nhận. FIFO: **ngày** nhận của lô (giao dịch `RECEIPT` đầu tiên) tăng dần. LIFO: giảm dần. So sánh theo ngày để hàng nhận cùng ngày ngang nhau, khi đó thứ tự vị trí quyết định.
2. **Thứ tự vị trí** (`location_order`):

| Giá trị | Thứ tự | Dùng khi |
|---|---|---|
| `PICK_FACE_FIRST` (mặc định) | Khu `PICKING` trước, dòng đủ cả số cần trước, rồi `pick_sequence` | Soạn lẻ hằng ngày |
| `FEWEST_PICKS` | Dòng đủ cả số cần trước, rồi tồn khả dụng giảm dần | Đơn lớn, chuyển kho: ít lần lấy nhất |
| `CLEAN_UP` | Tồn khả dụng tăng dần | Dọn vị trí lẻ, giải phóng chỗ |
| `WALK_PATH` | `pick_sequence`, rồi mã vị trí | Rút ngắn lộ trình đi |

**Xem trước** (`GET /allocation-rules/preview`): cho biết luật áp dụng, ngày hết hạn tối thiểu, và các dòng tồn sẽ được lấy theo thứ tự — không giữ hàng, không khóa. Kết quả phân bổ trả về `ruleName` cho từng dòng đơn.

**Điều kiện loại ứng viên:**
- Lô `HOLD` hoặc `EXPIRED`; hoặc hạn dùng < ngày tối thiểu của chiến lược.
- Ngoài `source_zone_id` khi luật có giới hạn khu.
- Vị trí `BLOCKED`, hoặc đang nằm trong một phiếu kiểm kê `IN_PROGRESS` khi `{count.freezeLocations}` = true.

**Số lượng trên dòng đơn:** `ordered_qty` theo đơn vị khách đặt; `allocated_qty`, `picked_qty`, `shipped_qty`, `short_qty` theo đơn vị cơ sở và **cộng dồn**. Số còn phải phân bổ = `ordered_qty × hệ số` − `allocated_qty` − `short_qty`. Thời điểm nhận của lô (cho FIFO / LIFO) lấy từ giao dịch `RECEIPT` đầu tiên của lô, không có thì lấy thời điểm tạo dòng tồn.

**Khóa khi phân bổ:** lượt 1 khóa ứng viên bằng `FOR UPDATE SKIP LOCKED` (bỏ qua dòng đơn khác đang giữ); thiếu thì lượt 2 chờ khóa với `lock_timeout` 3 giây.

**Phân bổ nhiều đơn cùng lúc** (`POST /outbound-orders/allocate`): xử lý theo `priority` tăng dần, `required_date` tăng dần, rồi `created_at`. Mỗi đơn chạy trong transaction riêng, để một đơn lỗi không làm hỏng cả lô.

```java
// Allocation core loop (one order line)
BigDecimal remaining = line.getOrderedQtyBase().subtract(line.getAllocatedQty());
List<InventoryBalance> candidates = balanceRepo.findAllocatable(
        line.getProductId(), order.getWarehouseId(), minExpiryDate, strategy); // ordered, FOR UPDATE SKIP LOCKED

for (InventoryBalance b : candidates) {
    if (remaining.signum() == 0) break;
    BigDecimal take = remaining.min(b.getQtyOnHand().subtract(b.getQtyReserved()));
    if (take.signum() <= 0) continue;
    inventoryService.reserve(b.getId(), take);          // increases qty_reserved
    reservationRepo.save(Reservation.active(line, b, take));
    remaining = remaining.subtract(take);
}
line.setAllocatedQty(line.getOrderedQtyBase().subtract(remaining));
```

### 8.6. Đợt soạn hàng và lộ trình đi

| Quy tắc | Chi tiết |
|---|---|
| Gom đơn | Chỉ đơn `ALLOCATED`, cùng kho. Tiêu chí gợi ý: cùng đơn vị vận chuyển, cùng ngày cần giao. Tối đa `{wave.maxOrders}` đơn (mặc định 30) |
| Sinh tác vụ | Mỗi reservation sinh một tác vụ `PICK` gắn `reservation_id`, ưu tiên bằng ưu tiên của đơn. Đợt `BATCH` gộp các reservation cùng vị trí, sản phẩm, lô thành một tác vụ soạn gộp (mục 8.24) |
| Soạn riêng một đơn | `POST /outbound-orders/{id}/release` tạo đợt một đơn rồi phát lệnh ngay, dùng cho đơn gấp |
| Hoàn tất đợt | Đợt → `COMPLETED` khi không còn đơn nào ở `ALLOCATED` hoặc `PICKING` |
| Thứ tự tác vụ | Sắp theo khu → dãy → `pick_sequence`. Dãy lẻ đi theo chiều tăng, dãy chẵn đi theo chiều giảm (đi hình rắn, không quay đầu) |
| Giao việc | `POST /tasks/next` trả tác vụ `PENDING` có ưu tiên cao nhất trong khu mà nhân viên đang đứng (khu của tác vụ vừa xong), rồi mới tới khu khác |
| Đích đến | Tác vụ `PICK` chuyển hàng tới vị trí đóng gói mặc định của kho (`{outbound.packingLocationCode}`) |

### 8.7. Xác nhận soạn hàng và xử lý thiếu hàng

**Kiểm tra khi xác nhận tác vụ `PICK`:**

| Kiểm tra | Lỗi |
|---|---|
| Mã vị trí quét = `from_location` của tác vụ | `WRONG_LOCATION` |
| Barcode thuộc đúng sản phẩm (barcode đơn vị cơ sở hoặc barcode trong `product_uoms`) | `WRONG_PRODUCT` |
| Lô quét = lô đã giữ | `WRONG_LOT`, trừ trường hợp đổi lô bên dưới |
| `qty` ≤ số còn lại của tác vụ | `VALIDATION_ERROR` |

**Giữ hàng đi theo hàng:** tác vụ `PICK` chuyển tồn từ vị trí → khu đóng gói bằng `move(carryReservation=true)`, nên số giữ chuyển theo sang dòng tồn ở khu đóng gói. Soạn đủ: reservation đổi vị trí sang khu đóng gói và chuyển `PICKED`. Soạn một phần: reservation được tách thành phần đã soạn (`PICKED`, ở khu đóng gói) và phần còn lại (`ACTIVE`, ở vị trí cũ). Đơn → `PICKED` khi không còn tác vụ `PICK` mở.

**Đổi lô khi soạn** (chỉ khi `{outbound.allowLotSubstitution}` = true): nhân viên lấy lô khác **cùng vị trí**, có hạn dùng **không muộn hơn** lô đã giữ, và còn đủ khả dụng. Hệ thống nhả giữ trên lô cũ, giữ trên lô mới, ghi audit log.

**Báo thiếu hàng (`POST /tasks/{id}/short`):**

```mermaid
sequenceDiagram
  autonumber
  actor NV as Worker (PDA)
  participant API as task API
  participant INV as InventoryService
  participant AL as Allocation
  actor QL as Warehouse manager
  NV->>API: short (picked X of N)
  API->>INV: pick X (if X > 0)
  API->>INV: release(N − X) on the original balance
  API->>INV: move (N − X) AVAILABLE → HOLD at that bin
  Note over INV: Only what is still on the books,<br/>at most on_hand − reserved
  API->>AL: reallocate (N − X) from other bins
  alt stock found elsewhere
    AL-->>API: new reservation + new PICK task
  else not enough stock
    AL-->>API: shortQty
    API-->>QL: notify order short
  end
  API-->>NV: task DONE + next task
```

**Kiểm đột xuất sau khi báo thiếu** (từ bản 0.14, `{count.spotOnShortPick}` = true): hệ thống lập ngay phiếu kiểm kê `SPOT` cho đúng vị trí và sản phẩm, bắt đầu luôn và đưa tác vụ `COUNT` vào hàng đợi với ưu tiên 3. Khi hoàn tất: phần hàng thật sự mất được trừ từ `HOLD` trước qua phiếu điều chỉnh (mục 8.10); phần `HOLD` còn lại mà người đếm đã thấy được chuyển về `AVAILABLE` (giao dịch `STATUS_CHANGE`, lý do `COUNT_CONFIRMED`). Chỉ nhả phần do báo thiếu giữ lại (giao dịch lý do `SHORT_PICK` chưa được phiếu kiểm nào nhả hay trừ); hàng người dùng tự chuyển sang `HOLD` (nghi lỗi chất lượng…) vẫn giữ nguyên sau kiểm kê (sửa ở bản 0.38). Nếu vị trí đang thuộc một phiếu kiểm kê khác chưa xong thì không lập thêm.

### 8.8. Đóng gói và giao hàng

| Quy tắc | Chi tiết |
|---|---|
| Mở thùng | Đơn ở `PICKING`, `PICKED` hoặc `PACKED` (mở thùng mới cho đơn `PACKED` đưa đơn về `PICKED`). Số thùng `TH-yyyyMMdd-nnnn` |
| Quét vào thùng | Tổng đã đóng gói của một dòng đơn ≤ `picked_qty` − `shipped_qty`, vượt thì `409`. Số lượng = số nhập × hệ số đơn vị của barcode (hoặc số lượng trong GS1). Lô lấy theo các reservation `PICKED` của dòng, trừ phần đã đóng; nhãn GS1 có lô thì phải khớp lô, sai lô → `WRONG_LOT` |
| Đóng thùng | Thùng rỗng không được đóng. Cân nặng bắt buộc khi `{outbound.requirePackageWeight}` = true |
| Đơn → `PACKED` | Khi mọi dòng có tổng đóng gói = `picked_qty` − `shipped_qty` và mọi thùng của đơn đã đóng |
| Lên chuyến | Chỉ thùng đã đóng, của đơn `PACKED`. Chuyến → `READY` khi có thùng. Xác nhận giao yêu cầu mọi thùng của mỗi đơn trong chuyến đều đã lên chuyến |
| Giao một phần | Đơn còn dòng thiếu (`picked_qty` < `ordered_qty`) chỉ được giao nếu `{outbound.allowPartialShipment}` = true; phần thiếu được nhả giữ, dòng ghi nhận số thiếu |
| Xác nhận giao (`ship`) | Với mỗi reservation `PICKED` của đơn: gọi `issue(khu đóng gói, qty, consumeReservation=true, SHIP)` với tham chiếu `SHIPMENT`, chuyển reservation → `SHIPPED`, cộng `shipped_qty`; `short_qty` = đặt − đã giao. Mọi đơn trong chuyến → `SHIPPED` |

**Phiếu giao hàng (`GET /outbound-orders/{id}/delivery-note`, PDF A4 dọc).** In được ngay khi đơn có hàng trong thùng (chưa có thì `INVALID_STATE`), thường in lúc giao để tài xế và khách ký.

| Phần | Nội dung |
|---|---|
| Đầu phiếu | Tiêu đề, mã đơn và mã vạch Code 128 của mã đơn, mã đơn khách (`external_ref`), ngày: ngày giao (chuyến đã xuất) hoặc hôm nay |
| Người gửi / người nhận | Tên và địa chỉ kho; tên, điện thoại, địa chỉ giao (thiếu tên thì lấy tên khách hàng) |
| Vận chuyển | Từng chuyến của đơn: đơn vị vận chuyển, mã chuyến, mã vận đơn; chưa lên chuyến thì đơn vị vận chuyển của đơn |
| Bảng hàng | Mỗi dòng đơn × lô một dòng: SKU, tên, lô · hạn dùng, **số lượng đã đóng thùng** (đơn vị cơ sở), các thùng chứa. Hàng quản lý serial có thêm một dòng liệt kê **mọi serial** của phần đó (mục 8.25) |
| Cuối phiếu | Số thùng, tổng số lượng, ghi chú của đơn, hai ô ký "Người giao hàng" / "Người nhận hàng" |

Màn chi tiết đơn xuất có nút *Phiếu giao hàng* khi đơn đã có thùng.

### 8.9. Hủy đơn xuất

| Trạng thái khi hủy | Hệ thống làm gì |
|---|---|
| `DRAFT`, `CONFIRMED` | Chỉ đổi trạng thái |
| `ALLOCATED` | Nhả toàn bộ reservation `ACTIVE`, hủy tác vụ `PICK` chưa làm |
| `PICKING`, `PICKED`, `PACKED` | Như trên; reservation `PICKED` được nhả, hàng đã soạn nằm ở khu đóng gói được sinh tác vụ `MOVE` (kèm gợi ý cất hàng) để đưa về kệ; các thùng của đơn bị xóa. API trả danh sách tác vụ `MOVE` |
| `SHIPPED` | Không được hủy. Phải tạo phiếu trả hàng |

### 8.10. Kiểm kê và điều chỉnh tồn

```mermaid
sequenceDiagram
  autonumber
  actor QL as Warehouse manager
  participant API as count API
  participant DB as PostgreSQL
  actor NV as Worker (PDA)
  QL->>API: start
  API->>DB: snapshot system_qty per line, store start time
  API->>DB: create COUNT tasks
  NV->>API: count (bin, product, lot, counted qty)
  API->>DB: save counted_qty
  QL->>API: submit
  API->>DB: diff = counted − (system_qty + movements since snapshot)
  alt abs(diff) above recount threshold
    QL->>API: recount differing lines
  end
  QL->>API: complete
  API->>DB: create stock_adjustments for lines with diff ≠ 0
  alt abs(diff) ≤ autoApproveQty
    API->>DB: auto-approve and post ADJUST_IN / ADJUST_OUT
  else
    API-->>QL: awaiting approval
  end
```

**Vòng đời phiếu kiểm kê:** `DRAFT` → *Bắt đầu* → `IN_PROGRESS` → mọi vị trí *Xong* → `REVIEW` → *Hoàn tất* → `COMPLETED`. Từ `REVIEW` có thể *Yêu cầu đếm lại* một số dòng: phiếu quay về `IN_PROGRESS`, dòng chuyển `RECOUNT` (tăng `recount_no`) và vị trí có tác vụ `COUNT` mới, ưu tiên 3. Hủy được khi chưa `COMPLETED` (tác vụ đang mở bị hủy).

| Loại | Phạm vi thường dùng |
|---|---|
| `FULL` | Toàn kho hoặc một khu; mọi vị trí lưu trữ, kể cả vị trí trống |
| `CYCLE` | Kiểm xoay vòng: lọc theo khu, sản phẩm, nhóm ABC; `max_locations` giới hạn số vị trí, ưu tiên vị trí **lâu chưa kiểm nhất** (theo lần đếm gần nhất của phiếu đã hoàn tất) |
| `SPOT` | Một vị trí (và có thể một sản phẩm), thường sinh tự động sau khi báo thiếu |

**Chọn vị trí khi bắt đầu:** vị trí của kho trừ `DOCK`; khi không chỉ định vị trí cụ thể thì chỉ lấy vị trí `AVAILABLE` và bỏ các khu trung chuyển (`RECEIVING`, `STAGING`, `SHIPPING`). Vị trí đang thuộc phiếu kiểm kê khác chưa xong bị bỏ qua để hai phiếu không tranh nhau. Mỗi vị trí có một tác vụ `COUNT`; mỗi (vị trí, sản phẩm, lô) đang có hàng thành một dòng với `system_qty` = tổng `qty_on_hand` mọi trạng thái, chụp lúc `started_at`.

**Đếm trên PDA:** quét vị trí → quét hàng (quét thùng cộng theo hệ số; GS1 cho lô) → nhập số, chế độ *Cộng thêm* hoặc *Ghi đè* → *Xong vị trí*: mặt hàng chưa đếm ghi nhận 0. Hàng không có trên sổ tạo dòng mới (`system_qty` là số trên sổ lúc chụp, thường 0). Sản phẩm quản lý lô bắt buộc có lô.

**Đếm theo pallet (LPN, mục 8.26):** ở bước quét hàng có thể quét nhãn pallet (`POST /cycle-counts/{id}/lpns`).

| Tình huống | Xử lý |
|---|---|
| *Nguyên pallet như nhãn* | Cộng nội dung pallet trên sổ vào các dòng của vị trí (chế độ cộng thêm) bằng một lần bấm. Chỉ dùng cho LPN `ACTIVE` có hàng trên sổ; pallet có hàng quản lý serial phải mở ra đếm |
| *Mở ra đếm từng mã* | Quét từng mặt hàng vào pallet trên máy, *Lưu pallet* gửi cả danh sách. Nội dung pallet trở thành số đếm được; phần vượt tồn của vị trí bị cắt khi ghi sổ (như mục 8.26), phần thừa chờ duyệt nằm ngoài pallet. LPN `NEW` / `EMPTY` có hàng thì thành `ACTIVE` tại vị trí đang đếm |
| Pallet nằm sai vị trí | Sổ ghi pallet ở vị trí Y nhưng quét thấy ở X: hệ thống **chuyển pallet trên sổ** từ Y sang X trước khi cộng (như *Chuyển nguyên pallet*). Nếu Y đã đếm trong phiếu này (không thấy pallet), chênh lệch của dòng ở Y được cộng lại phần pallet, vì sổ sai chứ kệ không thiếu. Hàng giữ cho đơn xuất không đi theo pallet: `INVALID_STATE` |
| Quét lại cùng pallet | Lần đếm trước bị trừ khỏi vị trí cũ rồi đếm lại; bản ghi giữ trạng thái sổ ở lần quét đầu |
| Pallet có trên sổ ở vị trí đã xong nhưng không ai quét | Liệt kê trên màn duyệt (người được xem số sổ); số lượng vẫn theo số đếm của vị trí, pallet tự trừ khi điều chỉnh ghi sổ |

Mỗi lần quét lưu một dòng `cycle_count_lpns`: vị trí thấy, vị trí và nội dung trên sổ, nguyên pallet hay mở ra, khớp nhãn hay không.

**Đếm theo serial (mục 8.25):** sản phẩm quản lý serial đếm bằng cách quét serial từng đơn vị; số đếm là số serial (`serials[]` trong `/count` và trong từng mặt hàng của pallet), lưu ở `cycle_count_serials`.

| Quy tắc | Chi tiết |
|---|---|
| Khi quét | Chuẩn hóa và kiểm tra như mục 8.25. Một serial chỉ đếm một lần trong phiếu (`SERIAL_ALREADY_COUNTED`, kèm vị trí đã đếm). Serial đang `PACKED` hoặc `IN_RETURN` bị từ chối (`SERIAL_NOT_AVAILABLE`). Serial lạ, ở kho khác, đã giao, đã hủy hoặc `MISSING` vẫn nhận |
| Tìm thấy | Khi hoàn tất, serial quét được mà sổ không ghi trong kho này về `IN_STOCK` tại kho, theo lô của dòng (sự kiện `COUNT_FOUND`); serial lạ được tạo mới |
| Thất lạc | Serial `IN_STOCK` của kho, thuộc sản phẩm có trong phiếu, không ai quét → `MISSING` (sự kiện `COUNT_MISSING`). Chỉ áp dụng khi **mọi vị trí đang có hàng của sản phẩm trong kho đều thuộc phiếu** và mọi dòng của sản phẩm đã đếm; nếu không, đơn vị đó có thể chỉ đang ở vị trí chưa đếm |
| Gặp lại | Serial `MISSING` được nhận lại khi nhận hàng, đóng gói hoặc kiểm kê sau |
| Số lượng | Serial chỉ là sổ theo dõi; số lượng tồn vẫn điều chỉnh theo chênh lệch của dòng như trên |

Màn duyệt kiểm kê liệt kê pallet đã quét và các serial sẽ đổi trạng thái khi hoàn tất (serial thất lạc chỉ hiện với người được xem số sổ).

| Quy tắc | Chi tiết |
|---|---|
| Kiểm mù | `{count.blindDefault}` = true: người đếm không thấy `system_qty` |
| Khóa vị trí khi kiểm | `{count.freezeLocations}` = true: không phân bổ và không cất hàng vào vị trí đang kiểm. Mặc định false để kho không phải dừng hoạt động |
| Chênh lệch khi kho vẫn chạy | `diff = counted_qty − (system_qty + Σ biến động của vị trí đó từ lúc chụp đến lúc đếm)`, tính từ `inventory_transactions`. Nhờ vậy không cần dừng kho |
| Ngưỡng đếm lại | Đếm lại khi `abs(diff) > max({count.recountQty}, system_qty × {count.recountPercent}/100)` |
| Tự duyệt | Dòng có `abs(diff) ≤ {count.autoApproveQty}` (mặc định 0, tức luôn cần duyệt) gom vào một phiếu được ghi sổ ngay; các dòng còn lại vào phiếu `PENDING_APPROVAL` |
| Trừ hàng mất | Phần thiếu trừ lần lượt từ `HOLD` → `AVAILABLE` (chỉ phần chưa giữ) → `QUARANTINE` → `DAMAGED`. Hàng đã giữ cho đơn xuất không bị trừ: nếu không đủ thì hoàn tất báo `INSUFFICIENT_STOCK`, quản lý nhả giữ trước. Phần thừa cộng vào `AVAILABLE` |
| Ghi sổ khi duyệt | Phiếu ghi đúng **chênh lệch đã duyệt** (`ADJUST_IN` / `ADJUST_OUT`, tham chiếu `STOCK_ADJUSTMENT`), không tính lại từ sổ, để hàng di chuyển sau khi đếm không bị trừ nhầm; `qty_before` / `qty_after` được cập nhật theo số thực tế lúc ghi |
| Duyệt điều chỉnh | Người duyệt khác người tạo (`APPROVAL_SELF`). Khi duyệt `ADJUST_OUT`, số trừ phải ≤ `qty_on_hand − qty_reserved` của dòng tồn; nếu không thì phải nhả giữ tồn trước (`INSUFFICIENT_STOCK`) |
| Lý do bắt buộc | Mỗi phiếu điều chỉnh có `reason_code`: `DAMAGE`, `LOSS`, `FOUND`, `EXPIRED`, `DATA_ERROR`; `COUNT_DIFF` chỉ sinh từ kiểm kê (lập tay bị từ chối) |
| Phiếu điều chỉnh tay | `DRAFT` (sửa / xóa được) → *Gửi duyệt* → `PENDING_APPROVAL` → *Duyệt* (`APPROVED`, ghi sổ) hoặc *Từ chối* (`REJECTED`, bắt buộc lý do). Mỗi dòng nhập **số đúng** của một dòng tồn (vị trí, sản phẩm, lô, trạng thái); hệ thống tính chênh lệch so với số hiện có |
| Cảnh báo tồn | `LOW_STOCK`: khả dụng < `products.min_stock`; `EXPIRING`: lô còn hàng, hết hạn trong `days` ngày (mặc định 30, gồm lô đã hết hạn); `SLOW_MOVING`: còn hàng nhưng không có giao dịch `PICK` trong `days` ngày (mặc định 90) |

### 8.11. Bổ sung hàng cho khu soạn hàng

Vị trí cố định (pick face, bảng `pick_faces`) là nơi soạn hàng nhanh của một sản phẩm. Khi nó vơi, hệ thống sinh tác vụ `REPLENISH` mang hàng từ khu lưu trữ ra.

**Khi nào kiểm tra.**

- Định kỳ mỗi `{replenish.intervalMinutes}` phút cho từng kho (mặc định 30; `0` tắt kiểm tra định kỳ).
- Ngay sau khi phát hành đợt soạn hoặc đơn: phân bổ đã giữ hàng ở vị trí cố định nên tồn khả dụng giảm.
- Ngay sau khi xong một tác vụ `PICK` lấy từ vị trí cố định (chỉ kiểm tra vị trí đó).
- Bấm tay trên màn hình Bổ sung hàng (`POST /tasks/replenishment/generate`).

Hai lần chạy cùng một kho không chồng nhau (khóa theo kho trong transaction). Kiểm tra sau phát hành và sau soạn chạy sau khi giao dịch của người dùng đã ghi xong; nếu lỗi chỉ ghi log, không làm hỏng thao tác của người dùng.

**Ngưỡng.** Mức tối thiểu / tối đa lấy từ `pick_faces.min_qty` / `max_qty`; vị trí cố định không khai báo thì dùng `products.min_stock` / `max_stock`. Thiếu một trong hai mức, sản phẩm ngừng dùng hoặc vị trí bị khóa thì bỏ qua.

**Cách tính.**

1. Mức hiện tại = tồn khả dụng (`AVAILABLE`, trừ phần đã giữ) ở vị trí cố định + **hàng đang mang tới** (phần chưa xong của các tác vụ `REPLENISH` chưa đóng tới vị trí đó). Nhờ vậy không sinh trùng tác vụ.
2. Mức hiện tại ≥ tối thiểu → không làm gì. Ngược lại cần bổ sung = tối đa − mức hiện tại.
3. Nếu `{replenish.roundToCase}` bật (mặc định) và sản phẩm có đơn vị quy đổi > 1: **làm tròn xuống** theo đơn vị lớn nhất (thùng) để không phải xé thùng và không vượt tối đa; chỗ trống chưa đủ một thùng thì lấy lẻ.
4. Nguồn: tồn `AVAILABLE` ở khu `STORAGE`, vị trí không khóa, không phải vị trí cố định khác; lô `HOLD`, `EXPIRED` hoặc đã quá hạn không dùng. Thứ tự: hạn dùng sớm trước (FEFO), rồi lô cũ trước, rồi thứ tự đi soạn. Một tác vụ cho mỗi dòng tồn nguồn cho đến khi đủ.
5. Tác vụ: `from` = vị trí nguồn, `to` = vị trí cố định, lô của dòng nguồn, `ref_type = PICK_FACE`, `ref_id` = id vị trí cố định. Ưu tiên **2 (gấp)** khi vị trí cố định đã hết hàng khả dụng, ngược lại 4 (trước cất hàng là 5).
6. **Giữ hàng nguồn** ngay khi sinh tác vụ (`qty_reserved` tăng) để phân bổ xuất không lấy mất.
7. Khu lưu trữ không đủ hàng → báo **thiếu** (sản phẩm, vị trí cố định, số thiếu) trên màn hình, không sinh tác vụ cho phần thiếu.

**Thực hiện trên PDA** (`/pda/replenish/[id]`): quét vị trí nguồn → quét hàng (sai sản phẩm / sai lô bị chặn) → quét vị trí cố định → xác nhận số lượng. Máy chủ kiểm tra lại: vị trí quét phải là vị trí cố định của tác vụ (`WRONG_LOCATION`), barcode đúng sản phẩm (`WRONG_PRODUCT`), lô đúng lô của tác vụ (`WRONG_LOT`, không cho đổi lô). Khi xác nhận, phần giữ ở nguồn được trả và hàng chuyển sang vị trí cố định trong cùng giao dịch `MOVE`; làm từng phần được. **Hủy** tác vụ (chưa làm phần nào) trả lại phần đã giữ ở nguồn.

Luật cất hàng `FIXED_LOCATION` cũng dùng bảng `pick_faces` và không cất vượt `max_qty` (mục 8.4).

### 8.12. Job định kỳ

| Job | Lịch | Việc làm |
|---|---|---|
| Đối soát tồn | 01:00 hằng ngày | So sánh sổ giao dịch với bảng tồn và reservation với `qty_reserved` (truy vấn bên dưới). **Chỉ báo cáo cho ADMIN, không tự sửa** |
| Hết hạn lô | 00:15 hằng ngày | Lô có `expiry_date < hôm nay` → `EXPIRED`; tồn của lô chuyển `AVAILABLE` → `HOLD` (giao dịch `STATUS_CHANGE`) |
| Cảnh báo | 07:00 hằng ngày | Sắp hết hạn trong `{alert.expiringDays}` ngày; tồn dưới `min_stock`; không xuất trong `{alert.slowMovingDays}` ngày. Job gửi số tồn dưới mức tối thiểu và số lô sắp hết hạn lên kênh `/topic/warehouses/{id}/alerts` và một thông báo `STOCK_ALERTS` cho người có `INVENTORY_VIEW` ở kho đó; kho không có gì cần báo thì không gửi (mục 8.22) |
| Bổ sung hàng | Mỗi phút xét từng kho; chạy khi đã qua `{replenish.intervalMinutes}` phút từ lần trước | Mục 8.11 |
| Phân loại ABC | 01:30 hằng ngày (`wms.abc.cron`) | Tính lại nhóm A/B/C cho mọi kho đang hoạt động (mục 8.4) |
| Gửi webhook | 5 giây một lần | Gửi các lần gửi đến hạn, tối đa 20 mỗi lượt (mục 8.23) |
| Dọn nhật ký webhook | 02:55 hằng ngày | Xóa lần gửi đã xong hoặc hết lượt thử quá 30 ngày (mục 8.23) |
| Dọn thông báo | 02:50 hằng ngày | Xóa thông báo đã đọc quá 90 ngày (mục 8.22) |
| Dọn refresh token | 02:45 hằng ngày | Xóa token hết hạn hoặc bị thu hồi quá 30 ngày (mục 8.19) |
| Dọn Idempotency-Key | Redis tự hết hạn sau 24 giờ | — |
| Dọn dòng tồn bằng 0 | Hằng tháng | Xóa dòng `qty_on_hand = 0`, `qty_reserved = 0`, không reservation nào trỏ tới |

**Truy vấn đối soát:**

```sql
-- Ledger vs. balances: every row returned is a discrepancy to investigate
WITH movements AS (
    SELECT to_location_id AS location_id, product_id, lot_id, to_status AS status, qty
    FROM inventory_transactions WHERE to_location_id IS NOT NULL
    UNION ALL
    SELECT from_location_id, product_id, lot_id, from_status, -qty
    FROM inventory_transactions WHERE from_location_id IS NOT NULL
),
ledger AS (
    SELECT location_id, product_id, lot_id, status, SUM(qty) AS ledger_qty
    FROM movements
    GROUP BY location_id, product_id, lot_id, status
)
SELECT COALESCE(b.location_id, l.location_id) AS location_id,
       COALESCE(b.product_id,  l.product_id)  AS product_id,
       COALESCE(b.lot_id,      l.lot_id)      AS lot_id,
       COALESCE(b.status,      l.status)      AS status,
       b.qty_on_hand, l.ledger_qty
FROM inventory_balances b
FULL JOIN ledger l
       ON  l.location_id = b.location_id
       AND l.product_id  = b.product_id
       AND l.lot_id IS NOT DISTINCT FROM b.lot_id
       AND l.status      = b.status
WHERE COALESCE(b.qty_on_hand, 0) <> COALESCE(l.ledger_qty, 0);

-- Reservations vs. qty_reserved
SELECT b.id, b.qty_reserved, COALESCE(SUM(r.qty), 0) AS reserved_by_rows
FROM inventory_balances b
LEFT JOIN reservations r ON r.inventory_balance_id = b.id AND r.status IN ('ACTIVE', 'PICKED')
GROUP BY b.id, b.qty_reserved
HAVING b.qty_reserved <> COALESCE(SUM(r.qty), 0);
```

Để truy vấn đối soát đúng, mọi giao dịch phải ghi đủ `from_status` / `to_status`: `RECEIPT` có `to_status`; `SHIP` và `ADJUST_OUT` có `from_status`; `MOVE`, `PUTAWAY`, `PICK`, `STATUS_CHANGE` có cả hai.

### 8.13. Cấu hình hệ thống (bảng `settings`)

Giá trị chung có `warehouse_id = NULL`; dòng có `warehouse_id` ghi đè cho kho đó. Chỉ ghi được các khóa trong bảng dưới; giá trị được kiểm tra theo kiểu và giới hạn. Màn hình cấu hình (`/system/settings`) chọn phạm vi chung hoặc một kho; mỗi thay đổi ghi nhật ký (`SETTING`).

| Khóa | Kiểu | Mặc định | Ý nghĩa |
|---|---|---|---|
| `inbound.overReceiptPercent` | number | 0 | % được nhận vượt số dự kiến |
| `inbound.minShelfLifePercent` | number | 70 | % hạn dùng còn lại tối thiểu khi nhận; thấp hơn thì vào cách ly |
| `putaway.allowMixedLots` | boolean | true | Cho cất nhiều lô cùng sản phẩm vào một vị trí |
| `putaway.allowMixedProducts` | boolean | false | Cho cất nhiều sản phẩm vào một vị trí |
| `abc.periodDays` | number | 90 | Số ngày lịch sử soạn hàng dùng để phân loại ABC |
| `abc.basis` | string | `LINES` | Tính theo số dòng soạn (`LINES`) hay số lượng (`QTY`) |
| `abc.aPercent` | number | 80 | Ngưỡng cộng dồn của nhóm A |
| `abc.bPercent` | number | 95 | Ngưỡng cộng dồn của nhóm B |
| `outbound.defaultStrategy` | string | `FIFO` | Chiến lược với sản phẩm không theo dõi hạn dùng |
| `outbound.minRemainingShelfLifeDays` | number | 30 | Không xuất lô còn hạn ít hơn số ngày này |
| `outbound.allowLotSubstitution` | boolean | true | Cho đổi lô khi soạn (mục 8.7) |
| `outbound.allowPartialShipment` | boolean | false | Cho giao đơn khi còn thiếu hàng |
| `outbound.requirePackageWeight` | boolean | false | Bắt buộc nhập cân nặng khi đóng thùng |
| `outbound.fullPalletFirst` | boolean | true | Phân bổ giữ trọn pallet một mã hàng trước (trong các lô chiến lược vẫn dùng) để lấy và giao nguyên pallet (mục 8.26) |
| `outbound.gs1CompanyPrefix` | text | (trống) | Mã doanh nghiệp GS1 6–12 chữ số; có thì cấp SSCC-18 cho LPN (mục 8.26). Chỉ có giá trị chung |
| `outbound.serialAtPick` | boolean | true | Hàng có serial phải quét serial từng chiếc khi soạn; đóng gói chỉ nhận serial đã soạn cho đơn (mục 8.25) |
| `outbound.packingLocationCode` | string | `PACK-01` | Vị trí đóng gói mặc định |
| `wave.maxOrders` | number | 30 | Số đơn tối đa trong một đợt |
| `wave.clusterMaxOrders` | number | 12 | Số ngăn của xe soạn theo cụm: số đơn tối đa của đợt `CLUSTER` (mục 8.29) |
| `count.blindDefault` | boolean | true | Kiểm mù mặc định |
| `count.freezeLocations` | boolean | false | Khóa vị trí đang kiểm |
| `count.recountQty` | number | 0 | Ngưỡng lệch tuyệt đối để đếm lại |
| `count.recountPercent` | number | 5 | Ngưỡng lệch % để đếm lại |
| `count.autoApproveQty` | number | 0 | Lệch không quá số này thì tự duyệt |
| `count.spotOnShortPick` | boolean | true | Tự lập phiếu kiểm đột xuất khi báo thiếu hàng |
| `alert.expiringDays` | number | 60 | Cảnh báo hàng sắp hết hạn |
| `alert.slowMovingDays` | number | 90 | Cảnh báo hàng chậm luân chuyển |
| `replenish.intervalMinutes` | number | 30 | Chu kỳ kiểm tra bổ sung hàng; 0 tắt kiểm tra định kỳ (mục 8.11) |
| `replenish.roundToCase` | boolean | true | Bổ sung theo thùng nguyên (mục 8.11) |
| `auth.maxFailedLogins` | number | 5 | Sai mật khẩu liên tiếp bao nhiêu lần thì khóa tài khoản (chỉ giá trị chung) |
| `auth.passwordMinLength` | number | 8 | Độ dài mật khẩu tối thiểu (chỉ giá trị chung) |
| `auth.refreshTtlHours` | number | 168 | Giữ đăng nhập trên web bao nhiêu giờ không dùng (chỉ giá trị chung) |
| `auth.pdaRefreshTtlHours` | number | 12 | Giữ đăng nhập trên PDA (chỉ giá trị chung) |
| `integration.rateLimitPerMinute` | number | 600 | Số lần gọi API tích hợp mỗi phút cho client không có giới hạn riêng (chỉ giá trị chung, mục 8.23) |

### 8.14. Đánh số chứng từ

Dùng bảng `document_sequences` thay vì Redis, để không mất số khi Redis khởi động lại và để số chứng từ nằm trong cùng transaction với chứng từ.

```sql
-- Returns the next number for a prefix on a given day; row lock serializes concurrent callers
INSERT INTO document_sequences (prefix, seq_date, last_value)
VALUES (:prefix, :today, 1)
ON CONFLICT (prefix, seq_date)
DO UPDATE SET last_value = document_sequences.last_value + 1
RETURNING last_value;
```

Định dạng: `{prefix}-{yyyyMMdd}-{số 4 chữ số}`, ví dụ `PN-20261210-0003`. Transaction bị hoàn tác thì số đó cũng không bị dùng, nên không có khoảng trống số.

| Tiền tố | Chứng từ |
|---|---|
| `PN` | Phiếu nhập |
| `NH` | Lần nhận hàng |
| `PX` | Đơn xuất |
| `DS` | Đợt soạn hàng |
| `TH` | Thùng hàng |
| `GH` | Chuyến giao |
| `TR` | Phiếu trả hàng |
| `KK` | Phiếu kiểm kê |
| `DC` | Phiếu điều chỉnh |
| `CK` | Phiếu chuyển kho |
| `TS` | Tác vụ kho |
| `GD` | Giao dịch tồn |

### 8.15. Chống gửi trùng (Idempotency-Key)

Mạng Wi-Fi trong kho chập chờn: PDA gửi xác nhận, không nhận được trả lời, gửi lại. Không có cơ chế này thì hàng bị nhận hai lần. Cách làm theo kiểu Stripe, áp dụng cho mọi `POST`, `PUT`, `PATCH`, `DELETE` có header `Idempotency-Key` (bộ lọc chạy sau bước xác thực JWT).

```mermaid
sequenceDiagram
  participant PDA
  participant API as API filter
  participant R as Redis
  participant S as Service
  PDA->>API: POST /receipts/7/scan<br/>Idempotency-Key: K
  API->>R: SET idem:user:K IN_PROGRESS NX EX 60
  R-->>API: OK
  API->>S: handle request
  S-->>API: 200 body
  API->>R: SET idem:user:K {fingerprint, status, body} EX 24h
  API-->>PDA: 200 body (lost on Wi-Fi)
  PDA->>API: retry, same key K
  API->>R: GET idem:user:K
  R-->>API: stored response
  API-->>PDA: 200 same body<br/>Idempotency-Replayed: true
```

1. Key là chuỗi 8–64 ký tự `[A-Za-z0-9_-]` (thường là UUID do client sinh), sai định dạng → `400 IDEMPOTENCY_KEY_INVALID`. Khóa Redis gồm id người dùng nên hai người dùng trùng key không ảnh hưởng nhau.
2. Tạo khóa bằng `SET NX` với giá trị `IN_PROGRESS`, hết hạn 60 giây (phòng server chết giữa chừng). Request thứ hai đến khi request đầu chưa xong → `409 REQUEST_IN_PROGRESS`; client đợi rồi thử lại.
3. Xử lý xong: lưu dấu vân tay request (SHA-256 của method, path, query, body), HTTP status, content type và body, hết hạn sau `wms.idempotency.ttl` (application.yml, mặc định 24h). Lỗi `4xx` vẫn lưu (gửi lại cũng sẽ lỗi như vậy). Lỗi `5xx` thì xóa khóa để client thử lại được.
4. Gửi lại cùng key và cùng nội dung → trả lại đúng response đã lưu, thêm header `Idempotency-Replayed: true`, không chạy lại nghiệp vụ.
5. Cùng key nhưng nội dung khác → `422 IDEMPOTENCY_KEY_REUSED`.
6. Phía web/PDA: hàm `api()` sinh key mới cho mỗi thao tác người dùng; lỗi mạng hoặc `409 REQUEST_IN_PROGRESS` thì tự thử lại sau 0,5 s, 1,5 s, 3 s **với cùng key**. Server từ chối (`4xx`) thì người dùng sửa dữ liệu và lần gửi sau dùng key mới.
7. Môi trường test dùng kho lưu trong bộ nhớ (`wms.idempotency.store=memory`); production dùng Redis.

### 8.16. Nhãn và mã vạch GS1

**Đọc mã khi quét.** Màn hình quét chấp nhận: mã sản phẩm (EAN-13/UPC), mã đơn vị (ví dụ mã thùng ITF-14), SKU, và nhãn **GS1-128** của nhà cung cấp, ở cả dạng có ngoặc `(01)…(17)…` lẫn dạng máy quét gửi lên (`]C1` + ký tự phân tách GS). GTIN được so khớp cả khi có hoặc không có số 0 ở đầu.

| AI | Ý nghĩa | Hệ thống dùng để |
|---|---|---|
| `01` | GTIN-14 | Tìm sản phẩm và đơn vị (chữ số đầu khác 0 thường là mã thùng) |
| `10` | Số lô | Điền sẵn lô |
| `17` | Hạn dùng YYMMDD (DD = 00 là ngày cuối tháng) | Điền sẵn hạn dùng |
| `11` | Ngày sản xuất | Ghi vào lô |
| `37` | Số lượng trong thùng | Điền sẵn số lượng |
| `240` | Mã hàng nội bộ | Tìm theo SKU khi sản phẩm chưa có GTIN |
| `00`, `21` | SSCC, serial | Đọc được, dùng ở giai đoạn sau (pallet, serial) |

**In nhãn.** Sau khi hoàn tất lần nhận, mỗi dòng nhận được in một nhãn cho phần hàng tốt và một nhãn cho phần hàng hỏng (nếu có). Nhãn 100 × 150 mm gồm: SKU chữ lớn, tên hàng, ô lô / hạn dùng / số lượng, **vị trí cần cất** (lấy từ tác vụ cất hàng), dải cảnh báo nếu hàng đang cách ly (`CHỜ QC – KHÔNG XUẤT`) hoặc hỏng, và mã vạch GS1-128 theo thứ tự `(01)` GTIN hoặc `(240)` SKU, `(17)` hạn dùng, `(37)` số lượng, `(10)` lô (trường độ dài thay đổi đặt cuối). Nhân viên cất hàng quét chính nhãn này ở bước 1 trên PDA.

Nhãn vị trí 100 × 50 mm: mã vị trí chữ lớn và mã vạch Code 128 của mã vị trí, dán ở thanh kệ.

| Định dạng | Dùng khi | Ghi chú |
|---|---|---|
| PDF (`format=pdf`) | Máy in văn phòng hoặc máy in nhãn qua driver | Font Liberation Sans, hiển thị đầy đủ dấu tiếng Việt |
| ZPL (`format=zpl`) | Máy in nhãn Zebra (203 dpi), gửi thẳng tới máy in | `^CI28` (UTF-8). Font có sẵn trong máy in (`wms.labels.zpl-font=0`) không có dấu nên chữ được bỏ dấu; nạp font TTF vào máy in rồi đổi cấu hình này để in có dấu |

### 8.17. Trả hàng của khách (RMA)

**Vòng đời phiếu trả hàng:**

```mermaid
stateDiagram-v2
    [*] --> REQUESTED: Create
    REQUESTED --> RECEIVING: First scan
    REQUESTED --> CANCELLED: Cancel
    RECEIVING --> REQUESTED: Undo all scans
    RECEIVING --> RECEIVED: Finish receiving
    RECEIVED --> INSPECTED: Every received line inspected
    INSPECTED --> CLOSED: Close and dispose
    CLOSED --> [*]
    CANCELLED --> [*]
```

| Bước | Quy tắc |
|---|---|
| Lập phiếu theo đơn đã giao | Chỉ đơn `SHIPPED` cùng kho. Mỗi dòng trỏ tới dòng đơn xuất gốc và có thể kèm lô; số được trả còn lại = số đã giao của dòng (theo lô lấy từ `package_items`) trừ số các phiếu khác đã nhận hoặc đang yêu cầu (phiếu `REQUESTED` / `RECEIVING` tính số lớn hơn giữa yêu cầu và thực nhận; phiếu đã hủy không tính). Vượt thì báo `RETURN_EXCEEDS_SHIPPED`. Khách hàng lấy theo đơn gốc |
| Lập phiếu không có đơn gốc | Chọn khách hàng (tùy chọn) và sản phẩm bất kỳ; dùng khi khách trả hàng mua qua kênh khác hoặc đơn quá cũ |
| Sửa / hủy | Chỉ khi `REQUESTED` (chưa nhận gì). Sau khi đã nhận thì không hủy được: hàng đã vào tồn, phải xử lý bằng kiểm tra |
| Nhận hàng (PDA) | Quét vị trí nhận: phải thuộc khu `RECEIVING` hoặc `QUARANTINE` của kho; **mọi hàng của một phiếu nhận cùng một vị trí** (vị trí đầu tiên được ghi vào `receive_location_id`). Quét hàng: số lượng theo đơn vị cơ sở (quét thùng nhân hệ số). Sản phẩm quản lý lô bắt buộc có lô **đã tồn tại** (hàng trả phải là lô kho đã giao); sản phẩm chỉ quản lý hạn dùng thì nhập hạn dùng |
| Ghi tồn khi nhận | Mỗi lần quét cộng ngay vào tồn tại vị trí nhận với trạng thái `QUARANTINE` (giao dịch `RETURN`, tham chiếu `RETURN_ORDER`), nên hàng trả không thể bị phân bổ trước khi được kiểm tra |
| Ghép dòng | Lần quét vào dòng cùng sản phẩm và lô; dòng yêu cầu chưa có lô nhận lô của lần quét đầu. Hàng không có trong yêu cầu tạo dòng mới với số yêu cầu 0 (cảnh báo `UNPLANNED`); nhận nhiều hơn số khách báo thì cảnh báo `OVER_REQUESTED`. Phiếu có đơn gốc: sản phẩm không có trong đơn bị từ chối (`WRONG_PRODUCT`), và tổng thực nhận của mọi phiếu không vượt số đã giao |
| Quét nhầm | Khi `RECEIVING`, *Hủy lần nhận* của một dòng trừ lại toàn bộ số đã nhận (`ADJUST_OUT`, lý do `RETURN_REVERSAL`); dòng ngoài yêu cầu bị xóa |
| Xong nhận hàng | `RECEIVING` → `RECEIVED`, ghi người và giờ nhận. Dòng nhận thiếu giữ nguyên chênh lệch để đối chiếu với khách |
| Kiểm tra | Mỗi dòng đã nhận được tách thành một hay nhiều phần (`return_line_results`): số lượng, tình trạng `GOOD` / `DAMAGED`, cách xử lý `RESTOCK` / `SCRAP` / `RETURN_TO_VENDOR`. **Tổng các phần phải bằng số đã nhận.** Kiểm tra lại được cho tới khi đóng phiếu. Khi mọi dòng có hàng đều đã kiểm tra, phiếu → `INSPECTED` |
| Đóng phiếu | `RESTOCK` + `GOOD`: `QUARANTINE` → `AVAILABLE` tại vị trí nhận; `RESTOCK` + `DAMAGED`: → `DAMAGED` (giao dịch `STATUS_CHANGE`, lý do `RESTOCK`). Mỗi phần nhập lại kho sinh một tác vụ `PUTAWAY` (tham chiếu `RETURN_RESULT`) với vị trí đích theo chiến lược cất hàng (mục 8.4), nên hàng hỏng đi về khu `DAMAGE`. `SCRAP` và `RETURN_TO_VENDOR`: trừ khỏi tồn (`ADJUST_OUT`, lý do là cách xử lý). Phiếu → `CLOSED` |

> Hủy bỏ và trả nhà cung cấp trừ tồn ngay khi đóng phiếu, không qua phiếu điều chỉnh có duyệt (mục 8.10): quyền `RETURN_EDIT` đã là người chịu trách nhiệm kiểm tra hàng trả. Việc lập phiếu xuất trả nhà cung cấp và chứng từ hủy hàng thuộc ERP.

### 8.18. Báo cáo và dashboard

Mọi báo cáo chạy trên một kho và một kỳ `[fromDate, toDate]`; ranh giới ngày theo giờ Việt Nam (Asia/Ho_Chi_Minh). Số lượng luôn theo đơn vị cơ sở. Báo cáo đọc trực tiếp sổ giao dịch và chứng từ, không có bảng tổng hợp riêng.

| Báo cáo | Cách tính |
|---|---|
| Nhập – xuất – tồn (RPT-02) | Chỉ tính các dòng sổ **đi qua ranh giới kho**: không có vị trí nguồn là nhập (+), không có vị trí đích là xuất (−). Chuyển vị trí, soạn hàng, đổi trạng thái không làm đổi tồn của kho. Tồn đầu kỳ = tổng trước `fromDate`; các cột trong kỳ: nhận hàng (`RECEIPT`), khách trả (`RETURN`), điều chỉnh tăng / giảm (`ADJUST_IN` / `ADJUST_OUT`), xuất giao (`SHIP`); tồn cuối kỳ = đầu kỳ + nhập − xuất. Nhóm theo sản phẩm hoặc danh mục |
| ABC (RPT-03) | Đọc kết quả phân loại gần nhất (`product_abc`, mục 8.6): lượt soạn, số lượng soạn, tỷ trọng cộng dồn, nhóm tính được, nhóm ghi đè, nhóm áp dụng |
| Sắp hết hạn, chậm luân chuyển (RPT-03) | Dùng cùng quy tắc với cảnh báo tồn (INV-08): lô còn tồn hết hạn trong `days` ngày (mặc định 30, gồm cả lô đã hết hạn); sản phẩm còn tồn không được soạn trong `days` ngày (mặc định 90) |
| Độ chính xác tồn kho (RPT-04) | Theo phiếu kiểm kê `COMPLETED` trong kỳ: tỷ lệ dòng khớp = dòng lệch 0 / tổng dòng; độ chính xác số lượng = 1 − Σ|lệch| / Σ số trên sổ |
| Giao hàng đúng hạn (RPT-04) | Đơn `SHIPPED` có ngày giao (lần giao cuối của các kiện) trong kỳ, theo khách hàng. Đúng hạn khi ngày giao ≤ `required_date`; đơn không có ngày yêu cầu không tính vào tỷ lệ. Tỷ lệ đáp ứng = SL giao / SL đặt, SL đặt quy về đơn vị cơ sở |
| Năng suất nhân viên (RPT-04) | Tác vụ `DONE` hoàn tất trong kỳ, theo người và loại tác vụ: số tác vụ, số lượng, thời gian trung bình (bắt đầu → hoàn tất), số giờ làm, tác vụ mỗi giờ |

**Dashboard (RPT-01)** của kho đang làm việc, tự làm mới mỗi phút:

- Tồn: số mã hàng có tồn, tổng tồn, tồn khả dụng (`AVAILABLE` trừ phần đã giữ).
- Lấp đầy vị trí: số vị trí lưu trữ có hàng / tổng vị trí lưu trữ (không tính khu nhận, khu tập kết, khu giao và vị trí `DOCK`).
- Nhập: phiếu nhập đang mở, dự kiến hôm nay, phiên nhận đang làm, dòng chờ QC, số lượng nhận hôm nay.
- Xuất: số đơn theo trạng thái đang xử lý, hạn hôm nay, quá hạn, số đơn đã giao hôm nay.
- Tác vụ mở theo loại; cảnh báo sắp hết hàng, sắp hết hạn (30 ngày), đã hết hạn; việc chờ xử lý (kiểm kê đang làm, điều chỉnh chờ duyệt, phiếu trả hàng đang mở).
- Biểu đồ cột 14 ngày: nhập (`RECEIPT` + `RETURN`) và xuất (`SHIP`) theo ngày, kèm bảng số liệu.

**Xuất file (RPT-05)**: Excel giữ số và ngày thật (định dạng số, dòng tiêu đề cố định, bộ lọc) để phân tích tiếp; PDF khổ A4 ngang, tiêu đề bảng lặp lại mỗi trang, chân trang ghi người lập và thời điểm lập.

### 8.19. Người dùng, phân quyền và nhật ký

**Tài khoản.** Quản trị tạo tài khoản không đặt mật khẩu: hệ thống sinh mật khẩu tạm (hiện một lần, không lưu dạng đọc được) và đánh dấu `must_change_password`. Lần đăng nhập tới, giao diện chỉ cho vào trang đổi mật khẩu. Đặt lại mật khẩu cũng vậy.

**Quy tắc mật khẩu.** Ít nhất `auth.passwordMinLength` ký tự (mặc định 8), có cả chữ và số, khác tên đăng nhập, khác mật khẩu cũ; sai thì `422 WEAK_PASSWORD`. Lưu bằng BCrypt.

**Khóa tài khoản.**

- Sai mật khẩu liên tiếp `auth.maxFailedLogins` lần (mặc định 5) thì tài khoản chuyển `LOCKED`; đăng nhập đúng thì bộ đếm về 0.
- Quản trị khóa / mở khóa bằng tay; mở khóa xóa bộ đếm. Không tự khóa mình; không khóa hoặc bỏ vai trò `ADMIN` của quản trị viên cuối cùng đang hoạt động (`409 LAST_ADMIN`).

**Thu hồi phiên.** Access token sống 15 phút, nên khóa hay đổi quyền phải có hiệu lực ngay chứ không chờ token hết hạn. Cột `users.tokens_revoked_at`: token cấp trước thời điểm này bị từ chối (`401`). Đặt cột khi khóa, đặt lại hoặc đổi mật khẩu, đổi vai trò hoặc kho của người dùng, đổi quyền của một vai trò (cho mọi người có vai trò đó). Token mang thời điểm cấp đến mili-giây (`iatMs`). Bộ lọc JWT tra trạng thái người dùng, có cache 10 giây mỗi người; máy chủ thực hiện thay đổi xóa cache ngay. Đổi mật khẩu trả token mới để phiên hiện tại tiếp tục, các phiên khác bị đăng xuất.

**Refresh token.** Đăng nhập trả access token (15 phút) trong thân response và refresh token trong cookie `refresh_token` (`HttpOnly; Secure; SameSite=Strict; Path=/api/v1/auth`), nên script trên trang không đọc được nó.

- Bảng `refresh_tokens` chỉ lưu SHA-256 của token, kèm chuỗi phiên (`family_id`), loại máy, hạn, user agent, IP. Lưu ở PostgreSQL chứ không ở Redis: Redis gián đoạn không làm mọi người bị đăng xuất, và thu hồi được kiểm tra cùng chỗ với `tokens_revoked_at`.
- Thời hạn tính từ lần dùng gần nhất: web `auth.refreshTtlHours` (mặc định 168 giờ = 7 ngày), PDA `auth.pdaRefreshTtlHours` (mặc định 12 giờ, một ca). Màn hình đăng nhập trên máy màn hình nhỏ (hoặc mở `/login?pda`) gửi `client = PDA`.
- `POST /auth/refresh` **xoay vòng**: token cũ đánh dấu `ROTATED`, cấp token mới cùng chuỗi. Token đã xoay mà bị dùng lại sau 30 giây nghĩa là đã bị sao chép: **thu hồi cả chuỗi** (`REUSE`), ghi nhật ký `REFRESH_TOKEN_REUSE`, trả `401`. Trong 30 giây đầu (hai tab làm mới cùng lúc) vẫn cấp access token nhưng không đặt cookie mới.
- Token hết hạn, người dùng bị khóa hoặc token tạo trước `tokens_revoked_at` → `401` và cookie bị xóa. Vì vậy khóa, đặt lại mật khẩu, đổi vai trò cũng chấm dứt các phiên đang giữ refresh token.
- `POST /auth/logout` thu hồi token của phiên này (`LOGOUT`), xóa cookie, ghi nhật ký `LOGOUT`. Job 02:45 hằng ngày xóa token đã hết hạn hoặc bị thu hồi quá 30 ngày.

**Không trao quyền vượt quyền mình.** Người có `USER_MANAGE` / `ROLE_MANAGE` nhưng không phải `ADMIN`:

- chỉ gán hoặc gỡ vai trò mà mình có đủ mọi quyền của nó, không bao giờ gán `ADMIN`;
- chỉ gán kho mà mình được làm việc;
- chỉ sửa, khóa, đặt lại mật khẩu người dùng có vai trò mình gán được (nên không chiếm được tài khoản quản trị);
- chỉ đưa vào vai trò những quyền mình có. Vi phạm → `403 FORBIDDEN`.

Vai trò `ADMIN` là vai trò hệ thống: luôn có mọi quyền, không xóa được. Vai trò còn người dùng không xóa được (`409 IN_USE`). Tên vai trò là dữ liệu, không dịch; nhãn quyền được dịch.

**Nhật ký thao tác (`audit_logs`).** Ghi trong cùng transaction với thay đổi (thay đổi bị hoàn tác thì không có dòng nhật ký), trừ đăng nhập thành công / thất bại được ghi riêng để vẫn còn khi đăng nhập lỗi. Không bao giờ ghi mật khẩu hay mã băm.

| Thao tác | Đối tượng | Giá trị lưu |
|---|---|---|
| `LOGIN`, `LOGIN_FAILED`, `ACCOUNT_LOCKED` | `USER` | Số lần sai, ngưỡng; tên đăng nhập khi tài khoản không tồn tại; `client = PDA` khi đăng nhập trên PDA |
| `LOGOUT`, `REFRESH_TOKEN_REUSE` | `USER` | — |
| `CREATE`, `UPDATE` | `USER`, `ROLE` | Ảnh chụp trước / sau: hồ sơ, vai trò, kho; mã quyền |
| `DELETE` | `ROLE` | Ảnh chụp trước khi xóa |
| `LOCK`, `UNLOCK`, `PASSWORD_RESET`, `PASSWORD_CHANGE` | `USER` | Trạng thái trước / sau |
| `UPDATE` | `SETTING` (`entity_id` = kho, trống là giá trị chung) | Khóa, phạm vi, giá trị trước / sau |
| `LOT_SUBSTITUTION` | `TASK` | Lô trước / sau (mục 8.7) |

Màn hình nhật ký (`/system/audit`) lọc theo thao tác, đối tượng, mã đối tượng và khoảng ngày, mở từng dòng để so sánh từng trường trước / sau.

### 8.20. Nhập dữ liệu gốc từ Excel

Áp dụng cho sản phẩm và vị trí (MD-07). Người dùng tải file mẫu, điền, bấm **Kiểm tra** (chạy thử, không ghi), sửa lỗi, rồi bấm **Nhập**.

- **File mẫu.** Trang đầu: dòng 1 là tiêu đề dạng `Nhãn (khóa)`, dấu `*` là cột bắt buộc, dòng 2 là ví dụ; cột mã và barcode định dạng văn bản để Excel không đổi thành số mũ. Trang hai giải thích từng cột. Hệ thống nhận cột theo **khóa** trong ngoặc, nên nhãn tiếng Việt hay tiếng Anh, thứ tự cột, cột thừa đều không sao. Thiếu cột bắt buộc → từ chối cả file (`400`).
- **Khớp theo mã.** Sản phẩm khớp theo SKU, vị trí khớp theo mã trong kho đang chọn (không phân biệt hoa thường). Mã có rồi thì cập nhật, chưa có thì tạo. Mã đơn vị, danh mục, khu tra theo mã.
- **Ô trống.** Cờ (Y / N, có / không, 1 / 0) để trống: sản phẩm mới lấy mặc định, sản phẩm có rồi giữ nguyên. Các cột còn lại để trống nghĩa là xóa giá trị.
- **Kiểm tra cả file trước.** Mỗi lỗi có số dòng Excel, khóa cột và lời giải thích: thiếu, quá dài, không phải số, mã không tồn tại, mã lặp trong file, barcode đã dùng, tồn tối đa nhỏ hơn tối thiểu, đổi đơn vị cơ sở của sản phẩm đã có giao dịch kho. **Có một lỗi là không ghi dòng nào**, để file luôn là nguồn đúng và nhập lại được nhiều lần.
- **Giới hạn.** Tối đa 5000 dòng và 10 MB mỗi file. Mỗi lần nhập thành công ghi một dòng nhật ký `IMPORT` (`PRODUCT` / `LOCATION`) với số dòng tạo, cập nhật.

### 8.21. Chuyển kho

Phiếu chuyển kho (`transfer_orders`, số `CK-…`) đưa hàng từ một kho sang kho khác trong hệ thống. Nó **không tự chuyển tồn**: hàng đi theo đúng luồng xuất ở kho đi và luồng nhập ở kho đến, nên vẫn có soạn, đóng gói, quét kiểm tra và sổ giao dịch `SHIP` / `RECEIPT` như mọi chứng từ khác.

```mermaid
stateDiagram-v2
  [*] --> DRAFT
  DRAFT --> CONFIRMED: confirm (creates outbound order)
  DRAFT --> CANCELLED: cancel
  CONFIRMED --> IN_TRANSIT: outbound order shipped (creates inbound order)
  CONFIRMED --> CANCELLED: cancel (cancels outbound order)
  IN_TRANSIT --> COMPLETED: inbound order received or closed
  CONFIRMED --> COMPLETED: shipped with nothing picked
```

1. **Nháp.** Kho đi là kho người tạo được làm việc; kho đến là bất kỳ kho nào đang hoạt động, khác kho đi. Mỗi sản phẩm một dòng. Màn hình hiện tồn khả dụng ở kho đi bên cạnh từng dòng.
2. **Xác nhận** → tạo đơn xuất loại `TRANSFER` ở kho đi, đã xác nhận, `external_ref` = số phiếu chuyển kho, người nhận = tên và địa chỉ kho đến. Đơn này phân bổ (luật phân bổ theo loại đơn `TRANSFER`, mục 8.5), soạn, đóng gói và giao như đơn bán.
3. **Xuất giao** đơn xuất → phiếu chuyển kho sang `IN_TRANSIT` và hệ thống tạo **phiếu nhập loại `TRANSFER` ở kho đến**, đã xác nhận: mỗi dòng là một cặp sản phẩm + lô **thực tế đã xuất**, theo đơn vị cơ sở, kèm số lô và hạn dùng. Người giao không cần quyền ở kho đến.
4. **Đang vận chuyển** = đã xuất − đã nhận. Tồn này không nằm trong kho nào (đã ghi `SHIP` ở kho đi, chưa ghi `RECEIPT` ở kho đến) và hiện trên màn hình chuyển kho.
5. **Nhận ở kho đến** như phiếu nhập thường (mục 8.3). Khi phiếu nhập chỉ báo trước **một** lô cho sản phẩm, quét hàng không có lô thì hệ thống dùng lô đó (áp dụng cho mọi phiếu nhập có báo lô trước).
6. Kho đến nhận đủ (`RECEIVED`) hoặc **đóng phiếu nhập khi thiếu** → phiếu chuyển kho `COMPLETED`. Phần đã xuất mà không nhận được ghi là **hao hụt vận chuyển** trên phiếu chuyển kho.
7. **Hủy** chỉ được trước khi giao. Hủy phiếu chuyển kho thì hủy luôn đơn xuất (trả hàng giữ, hàng đã soạn có tác vụ cất trả lại, mục 8.9); hủy đơn xuất từ màn hình xuất kho thì phiếu chuyển kho cũng thành `CANCELLED`. Phiếu nhập loại `TRANSFER` **không hủy được** (hàng đã rời kho đi), chỉ đóng.
8. **Quyền.** Xem: `INVENTORY_VIEW` và có quyền ở kho đi hoặc kho đến. Tạo, sửa, xác nhận, hủy: `TRANSFER_CREATE` và có quyền ở kho đi.

### 8.22. Thông báo realtime

Hai loại tin, cùng đi qua STOMP (mục 7.4.8):

- **Tin làm mới**: tác vụ thay đổi hoặc có cảnh báo tồn thì gửi lên kênh của kho. Không lưu; màn hình nhận tin thì tải lại dữ liệu đang xem. Mọi chỗ tạo hoặc đổi tác vụ (nhận hàng, đợt soạn, kiểm kê, bổ sung hàng, màn hình điều phối) đều được bắt ở tầng Hibernate, nên không phụ thuộc từng service có nhớ gửi hay không.
- **Thông báo riêng**: lưu vào bảng `notifications` trong cùng giao dịch với thay đổi gây ra nó, rồi đẩy tới `/user/queue/notifications` sau khi commit. Người dùng mở lại trang vẫn thấy trên chuông.

| Mã | Khi nào | Người nhận | Tham số | Mở tới |
|---|---|---|---|---|
| `TASK_ASSIGNED` | Giao tác vụ cho một người (`POST /tasks/{id}/assign`) | Người được giao, trừ khi tự giao cho mình | `taskNo`, `taskType` | Tác vụ trên PDA |
| `ADJUSTMENT_PENDING` | Gửi duyệt phiếu điều chỉnh, hoặc chênh lệch kiểm kê vượt ngưỡng tự duyệt | Người có `ADJUST_APPROVE` ở kho đó và quản trị viên, trừ người gửi | `adjNo` | Phiếu điều chỉnh |
| `ADJUSTMENT_APPROVED` / `ADJUSTMENT_REJECTED` | Duyệt / từ chối phiếu | Người lập phiếu | `adjNo`, `reason` (khi từ chối) | Phiếu điều chỉnh |
| `TRANSFER_IN_TRANSIT` | Kho đi giao hàng chuyển kho, phiếu nhập ở kho đến được tạo | Người có `INBOUND_RECEIVE` ở kho đến | `transferNo`, `from`, `inboundOrderNo` | Phiếu nhập |
| `STOCK_ALERTS` | Job cảnh báo 07:00, khi có hàng dưới mức tối thiểu hoặc sắp hết hạn | Người có `INVENTORY_VIEW` ở kho đó | `warehouse`, `LOW_STOCK`, `EXPIRING` | Tra cứu tồn, tab cảnh báo |

Quy tắc:

- Không lưu câu chữ: chỉ lưu `code` và `params`; web dịch theo ngôn ngữ người dùng đang chọn (mục 9.9).
- Realtime chỉ là tiện ích: gửi lỗi thì ghi log, không làm hỏng nghiệp vụ. Màn hình vẫn tự tải lại định kỳ, chỉ giãn ra 5 phút khi đang có kết nối.
- Người dùng chỉ đọc và đánh dấu thông báo của chính mình. Thông báo đã đọc giữ 90 ngày.

### 8.23. Tích hợp: API key và webhook

**API client.** Mỗi hệ thống bên ngoài (ERP, sàn TMĐT, đơn vị vận chuyển) là một client có mã, danh sách scope (`inbound:write`, `outbound:write`, `inventory:read`) và danh sách kho được phép.

- Key có dạng `wms_XXXXXXXX_<32 ký tự ngẫu nhiên>`. Chỉ lưu SHA-256 của cả key; 12 ký tự đầu lưu riêng để nhận ra trên màn hình. Key đầy đủ chỉ hiện một lần khi tạo hoặc đổi key.
- Mỗi client có một tài khoản dịch vụ `api.<mã>` (`users.is_service`). Chứng từ client tạo và nhật ký thao tác ghi tên tài khoản này. Tài khoản dịch vụ không đăng nhập bằng mật khẩu được và không hiện trong quản trị người dùng. Kho được phép là `user_warehouses` của tài khoản đó.
- Ngừng dùng, hết hạn hoặc đổi key có hiệu lực ngay trên máy chủ đã thao tác; máy chủ khác chậm tối đa 10 giây (bộ nhớ đệm kiểm tra key).

**Giới hạn tần suất gọi.** Mỗi client có một ngân sách số lần gọi mỗi phút: `api_clients.rate_limit_per_minute` nếu có, không thì cấu hình `integration.rateLimitPerMinute` (mặc định 600, tức 10 lần / giây). Giới hạn tính theo client, không theo key hay địa chỉ IP, và chỉ áp cho `/integrations/**`; người dùng trên màn hình không bị ảnh hưởng.

- Cửa sổ trượt một phút, ước lượng từ hai bộ đếm theo phút: số đã dùng = số lần của phút trước × phần phút trước còn nằm trong cửa sổ + số lần của phút này. Cách này không cho dồn gấp đôi ở ranh giới hai phút như bộ đếm theo phút cố định.
- Bộ đếm nằm trên Redis (khóa `wms:rl:<client>:<phút>`, sống 2 phút), nên mọi máy chủ dùng chung một ngân sách.
- Lần gọi bị từ chối không bị tính, nên client thử lại đúng sau `Retry-After` sẽ qua.
- Mọi câu trả lời kèm `X-RateLimit-Limit` và `X-RateLimit-Remaining`; bị từ chối thì 429 `RATE_LIMITED` kèm `Retry-After` (giây).
- Redis lỗi thì cho qua và ghi log cảnh báo: tích hợp vẫn chạy thay vì mọi lần gọi đều lỗi.
- Đổi giới hạn có hiệu lực sau tối đa 10 giây (cùng bộ nhớ đệm với key).

**Nhận chứng từ.** Khóa của một chứng từ là (kho, `externalRef`) trong các chứng từ chưa hủy; hai lần đẩy cùng lúc được xếp hàng bằng khóa tư vấn (advisory lock) của PostgreSQL.

| Tình huống | Kết quả |
|---|---|
| Chưa có | Tạo phiếu và xác nhận luôn (`CONFIRMED`), 201 |
| Đang `DRAFT` (tạo tay chưa xác nhận) | Thay nội dung rồi xác nhận, 200 `changed: true` |
| Đã xác nhận trở đi, cùng dòng hàng và cùng đối tác | 200 `changed: false`: coi là gửi lại sau khi mất kết nối |
| Đã xác nhận trở đi, nội dung khác | `EXTERNAL_REF_LOCKED` (409): kho đã bắt đầu làm; muốn đổi thì hủy rồi gửi chứng từ mới |
| Đã hủy | Lần đẩy sau tạo chứng từ mới cùng `externalRef` |

Chứng từ đi qua đúng các service của màn hình, nên mọi quy tắc (đơn vị quy đổi, lô bắt buộc, trạng thái) giữ nguyên. Phiếu nhập từ API chỉ nhận loại `PURCHASE` hoặc `CUSTOMER_RETURN`; đơn xuất từ API là `SALES`.

**Webhook (outbox).** Sự kiện được ghi vào `webhook_deliveries` trong cùng giao dịch với thay đổi: có commit thì chắc chắn gửi, rollback thì không gửi gì, máy chủ tắt giữa chừng cũng không mất. Mỗi webhook nhận sự kiện của các kho mà client được phép.

- Job gửi lấy các lần gửi đến hạn bằng `FOR UPDATE SKIP LOCKED` và giữ chỗ 2 phút, nên nhiều máy chủ không gửi trùng; lời gọi HTTP chạy ngoài giao dịch, chờ tối đa 10 giây, không theo chuyển hướng.
- Bên nhận trả 2xx là xong. Lỗi thì thử lại sau 1 phút, 5 phút, 15 phút, 1 giờ, 3 giờ, 6 giờ, 12 giờ, 24 giờ; sau 9 lần là `DEAD`, người quản trị bấm gửi lại được.
- Gửi ít nhất một lần: một sự kiện có thể đến nhiều lần, bên nhận bỏ trùng theo `X-WMS-Event-Id`. Thứ tự giữa các sự kiện không được bảo đảm khi có lần gửi lỗi.
- `inventory.changed` gộp mọi sản phẩm đổi tồn trong một giao dịch thành một sự kiện cho mỗi kho, mang số tổng mới. Bên nhận nên coi `GET /integrations/inventory` là nguồn chuẩn và dùng sự kiện để biết lúc cần đồng bộ.
- Chống SSRF: chỉ nhận URL HTTPS trỏ tới địa chỉ công khai, kiểm tra cả khi lưu lẫn trước mỗi lần gửi (tên miền có thể đổi địa chỉ). `WMS_WEBHOOKS_ALLOW_INSECURE=true` bỏ kiểm tra này, chỉ dùng khi phát triển.
- Secret ký phải giữ bản gốc để ký nên được lưu nguyên trong cơ sở dữ liệu; chỉ trả ra khi tạo hoặc đổi secret.

### 8.24. Soạn gộp rồi chia (batch picking)

Đợt soạn có hai cách: `DISCRETE` soạn từng đơn (như cũ) và `BATCH` soạn gộp nhiều đơn rồi chia. Soạn gộp hợp với kho TMĐT có nhiều đơn nhỏ cùng mã hàng: thay vì đi lấy cùng một ô kệ nhiều lần, nhân viên lấy một lần tổng số rồi chia ở khu đóng gói.

**Phát lệnh đợt `BATCH`:**

| Bước | Chi tiết |
|---|---|
| Ô chia | Mỗi đơn được gán một ô `sort_slot` = 1, 2, … theo ưu tiên rồi id đơn |
| Gộp | Các reservation cùng vị trí, sản phẩm, lô của mọi đơn trong đợt thành một **tác vụ cha** (`ref_type` = `WAVE`, `ref_id` = đợt, số lượng = tổng, ưu tiên = ưu tiên cao nhất). Mỗi đơn vẫn giữ **tác vụ con** của mình (`parent_task_id` trỏ tới tác vụ cha). Nhóm chỉ có một reservation giữ là tác vụ thường |
| Thứ tự | Các nhóm theo lộ trình rắn bò như đợt thường (mục 8.6), lấy vị trí của lần lấy đầu tiên |

**Tác vụ con không được giao riêng:** `/tasks/next` bỏ qua chúng, mọi thao tác (nhận, bắt đầu, xác nhận, hủy) trên tác vụ con trả `INVALID_STATE`. Bảng tác vụ chỉ hiện tác vụ cha; trang chi tiết đơn vẫn thấy tác vụ con của đơn.

**Xác nhận tác vụ gộp:** kiểm tra vị trí, sản phẩm, lô như mục 8.7, nhưng **không cho đổi lô** (một lô đang phục vụ nhiều đơn). Số lượng xác nhận được chia cho các tác vụ con theo thứ tự ưu tiên đơn, rồi id đơn; mỗi tác vụ con đi qua đúng logic soạn của một đơn (chuyển tồn kèm giữ hàng sang khu đóng gói, tách reservation khi soạn một phần), nên mỗi đơn nhận đúng phần hàng của mình trên sổ sách.

**Báo thiếu trên tác vụ gộp:** số tìm thấy chia cho đơn gấp trước; mỗi đơn còn thiếu được xử lý như báo thiếu của một đơn (nhả giữ, chuyển phần còn trên sổ sang `HOLD`, kiểm đột xuất, phân bổ lại từ vị trí khác). Kết quả là tổng của các đơn. Tác vụ phân bổ lại là tác vụ thường.

**Thay đổi từ phía đơn:** hủy hoặc bỏ phân bổ một đơn hủy tác vụ con của đơn đó, tác vụ cha giảm số lượng còn lại (= đã làm + phần còn của các con đang mở) và tự đóng khi không còn con nào mở.

**Tách tác vụ gộp:** hủy tác vụ cha (quyền `TASK_ASSIGN`) trả các tác vụ con đang mở về hàng đợi thành tác vụ thường của từng đơn; phần đã soạn giữ nguyên, tác vụ cha đóng `DONE` (nếu đã soạn một phần) hoặc `CANCELLED`.

**Chia hàng (sort to order):** hàng của đợt gộp tới khu đóng gói lẫn lộn trong một thùng. Ở trạm chia, nhân viên quét từng món (số lượng theo đơn vị quét, barcode thùng nhân hệ số, GS1 lấy số lượng trên nhãn):

| Quy tắc | Chi tiết |
|---|---|
| Ô nhận | Đơn gấp nhất (ưu tiên, rồi số ô) có dòng cùng sản phẩm còn `picked_qty` − `sorted_qty` > 0. Nếu số quét vượt nhu cầu ô đó, phần dư sang ô kế tiếp |
| Ghi nhận | Cộng `outbound_order_lines.sorted_qty`. Chia không chuyển tồn (hàng vẫn ở khu đóng gói, giữ hàng đã theo đơn từ lúc soạn) |
| Lỗi | Sản phẩm không có gì chờ chia trong đợt, hoặc quét nhiều hơn số còn chờ chia: `INVALID_STATE` |
| Ô đủ | Đơn đã soạn xong (`PICKED`) và mọi dòng có `sorted_qty` = `picked_qty` |
| Đóng gói | Đơn thuộc đợt `BATCH` chỉ đóng gói được phần đã chia vào ô của nó (từng dòng: `sorted_qty` − đã đóng gói); vượt thì `INVALID_STATE` "chia hàng trước khi đóng gói" |

**Lấy hàng ra khỏi ô** (từ bản 0.35, `POST /waves/{id}/sort/{orderId}/remove`): khi bỏ nhầm ô, hoặc không chắc trong ô có gì, nhân viên bấm *Lấy ra* trên ô rồi quét từng món lấy ra (số lượng như khi chia):

| Quy tắc | Chi tiết |
|---|---|
| Lấy được | Chỉ phần đã chia mà chưa đóng gói của đơn đó (từng dòng: `sorted_qty` − đã đóng gói), dòng sau trước; vượt thì `INVALID_STATE` kèm số còn lấy được. Đơn phải thuộc đợt và đang `PICKING`, `PICKED` hoặc `PACKED` (đơn đã hủy thì hàng trong ô về kệ theo tác vụ `MOVE`, mục 8.9) |
| Ghi nhận | Trừ `sorted_qty`; hàng trở lại chờ chia, lần quét chia sau chỉ ô cần nó. Không chuyển tồn. Ghi audit log `SORT_REMOVE` (đợt, ô, SKU, số lượng) |
| Màn hình | Ô số lớn màu cam "đã lấy ra khỏi ô", nhắc để hàng lại vào thùng chờ chia |

Soạn theo cụm vào xe nhiều ngăn (không cần chia) ở mục 8.29. Chưa có: đèn báo ô (put-to-light).

### 8.25. Quản lý serial

Sản phẩm bật `track_serial` (điện thoại, laptop, đồ điện máy có bảo hành) được theo dõi **từng đơn vị** bằng số serial. Serial được ghi nhận ở những chỗ hàng vào hoặc ra khỏi kho: nhận hàng, đóng gói (và giao đi), khách trả hàng. Di chuyển trong kho (cất hàng, chuyển vị trí, soạn hàng) không theo dõi theo serial: tồn kho vẫn tính theo vị trí, sản phẩm, lô như mục 8.1.

**Nhập serial:**

| Quy tắc | Chi tiết |
|---|---|
| Số lượng | Một serial cho mỗi đơn vị cơ sở: số lượng quét (đã quy đổi, kể cả hàng hỏng) phải là số nguyên và bằng số serial, sai thì `SERIAL_COUNT_MISMATCH` |
| Chuẩn hóa | Bỏ khoảng trắng hai đầu, viết hoa; tối đa 64 ký tự, không có khoảng trắng hay ký tự điều khiển (`SERIAL_INVALID`) |
| Trùng | Một serial quét hai lần trong cùng yêu cầu: `SERIAL_DUPLICATE`. Serial là duy nhất theo sản phẩm (`product_id`, `serial_no`) |
| GS1 | Nhãn GS1-128 có AI 21 điền sẵn serial đầu tiên |

**Vòng đời (`serial_numbers.status`):**

| Sự kiện | Điều kiện | Trạng thái sau |
|---|---|---|
| Nhận hàng (`POST /receipts/{id}/scan`) | Serial mới, hoặc serial đã giao đi / đã trả nhà cung cấp / thất lạc quay lại (hàng chuyển kho tới, hàng mua lại). Serial đang ở trong một kho: `SERIAL_NOT_AVAILABLE` | `IN_STOCK` |
| Xóa dòng nhận | Serial mới bị xóa hẳn; serial quay lại trở về trạng thái và kho trước đó | |
| Soạn hàng (`POST /tasks/{id}/confirm`, `/short`), khi `{outbound.serialAtPick}` = true | Một serial cho mỗi đơn vị lấy khỏi kệ (cả phần tìm thấy khi báo thiếu). Serial `IN_STOCK` (hoặc `MISSING`, nay đã tìm thấy) ở kho của tác vụ, cùng lô với tác vụ nếu serial đã biết lô (sai lô: `WRONG_LOT`). Serial chưa từng ghi nhận được tạo mới như khi đóng gói. Serial ghi theo dòng đơn; soạn gộp chia serial cho các đơn theo thứ tự quét | `PICKED` |
| Đóng gói (`POST /packages/{id}/scan`) | Đơn có serial đã soạn (`PICKED`) của sản phẩm: **chỉ nhận các serial đó**, sai thì `SERIAL_NOT_PICKED` kèm danh sách serial đang chờ. Serial đã soạn cho đơn khác **cùng đợt** (soạn gộp rồi chia, có thể chia nhầm máy) được nhận bằng cách đổi chỗ: một serial cùng lô của đơn này chuyển sang đơn kia. Serial vừa được nhả ra từ một đơn **cùng đợt đã hủy** (sự kiện gần nhất là `UNPICKED` của đơn đó: máy nằm nhầm trong ô đơn này khi đơn kia bị hủy) cũng được nhận: nó thành `PICKED` cho đơn này, một serial cùng lô đang chờ của đơn này về `IN_STOCK` (`UNPICKED`), vì máy đó đang nằm trong ô đơn đã hủy và về kệ cùng hàng của đơn ấy (từ bản 0.35). Đơn không có serial đã soạn (tắt cài đặt, soạn trước khi bật): serial `IN_STOCK` ở đúng kho của đơn; serial **chưa từng ghi nhận** vẫn được nhận và tạo mới (hàng vào kho trước khi bật theo dõi, tồn đầu kỳ, điều chỉnh tăng). Serial ghi theo dòng đơn và lô của thùng | `PACKED` |
| Bỏ hàng khỏi thùng | Serial đã soạn trở lại `PICKED` trên dòng đơn cũ (hàng vẫn ở bàn đóng gói); serial nhận lúc đóng gói về `IN_STOCK` | `PICKED` / `IN_STOCK` |
| Hủy đơn đã soạn hoặc đã đóng gói | Serial trong thùng và serial `PICKED` của đơn (sự kiện `UNPICKED`); hàng về kệ theo tác vụ `MOVE` (mục 8.9) | `IN_STOCK` |
| Giao (`POST /shipments/{id}/ship`) | Mỗi dòng thùng có serial phải đủ một serial mỗi đơn vị (có thể thiếu nếu bật theo dõi sau khi đóng gói), thiếu thì `SERIAL_COUNT_MISMATCH` và phải mở lại thùng đóng lại | `SHIPPED` |
| Khách trả (`POST /return-orders/{id}/receive`) | Phiếu trả có đơn gốc: serial phải đã giao theo đơn đó (`SERIAL_NOT_ON_ORDER`). Phiếu không có đơn gốc: serial lạ vẫn nhận, kèm cảnh báo `SERIAL_UNKNOWN`. Serial chưa giao: `SERIAL_NOT_AVAILABLE` | `IN_RETURN` |
| Đóng phiếu trả | Theo cách xử lý: nhập lại kho `IN_STOCK`, hủy bỏ `SCRAPPED`, trả nhà cung cấp `RETURNED_TO_VENDOR` | |
| Hoàn tất kiểm kê | Serial quét được ở kệ: `IN_STOCK` tại kho kiểm. Serial trong kho không ai thấy khi phiếu bao trọn hàng của sản phẩm: `MISSING` (mục 8.10) | `IN_STOCK` / `MISSING` |

**Kiểm tra hàng trả:** dòng có serial chia thành nhiều phần (ví dụ 1 máy tốt nhập lại, 1 máy hỏng hủy) thì mỗi phần phải chỉ rõ serial của nó, số serial bằng số lượng của phần. Dòng chỉ có một phần thì mọi serial theo phần đó.

**Lịch sử:** mọi thay đổi ghi một dòng `serial_events` (sự kiện, trạng thái trước và sau, kho, chứng từ, người làm, thời điểm); bảng chỉ INSERT, trừ khi xóa dòng nhận một serial mới (serial đó coi như chưa từng có). Trang tra cứu serial (`/inventory/serials`) cho biết đơn vị đang ở đâu, đã giao theo đơn nào cho khách nào, phục vụ bảo hành và đổi trả.

**Quét serial khi soạn hàng** (từ bản 0.33, `{outbound.serialAtPick}`, mặc định bật): tác vụ `PICK` của hàng có serial trả `serialsRequired` = true; PDA hiện ô quét serial và chỉ cho xác nhận (hoặc báo thiếu) khi số serial bằng số lượng. Nhờ vậy serial rời kệ được ghi ngay lúc lấy hàng, và bàn đóng gói (`GET /outbound-orders/{id}/packing`, `pickedSerials` từng dòng) biết phải đóng đúng những máy nào. Tắt cài đặt thì serial chỉ quét khi đóng gói như trước.

Serial đã đóng gói được in trên phiếu giao hàng (mục 8.8) và gửi trong `serials[]` của `GET /integrations/outbound-orders/{externalRef}` và webhook `outbound.shipped` (mục 7.4.9).

### 8.26. Pallet và mã LPN

LPN (license plate number) là mã dán trên một pallet hoặc thùng hàng. Nhờ LPN, nhân viên cất hoặc chuyển cả pallet bằng hai lần quét (nhãn LPN, vị trí đến) thay vì quét từng mã hàng, từng lô.

**Mô hình:** `lpns` ghi pallet đang ở vị trí nào, `lpn_contents` ghi bên trong có gì (sản phẩm, lô, số lượng). Đây là **lớp theo dõi đặt trên tồn kho theo vị trí** (mục 8.1): tồn kho, giữ hàng, sổ giao dịch vẫn tính theo vị trí, sản phẩm, lô, trạng thái như cũ, nên mọi luồng hiện có chạy không đổi.

| Trạng thái | Ý nghĩa |
|---|---|
| `NEW` | Đã tạo mã và in nhãn, chưa dùng |
| `ACTIVE` | Đang chứa hàng, đặt tại `location_id` |
| `EMPTY` | Hết hàng; không còn vị trí, nhãn dùng lại được cho lần nhận sau |
| `SHIPPED` | Đã giao nguyên pallet; nhãn đi theo hàng, không dùng lại (nhận vào, gộp vào: `INVALID_STATE`) |

**Nhận hàng vào pallet:** màn nhận hàng có thanh "Pallet": quét nhãn LPN in sẵn hoặc bấm "Pallet mới" (tạo mã và in nhãn). Mọi lần quét sau đó gửi `lpnCode` và cộng vào pallet. LPN phải có sẵn trong kho (`LPN_NOT_FOUND`). LPN `NEW` / `EMPTY` được đặt tại vị trí nhận; LPN đang `ACTIVE` ở vị trí khác thì không nhận thêm. Xóa dòng nhận thì số lượng rời khỏi pallet. Hoàn tất phiếu nhận: tác vụ cất hàng của các dòng trong pallet mang `tasks.lpn_id`.

**Cất và chuyển nguyên pallet (`POST /lpns/{id}/move`):**

| Trường hợp | Xử lý |
|---|---|
| Phiếu nhận của pallet chưa hoàn tất | Từ chối: hoàn tất nhận hàng trước |
| Pallet có tác vụ cất hàng đang mở | Hoàn tất từng tác vụ tới vị trí quét, cùng kiểm tra như cất từng tác vụ (khu phù hợp trạng thái hàng, sức chứa; quản lý được bỏ qua sức chứa) |
| Pallet không có tác vụ | Chuyển toàn bộ hàng bên trong (giao dịch `MOVE`, `ref_type` = `LPN`), giữ nguyên trạng thái tồn; vị trí đến phải nhận được trạng thái đó |
| Có hàng trong pallet đang được giữ cho đơn xuất | Từ chối: soạn hoặc bỏ phân bổ trước, giữ hàng không đi theo pallet |

**Gộp và tách pallet (`POST /lpns/{id}/transfer`):** chuyển hàng từ pallet nguồn sang pallet nhận **trong cùng một vị trí**. Không gửi danh sách hàng thì chuyển hết (**gộp**: dồn hai pallet lẻ thành một); gửi `items[]` (sản phẩm, lô, số lượng) thì chỉ chuyển phần đó (**tách**: tách một phần sang pallet khác, ví dụ để chuyển đi chỗ khác hay giao riêng).

| Quy tắc | Chi tiết |
|---|---|
| Pallet nhận | LPN `ACTIVE` ở cùng vị trí với pallet nguồn, hoặc nhãn `NEW` / `EMPTY` (được đặt tại vị trí đó và thành `ACTIVE`). Pallet ở vị trí khác: chuyển pallet về cùng chỗ trước. Không chuyển vào chính nó |
| Không được tham gia | Pallet có phiếu nhận chưa hoàn tất hoặc còn tác vụ cất hàng đang mở: cất xong rồi mới gộp / tách |
| Số lượng | Mỗi dòng lấy ra lớn hơn 0 và không quá số pallet đang có của sản phẩm, lô đó |
| Tồn kho | **Không đổi**: hàng vẫn ở vị trí cũ, chỉ đổi pallet chứa nó, nên không sinh giao dịch kho và không ảnh hưởng hàng đã giữ cho đơn |
| Pallet nguồn hết hàng | Chuyển `EMPTY`, nhãn dùng lại được |
| Lịch sử | Ghi nhật ký kiểm toán `LPN_TRANSFER` (pallet nhận, gộp hay tách, các dòng đã chuyển) |

Trên PDA, màn pallet có nút *Gộp / tách pallet*: quét pallet nguồn, nhập số lấy ra cho từng mã (để trống là chuyển hết), rồi quét LPN nhận. Trang quản lý LPN có cùng chức năng trong hộp chi tiết pallet. Muốn tách rồi chuyển phần tách đi nơi khác: tách sang nhãn mới, sau đó *Chuyển cả pallet* như trên.

**Hàng rời pallet bằng luồng khác:** soạn hàng, điều chỉnh, kiểm kê, cất từng tác vụ, chuyển lẻ… chỉ làm giảm tồn tại vị trí. Trước khi giao dịch commit, ở mỗi (vị trí, sản phẩm, lô) vừa giảm, nếu tổng trong các pallet tại đó lớn hơn tồn thực có thì phần chênh được trừ khỏi pallet, **pallet ít hàng nhất trước** (pallet đã mở). Pallet hết hàng chuyển `EMPTY`. Hàng tăng thêm tại vị trí (kiểm kê thừa, nhập lẻ) là hàng rời, không tự vào pallet.

**Mã SSCC-18** (từ bản 0.34): khi cấu hình `{outbound.gs1CompanyPrefix}` (mã doanh nghiệp GS1, 6–12 chữ số), mỗi LPN được cấp một SSCC lúc tạo mã hoặc lần in nhãn đầu: số mở rộng `0` + mã doanh nghiệp + số tham chiếu (lấy từ sequence `sscc_serial_seq`, đủ 16 chữ số) + số kiểm tra GS1. SSCC duy nhất, lưu ở `lpns.sscc`. Mọi ô quét pallet nhận cả mã LPN lẫn SSCC (18 chữ số, dạng `(00)…` hay nhãn GS1-128 máy quét gửi lên). Không cấu hình thì không dùng SSCC.

**Nhãn pallet** (`GET /lpns/labels?format=pdf`, khổ A6 105 × 148 mm, theo kiểu nhãn logistic GS1): kho, mã LPN chữ lớn và Code 128, danh sách hàng (SKU · lô · số lượng, tối đa 7 dòng), đơn đã lấy pallet (nếu có), và khi có SSCC thì mã vạch **GS1-128 `(00)` + SSCC** ở cuối nhãn. ZPL vẫn là nhãn 100 × 50 mm như trước.

**Xuất nguyên pallet** (từ bản 0.34):

| Bước | Quy tắc |
|---|---|
| Phân bổ (`{outbound.fullPalletFirst}`, mặc định bật) | Trong các lô mà chiến lược FIFO / FEFO vẫn sẽ dùng cho số cần giữ (không phá thứ tự lô), pallet **một mã hàng một lô**, đang `ACTIVE`, không có tác vụ cất đang mở, chưa thuộc đơn nào và **không lớn hơn số còn cần** được giữ trọn trước, pallet lớn trước; phần còn lại giữ như cũ. Nhờ vậy tác vụ soạn rơi đúng vào vị trí có pallet |
| Soạn (`POST /tasks/{id}/pick-lpn`) | Trên PDA, sau khi quét vị trí, bấm *Lấy nguyên pallet* rồi quét nhãn pallet (LPN hoặc SSCC). Pallet phải ở đúng vị trí đó (`state.lpnPickNotHere`), không đang nhận / chờ cất, chưa lấy cho đơn khác. Các tác vụ `PICK` đang mở của **cùng đơn tại vị trí đó** (tác vụ đang làm trước, không lấy tác vụ người khác đã nhận) phải phủ đủ từng sản phẩm, lô trên pallet; pallet có nhiều hơn số đơn cần thì từ chối, hướng dẫn **tách pallet** trước. Mỗi tác vụ được soạn phần của nó như soạn thường (giao dịch `PICK`), pallet chuyển tới khu đóng gói và ghi `lpns.outbound_order_id`. Không áp dụng cho soạn gộp và hàng có serial (soạn từng chiếc) |
| Pallet đã lấy cho đơn | Không chuyển, gộp, tách được (`state.lpnPicked`) cho tới khi giao hoặc hủy đơn |
| Đóng gói (`POST /outbound-orders/{id}/pallets`) | Bàn đóng gói liệt kê pallet chờ đóng (`pallets` trong `GET …/packing`); quét nhãn pallet hoặc bấm *Đóng nguyên pallet*: tạo **một kiện** `packages` có `lpn_id`, số kiện = SSCC (không có thì mã LPN), chứa đúng hàng trong pallet, đóng ngay (cân nặng tùy chọn) và in nhãn giao hàng; nhãn giao hàng của kiện SSCC in mã vạch GS1-128 `(00)`. Kiện pallet không mở lại để sửa (`state.palletPackage`); *Bỏ pallet ra* (`DELETE /packages/{id}`, khi chưa lên chuyến) trả pallet về trạng thái chờ đóng |
| Giao (`POST /shipments/{id}/ship`) | Như kiện thường; pallet chuyển `SHIPPED`, xóa nội dung, bỏ vị trí. Phiếu giao hàng ghi số kiện (SSCC) ở cột thùng |
| Hủy đơn | Pallet ở lại khu đóng gói và được trả tự do (`outbound_order_id` = null); hàng về kệ theo tác vụ `MOVE` như hàng lẻ (mục 8.9) |

Chưa có: LPN lồng nhau (thùng trong pallet), lấy nguyên pallet nhiều mã hàng cho nhiều dòng của nhiều đơn. Kiểm kê theo pallet: mục 8.10.

### 8.27. Mã PIN mở khóa PDA

PDA dùng chung trong ca, để trên xe nâng hoặc kệ. Sau một lúc không dùng, máy phải khóa để người khác không thao tác bằng tài khoản đang mở, nhưng người dùng quay lại không phải gõ cả mật khẩu trên bàn phím nhỏ: chỉ cần mã PIN.

**Đặt PIN:** trang `/pda/pin`, hỏi lại mật khẩu hiện tại (người mượn máy đang mở không đặt được PIN). PIN gồm 4–6 chữ số, không được là một số lặp (1111) hay dãy liên tiếp tăng hoặc giảm (1234, 4321), lỗi `PIN_WEAK`. Lưu BCrypt trong `users.pin_hash`. Quên PIN thì đăng nhập bằng mật khẩu rồi đặt lại.

**Khóa do server giữ**, không chỉ là màn hình che: khóa ghi `refresh_tokens.locked_at` trên phiên hiện tại. Từ đó `/auth/refresh` trả 423 `SESSION_LOCKED` và giữ cookie, nên tải lại trang hay mở tab mới (kể cả màn hình web) đều về màn khóa. Ứng dụng bỏ access token trong bộ nhớ khi khóa; access token đã cấp vẫn hợp lệ tới khi hết hạn (tối đa 15 phút) nhưng chỉ nằm trong bộ nhớ trang đã khóa.

| Khi | Xử lý |
|---|---|
| Không chạm, bấm phím, quét trong `auth.pdaLockMinutes` phút (mặc định 10, 0 là tắt) | Có PIN: khóa. Chưa có PIN: đăng xuất (thu hồi phiên) |
| Bấm 🔒 ở đầu màn hình PDA | Khóa ngay |
| Mở lại PDA sau khi tắt trình duyệt quá thời gian trên | Khóa ngay khi mở (thời điểm dùng cuối lưu trên máy) |
| Nhập đúng PIN | Mở khóa, xóa đếm sai, cấp token mới như làm mới phiên |
| Nhập sai PIN | Đếm trên phiên (`refresh_tokens.pin_failures`), báo số lần còn lại |
| Sai đủ `auth.maxPinAttempts` lần (mặc định 5) | Thu hồi cả chuỗi phiên (`revoke_reason` = `PIN_FAILED`), ghi nhật ký `PIN_ATTEMPTS_EXCEEDED`; phải đăng nhập bằng mật khẩu |
| Bấm "Đăng nhập tài khoản khác" trên màn khóa | Đăng xuất phiên đang khóa, về trang đăng nhập |

PIN chỉ mở được phiên đang có trên chính máy đó (cookie HttpOnly), không dùng để đăng nhập; số lần thử bị giới hạn theo phiên nên dò PIN không có lợi. Nhật ký ghi `PIN_SET`, `PIN_REMOVED`, `PIN_ATTEMPTS_EXCEEDED`.

### 8.28. Thông báo đẩy (Web Push)

Thông báo riêng (mục 8.22) đi qua STOMP nên chỉ tới khi trang WMS đang mở. Web Push đưa chúng tới thiết bị cả khi đã đóng trình duyệt hoặc PDA tắt màn hình, dưới dạng thông báo của hệ điều hành; bấm vào thì mở đúng màn hình (`link` của thông báo).

**Bật trên một thiết bị:** trang thông báo đẩy, bấm "Bật thông báo", trình duyệt hỏi quyền. Service worker `/sw.js` đăng ký với dịch vụ đẩy của trình duyệt (Chrome/Android: FCM; Firefox: Mozilla; Edge: Microsoft; Safari: Apple) bằng khóa công khai VAPID của server, rồi gửi `endpoint` và khóa của nó về `push_subscriptions`. Mỗi thiết bị chọn loại thông báo nhận (`codes`, mặc định tất cả). Mỗi người tối đa 20 thiết bị, thiết bị lâu không cập nhật bị bỏ trước.

**Khi nào đẩy:** mỗi lần `notifications` có dòng mới cho một người, sau khi giao dịch commit (giao dịch hủy thì không gửi), **chỉ khi người đó không có trang WMS nào đang kết nối STOMP**. Trang đang mở đã nhận trên chuông, đẩy thêm là báo lặp. PDA đang khóa PIN (mục 8.27) không giữ kết nối nên vẫn nhận đẩy.

| Thông báo | Tiêu đề | Độ khẩn |
|---|---|---|
| `TASK_ASSIGNED` | Tác vụ mới | `high` (đánh thức máy) |
| `ADJUSTMENT_PENDING`, `ADJUSTMENT_APPROVED`, `ADJUSTMENT_REJECTED` | Chờ duyệt / đã duyệt / bị từ chối điều chỉnh | `normal` |
| `TRANSFER_IN_TRANSIT` | Hàng chuyển kho đang tới | `normal` |
| `STOCK_ALERTS` | Cảnh báo tồn kho | `normal` |

Câu chữ do server soạn theo ngôn ngữ của người nhận (`users.locale`), vì service worker không có bộ dịch của trang. Nội dung được mã hóa đầu-cuối cho trình duyệt (RFC 8291, `aes128gcm`): dịch vụ đẩy không đọc được. Thông báo giữ ở dịch vụ đẩy tối đa 24 giờ nếu máy đang tắt.

**Gửi và lỗi:** gửi trên luồng riêng, lỗi chỉ ghi log. Dịch vụ đẩy trả 404 hoặc 410 (trình duyệt đã bỏ đăng ký, xóa dữ liệu) thì xóa thiết bị; lỗi khác tăng `failure_count`, 10 lần liên tiếp thì xóa.

**Bảo mật:**

- Server chỉ gửi tới HTTPS của các dịch vụ đẩy đã biết (`wms.push.allowed-hosts`), không gửi tới địa chỉ người dùng tự nhập (chặn SSRF).
- Khóa VAPID ký mọi lần gửi (JWT ES256, RFC 8292). Server tự tạo cặp khóa lần đầu và lưu trong `push_vapid_keys`; môi trường thật nên đặt cố định qua `WMS_PUSH_VAPID_PUBLIC_KEY` / `WMS_PUSH_VAPID_PRIVATE_KEY` và `WMS_PUSH_SUBJECT` (mailto hoặc https của đơn vị vận hành). Đổi khóa thì mọi thiết bị phải bật lại.
- **Đăng xuất gỡ thiết bị khỏi tài khoản** (máy dùng chung không nhận thông báo của người trước); trình duyệt vẫn giữ quyền, người sau bật lại không bị hỏi lần nữa. Một `endpoint` đăng ký lại bởi người khác thì chuyển sang người đó.
- Cần trang chạy qua HTTPS (trên máy phát triển, `localhost` được coi là an toàn). iPhone/iPad chỉ nhận đẩy khi đã thêm WMS vào màn hình chính (iOS 16.4 trở lên).

### 8.29. Soạn theo cụm (cluster picking)

Cách soạn thứ ba của đợt soạn, `CLUSTER` (từ bản 0.36). Một người đẩy **xe nhiều ngăn**, mỗi ngăn đựng một thùng cho một đơn. Người soạn đi một vòng kệ, mỗi vị trí lấy một lần cho mọi đơn cần hàng ở đó, rồi bỏ thẳng vào ngăn của từng đơn. Hàng tới khu đóng gói đã tách sẵn theo đơn nên **không cần trạm chia** như soạn gộp (mục 8.24). Hợp với kho TMĐT có nhiều đơn nhỏ mà một người đi hết được trong một vòng.

| Bước | Quy tắc |
|---|---|
| Tạo đợt | Như đợt thường, chọn cách soạn *Soạn theo cụm*. Số đơn không vượt số ngăn của xe `{wave.clusterMaxOrders}` (mặc định 12), vượt thì `INVALID_STATE` |
| Phát lệnh | Như soạn gộp: mỗi đơn một ngăn `sort_slot` = 1, 2, … theo ưu tiên rồi id đơn; các lần lấy cùng vị trí, sản phẩm, lô của nhiều đơn gộp thành một tác vụ cha, mỗi đơn giữ tác vụ con; thứ tự theo lộ trình rắn bò (mục 8.6) |
| Nhãn ngăn xe | `GET /waves/{id}/cart-labels`: PDF khổ A6, mỗi đơn một nhãn có **số ngăn chữ rất lớn**, số đơn và mã vạch Code 128 của số đơn, người nhận. Dán lên thùng ở ngăn tương ứng trước khi đi soạn. Ở bàn đóng gói, quét nhãn thùng này là mở đúng đơn |
| Một xe, một người | Người đầu tiên nhận một tác vụ của đợt (`/tasks/next` hoặc nhận tay) **nhận luôn mọi tác vụ đang chờ của đợt**. `/tasks/next` trả tác vụ tiếp theo trên xe của mình (theo lộ trình) trước mọi tác vụ khác, và không giao cho người khác tác vụ của xe đang có người làm. Quản lý giao một tác vụ cho người khác thì cả xe chuyển theo; trả tác vụ về hàng đợi thì cả xe về |
| Soạn | Như soạn gộp: quét vị trí, quét hàng, xác nhận tổng số; số lượng được chia cho các đơn theo ưu tiên rồi số ngăn (mục 8.24). Tác vụ trả `cartPuts` (ngăn, đơn, số cần, số đã lấy). PDA hiện trước các ngăn sẽ nhận hàng (*#2 × 3*) |
| Bỏ vào ngăn | Soạn xong một vị trí, PDA hiện danh sách *số ngăn chữ lớn × số lượng*; người soạn bỏ hàng vào từng ngăn và quét nhãn thùng của ngăn (số đơn) hoặc gõ số ngăn. Sai ngăn thì báo lỗi; chỉ khi bỏ đủ mới qua lần soạn tiếp. Đây là bước kiểm tra trên PDA: sổ sách đã ghi hàng cho từng đơn từ lúc xác nhận soạn |
| Báo thiếu | Như soạn gộp: số tìm thấy chia cho đơn gấp trước, phần thiếu xử lý theo từng đơn |
| Danh sách soạn hàng | Cột đơn ghi ngăn và số lượng: `#1 ×5, #3 ×4` cho lần lấy dùng chung, `#2 PX-…` cho lần lấy của một đơn |
| Đóng gói | Không cần chia: đơn của đợt theo cụm đóng gói như đơn soạn từng đơn. Trạm chia (`POST /waves/{id}/sort`) từ chối đợt theo cụm |

Chưa có: đèn báo ngăn (put-to-light), xe có nhiều thùng cho một đơn lớn, gán mã xe cố định (hiện dùng nhãn thùng in theo đợt).

### 8.30. Chạy nhiều backend

Từ bản 0.37, có thể chạy nhiều backend cùng lúc sau một load balancer (để chịu tải hoặc dự phòng), dùng chung PostgreSQL và Redis. Backend không giữ trạng thái phiên: access token tự chứa, refresh token nằm trong cơ sở dữ liệu. Những phần trước đây chỉ đúng với một máy:

| Phần | Cách làm khi có nhiều backend |
|---|---|
| Tin realtime (STOMP, mục 7.4.8 và 8.22) | Mỗi backend giữ broker trong bộ nhớ cho các WebSocket nối vào nó. Tin phát ra (sau commit) được đăng lên kênh Redis pub/sub `wms:realtime` dạng `{ d: kênh, u: người nhận, p: nội dung }`; mọi backend nghe kênh này và giao cho các kết nối của mình, kể cả tin riêng `/user/queue/notifications`. Redis lỗi thì tin vẫn tới các kết nối của chính backend đó (màn hình vẫn tự tải lại định kỳ). Cấu hình `wms.realtime.bus` (`WMS_REALTIME_BUS`): `redis` (mặc định) hoặc `memory` (một máy, môi trường test) |
| Job theo giờ | Bảng `scheduled_locks`: khi đến giờ, mọi backend cùng chạy cron nhưng chỉ máy đầu tiên lấy được dòng của job mới chạy, các máy khác bỏ qua. Dòng được giữ **ít nhất 5 phút** (máy có đồng hồ chậm vài giây không chạy lại) và **nhiều nhất** theo từng job (máy chết giữa chừng không khóa job mãi). Áp dụng cho: phân loại ABC ban đêm (giữ tối đa 2 giờ), cảnh báo tồn kho buổi sáng, dọn refresh token, dọn lịch sử webhook (tối đa 30 phút) |
| Job gửi webhook | Đã an toàn: lấy các lần gửi đến hạn bằng `FOR UPDATE SKIP LOCKED` và giữ chỗ (mục 8.23) |
| Job bổ sung ô soạn hàng | Đã an toàn: khóa theo kho (`pg_advisory_xact_lock`) và tính cả hàng đang trên đường tới ô, nên chạy trên hai máy không sinh tác vụ trùng (mục 8.11) |
| Idempotency-Key, giới hạn tần suất API tích hợp | Đã dùng Redis chung (mục 7.1, 8.23) |
| Thông báo đẩy (Web Push) | Gửi từ backend tạo thông báo, một lần (mục 8.28) |

**Đã thử:** hai backend (cổng 8088 và 8089) cùng chạy; một WebSocket nối vào backend này nhận đủ tin `TASKS_CHANGED` khi phát lệnh và hủy đơn qua backend kia (theo cả hai chiều, không trùng); đặt cảnh báo tồn kho chạy mỗi phút trên cả hai máy thì chỉ một máy chạy và mỗi người nhận một thông báo.

**Khi triển khai:** load balancer chuyển tiếp WebSocket (`/ws`, header `Upgrade`); không cần sticky session. Mọi backend phải cùng `WMS_JWT_SECRET`.

### 8.31. Đóng gói và triển khai

Từ bản 0.39, cả hệ thống chạy trên Docker bằng một lệnh, đúng cấu hình nhiều backend ở mục 8.30:

```mermaid
flowchart LR
  B["Browser / PDA"] -->|"HTTP :8000"| N["nginx<br/>load balancer"]
  N -->|"/api, /ws"| B1["backend1"]
  N -->|"/api, /ws"| B2["backend2"]
  N -->|"other paths"| W["web<br/>Next.js standalone"]
  B1 --> P[("PostgreSQL 16")]
  B2 --> P
  B1 <-->|"wms:realtime"| R[("Redis 7")]
  B2 <--> R
```

| Thành phần | Cách đóng gói |
|---|---|
| `backend/Dockerfile` | Build jar bằng Maven (tải dependency một lần, đổi code không tải lại), chạy trên JRE 21 với người dùng không phải root, múi giờ `Asia/Ho_Chi_Minh`, healthcheck `/actuator/health`. Font PDF có dấu đã nằm trong jar |
| `web/Dockerfile` | `next build` dạng `standalone`, chạy `node server.js` (Node 24, cùng bản với máy dev để `npm ci` đọc đúng lock file) |
| `deploy/nginx.conf` | Một địa chỉ cho trình duyệt: `/api` và `/ws` (WebSocket, giữ kết nối tới 1 giờ) chia đều cho hai backend, không cần sticky session; còn lại tới web. Ghi đè `X-Forwarded-For` bằng địa chỉ thật của máy khách (nhật ký kiểm toán, đăng nhập), không chuyển tiếp giá trị máy khách tự gửi. Yêu cầu lỗi kết nối tới một backend được thử lại ở backend kia, chờ kết nối tối đa 2 giây; tên backend được phân giải lại qua DNS của Docker mỗi 10 giây (backend khởi động lại có thể đổi địa chỉ). Log ghi backend nào xử lý từng yêu cầu (`upstream=`). Không mở `/actuator` ra ngoài |
| `deploy/docker-compose.yml` | PostgreSQL, Redis, `backend1`, `backend2`, `web`, `nginx`; chỉ nginx mở cổng (`HTTP_PORT`, mặc định 8000). `backend1` chạy migration Flyway và tạo tài khoản admin trên cơ sở dữ liệu trống; `backend2` khởi động sau khi `backend1` sẵn sàng. Tên dự án `wms-deploy` khác với file compose dev ở thư mục gốc, nên hai bên không dùng chung container hay volume dữ liệu. Thiếu `DB_PASSWORD`, `WMS_JWT_SECRET` hay `WMS_ADMIN_PASSWORD` thì compose dừng và báo biến còn thiếu |

**Lệnh** (ở thư mục gốc, `.env` theo mẫu `.env.example`):

| Việc | Lệnh |
|---|---|
| Dựng và chạy | `docker compose -f deploy/docker-compose.yml --env-file .env up -d --build` |
| Xem trạng thái, log | `docker compose -f deploy/docker-compose.yml --env-file .env ps` (mọi lệnh đều cần `--env-file`, nếu không compose báo thiếu biến) và `... logs nginx` |
| Dừng (giữ dữ liệu) | `docker compose -f deploy/docker-compose.yml --env-file .env down` |
| Cập nhật phiên bản mới | Lấy mã mới rồi chạy lại lệnh dựng; backend chạy migration khi khởi động |
| Thêm backend | Thêm dịch vụ `backend3` như `backend2` và một dòng `server` trong `nginx.conf` |

**Khi đưa ra môi trường thật:** đặt HTTPS trước nginx (hoặc thêm chứng chỉ vào nginx). Cookie refresh token có cờ `Secure` và Web Push cần HTTPS; trình duyệt chỉ miễn cho `localhost`. Đặt `WMS_PUBLIC_URL` là địa chỉ người dùng mở. Sao lưu volume `pgdata` (hoặc `pg_dump`); Redis chỉ giữ dữ liệu tạm (khóa chống gửi trùng, tin realtime) nên không cần sao lưu.

**Đã thử:** dựng cả cụm từ đầu trên cơ sở dữ liệu trống (22 migration, tạo tài khoản admin); nạp dữ liệu mẫu và chạy đủ 15 bước nghiệp vụ (nhập, cất, xuất, soạn, đóng gói, giao, trả hàng, kiểm kê, điều chỉnh, pallet, đợt soạn gộp, báo cáo) qua `http://localhost:8000`; yêu cầu chia đều cho hai backend (77/74); WebSocket nối vào backend này nhận tin khi thao tác đi qua backend kia, bảng tác vụ trên trình duyệt tự cập nhật; dừng một backend thì mọi yêu cầu vẫn thành công (vài yêu cầu đầu chậm tối đa 2 giây), bật lại thì backend đó nhận việc trở lại; nhật ký ghi đúng địa chỉ máy khách.

### 8.32. Nhiều chủ hàng trong một kho (3PL)

Từ bản 0.40, một kho phục vụ nhiều chủ hàng (khách thuê kho). Mỗi chủ hàng có sản phẩm, nhà cung cấp, khách hàng, chứng từ và thiết lập riêng; nhân viên kho làm việc cho mọi chủ hàng trên cùng màn hình. Kho chỉ có một chủ hàng thì mọi thứ chạy như trước: không có ô chọn chủ hàng, máy chủ tự điền.

```mermaid
flowchart LR
  O["owners<br/>chủ hàng"] --> P["products<br/>SKU, barcode riêng"]
  O --> PT["partners<br/>NCC, khách riêng"]
  C["partners CARRIER<br/>dùng chung"] -.-> D
  O --> D["inbound / outbound / return /<br/>adjustment / transfer orders"]
  O --> S["settings<br/>riêng theo chủ hàng"]
  O --> A["api_clients<br/>gắn một chủ hàng"]
  P --> B["inventory_balances<br/>một vị trí có thể chứa hàng nhiều chủ"]
```

| Quy tắc | Cách làm |
|---|---|
| Mã | SKU, mã vạch (cả mã vạch đơn vị quy đổi) và mã đối tác chỉ cần không trùng trong một chủ hàng. Hai chủ hàng có thể cùng SKU, cùng mã vạch: đó là hai sản phẩm. Mã chủ hàng không đổi được sau khi tạo; chủ hàng của sản phẩm cũng vậy |
| Đối tác | Nhà cung cấp và khách hàng thuộc một chủ hàng; đơn vị vận chuyển dùng chung (không có chủ hàng). Danh sách đối tác lọc theo chủ hàng trả về cả đối tác dùng chung |
| Chứng từ | Phiếu nhập, đơn xuất, phiếu trả, phiếu điều chỉnh, phiếu chuyển kho thuộc đúng một chủ hàng. Không gửi `ownerId` thì lấy theo sản phẩm trên dòng (hoặc chủ hàng duy nhất). Hàng hai chủ hàng trên một chứng từ, hay nhà cung cấp / khách hàng của chủ hàng khác, bị từ chối. Phiếu trả theo đơn xuất lấy chủ hàng của đơn |
| Vị trí, đợt soạn, chuyến giao | Một vị trí được chứa hàng nhiều chủ hàng. Đợt soạn và chuyến giao được gộp đơn của nhiều chủ hàng |
| Kiểm kê | Phiếu kiểm kê có thể lọc theo chủ hàng (chọn vị trí có hàng của chủ hàng đó) nhưng vẫn đếm cả vị trí. Chênh lệch được tách thành một phiếu điều chỉnh cho mỗi chủ hàng |
| Quét mã | Mã trùng giữa các chủ hàng được hiểu theo việc đang làm: nhận hàng và đóng gói lấy sản phẩm của chủ hàng trên chứng từ, soạn và bổ sung hàng lấy sản phẩm của tác vụ, phân loại lấy sản phẩm còn chờ chia trong đợt; khi hàng của hai chủ hàng cùng mã đều đang chờ chia (hàng giống hệt nhau), màn chia ô hỏi chủ hàng của món vừa quét (API nhận `ownerId`), còn lấy hàng ra khỏi ô thì theo chủ hàng của đơn ở ô đó. Không phân biệt được thì báo `BARCODE_AMBIGUOUS` (409) kèm các mã chủ hàng; tra mã `/barcodes/resolve` nhận `ownerId` |
| Thiết lập | Thứ tự ưu tiên: chủ hàng > kho > chung. Đặt riêng được: dung sai nhập thừa, hạn dùng tối thiểu khi nhận, chiến lược xuất mặc định, hạn dùng còn lại tối thiểu khi xuất, cho đổi lô khi soạn, cho giao thiếu (mỗi đơn trong chuyến giao theo chủ hàng của đơn) |
| Báo cáo | Xuất nhập tồn, ABC, sắp hết hạn, chậm luân chuyển, giao đúng hạn nhận `ownerId`; tiêu đề ghi chủ hàng. Không lọc mà kho có nhiều chủ hàng thì năm báo cáo này thêm cột đầu *Chủ hàng* (hai chủ hàng có thể trùng SKU hoặc tên khách hàng; giao đúng hạn tách khách theo chủ hàng). Độ chính xác kiểm kê và năng suất vẫn tính cho cả kho |
| Chứng từ in | Khi kho có từ hai chủ hàng, nhãn vận chuyển và phiếu giao hàng ghi người gửi là "Tên chủ hàng · Tên kho" |
| API tích hợp | Khách API có thể gắn một chủ hàng: đẩy đơn theo SKU của chủ hàng đó, chỉ thấy chứng từ và tồn kho của chủ hàng đó; gửi mã chủ hàng khác thì nhận `CODE_NOT_FOUND`. Khách không gắn chủ hàng (hệ thống của chính kho) gửi `ownerCode` khi kho có nhiều chủ hàng |
| Xóa | Chủ hàng đã có sản phẩm, đối tác, chứng từ hay khách API thì không xóa được, chỉ ngừng hoạt động. Chủ hàng ngừng hoạt động không nhận dữ liệu mới |

**API:** `GET/POST /owners`, `GET/PUT/DELETE /owners/{id}` (xem: `MASTER_VIEW`, sửa: `MASTER_EDIT`). Các danh sách sản phẩm, đối tác, phiếu nhập, đơn xuất, phiếu trả, điều chỉnh, chuyển kho, kiểm kê nhận thêm `ownerId`; các phản hồi chứng từ có `ownerId`, `ownerCode`. `GET/PUT /settings` nhận `ownerId` (không đi cùng `warehouseId`).

**Giao diện:** màn hình Dữ liệu gốc → Chủ hàng. Ô chủ hàng ở mọi nơi gồm ba phần: ô mã chủ hàng (gõ hoặc quét mã, Enter để nhận), nút kính lúp mở hộp tìm theo mã hoặc tên, và ô tên chủ hàng chỉ đọc; gõ mã không khớp thì mở hộp tìm với đoạn đã gõ. Khi có từ hai chủ hàng, thanh tiêu đề có ô chủ hàng (để trống là tất cả chủ hàng): mọi danh sách lọc theo chủ hàng đã chọn và thêm cột Chủ hàng; form tạo chứng từ, sản phẩm, đối tác chọn sẵn chủ hàng đó, ô chọn sản phẩm chỉ gợi ý sản phẩm của chủ hàng; báo cáo theo hàng hóa lọc theo chủ hàng; trang thiết lập có phạm vi "Chủ hàng …"; khách API có ô chủ hàng.

**Chuyển dữ liệu cũ (V23):** tạo chủ hàng `DEFAULT` và gán cho mọi sản phẩm, nhà cung cấp, khách hàng và chứng từ đã có; ràng buộc duy nhất của SKU, mã vạch, mã đối tác, thiết lập đổi sang theo chủ hàng.

**Đã thử:** test tự động cho hai chủ hàng cùng SKU và mã vạch, chứng từ trộn chủ hàng, đối tác của chủ hàng khác, nhận hàng quét mã trùng, tra mã không rõ chủ hàng, thiết lập riêng (nhập thừa 10 % qua với chủ hàng cho 20 %, bị chặn với chủ hàng theo mức kho 5 %), khách API gắn chủ hàng, tách phiếu điều chỉnh khi kiểm kê vị trí chung. Trên dữ liệu dev: migration giữ nguyên dữ liệu cũ dưới chủ hàng `DEFAULT`; tạo chủ hàng thứ hai và sản phẩm trùng SKU, mã vạch qua giao diện; lọc theo chủ hàng trên thanh tiêu đề.

### 8.33. Cổng chủ hàng

Từ bản 0.41, người của chủ hàng (khách thuê kho) tự đăng nhập để xem tồn kho, theo dõi đơn, gửi đơn xuất và báo hàng sắp nhập, không cần gọi điện hay gửi email cho kho. Cổng dùng chung trang đăng nhập với nhân viên kho; sau khi đăng nhập, tài khoản chủ hàng vào thẳng `/portal`, nhân viên kho vào màn hình vận hành.

```mermaid
flowchart LR
  C["Client user<br/>users.owner_id"] -->|"PORTAL_VIEW, PORTAL_ORDER"| P["/api/v1/portal"]
  P -->|"owner and warehouses<br/>from the token"| D[("stock, orders,<br/>reports of one owner")]
  P -->|"create + confirm"| O["outbound / inbound order<br/>CONFIRMED"]
  O -->|"notification"| S["Warehouse staff<br/>OUTBOUND_ALLOCATE / INBOUND_RECEIVE"]
```

| Quy tắc | Cách làm |
|---|---|
| Tài khoản | Người dùng có `owner_id` là tài khoản chủ hàng. Quản trị tạo ở Hệ thống → Người dùng: chọn chủ hàng, vai trò **Chủ hàng** (`CLIENT`) và kho được dùng. Tài khoản chủ hàng chỉ được có vai trò gồm toàn quyền cổng (`PORTAL_*`); quyền cổng chỉ dành cho tài khoản chủ hàng. Đổi chủ hàng, vai trò hay kho thì phiên đăng nhập cũ bị thu hồi |
| Quyền | `PORTAL_VIEW`: xem tồn kho, đơn, báo cáo. `PORTAL_ORDER`: gửi và hủy đơn. Khi cấp token, tài khoản chủ hàng chỉ giữ quyền `PORTAL_*`, nhân viên kho không bao giờ có quyền `PORTAL_*`, dù vai trò ghi gì: mọi API vận hành kho đóng với chủ hàng, API cổng đóng với nhân viên |
| Phạm vi dữ liệu | Chủ hàng và kho lấy từ token, không từ yêu cầu. Chứng từ, sản phẩm của chủ hàng khác hoặc ở kho không được gán trả về 404 (không lộ là có tồn tại) |
| Chủ hàng ngừng hoạt động | Người của chủ hàng đó không đăng nhập được nữa |
| Gửi đơn xuất | Chọn khách hàng (của chủ hàng) hoặc chỉ ghi người nhận, đơn vị vận chuyển (dùng chung), ngày cần giao, dòng hàng theo SKU và đơn vị quy đổi. Đơn vào kho ở trạng thái `CONFIRMED`, loại `SALES`; người có quyền `OUTBOUND_ALLOCATE` ở kho đó nhận thông báo `CLIENT_OUTBOUND` |
| Báo hàng sắp nhập | Nhà cung cấp, ngày dự kiến, dòng hàng (có thể ghi lô, hạn dùng). Phiếu nhập `PURCHASE` ở trạng thái `CONFIRMED`; người có quyền `INBOUND_RECEIVE` nhận thông báo `CLIENT_INBOUND` |
| Hủy | Đơn xuất hủy được khi kho chưa phân bổ (`DRAFT`, `CONFIRMED`); phiếu nhập hủy được khi chưa nhận hàng. Kho nhận thông báo `CLIENT_CANCELLED` |
| Tồn kho | Mỗi sản phẩm một dòng: tồn thực tế, đã giữ cho đơn, có thể xuất (trạng thái `AVAILABLE` trừ phần đã giữ), tạm giữ / hỏng; mở xem theo lô và hạn dùng (hết hạn sớm trước). Không hiện vị trí trong kho |
| Báo cáo | Xuất nhập tồn, sắp hết hạn, chậm luân chuyển, giao đúng hạn, luôn lọc theo chủ hàng của tài khoản; xem trên màn hình hoặc tải Excel, PDF |

**API** (`/api/v1/portal`): `GET summary`, `GET stock`, `GET stock/{productId}/lots`, `GET products`, `GET partners?type=`, `GET/POST outbound-orders`, `GET outbound-orders/{id}`, `POST outbound-orders/{id}/cancel`, `GET/POST inbound-orders`, `GET inbound-orders/{id}`, `POST inbound-orders/{id}/cancel`, `GET reports`, `GET reports/{code}` (`format=json|xlsx|pdf`). Mọi yêu cầu đọc cần `warehouseId` của một kho được gán. `GET /auth/me` có thêm `owner` (mã, tên) với tài khoản chủ hàng.

**Giao diện** (`/portal`): thanh trên cùng ghi mã và tên chủ hàng, kho (chọn được khi có nhiều kho), ngôn ngữ, đổi mật khẩu; các trang Tổng quan (số mã đang có tồn, lô hết hạn trong 30 ngày, đơn đang xử lý, hàng sắp nhập, số đơn theo trạng thái), Tồn kho, Đơn xuất, Thông báo nhập, Báo cáo. Lần đăng nhập đầu phải đổi mật khẩu tạm như nhân viên kho.

**Chuyển dữ liệu (V24):** cột `users.owner_id`, quyền `PORTAL_VIEW`, `PORTAL_ORDER`, vai trò `CLIENT`.

**Đã thử:** test tự động cho tài khoản chủ hàng (vai trò sai bị từ chối, token chỉ có quyền cổng, API kho trả 403, API cổng trả 403 với nhân viên), tồn kho chỉ của chủ hàng mình, sản phẩm và chứng từ của chủ hàng khác trả 404, kho không được gán trả 403, gửi đơn xuất vào kho ở trạng thái đã xác nhận kèm thông báo, hàng của chủ hàng khác trên đơn bị từ chối, hủy đơn trước và sau khi phân bổ, gửi và hủy báo hàng sắp nhập, báo cáo được phép và không được phép, tải PDF, chủ hàng ngừng hoạt động không đăng nhập được.
---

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

---

## 10. Phụ lục A: Sơ đồ ERD (Mermaid)

Hiển thị được trên GitHub, GitLab, VS Code (extension Markdown Preview Mermaid). Ký hiệu `||--o{` nghĩa là một bản ghi cha – nhiều bản ghi con; nhãn là tên cột khóa ngoại.

```mermaid
erDiagram
  owners ||--o{ products : "owner_id"
  categories ||--o{ products : "category_id"
  uoms ||--o{ products : "base_uom_id"
  products ||--o{ product_uoms : "product_id"
  uoms ||--o{ product_uoms : "uom_id"
  owners ||--o{ partners : "owner_id"
  warehouses ||--o{ zones : "warehouse_id"
  warehouses ||--o{ locations : "warehouse_id"
  zones ||--o{ locations : "zone_id"
  products ||--o{ lots : "product_id"
  partners ||--o{ lots : "supplier_id"
  warehouses ||--o{ inventory_balances : "warehouse_id"
  locations ||--o{ inventory_balances : "location_id"
  products ||--o{ inventory_balances : "product_id"
  lots ||--o{ inventory_balances : "lot_id"
  warehouses ||--o{ inventory_transactions : "warehouse_id"
  products ||--o{ inventory_transactions : "product_id"
  lots ||--o{ inventory_transactions : "lot_id"
  locations ||--o{ inventory_transactions : "from_location_id"
  locations ||--o{ inventory_transactions : "to_location_id"
  users ||--o{ inventory_transactions : "performed_by"
  warehouses ||--o{ product_abc : "warehouse_id"
  products ||--o{ product_abc : "product_id"
  warehouses ||--o{ pick_faces : "warehouse_id"
  products ||--o{ pick_faces : "product_id"
  locations ||--o{ pick_faces : "location_id"
  warehouses ||--o{ putaway_rules : "warehouse_id"
  products ||--o{ putaway_rules : "product_id"
  categories ||--o{ putaway_rules : "category_id"
  zones ||--o{ putaway_rules : "target_zone_id"
  warehouses ||--o{ cycle_counts : "warehouse_id"
  owners ||--o{ cycle_counts : "owner_id"
  zones ||--o{ cycle_counts : "zone_id"
  locations ||--o{ cycle_counts : "location_id"
  products ||--o{ cycle_counts : "product_id"
  cycle_counts ||--o{ cycle_count_lines : "cycle_count_id"
  locations ||--o{ cycle_count_lines : "location_id"
  products ||--o{ cycle_count_lines : "product_id"
  lots ||--o{ cycle_count_lines : "lot_id"
  users ||--o{ cycle_count_lines : "counted_by"
  cycle_counts ||--o{ cycle_count_serials : "cycle_count_id"
  cycle_count_lines ||--o{ cycle_count_serials : "line_id"
  products ||--o{ cycle_count_serials : "product_id"
  serial_numbers ||--o{ cycle_count_serials : "serial_id"
  warehouses ||--o{ cycle_count_serials : "found_warehouse_id"
  lpns ||--o{ cycle_count_serials : "lpn_id"
  cycle_counts ||--o{ cycle_count_lpns : "cycle_count_id"
  locations ||--o{ cycle_count_lpns : "location_id"
  lpns ||--o{ cycle_count_lpns : "lpn_id"
  locations ||--o{ cycle_count_lpns : "book_location_id"
  users ||--o{ cycle_count_lpns : "counted_by"
  warehouses ||--o{ stock_adjustments : "warehouse_id"
  owners ||--o{ stock_adjustments : "owner_id"
  cycle_counts ||--o{ stock_adjustments : "cycle_count_id"
  users ||--o{ stock_adjustments : "approved_by"
  stock_adjustments ||--o{ stock_adjustment_lines : "adjustment_id"
  locations ||--o{ stock_adjustment_lines : "location_id"
  products ||--o{ stock_adjustment_lines : "product_id"
  lots ||--o{ stock_adjustment_lines : "lot_id"
  warehouses ||--o{ transfer_orders : "from_warehouse_id"
  warehouses ||--o{ transfer_orders : "to_warehouse_id"
  owners ||--o{ transfer_orders : "owner_id"
  outbound_orders ||--o{ transfer_orders : "outbound_order_id"
  inbound_orders ||--o{ transfer_orders : "inbound_order_id"
  transfer_orders ||--o{ transfer_order_lines : "transfer_order_id"
  products ||--o{ transfer_order_lines : "product_id"
  uoms ||--o{ transfer_order_lines : "uom_id"
  warehouses ||--o{ lpns : "warehouse_id"
  locations ||--o{ lpns : "location_id"
  outbound_orders ||--o{ lpns : "outbound_order_id"
  lpns ||--o{ lpn_contents : "lpn_id"
  products ||--o{ lpn_contents : "product_id"
  lots ||--o{ lpn_contents : "lot_id"
  products ||--o{ serial_numbers : "product_id"
  warehouses ||--o{ serial_numbers : "warehouse_id"
  lots ||--o{ serial_numbers : "lot_id"
  receipt_lines ||--o{ serial_numbers : "receipt_line_id"
  packages ||--o{ serial_numbers : "package_id"
  outbound_order_lines ||--o{ serial_numbers : "outbound_order_line_id"
  return_order_lines ||--o{ serial_numbers : "return_order_line_id"
  return_line_results ||--o{ serial_numbers : "return_line_result_id"
  serial_numbers ||--o{ serial_events : "serial_id"
  warehouses ||--o{ serial_events : "warehouse_id"
  warehouses ||--o{ inbound_orders : "warehouse_id"
  owners ||--o{ inbound_orders : "owner_id"
  partners ||--o{ inbound_orders : "supplier_id"
  inbound_orders ||--o{ inbound_order_lines : "inbound_order_id"
  products ||--o{ inbound_order_lines : "product_id"
  uoms ||--o{ inbound_order_lines : "uom_id"
  inbound_orders ||--o{ receipts : "inbound_order_id"
  warehouses ||--o{ receipts : "warehouse_id"
  locations ||--o{ receipts : "dock_location_id"
  users ||--o{ receipts : "received_by"
  receipts ||--o{ receipt_lines : "receipt_id"
  inbound_order_lines ||--o{ receipt_lines : "inbound_order_line_id"
  products ||--o{ receipt_lines : "product_id"
  lots ||--o{ receipt_lines : "lot_id"
  locations ||--o{ receipt_lines : "location_id"
  lpns ||--o{ receipt_lines : "lpn_id"
  warehouses ||--o{ return_orders : "warehouse_id"
  owners ||--o{ return_orders : "owner_id"
  outbound_orders ||--o{ return_orders : "outbound_order_id"
  partners ||--o{ return_orders : "customer_id"
  locations ||--o{ return_orders : "receive_location_id"
  users ||--o{ return_orders : "received_by"
  return_orders ||--o{ return_order_lines : "return_order_id"
  outbound_order_lines ||--o{ return_order_lines : "outbound_order_line_id"
  products ||--o{ return_order_lines : "product_id"
  lots ||--o{ return_order_lines : "lot_id"
  locations ||--o{ return_order_lines : "location_id"
  users ||--o{ return_order_lines : "inspected_by"
  return_order_lines ||--o{ return_line_results : "return_order_line_id"
  tasks ||--o{ return_line_results : "task_id"
  warehouses ||--o{ waves : "warehouse_id"
  warehouses ||--o{ outbound_orders : "warehouse_id"
  owners ||--o{ outbound_orders : "owner_id"
  partners ||--o{ outbound_orders : "customer_id"
  partners ||--o{ outbound_orders : "carrier_id"
  waves ||--o{ outbound_orders : "wave_id"
  outbound_orders ||--o{ outbound_order_lines : "outbound_order_id"
  products ||--o{ outbound_order_lines : "product_id"
  uoms ||--o{ outbound_order_lines : "uom_id"
  outbound_order_lines ||--o{ reservations : "outbound_order_line_id"
  inventory_balances ||--o{ reservations : "inventory_balance_id"
  products ||--o{ reservations : "product_id"
  locations ||--o{ reservations : "location_id"
  lots ||--o{ reservations : "lot_id"
  warehouses ||--o{ allocation_rules : "warehouse_id"
  partners ||--o{ allocation_rules : "customer_id"
  products ||--o{ allocation_rules : "product_id"
  categories ||--o{ allocation_rules : "category_id"
  zones ||--o{ allocation_rules : "source_zone_id"
  warehouses ||--o{ shipments : "warehouse_id"
  partners ||--o{ shipments : "carrier_id"
  users ||--o{ shipments : "shipped_by"
  shipments ||--o{ packages : "shipment_id"
  outbound_orders ||--o{ packages : "outbound_order_id"
  lpns ||--o{ packages : "lpn_id"
  users ||--o{ packages : "packed_by"
  packages ||--o{ package_items : "package_id"
  outbound_order_lines ||--o{ package_items : "outbound_order_line_id"
  products ||--o{ package_items : "product_id"
  lots ||--o{ package_items : "lot_id"
  warehouses ||--o{ tasks : "warehouse_id"
  products ||--o{ tasks : "product_id"
  lots ||--o{ tasks : "lot_id"
  locations ||--o{ tasks : "from_location_id"
  locations ||--o{ tasks : "to_location_id"
  reservations ||--o{ tasks : "reservation_id"
  lpns ||--o{ tasks : "lpn_id"
  users ||--o{ tasks : "assigned_to"
  owners ||--o{ users : "owner_id"
  users ||--o{ api_clients : "user_id"
  owners ||--o{ api_clients : "owner_id"
  api_clients ||--o{ webhooks : "client_id"
  webhooks ||--o{ webhook_deliveries : "webhook_id"
  warehouses ||--o{ webhook_deliveries : "warehouse_id"
  users ||--o{ notifications : "user_id"
  warehouses ||--o{ notifications : "warehouse_id"
  users ||--o{ push_subscriptions : "user_id"
  users ||--o{ refresh_tokens : "user_id"
  roles ||--o{ role_permissions : "role_id"
  permissions ||--o{ role_permissions : "permission_id"
  users ||--o{ user_roles : "user_id"
  roles ||--o{ user_roles : "role_id"
  users ||--o{ user_warehouses : "user_id"
  warehouses ||--o{ user_warehouses : "warehouse_id"
  warehouses ||--o{ settings : "warehouse_id"
  owners ||--o{ settings : "owner_id"
  users ||--o{ audit_logs : "user_id"
```

---

## 11. Phụ lục B: Script DDL PostgreSQL

Lược đồ đầy đủ ở phiên bản hiện tại (file `docs/schema.sql`). Trong mã nguồn, Flyway dựng lược đồ này qua `V1__init_schema.sql` và các migration bổ sung; Hibernate kiểm tra kết quả khớp với entity. Các bảng đã sắp theo thứ tự phụ thuộc khóa ngoại.

```sql
-- Product categories (tree)
create table categories (
  id bigint generated always as identity primary key,
  code varchar(50) not null unique,
  name varchar(150) not null,
  parent_id bigint references categories(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Units of measure
create table uoms (
  id bigint generated always as identity primary key,
  code varchar(20) not null unique,
  name varchar(100) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Clients (stock owners) of a 3PL warehouse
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

-- Products (SKU) and tracking flags
create table products (
  id bigint generated always as identity primary key,
  owner_id bigint not null references owners(id),
  sku varchar(64) not null,
  name varchar(255) not null,
  category_id bigint references categories(id),
  base_uom_id bigint not null references uoms(id),
  barcode varchar(64),
  track_lot boolean not null default false,
  track_expiry boolean not null default false,
  track_serial boolean not null default false,
  requires_qc boolean not null default false,
  shelf_life_days integer,
  length_cm numeric(10,2),
  width_cm numeric(10,2),
  height_cm numeric(10,2),
  weight_kg numeric(10,3),
  min_stock numeric(18,3),
  max_stock numeric(18,3),
  image_url varchar(500),
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_products_owner_sku unique (owner_id, sku),
  constraint uq_products_owner_barcode unique (owner_id, barcode)
);
create index ix_products_category_id on products (category_id);
create index ix_products_barcode on products (barcode);

-- Unit conversions per product
create table product_uoms (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  conversion_factor numeric(18,6) not null check (conversion_factor > 0),
  barcode varchar(64) unique,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_product_uoms_product_uom unique (product_id, uom_id)
);

-- Suppliers, customers and carriers
create table partners (
  id bigint generated always as identity primary key,
  owner_id bigint references owners(id),
  code varchar(50) not null,
  name varchar(255) not null,
  type varchar(20) not null,
  tax_code varchar(20),
  phone varchar(20),
  email varchar(150),
  address text,
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_partners_owner_code unique nulls not distinct (owner_id, code)
);
create index ix_partners_type on partners (type);

-- Physical warehouses
create table warehouses (
  id bigint generated always as identity primary key,
  code varchar(20) not null unique,
  name varchar(150) not null,
  address text,
  is_active boolean not null default true,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Zones inside a warehouse
create table zones (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  code varchar(20) not null,
  name varchar(100),
  zone_type varchar(20) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_zones_warehouse_code unique (warehouse_id, code)
);

-- Storage locations (bins)
create table locations (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  zone_id bigint not null references zones(id),
  code varchar(50) not null,
  aisle varchar(10),
  rack varchar(10),
  level varchar(10),
  bin varchar(10),
  location_type varchar(20) not null default 'BIN',
  max_weight_kg numeric(10,2),
  max_volume_m3 numeric(10,4),
  pick_sequence integer,
  status varchar(20) not null default 'AVAILABLE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_locations_warehouse_code unique (warehouse_id, code)
);
create index ix_locations_zone_id on locations (zone_id);

-- Lots with manufacturing and expiry dates
create table lots (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  lot_no varchar(64) not null,
  mfg_date date,
  expiry_date date,
  supplier_id bigint references partners(id),
  status varchar(20) not null default 'ACTIVE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_lots_product_lot_no unique (product_id, lot_no)
);
create index ix_lots_expiry_date on lots (expiry_date);

-- Current stock per location, product, lot and status (hot table)
create table inventory_balances (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  status varchar(20) not null default 'AVAILABLE',
  qty_on_hand numeric(18,3) not null default 0 check (qty_on_hand >= 0),
  qty_reserved numeric(18,3) not null default 0 check (qty_reserved >= 0),
  qty_available numeric(18,3) generated always as (qty_on_hand - qty_reserved) stored,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_inventory_balances_location_product_lot_status unique nulls not distinct (location_id, product_id, lot_id, status)
);
create index ix_inventory_balances_product_id_warehouse_id on inventory_balances (product_id, warehouse_id);
create index ix_inventory_balances_lot_id on inventory_balances (lot_id);

-- User accounts
create table users (
  id bigint generated always as identity primary key,
  username varchar(50) not null unique,
  password_hash varchar(255) not null,
  full_name varchar(150) not null,
  email varchar(150) unique,
  phone varchar(20),
  status varchar(20) not null default 'ACTIVE',
  locale varchar(5) not null default 'vi',
  last_login_at timestamptz,
  failed_login_count integer not null default 0,
  must_change_password boolean not null default false,
  password_changed_at timestamptz,
  tokens_revoked_at timestamptz,
  pin_hash varchar(255),
  pin_set_at timestamptz,
  is_service boolean not null default false,
  owner_id bigint references owners(id),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Append-only stock ledger
create table inventory_transactions (
  id bigint generated always as identity primary key,
  txn_no varchar(30) not null unique,
  txn_type varchar(30) not null,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  from_location_id bigint references locations(id),
  to_location_id bigint references locations(id),
  from_status varchar(20),
  to_status varchar(20),
  qty numeric(18,3) not null check (qty > 0),
  ref_type varchar(30),
  ref_id bigint,
  ref_line_id bigint,
  reason_code varchar(50),
  performed_by bigint not null references users(id),
  performed_at timestamptz not null default now(),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_inventory_transactions_product_id_performed_at on inventory_transactions (product_id, performed_at);
create index ix_inventory_transactions_ref_type_ref_id on inventory_transactions (ref_type, ref_id);
create index ix_inventory_transactions_from_location_id on inventory_transactions (from_location_id);
create index ix_inventory_transactions_to_location_id on inventory_transactions (to_location_id);

-- ABC classification per warehouse by pick velocity
create table product_abc (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  abc_class char(1) not null,
  override_class char(1),
  pick_lines integer not null default 0,
  pick_qty numeric(18,3) not null default 0,
  cumulative_percent numeric(7,3) not null default 0,
  calculated_at timestamptz not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_product_abc_warehouse_product unique (warehouse_id, product_id)
);

-- Fixed pick locations per product with min / max
create table pick_faces (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  product_id bigint not null references products(id),
  location_id bigint not null references locations(id),
  min_qty numeric(18,3),
  max_qty numeric(18,3),
  priority integer not null default 1,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_pick_faces_location_product unique (location_id, product_id)
);
create index ix_pick_faces_product_id on pick_faces (product_id);

-- Putaway strategy rules evaluated in sequence
create table putaway_rules (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  seq integer not null,
  name varchar(100) not null,
  product_id bigint references products(id),
  category_id bigint references categories(id),
  abc_class char(1),
  stock_status varchar(20),
  target_zone_id bigint references zones(id),
  method varchar(20) not null,
  max_fill_percent integer,
  allow_mixed_products boolean,
  allow_mixed_lots boolean,
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_putaway_rules_warehouse_id on putaway_rules (warehouse_id);

-- Stock count headers
create table cycle_counts (
  id bigint generated always as identity primary key,
  count_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint references owners(id),
  count_type varchar(20) not null,
  blind boolean not null default true,
  status varchar(20) not null default 'DRAFT',
  zone_id bigint references zones(id),
  location_id bigint references locations(id),
  product_id bigint references products(id),
  abc_class char(1),
  max_locations integer,
  scheduled_date date,
  started_at timestamptz,
  completed_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Stock count lines
create table cycle_count_lines (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  system_qty numeric(18,3) not null,
  counted_qty numeric(18,3),
  diff_qty numeric(18,3),
  status varchar(20) not null default 'PENDING',
  recount_no integer not null default 0,
  counted_by bigint references users(id),
  counted_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_cycle_count_lines_cycle_count_id on cycle_count_lines (cycle_count_id);
create index ix_cycle_count_lines_location_id on cycle_count_lines (location_id);

-- Expected receipts (ASN / PO)
create table inbound_orders (
  id bigint generated always as identity primary key,
  order_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  supplier_id bigint references partners(id),
  order_type varchar(20) not null default 'PURCHASE',
  external_ref varchar(64),
  expected_date date,
  status varchar(20) not null default 'DRAFT',
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_inbound_orders_status_expected_date on inbound_orders (status, expected_date);

-- Physical receiving sessions
create table receipts (
  id bigint generated always as identity primary key,
  receipt_no varchar(30) not null unique,
  inbound_order_id bigint not null references inbound_orders(id),
  warehouse_id bigint not null references warehouses(id),
  dock_location_id bigint references locations(id),
  status varchar(20) not null default 'IN_PROGRESS',
  received_by bigint references users(id),
  received_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_receipts_inbound_order_id on receipts (inbound_order_id);

-- Expected receipt lines
create table inbound_order_lines (
  id bigint generated always as identity primary key,
  inbound_order_id bigint not null references inbound_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  expected_qty numeric(18,3) not null,
  received_qty numeric(18,3) not null default 0,
  lot_no varchar(64),
  expiry_date date,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_inbound_order_lines_inbound_order_line_no unique (inbound_order_id, line_no)
);

-- Pick waves
create table waves (
  id bigint generated always as identity primary key,
  wave_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  status varchar(20) not null default 'PLANNED',
  pick_method varchar(20) not null default 'DISCRETE',
  released_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Outbound orders (SO)
create table outbound_orders (
  id bigint generated always as identity primary key,
  order_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  customer_id bigint references partners(id),
  carrier_id bigint references partners(id),
  wave_id bigint references waves(id),
  sort_slot integer,
  order_type varchar(20) not null default 'SALES',
  external_ref varchar(64),
  priority smallint not null default 5,
  required_date date,
  ship_to_name varchar(150),
  ship_to_phone varchar(20),
  ship_to_address text,
  note text,
  status varchar(20) not null default 'DRAFT',
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_outbound_orders_status_required_date on outbound_orders (status, required_date);
create index ix_outbound_orders_wave_id on outbound_orders (wave_id);

-- lpns
create table lpns (
  id bigint generated always as identity primary key,
  lpn_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  location_id bigint references locations(id),
  sscc varchar(18),
  status varchar(20) not null,
  outbound_order_id bigint references outbound_orders(id),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_lpns_warehouse_id_status on lpns (warehouse_id, status);
create index ix_lpns_location_id on lpns (location_id);

-- Scanned received goods with QC result
create table receipt_lines (
  id bigint generated always as identity primary key,
  receipt_id bigint not null references receipts(id),
  inbound_order_line_id bigint not null references inbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  location_id bigint not null references locations(id),
  qty numeric(18,3) not null check (qty > 0),
  damaged_qty numeric(18,3) not null default 0,
  qc_status varchar(20) not null default 'PENDING',
  lpn_id bigint references lpns(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_receipt_lines_receipt_id on receipt_lines (receipt_id);
create index ix_receipt_lines_lpn_id on receipt_lines (lpn_id);

-- Shipments handed to carriers
create table shipments (
  id bigint generated always as identity primary key,
  shipment_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  carrier_id bigint references partners(id),
  tracking_no varchar(100),
  status varchar(20) not null default 'PACKING',
  shipped_by bigint references users(id),
  shipped_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Packed cartons
create table packages (
  id bigint generated always as identity primary key,
  package_no varchar(40) not null unique,
  shipment_id bigint references shipments(id),
  outbound_order_id bigint not null references outbound_orders(id),
  lpn_id bigint references lpns(id),
  weight_kg numeric(10,3),
  packed_by bigint references users(id),
  packed_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_packages_outbound_order_id on packages (outbound_order_id);
create index ix_packages_shipment_id on packages (shipment_id);

-- Outbound order lines
create table outbound_order_lines (
  id bigint generated always as identity primary key,
  outbound_order_id bigint not null references outbound_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  ordered_qty numeric(18,3) not null,
  allocated_qty numeric(18,3) not null default 0,
  picked_qty numeric(18,3) not null default 0,
  sorted_qty numeric(18,3) not null default 0,
  shipped_qty numeric(18,3) not null default 0,
  short_qty numeric(18,3) not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_outbound_order_lines_outbound_order_line_no unique (outbound_order_id, line_no)
);

-- Customer returns (RMA)
create table return_orders (
  id bigint generated always as identity primary key,
  return_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  outbound_order_id bigint references outbound_orders(id),
  customer_id bigint references partners(id),
  external_ref varchar(50),
  reason varchar(255),
  status varchar(20) not null default 'REQUESTED',
  receive_location_id bigint references locations(id),
  received_by bigint references users(id),
  received_at timestamptz,
  closed_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_orders_outbound_order_id on return_orders (outbound_order_id);

-- Customer return lines (requested and received)
create table return_order_lines (
  id bigint generated always as identity primary key,
  return_order_id bigint not null references return_orders(id),
  outbound_order_line_id bigint references outbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty >= 0),
  received_qty numeric(18,3) not null default 0,
  location_id bigint references locations(id),
  inspected_by bigint references users(id),
  inspected_at timestamptz,
  note varchar(255),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_order_lines_return_order_id on return_order_lines (return_order_id);

-- Stock reserved for outbound order lines
create table reservations (
  id bigint generated always as identity primary key,
  outbound_order_line_id bigint not null references outbound_order_lines(id),
  inventory_balance_id bigint not null references inventory_balances(id),
  product_id bigint not null references products(id),
  location_id bigint not null references locations(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  status varchar(20) not null default 'ACTIVE',
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_reservations_outbound_order_line_id on reservations (outbound_order_line_id);
create index ix_reservations_inventory_balance_id on reservations (inventory_balance_id);
create index ix_reservations_status on reservations (status);

-- Warehouse task queue (putaway, pick, move, replenish, count)
create table tasks (
  id bigint generated always as identity primary key,
  task_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  task_type varchar(20) not null,
  status varchar(20) not null default 'PENDING',
  priority smallint not null default 5,
  product_id bigint references products(id),
  lot_id bigint references lots(id),
  from_location_id bigint references locations(id),
  to_location_id bigint references locations(id),
  qty numeric(18,3) not null,
  done_qty numeric(18,3) not null default 0,
  reservation_id bigint references reservations(id),
  parent_task_id bigint references tasks(id),
  lpn_id bigint references lpns(id),
  ref_type varchar(30),
  ref_id bigint,
  assigned_to bigint references users(id),
  started_at timestamptz,
  completed_at timestamptz,
  stock_status varchar(20),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_tasks_warehouse_id_status_task_type on tasks (warehouse_id, status, task_type);
create index ix_tasks_assigned_to_status on tasks (assigned_to, status);
create index ix_tasks_ref_type_ref_id on tasks (ref_type, ref_id);
create index ix_tasks_reservation_id on tasks (reservation_id);
create index ix_tasks_parent_task_id on tasks (parent_task_id);
create index ix_tasks_lpn_id on tasks (lpn_id);

-- Inspection result and disposition per part of a return line
create table return_line_results (
  id bigint generated always as identity primary key,
  return_order_line_id bigint not null references return_order_lines(id),
  qty numeric(18,3) not null check (qty > 0),
  condition varchar(20) not null,
  disposition varchar(20) not null,
  task_id bigint references tasks(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_return_line_results_return_order_line_id on return_line_results (return_order_line_id);

-- serial_numbers
create table serial_numbers (
  id bigint generated always as identity primary key,
  product_id bigint not null references products(id),
  serial_no varchar(64) not null,
  status varchar(20) not null,
  warehouse_id bigint not null references warehouses(id),
  lot_id bigint references lots(id),
  receipt_line_id bigint references receipt_lines(id),
  package_id bigint references packages(id),
  outbound_order_line_id bigint references outbound_order_lines(id),
  return_order_line_id bigint references return_order_lines(id),
  return_line_result_id bigint references return_line_results(id),
  received_at timestamptz,
  shipped_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_serial_numbers_product_serial_no unique (product_id, serial_no)
);
create index ix_serial_numbers_status_warehouse_id on serial_numbers (status, warehouse_id);
create index ix_serial_numbers_outbound_order_line_id on serial_numbers (outbound_order_line_id);
create index ix_serial_numbers_package_id on serial_numbers (package_id);
create index ix_serial_numbers_receipt_line_id on serial_numbers (receipt_line_id);
create index ix_serial_numbers_return_order_line_id on serial_numbers (return_order_line_id);

-- cycle_count_serials
create table cycle_count_serials (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  line_id bigint not null references cycle_count_lines(id),
  product_id bigint not null references products(id),
  serial_no varchar(64) not null,
  serial_id bigint references serial_numbers(id),
  found_status varchar(20),
  found_warehouse_id bigint references warehouses(id),
  lpn_id bigint references lpns(id),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_cycle_count_serials_cycle_count_product_serial_no unique (cycle_count_id, product_id, serial_no)
);
create index ix_cycle_count_serials_line_id on cycle_count_serials (line_id);

-- cycle_count_lpns
create table cycle_count_lpns (
  id bigint generated always as identity primary key,
  cycle_count_id bigint not null references cycle_counts(id),
  location_id bigint not null references locations(id),
  lpn_id bigint not null references lpns(id),
  book_location_id bigint references locations(id),
  book_status varchar(20) not null,
  intact boolean not null,
  matches boolean not null,
  book_contents jsonb not null,
  counted jsonb not null,
  counted_by bigint references users(id),
  counted_at timestamptz not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_cycle_count_lpns_cycle_count_lpn unique (cycle_count_id, lpn_id)
);

-- Stock adjustment headers (require approval)
create table stock_adjustments (
  id bigint generated always as identity primary key,
  adj_no varchar(30) not null unique,
  warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  reason_code varchar(30) not null,
  cycle_count_id bigint references cycle_counts(id),
  status varchar(20) not null default 'DRAFT',
  approved_by bigint references users(id),
  approved_at timestamptz,
  reject_reason varchar(255),
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Stock adjustment lines
create table stock_adjustment_lines (
  id bigint generated always as identity primary key,
  adjustment_id bigint not null references stock_adjustments(id),
  location_id bigint not null references locations(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  status varchar(20) not null default 'AVAILABLE',
  qty_before numeric(18,3) not null,
  qty_after numeric(18,3) not null,
  qty_diff numeric(18,3) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_stock_adjustment_lines_adjustment_id on stock_adjustment_lines (adjustment_id);

-- Warehouse transfers between two warehouses
create table transfer_orders (
  id bigint generated always as identity primary key,
  transfer_no varchar(30) not null unique,
  from_warehouse_id bigint not null references warehouses(id),
  to_warehouse_id bigint not null references warehouses(id),
  owner_id bigint not null references owners(id),
  outbound_order_id bigint references outbound_orders(id),
  inbound_order_id bigint references inbound_orders(id),
  status varchar(20) not null default 'DRAFT',
  required_date date,
  shipped_at timestamptz,
  received_at timestamptz,
  note text,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_transfer_orders_from_warehouse_id_status on transfer_orders (from_warehouse_id, status);
create index ix_transfer_orders_to_warehouse_id_status on transfer_orders (to_warehouse_id, status);

-- Warehouse transfer lines
create table transfer_order_lines (
  id bigint generated always as identity primary key,
  transfer_order_id bigint not null references transfer_orders(id),
  line_no integer not null,
  product_id bigint not null references products(id),
  uom_id bigint not null references uoms(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_transfer_order_lines_transfer_order_line_no unique (transfer_order_id, line_no)
);

-- lpn_contents
create table lpn_contents (
  id bigint generated always as identity primary key,
  lpn_id bigint not null references lpns(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_lpn_contents_lpn_product_lot unique (lpn_id, product_id, lot_id)
);
create index ix_lpn_contents_product_id on lpn_contents (product_id);

-- serial_events
create table serial_events (
  id bigint generated always as identity primary key,
  serial_id bigint not null references serial_numbers(id),
  event varchar(20) not null,
  from_status varchar(20),
  to_status varchar(20),
  warehouse_id bigint not null references warehouses(id),
  ref_type varchar(30),
  ref_id bigint,
  ref_no varchar(30),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_serial_events_serial_id on serial_events (serial_id);

-- Allocation strategy rules per customer / product / order type
create table allocation_rules (
  id bigint generated always as identity primary key,
  warehouse_id bigint not null references warehouses(id),
  seq integer not null,
  name varchar(100) not null,
  customer_id bigint references partners(id),
  product_id bigint references products(id),
  category_id bigint references categories(id),
  order_type varchar(20),
  rotation varchar(10) not null,
  location_order varchar(20) not null default 'PICK_FACE_FIRST',
  source_zone_id bigint references zones(id),
  min_shelf_life_days integer,
  min_shelf_life_percent integer,
  single_lot boolean not null default false,
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_allocation_rules_warehouse_id on allocation_rules (warehouse_id);

-- Items inside each carton
create table package_items (
  id bigint generated always as identity primary key,
  package_id bigint not null references packages(id),
  outbound_order_line_id bigint not null references outbound_order_lines(id),
  product_id bigint not null references products(id),
  lot_id bigint references lots(id),
  qty numeric(18,3) not null check (qty > 0),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_package_items_package_id on package_items (package_id);

-- External systems calling the integration API with an API key
create table api_clients (
  id bigint generated always as identity primary key,
  code varchar(30) not null unique,
  name varchar(150) not null,
  user_id bigint not null unique references users(id),
  owner_id bigint references owners(id),
  key_prefix varchar(16) not null,
  key_hash char(64) not null unique,
  scopes varchar(200) not null,
  is_active boolean not null default true,
  rate_limit_per_minute integer,
  expires_at timestamptz,
  last_used_at timestamptz,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Event endpoints of an API client, HMAC-signed
create table webhooks (
  id bigint generated always as identity primary key,
  client_id bigint not null references api_clients(id),
  url varchar(500) not null,
  events varchar(200) not null,
  secret varchar(80) not null,
  description varchar(255),
  is_active boolean not null default true,
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_webhooks_client_id on webhooks (client_id);

-- Webhook outbox with retries
create table webhook_deliveries (
  id bigint generated always as identity primary key,
  webhook_id bigint not null references webhooks(id),
  event varchar(40) not null,
  event_id uuid not null,
  warehouse_id bigint references warehouses(id),
  payload jsonb not null,
  status varchar(20) not null default 'PENDING',
  attempts integer not null default 0,
  next_attempt_at timestamptz not null default now(),
  last_attempt_at timestamptz,
  response_code integer,
  last_error varchar(500),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_webhook_deliveries_status_next_attempt_at on webhook_deliveries (status, next_attempt_at);
create index ix_webhook_deliveries_webhook_id_id on webhook_deliveries (webhook_id, id);

-- Per-user notifications (bell), pushed over WebSocket
create table notifications (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  warehouse_id bigint references warehouses(id),
  code varchar(50) not null,
  params jsonb,
  link varchar(255),
  read_at timestamptz,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_notifications_user_id_read_at on notifications (user_id, read_at);

-- push_subscriptions
create table push_subscriptions (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  endpoint varchar(1000) not null unique,
  p256dh varchar(200) not null,
  auth varchar(100) not null,
  codes varchar(300),
  user_agent varchar(255),
  last_success_at timestamptz,
  failure_count integer not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_push_subscriptions_user_id on push_subscriptions (user_id);

-- push_vapid_keys
create table push_vapid_keys (
  id bigint generated always as identity primary key,
  public_key varchar(100) not null,
  private_key varchar(100) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Locks so each clock-driven job runs on one backend only
create table scheduled_locks (
  id bigint generated always as identity primary key,
  name varchar(80) not null,
  locked_until timestamptz not null,
  locked_at timestamptz not null,
  locked_by varchar(160) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Refresh tokens per login session (hash only, rotated on use)
create table refresh_tokens (
  id bigint generated always as identity primary key,
  user_id bigint not null references users(id),
  token_hash char(64) not null unique,
  family_id uuid not null,
  client varchar(10) not null default 'WEB',
  expires_at timestamptz not null,
  last_used_at timestamptz,
  revoked_at timestamptz,
  revoke_reason varchar(20),
  locked_at timestamptz,
  pin_failures smallint not null default 0,
  user_agent varchar(255),
  ip varchar(45),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_refresh_tokens_user_id on refresh_tokens (user_id);
create index ix_refresh_tokens_family_id on refresh_tokens (family_id);

-- Roles
create table roles (
  id bigint generated always as identity primary key,
  code varchar(50) not null unique,
  name varchar(100) not null,
  description varchar(255),
  version bigint not null default 0,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Fine-grained permissions
create table permissions (
  id bigint generated always as identity primary key,
  code varchar(100) not null unique,
  name varchar(150) not null,
  module varchar(50) not null,
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);

-- Role to permission mapping
create table role_permissions (
  role_id bigint not null references roles(id),
  permission_id bigint not null references permissions(id),
  primary key (role_id, permission_id)
);

-- User to role mapping
create table user_roles (
  user_id bigint not null references users(id),
  role_id bigint not null references roles(id),
  primary key (user_id, role_id)
);

-- Warehouses a user may operate in
create table user_warehouses (
  user_id bigint not null references users(id),
  warehouse_id bigint not null references warehouses(id),
  primary key (user_id, warehouse_id)
);

-- System settings with optional per-warehouse override
create table settings (
  id bigint generated always as identity primary key,
  setting_key varchar(100) not null,
  warehouse_id bigint references warehouses(id),
  owner_id bigint references owners(id),
  value jsonb not null,
  description varchar(255),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint,
  constraint uq_settings_setting_key_warehouse_owner unique nulls not distinct (setting_key, warehouse_id, owner_id)
);

-- Document number counters per prefix and day
create table document_sequences (
  prefix varchar(10) not null,
  seq_date date not null,
  last_value integer not null default 0,
  primary key (prefix, seq_date)
);

-- User action audit log
create table audit_logs (
  id bigint generated always as identity primary key,
  user_id bigint references users(id),
  action varchar(50) not null,
  entity_type varchar(50) not null,
  entity_id bigint,
  old_value jsonb,
  new_value jsonb,
  ip_address varchar(45),
  created_at timestamptz not null default now(),
  created_by bigint,
  updated_at timestamptz,
  updated_by bigint
);
create index ix_audit_logs_entity_type_entity_id on audit_logs (entity_type, entity_id);
create index ix_audit_logs_user_id on audit_logs (user_id);
create index ix_audit_logs_created_at_desc on audit_logs (created_at desc);
```

---

## 12. Các hạng mục còn mở

| # | Hạng mục | Ghi chú |
|---|---|---|
| 1 | ~~Module xuất kho~~: đơn xuất, phân bổ tồn, sóng soạn hàng, tác vụ soạn, đóng gói, giao hàng (mục 8.5 trở đi) | **Đã xong** ở bản 0.12; kiểm đột xuất khi báo thiếu hàng ở 0.14; soạn gộp rồi chia ở 0.25 (mục 8.24). Còn có thể làm thêm: soạn theo cụm (cluster picking), đèn báo ô (put-to-light) |
| 2 | ~~API key tích hợp~~ | **Đã xong**: refresh token ở 0.21 (mục 8.19); `api_clients`, `webhooks`, `webhook_deliveries` ở 0.23; giới hạn tần suất gọi cho mỗi client ở 0.24 (mục 8.23) |
| 3 | ~~Cấu hình vị trí soạn hàng cố định~~ | Đã làm ở 0.13: bảng `pick_faces`, dùng cho luật cất hàng `FIXED_LOCATION` (mục 8.4, 8.11) |
| 4 | ~~Quản lý serial từng sản phẩm~~ | **Đã xong** ở bản 0.26 (mục 8.25). Kiểm kê theo serial xong ở bản 0.30 (mục 8.10). Serial trên phiếu giao và webhook xong ở bản 0.32, quét serial khi soạn hàng ở bản 0.33 |
| 5 | ~~Quản lý pallet / LPN~~ | **Đã xong** ở bản 0.27 (mục 8.26): nhận vào pallet, cất và chuyển nguyên pallet. Kiểm kê theo LPN xong ở bản 0.30 (mục 8.10), gộp / tách pallet ở bản 0.31, xuất nguyên pallet và SSCC-18 ở bản 0.34. Còn có thể làm thêm: LPN lồng nhau |
| 6 | Phân loại ABC dùng cho gợi ý vị trí | **Đã xong** ở bản 0.11: bảng `product_abc`, job đêm, ghi đè (mục 8.4) |
| 7 | Chạy thử script DDL trên PostgreSQL 15+ | **Đã xong**: Flyway chạy V1 trên PostgreSQL 16.4, Hibernate kiểm tra khớp 38 bảng |
| 8 | Wireframe các màn hình còn lại | Mục 9 có 4 màn hình web theo 3 mẫu trang và 3 màn hình PDA; các màn hình khác dựng theo mẫu khi code |
| 9 | ~~Mã PIN mở khóa PDA~~ | **Đã xong** ở bản 0.28 (mục 8.27): khóa do server giữ, mở bằng PIN, giới hạn số lần sai |
| 10 | Người duyệt bản dịch tiếng Anh | Cần chỉ định người chịu trách nhiệm thuật ngữ tiếng Anh (ví dụ "phiếu nhập" là *inbound order* hay *receipt*) |
| 11 | ~~Nhãn có dấu tiếng Việt trên máy in Zebra~~ | **Không cần** (quyết định ở bản 0.28): nhãn in bằng PDF, PDF đã có dấu. File ZPL vẫn tải được nhưng in không dấu; nếu sau này dùng ZPL thì nạp font TTF có dấu vào máy in rồi đặt `wms.labels.zpl-font` (mục 8.16) |
| 12 | ~~In thẳng ra máy in nhãn mạng~~ | **Không làm** (quyết định ở bản 0.28): mọi nhãn và chứng từ xuất PDF, người dùng in từ trình duyệt hoặc máy tính. Không quản lý máy in, không gửi qua cổng 9100 |
| 13 | ~~Thông báo đẩy khi trình duyệt đóng~~ | **Đã xong** ở bản 0.29 (mục 8.28): Web Push qua service worker, mã hóa và ký VAPID trong backend. Chạy nhiều backend: tin realtime đi qua Redis tới mọi backend từ bản 0.37 (mục 8.30) |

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
| 0.15 | 12/12/2026 | Trả hàng (RMA): lập phiếu theo đơn đã giao (số còn được trả theo dòng và lô) hoặc không có đơn gốc; nhận trên PDA vào khu nhận / cách ly với trạng thái `QUARANTINE`, hàng ngoài yêu cầu, hủy lần nhận; kiểm tra tách từng dòng theo tình trạng và cách xử lý (bảng mới `return_line_results`); đóng phiếu nhập lại kho kèm tác vụ cất hàng, hủy bỏ, trả NCC. Lỗi `RETURN_EXCEEDS_SHIPPED`. Flyway V8. Giao diện web và PDA (mục 8.17) |
| 0.16 | 12/12/2026 | Báo cáo: dashboard kho (tồn, lấp đầy vị trí, việc chờ, xu hướng nhập / xuất 14 ngày); nhập – xuất – tồn theo sản phẩm hoặc danh mục, ABC, sắp hết hạn, chậm luân chuyển, độ chính xác tồn kho, giao hàng đúng hạn, năng suất nhân viên; xuất Excel và PDF; endpoint `GET /reports` (mục 8.18, 7.4.7) |
| 0.17 | 12/12/2026 | Hệ thống: quản trị người dùng (mật khẩu tạm, bắt đổi mật khẩu, khóa / mở khóa, đặt lại mật khẩu), tự khóa khi sai mật khẩu nhiều lần, thu hồi phiên ngay khi khóa hoặc đổi quyền (`tokens_revoked_at`), vai trò và ma trận quyền, quy tắc không trao quyền vượt quyền mình; màn hình cấu hình theo phạm vi chung / kho; nhật ký thao tác có so sánh trước / sau. Lỗi `WEAK_PASSWORD`, `WRONG_PASSWORD`, `LAST_ADMIN`. Khóa cấu hình `auth.*`; cảnh báo hết hạn / chậm luân chuyển đọc từ cấu hình. Flyway V9 (mục 8.19, 8.13, 7.4.1, 7.4.7) |
| 0.18 | 12/12/2026 | Dữ liệu gốc: màn hình danh mục và đơn vị tính, đối tác, kho và khu, vị trí (sinh hàng loạt, khóa, in nhãn), lô hàng (tạm giữ, sửa ngày); sản phẩm thêm kích thước, ảnh, tồn tối đa, đơn vị quy đổi trên cùng hộp sửa; barcode không trùng giữa sản phẩm và đơn vị quy đổi. Nhập sản phẩm và vị trí từ Excel có chạy thử và báo lỗi từng dòng (mục 8.20, 7.4.2, 9.2) |
| 0.19 | 12/12/2026 | Bổ sung hàng (TSK-04): kiểm tra định kỳ, sau phát hành đợt / đơn, sau mỗi lần soạn từ vị trí cố định và bấm tay; tính cả hàng đang mang tới; làm tròn theo thùng; nguồn FEFO ở khu lưu trữ; giữ hàng nguồn khi sinh tác vụ, trả lại khi hủy; báo thiếu khi kho không đủ; màn hình mức tồn và PDA 4 bước. Khóa cấu hình `replenish.intervalMinutes`, `replenish.roundToCase` (mục 8.11, 8.12, 8.13, 7.4.6, 9.2) |
| 0.20 | 12/12/2026 | Chuyển kho (INV-04): bảng `transfer_orders`, `transfer_order_lines`; xác nhận sinh đơn xuất `TRANSFER`, giao sinh phiếu nhập `TRANSFER` theo lô thực xuất; trạng thái đang vận chuyển, hao hụt khi đóng phiếu nhập thiếu; hủy theo đơn xuất; phiếu nhập chuyển kho không hủy được; nhận hàng tự lấy lô khi phiếu nhập chỉ báo một lô. Tiền tố `CK` (mục 8.14, 8.21, 7.4.4, 9.2) |
| 0.42 | 15/12/2026 | Kiểm thử lại toàn hệ thống với hai chủ hàng dùng chung SKU và mã vạch. Sửa: chia ô đợt BATCH gộp đơn hai chủ hàng báo `BARCODE_AMBIGUOUS` dù chỉ một bên còn hàng chờ chia; nay mã được hiểu theo hàng còn chờ chia, cả hai cùng chờ thì màn chia ô hỏi chủ hàng. Sai đường dẫn / phương thức / kiểu nội dung trả `404 ENDPOINT_NOT_FOUND` / `405 METHOD_NOT_ALLOWED` / `415 UNSUPPORTED_MEDIA_TYPE` thay vì 500. Báo cáo cả kho khi có nhiều chủ hàng thêm cột *Chủ hàng* (mục 7.2, 8.32) |
| 0.41 | 15/12/2026 | Cổng chủ hàng: tài khoản gắn với chủ hàng (`users.owner_id`), vai trò `CLIENT` với quyền `PORTAL_VIEW`, `PORTAL_ORDER`; API `/api/v1/portal` và màn hình `/portal`: tồn kho theo lô, gửi và hủy đơn xuất, báo hàng sắp nhập, báo cáo của chủ hàng; kho nhận thông báo khi chủ hàng gửi hoặc hủy đơn. Flyway V24 (mục 8.33) |
| 0.40 | 14/12/2026 | Nhiều chủ hàng trong một kho (3PL): bảng `owners`; SKU, mã vạch, mã đối tác riêng theo chủ hàng; mỗi chứng từ thuộc một chủ hàng; quét mã trùng theo việc đang làm (lỗi `BARCODE_AMBIGUOUS`); kiểm kê tách điều chỉnh theo chủ hàng; thiết lập, báo cáo, khách API, chứng từ in theo chủ hàng; ô chọn chủ hàng trên thanh tiêu đề. Flyway V23 (mục 8.32) |
| 0.39 | 13/12/2026 | Đóng gói và triển khai: Dockerfile cho backend và web, `deploy/docker-compose.yml` dựng PostgreSQL, Redis, 2 backend, web và nginx làm load balancer (WebSocket, `X-Forwarded-For`), một lệnh chạy cả hệ thống (mục 8.31) |
| 0.38 | 13/12/2026 | Kiểm thử lại toàn bộ (test tự động, luồng nghiệp vụ trên hệ thống thật, mọi màn hình). Sửa lỗi: hoàn tất phiếu kiểm kê từng nhả cả hàng `HOLD` do người dùng đặt tay; nay chỉ nhả phần do báo thiếu giữ (mục 8.7). Màn hình PDA soạn, cất, bổ sung hàng: tác vụ bị hủy (đơn hủy khi đang làm) hiện thông báo "Tác vụ đã bị hủy" thay vì vẫn cho quét, cập nhật ngay qua realtime |
| 0.37 | 13/12/2026 | Chạy nhiều backend cùng lúc: tin realtime đi qua kênh Redis `wms:realtime` tới mọi backend (`wms.realtime.bus`), job theo giờ (ABC, cảnh báo tồn kho, dọn token, dọn webhook) chỉ chạy trên một máy nhờ bảng `scheduled_locks` (V22). Đã thử với 2 backend (mục 8.30) |
| 0.36 | 13/12/2026 | Soạn theo cụm (cluster picking): cách soạn `CLUSTER`, xe nhiều ngăn `{wave.clusterMaxOrders}`, một xe một người (nhận một tác vụ là nhận cả đợt), PDA hiện `cartPuts` và bắt quét nhãn ngăn khi bỏ hàng, nhãn ngăn xe A6 (`GET /waves/{id}/cart-labels`), danh sách soạn hàng ghi ngăn (mục 8.29) |
| 0.35 | 13/12/2026 | Lấy hàng ra khỏi ô chia (`POST /waves/{id}/sort/{orderId}/remove`, nút *Lấy ra* trên tường chia, audit `SORT_REMOVE`). Đóng gói nhận serial vừa được nhả từ đơn cùng đợt đã hủy, đổi chỗ với serial đang chờ của đơn, bỏ giới hạn hủy đơn sau khi chia (mục 8.24, 8.25) |
| 0.34 | 13/12/2026 | Xuất nguyên pallet: phân bổ ưu tiên giữ trọn pallet một mã hàng (`{outbound.fullPalletFirst}`), PDA *Lấy nguyên pallet* (`POST /tasks/{id}/pick-lpn`), bàn đóng gói *Đóng nguyên pallet* thành một kiện (`POST /outbound-orders/{id}/pallets`), pallet `SHIPPED` khi giao. Mã SSCC-18 cho LPN theo `{outbound.gs1CompanyPrefix}`, quét được ở mọi ô quét pallet; nhãn pallet A6 có GS1-128 `(00)`, nhãn giao hàng của kiện SSCC cũng vậy. Thêm `lpns.sscc`, `lpns.outbound_order_id`, `packages.lpn_id` (V21) (mục 8.13, 8.26) |
| 0.33 | 13/12/2026 | Quét serial khi soạn hàng (`{outbound.serialAtPick}`, mặc định bật): xác nhận và báo thiếu tác vụ `PICK` nhận `serials[]`, serial chuyển `PICKED` theo dòng đơn; đóng gói chỉ nhận serial đã soạn (`SERIAL_NOT_PICKED`), đổi chỗ serial giữa các đơn cùng đợt; bỏ khỏi thùng trả về `PICKED`, hủy đơn nhả về `IN_STOCK` (`UNPICKED`). PDA soạn hàng có ô quét serial, bàn đóng gói hiện serial đã soạn (mục 8.13, 8.25) |
| 0.32 | 13/12/2026 | Phiếu giao hàng PDF (`GET /outbound-orders/{id}/delivery-note`): người gửi / nhận, chuyến và mã vận đơn, hàng đã đóng thùng theo dòng và lô kèm serial, ô ký; nút trên màn đơn xuất. API tích hợp và webhook `outbound.shipped` có thêm `serials[]` (mục 7.4.9, 8.8, 8.25) |
| 0.31 | 13/12/2026 | Gộp và tách pallet: API `POST /lpns/{id}/transfer` chuyển hết hoặc một phần hàng sang pallet cùng vị trí (hoặc nhãn chưa dùng), tồn kho không đổi, ghi nhật ký kiểm toán `LPN_TRANSFER`; chế độ *Gộp / tách pallet* trên PDA và trong trang quản lý LPN (mục 8.26) |
| 0.30 | 13/12/2026 | Kiểm kê theo pallet và serial: bảng `cycle_count_lpns`, `cycle_count_serials`, trạng thái serial `MISSING`; API `POST /cycle-counts/{id}/lpns`, `serials[]` khi đếm; xác nhận nguyên pallet hoặc mở ra đếm, pallet sai vị trí tự chuyển trên sổ; hoàn tất đưa serial tìm thấy về kho và đánh dấu serial thất lạc; màn duyệt liệt kê pallet và serial; mã lỗi `SERIAL_ALREADY_COUNTED`. Flyway V20 (mục 7.4.4, 8.10, 8.25, 9.2) |
| 0.29 | 13/12/2026 | Thông báo đẩy (Web Push): bảng `push_subscriptions`, `push_vapid_keys`; API `/push/*`; service worker `/sw.js`; trang thông báo đẩy trên web và PDA; chỉ đẩy khi người dùng không mở trang; nội dung mã hóa RFC 8291, ký VAPID; đăng xuất gỡ thiết bị; mã lỗi `PUSH_SUBSCRIPTION_INVALID`. Flyway V19 (mục 7.4.4, 8.28, 9.2) |
| 0.28 | 13/12/2026 | Chốt in nhãn bằng PDF: bỏ mục mở in thẳng ra máy in mạng và font ZPL có dấu (mục 11). Mã PIN mở khóa PDA: cột `users.pin_hash`, `pin_set_at`, `refresh_tokens.locked_at`, `pin_failures`; API `/auth/lock`, `/auth/unlock`, `/auth/me/pin`; PDA tự khóa sau `auth.pdaLockMinutes` phút, nút khóa, màn khóa bàn phím số, trang đặt PIN; sai quá `auth.maxPinAttempts` lần thì thu hồi phiên; mã lỗi `PIN_WEAK`, `PIN_NOT_SET`, `PIN_INVALID`, `PIN_ATTEMPTS_EXCEEDED`, `SESSION_LOCKED`. Flyway V18 (mục 7.4.4, 8.27, 9.6) |
| 0.27 | 13/12/2026 | Pallet và mã LPN: bảng `lpns`, `lpn_contents`, cột `receipt_lines.lpn_id`, `tasks.lpn_id`; tạo và in nhãn LPN; nhận hàng vào pallet; cất cả pallet (hoàn tất mọi tác vụ cất hàng của LPN) hoặc chuyển nguyên pallet bằng hai lần quét; nội dung pallet tự trừ khi hàng rời vị trí bằng luồng khác; màn PDA và trang quản lý LPN; mã lỗi `LPN_NOT_FOUND`. Flyway V17 (mục 7.4.4, 8.26, 9.2) |
| 0.26 | 13/12/2026 | Quản lý serial: bảng `serial_numbers`, `serial_events`; quét serial khi nhận hàng, đóng gói, khách trả hàng (kiểm tra theo đơn gốc), chia serial khi kiểm tra hàng trả; giao hàng chuyển serial sang `SHIPPED`; hủy dòng nhận, bỏ hàng khỏi thùng, hủy đơn trả serial về trạng thái trước; trang tra cứu serial và lịch sử; mã lỗi `SERIAL_*`. Flyway V16 (mục 7.4.4, 8.25, 9.2) |
| 0.25 | 13/12/2026 | Soạn gộp rồi chia (batch picking): đợt soạn có cách soạn `DISCRETE` / `BATCH`; đợt gộp sinh tác vụ cha cho mỗi vị trí, sản phẩm, lô và giữ tác vụ con theo đơn; xác nhận và báo thiếu chia theo ưu tiên đơn; hủy đơn thu nhỏ tác vụ gộp, hủy tác vụ gộp thì tách; trạm chia hàng theo ô, đóng gói chỉ nhận phần đã chia; danh sách soạn in theo tác vụ gộp. Cột mới `waves.pick_method`, `outbound_orders.sort_slot`, `outbound_order_lines.sorted_qty`, `tasks.parent_task_id`. Flyway V15 (mục 7.4.5, 8.6, 8.24, 9.2) |
| 0.24 | 13/12/2026 | Giới hạn tần suất gọi API tích hợp cho mỗi client: cửa sổ trượt một phút đếm trên Redis, giới hạn riêng `api_clients.rate_limit_per_minute` hoặc cấu hình `integration.rateLimitPerMinute` (mặc định 600); header `X-RateLimit-*`, 429 `RATE_LIMITED` kèm `Retry-After`. Flyway V14 (mục 7.4.9, 8.12, 8.23) |
| 0.23 | 13/12/2026 | Tích hợp (SYS-06): API client với API key băm SHA-256 và tài khoản dịch vụ, scope và kho được phép; API đẩy / xem / hủy phiếu nhập và đơn xuất theo `externalRef` (gửi lại an toàn, `EXTERNAL_REF_LOCKED` khi kho đã xử lý), tra tồn đồng bộ tăng dần; webhook kiểu outbox `inbound.received`, `outbound.shipped`, `outbound.cancelled`, `inventory.changed`, ký HMAC-SHA256, thử lại 8 lần, chống SSRF, nhật ký gửi và gửi lại; quyền `INTEGRATION_MANAGE`; màn hình Tích hợp. Lỗi mới `CODE_NOT_FOUND`, `EXTERNAL_REF_LOCKED`, `WEBHOOK_URL_INVALID`. Flyway V13 (mục 7.4.9, 8.12, 8.23, 9.2) |
| 0.22 | 12/12/2026 | Thông báo realtime (SYS-05): STOMP tại `/ws` xác thực bằng access token, kiểm tra quyền khi nghe kênh; kênh tác vụ và cảnh báo của kho chỉ gửi sau commit; bảng `notifications` (Flyway V12) và API đọc / đánh dấu đã đọc; thông báo giao tác vụ, phiếu điều chỉnh chờ duyệt / được duyệt / bị từ chối, hàng chuyển kho đang tới, cảnh báo tồn 07:00; chuông thông báo trên web, thẻ nổi trên web và PDA, giãn polling khi có kết nối (mục 7.4.8, 8.12, 8.22, 9.8) |
| 0.21 | 12/12/2026 | Refresh token (SYS-01): bảng `refresh_tokens` chỉ lưu mã băm; cookie `HttpOnly`; xoay vòng mỗi lần làm mới, dùng lại token cũ thì thu hồi cả phiên; thời hạn web / PDA cấu hình được; đăng xuất thu hồi phiên; web giữ access token trong bộ nhớ và tự làm mới; nút đăng xuất trên PDA. Lưu ở PostgreSQL thay vì Redis (mục 8.19, 8.13, 9.8) |
| 0.14 | 12/12/2026 | Tồn kho, kiểm kê và điều chỉnh: tra cứu tồn theo sản phẩm / vị trí, sổ giao dịch, cảnh báo sắp hết hàng / sắp hết hạn / chậm luân chuyển; phiếu kiểm kê `FULL` / `CYCLE` (theo ABC, ưu tiên vị trí lâu chưa kiểm) / `SPOT`, kiểm mù, tác vụ `COUNT` theo vị trí, đếm trên PDA, chênh lệch tính cả biến động sau khi chụp số, đếm lại, tự duyệt chênh lệch nhỏ, khóa vị trí đang kiểm; phiếu điều chỉnh có duyệt hai người (`APPROVAL_SELF`); kiểm đột xuất tự động sau khi báo thiếu, nhả `HOLD` khi đếm thấy hàng. Flyway V7 (phạm vi kiểm kê, `started_at`, `recount_no`, `reject_reason`). Giao diện web và PDA (mục 8.7, 8.10, 8.13) |
| 0.13 | 12/12/2026 | Chiến lược cất hàng và phân bổ cấu hình được, như các WMS thương mại: bảng `putaway_rules` (5 phương pháp, điều kiện theo SP / danh mục / ABC / trạng thái, giới hạn khu và % lấp đầy, tràn sang luật sau), `pick_faces` (vị trí cố định), `allocation_rules` (theo khách / SP / danh mục / loại đơn; FEFO / FIFO / LIFO, 4 thứ tự vị trí, khu lấy hàng, hạn dùng còn lại theo ngày và %, một lô mỗi dòng). Thử luật cất hàng và xem trước phân bổ. Flyway V6. Giao diện *Chiến lược kho* (mục 8.4, 8.5, 8.11) |
| 0.12 | 12/12/2026 | Xuất kho: đơn xuất, phân bổ FEFO / FIFO / LIFO có khóa `SKIP LOCKED` và ngưỡng hạn dùng, phân bổ nhiều đơn, đợt soạn và lộ trình rắn bò, tác vụ `PICK` kiểm tra vị trí / sản phẩm / lô, đổi lô, báo thiếu hàng (khóa `HOLD` và phân bổ lại), giữ hàng đi theo hàng, đóng gói theo thùng, chuyến giao và xác nhận xuất, hủy đơn sinh tác vụ `MOVE` (mục 8.5–8.9). Flyway V5: `outbound_orders.note`, `outbound_order_lines.short_qty`, `version` cho `waves` và `shipments`. In danh sách soạn và nhãn giao hàng PDF / ZPL. Giao diện web: đơn xuất, đợt soạn, bàn đóng gói, chuyến giao; PDA soạn hàng |
