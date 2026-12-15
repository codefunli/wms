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
