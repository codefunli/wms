// Response shapes of the inbound, task and ABC endpoints (mirrors the backend records until types are generated).
export type OrderLine = {
  id: number; lineNo: number; productId: number; sku: string; productName: string; uomId: number; uomCode: string;
  conversionFactor: number; expectedQty: number; expectedBaseQty: number; receivedQty: number; remainingQty: number;
  lotNo?: string; expiryDate?: string;
};
export type InboundOrder = {
  ownerId?: number; ownerCode?: string;
  id: number; orderNo: string; status: string; version: number; warehouseId: number; warehouseCode?: string;
  supplierId?: number; supplierName?: string; orderType: string; externalRef?: string; expectedDate?: string; note?: string;
  createdAt: string; lines: OrderLine[]; allowedActions: string[];
};
export type OrderSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; orderNo: string; status: string; orderType: string; warehouseId: number; warehouseCode?: string;
  supplierId?: number; supplierName?: string; externalRef?: string; expectedDate?: string; createdAt: string;
  lineCount: number; progressPercent: number;
};
export type ReceiptLine = {
  id: number; orderLineId: number; productId: number; sku: string; productName: string; lotId?: number; lotNo?: string;
  expiryDate?: string; locationId: number; locationCode: string; qty: number; damagedQty: number; qcStatus: string;
  scannedAt?: string; scannedBy?: string; serials: string[]; lpnId?: number | null; lpnNo?: string | null;
};
export type Receipt = {
  id: number; receiptNo: string; inboundOrderId: number; orderNo: string; warehouseId: number; dockLocationId: number;
  status: string; receivedBy?: number; receivedAt?: string; lines: ReceiptLine[];
};
export type ScanResult = {
  receiptLine: ReceiptLine;
  orderLine: { id: number; expectedBaseQty: number; receivedQty: number; remainingQty: number };
  warnings: string[];
};
export type Task = {
  id: number; taskNo: string; warehouseId: number; taskType: string; status: string; priority: number;
  productId?: number; sku?: string; productName?: string; uomCode?: string; lotId?: number; lotNo?: string;
  expiryDate?: string; stockStatus?: string; fromLocationId?: number; fromLocationCode?: string; toLocationId?: number;
  toLocationCode?: string; qty: number; doneQty: number; refType?: string; refId?: number; assignedTo?: number;
  assignedToName?: string; startedAt?: string; completedAt?: string; version: number;
  /** Set on the order tasks inside a batch pick. */
  parentTaskId?: number | null;
  /** Set on a batch pick: how many orders it serves. */
  batchOrders?: number | null;
  /** Cluster picking: which cart slot (order) gets how much of this pick; doneQty is what went in. */
  cartPuts?: { slot: number; orderId: number; orderNo: string; qty: number; doneQty: number }[] | null;
  /** Set on putaway tasks of goods received into an LPN. */
  lpnId?: number | null; lpnNo?: string | null;
  /** Pick of a serial-tracked product while the warehouse captures serials at picking: one serial per unit. */
  serialsRequired?: boolean;
};
export type Resolved = {
  ownerId?: number; ownerCode?: string;
  productId: number; sku: string; name: string; uomId: number; uomCode: string; baseUomCode: string; factor: number;
  trackLot: boolean; trackExpiry: boolean; requiresQc: boolean; gs1: boolean; lotNo?: string; expiryDate?: string;
  productionDate?: string; count?: number; trackSerial: boolean; serial?: string;
};
export type Suggestion = { locationId: number; locationCode: string; zoneType: string; score: number; reasons: string[]; ruleId?: number | null; rule?: string | null };
export type PutawayRule = {
  id: number; warehouseId: number; seq: number; name: string; productId?: number | null; sku?: string | null; categoryId?: number | null;
  categoryName?: string | null; abcClass?: string | null; stockStatus?: string | null; targetZoneId?: number | null; targetZoneCode?: string | null;
  method: string; maxFillPercent?: number | null; allowMixedProducts?: boolean | null; allowMixedLots?: boolean | null; active: boolean; version: number;
};
export type AllocationRule = {
  id: number; warehouseId: number; seq: number; name: string; customerId?: number | null; customerName?: string | null; productId?: number | null;
  sku?: string | null; categoryId?: number | null; categoryName?: string | null; orderType?: string | null; rotation: string; locationOrder: string;
  sourceZoneId?: number | null; sourceZoneCode?: string | null; minShelfLifeDays?: number | null; minShelfLifePercent?: number | null;
  singleLot: boolean; active: boolean; version: number;
};
export type PickFace = { id: number; warehouseId: number; productId: number; sku: string; productName: string; locationId: number; locationCode: string; minQty?: number | null; maxQty?: number | null; priority: number };
export type PutawaySimulation = { matchedRules: { id: number; seq: number; name: string; method: string }[]; suggestions: Suggestion[] };
export type AllocationPreview = {
  ruleId?: number | null; ruleName?: string | null; rotation: string; locationOrder: string; minExpiryDate: string; sourceZoneId?: number | null;
  singleLot: boolean; requestedQty: number; coveredQty: number;
  rows: { balanceId: number; locationId: number; locationCode: string; zoneType: string; lotId?: number | null; lotNo?: string | null; expiryDate?: string | null; available: number; take: number }[];
};
export type Dock = { id: number; code: string; zoneCode: string };
export type AbcRow = {
  productId: number; sku: string; name: string; abcClass: string; overrideClass?: string; effectiveClass: string;
  pickLines: number; pickQty: number; cumulativePercent: number; calculatedAt: string;
};

// ---------- outbound

export type OutboundLine = {
  id: number; lineNo: number; productId: number; sku: string; productName: string; uomId: number; uomCode: string;
  baseUomCode: string; conversionFactor: number; orderedQty: number; orderedBaseQty: number; allocatedQty: number;
  pickedQty: number; packedQty: number; shippedQty: number; shortQty: number;
};

export type OutboundOrder = {
  ownerId?: number; ownerCode?: string;
  id: number; orderNo: string; status: string; version: number; warehouseId: number; warehouseCode: string;
  customerId?: number; customerName?: string; carrierId?: number; carrierName?: string; waveId?: number; waveNo?: string;
  orderType: string; externalRef?: string; priority: number; requiredDate?: string; shipToName?: string;
  shipToPhone?: string; shipToAddress?: string; note?: string; createdAt: string; lines: OutboundLine[]; actions: string[];
};

export type OutboundSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; orderNo: string; status: string; orderType: string; warehouseId: number; warehouseCode: string;
  customerName?: string; carrierName?: string; externalRef?: string; priority: number; requiredDate?: string;
  waveNo?: string; createdAt: string; lineCount: number; allocatedPercent: number; pickedPercent: number;
};

export type ReservationRow = {
  id: number; lineId: number; lineNo: number; sku: string; locationId: number; locationCode: string; lotId?: number;
  lotNo?: string; expiryDate?: string; qty: number; status: string;
};

export type AllocationResult = {
  orderId: number; orderNo: string; status: string; version: number; fullyAllocated: boolean;
  lines: { lineId: number; lineNo: number; sku: string; orderedQty: number; allocatedQty: number; shortQty: number; reservations: ReservationRow[] }[];
};

export type BulkAllocationItem = { orderId: number; orderNo: string; ok: boolean; fullyAllocated?: boolean; errorCode?: string; errorMessage?: string };

export type Wave = {
  id: number; waveNo: string; warehouseId: number; status: string; pickMethod: "DISCRETE" | "BATCH" | "CLUSTER"; version: number;
  releasedAt?: string; createdAt: string; orderCount: number; taskCount: number; tasksDone: number; orders: OutboundSummary[];
};

export type SortPlacement = {
  orderId: number; orderNo: string; slot?: number | null; lineId: number; lineNo: number; qty: number;
  lineSorted: number; linePicked: number; orderSorted: boolean;
};
export type SortResult = { productId: number; sku: string; productName: string; qty: number; placements: SortPlacement[]; waveLeft: number };
export type SortSlot = {
  slot?: number | null; orderId: number; orderNo: string; status: string; ordered: number; picked: number; sorted: number;
  picking: boolean; complete: boolean; ownerId?: number | null; ownerCode?: string | null;
};
export type SortView = { waveId: number; waveNo: string; status: string; pickMethod: string; toSort: number; slots: SortSlot[] };

export type ReleaseResult = { waveId: number; waveNo: string; tasksCreated: number; taskIds: number[] };

export type PackageItem = { id: number; lineId: number; productId: number; sku: string; productName: string; lotId?: number; lotNo?: string; qty: number; serials: string[] };

export type ShippingPackage = {
  id: number; packageNo: string; orderId: number; orderNo: string; shipmentId?: number; shipmentNo?: string; closed: boolean;
  weightKg?: number; packedAt?: string; packedByName?: string; items: PackageItem[];
  /** Set when the package is a pallet shipped whole (packageNo is then its SSCC or LPN code). */
  lpnId?: number | null; lpnNo?: string | null;
};

export type PackingView = {
  orderId: number; orderNo: string; status: string; version: number; customerName?: string; carrierName?: string;
  shipToName?: string; shipToAddress?: string; complete: boolean;
  lines: { lineId: number; lineNo: number; productId: number; sku: string; productName: string; baseUomCode: string; orderedQty: number; pickedQty: number; packedQty: number; toPackQty: number; trackSerial: boolean; pickedSerials: string[] }[];
  packages: ShippingPackage[];
  /** Pallets picked whole for the order, waiting to be packed as one package each. */
  pallets: { lpnId: number; lpnNo: string; sscc?: string | null; locationCode?: string | null; totalQty: number; productCount: number }[];
};

export type Shipment = {
  id: number; shipmentNo: string; warehouseId: number; status: string; version: number; carrierId?: number; carrierName?: string;
  trackingNo?: string; shippedAt?: string; shippedByName?: string; createdAt: string; packageCount: number; totalWeightKg: number;
  orders: { id: number; orderNo: string; status: string; customerName?: string; packageCount: number; packagesOnShipment: number }[];
  packages: ShippingPackage[];
};

export type ShipmentSummary = {
  id: number; shipmentNo: string; status: string; carrierName?: string; trackingNo?: string; packageCount: number;
  orderCount: number; shippedAt?: string; createdAt: string;
};

export type ShortResult = {
  taskId: number; pickedQty: number; missingQty: number; heldQty: number; reallocatedQty: number; shortQty: number; newTaskIds: number[];
};

export type Balance = {
  id: number; warehouseId: number; locationId: number; locationCode: string; productId: number; sku: string; productName: string;
  lotId?: number | null; lotNo?: string | null; expiryDate?: string | null; status: string; qtyOnHand: number; qtyReserved: number; qtyAvailable: number;
};
export type StockSummary = { productId: number; sku: string; productName: string; qtyOnHand: number; qtyReserved: number; qtyAvailable: number; locationCount: number };
export type Txn = {
  id: number; txnNo: string; txnType: string; productId: number; sku: string; lotNo?: string | null; fromLocationCode?: string | null;
  toLocationCode?: string | null; fromStatus?: string | null; toStatus?: string | null; qty: number; refType?: string | null; refId?: number | null;
  reasonCode?: string | null; performedAt: string;
};
export type StockAlert = {
  type: string; productId: number; sku: string; productName: string; lotId?: number | null; lotNo?: string | null; expiryDate?: string | null;
  daysLeft?: number | null; qty: number; threshold?: number | null; lastPickAt?: string | null;
};
export type CountSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; countNo: string; countType: string; blind: boolean; status: string; scope: string; scheduledDate?: string | null;
  startedAt?: string | null; completedAt?: string | null; lineCount: number; countedLines: number; diffLines: number; createdAt: string;
};
export type CountLine = {
  id: number; locationId: number; locationCode: string; productId: number; sku: string; productName: string; lotId?: number | null;
  lotNo?: string | null; expiryDate?: string | null; systemQty?: number | null; expectedQty?: number | null; countedQty?: number | null;
  diffQty?: number | null; status: string; recountNo: number; needsRecount: boolean; countedByName?: string | null; countedAt?: string | null;
};
export type CountView = {
  ownerId?: number; ownerCode?: string;
  id: number; countNo: string; warehouseId: number; countType: string; blind: boolean; status: string; zoneCode?: string | null;
  locationCode?: string | null; sku?: string | null; abcClass?: string | null; maxLocations?: number | null; scheduledDate?: string | null;
  startedAt?: string | null; completedAt?: string | null; note?: string | null; showSystemQty: boolean;
  locations: { locationId: number; locationCode: string; taskId: number; taskStatus: string; lines: number; counted: number }[];
  lines: CountLine[]; adjustments: { id: number; adjNo: string; status: string }[]; lpns: CountLpn[]; serials: CountSerial[]; version: number;
};
export type CountLpn = {
  lpnId: number; lpnNo: string; locationCode: string; bookLocationCode?: string | null; bookStatus: string; scanned: boolean;
  intact: boolean; matches: boolean; moved: boolean; countedByName?: string | null; countedAt?: string | null;
};
export type CountSerial = {
  serialNo: string; productId: number; sku: string; finding: "FOUND" | "MISSING"; locationCode?: string | null;
  bookStatus?: string | null; bookWarehouseCode?: string | null;
};
export type AdjustmentSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; adjNo: string; reasonCode: string; status: string; cycleCountId?: number | null; countNo?: string | null; lineCount: number;
  qtyIn: number; qtyOut: number; createdByName?: string | null; createdAt: string;
};
export type AdjustmentView = {
  ownerId?: number; ownerCode?: string;
  id: number; adjNo: string; warehouseId: number; reasonCode: string; status: string; cycleCountId?: number | null; countNo?: string | null;
  note?: string | null; rejectReason?: string | null; createdBy?: number | null; createdByName?: string | null; createdAt: string;
  approvedByName?: string | null; approvedAt?: string | null; canApprove: boolean; version: number;
  lines: { id: number; locationId: number; locationCode: string; productId: number; sku: string; productName: string; lotId?: number | null; lotNo?: string | null; status: string; qtyBefore: number; qtyAfter: number; qtyDiff: number }[];
};

// Customer returns (design doc 8.17)
export type ReturnSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; returnNo: string; warehouseId: number; status: string; outboundOrderId?: number | null; orderNo?: string | null;
  customerId?: number | null; customerName?: string | null; externalRef?: string | null; reason?: string | null;
  lineCount: number; requestedQty: number; receivedQty: number; createdAt: string;
};
export type ReturnResult = {
  id: number; qty: number; condition: "GOOD" | "DAMAGED"; disposition: "RESTOCK" | "SCRAP" | "RETURN_TO_VENDOR";
  taskId?: number | null; taskNo?: string | null; taskStatus?: string | null; serials: string[];
};
export type ReturnLine = {
  id: number; outboundOrderLineId?: number | null; productId: number; sku: string; productName: string; trackLot: boolean; trackSerial: boolean;
  uomCode?: string | null; lotId?: number | null; lotNo?: string | null; expiryDate?: string | null; qty: number; receivedQty: number;
  locationId?: number | null; locationCode?: string | null; inspectedByName?: string | null; inspectedAt?: string | null;
  note?: string | null; results: ReturnResult[]; serials: string[];
};
export type ReturnView = Omit<ReturnSummary, "lineCount" | "requestedQty" | "receivedQty"> & {
  note?: string | null; receiveLocationId?: number | null; receiveLocationCode?: string | null; receivedByName?: string | null;
  receivedAt?: string | null; closedAt?: string | null; createdByName?: string | null; lines: ReturnLine[]; version: number;
};
export type ReturnableLine = {
  outboundOrderLineId: number; lineNo: number; productId: number; sku: string; productName: string; lotId?: number | null;
  lotNo?: string | null; shippedQty: number; returnedQty: number; returnableQty: number;
};
export type ShippedOrder = { id: number; orderNo: string; customerId?: number | null; customerName?: string | null; shippedAt?: string | null };

// ---------- reports (RPT-01 … RPT-05)
export type DashboardSummary = {
  today: string;
  stock: { skus: number; onHand: number; available: number };
  occupancy: { used: number; total: number; percent: number | null };
  inbound: { openOrders: number; expectedToday: number; openReceipts: number; qcPending: number; receivedToday: number };
  outbound: { byStatus: Record<string, number>; dueToday: number; overdue: number; shippedToday: number };
  openTasks: Record<string, number>;
  alerts: { lowStock: number; expiring: number; expired: number; expiringDays: number };
  control: { countsOpen: number; adjustmentsPending: number; returnsOpen: number };
  trend: { date: string; in: number; out: number }[];
};
export type ReportColumnType = "TEXT" | "CODE" | "QTY" | "INT" | "PERCENT" | "DATE" | "DATETIME" | "DECIMAL";
export type ReportResult = {
  code: string;
  title: string;
  subtitle: string;
  columns: { key: string; label: string; type: ReportColumnType }[];
  rows: (string | number | null)[][];
  summary: { key: string; label: string; value: string | number | null; type: ReportColumnType }[];
};
export type ReportInfo = { code: string; title: string; description: string };

// ---------- system (SYS-01 … SYS-04)
export type RoleRef = { id: number; code: string; name: string };
export type UserView = {
  id: number; username: string; fullName: string; email?: string; phone?: string; status: "ACTIVE" | "LOCKED";
  locale: "vi" | "en"; lastLoginAt?: string; failedLoginCount: number; mustChangePassword: boolean; passwordChangedAt?: string;
  roles: RoleRef[]; allWarehouses: boolean; warehouses: { id: number; code: string; name: string }[]; createdAt: string; version: number;
  /** Set for a client portal account. */
  ownerId?: number | null;
};
export type TemporaryPassword = { user: UserView; temporaryPassword: string };
export type RoleView = { id: number; code: string; name: string; description?: string; system: boolean; userCount: number; permissions: string[]; version: number };
export type PermissionView = { code: string; module: string; label: string };
export type SettingValue = number | boolean | string;
export type SettingView = {
  perOwner?: boolean; ownerValue?: SettingValue;
  key: string; group: string; label: string; help: string; type: "NUMBER" | "BOOLEAN" | "CHOICE" | "TEXT";
  defaultValue: SettingValue; min?: number; max?: number; options?: string[]; perWarehouse: boolean;
  globalValue?: SettingValue; warehouseValue?: SettingValue; effectiveValue: SettingValue;
};
export type AuditEntry = {
  id: number; createdAt: string; userId?: number; username?: string; fullName?: string; action: string; actionLabel: string;
  entityType: string; entityLabel: string; entityId?: number; oldValue?: unknown; newValue?: unknown; ipAddress?: string;
};
export type Option = { value: string; label: string };

// ---------- Master data (design doc 7.4.2)

export type Product = {
  id: number; ownerId?: number; sku: string; name: string; categoryId?: number; baseUomId: number; barcode?: string;
  trackLot: boolean; trackExpiry: boolean; trackSerial: boolean; requiresQc: boolean; shelfLifeDays?: number;
  lengthCm?: number; widthCm?: number; heightCm?: number; weightKg?: number; minStock?: number; maxStock?: number;
  imageUrl?: string; isActive: boolean;
};
export type Uom = { id: number; code: string; name: string };
export type Category = { id: number; code: string; name: string; parentId?: number };
export type CategoryNode = { id: number; code: string; name: string; children: CategoryNode[] };
export type ProductUom = { id: number; uomId: number; conversionFactor: number; barcode?: string };
export type Partner = {
  id: number; ownerId?: number | null; code: string; name: string; type: "SUPPLIER" | "CUSTOMER" | "CARRIER"; taxCode?: string; phone?: string;
  email?: string; address?: string; isActive: boolean;
};
export type Warehouse = { id: number; code: string; name: string; address?: string; isActive: boolean };
export type Zone = { id: number; warehouseId: number; code: string; name?: string; zoneType: string };
export type Location = {
  id: number; warehouseId: number; zoneId: number; code: string; aisle?: string; rack?: string; level?: string; bin?: string;
  locationType: string; maxWeightKg?: number; maxVolumeM3?: number; pickSequence?: number; status: "AVAILABLE" | "BLOCKED";
};
export type LotView = {
  id: number; productId: number; sku: string; productName: string; lotNo: string; mfgDate?: string; expiryDate?: string;
  daysLeft?: number; supplierId?: number; supplierName?: string; status: "ACTIVE" | "HOLD" | "EXPIRED"; qtyOnHand: number;
};
export type ImportResult = {
  applied: boolean; rows: number; created: number; updated: number;
  errors: { row: number; column: string; message: string }[];
};

// ---- Warehouse transfers (INV-04)
export type TransferSummary = {
  ownerId?: number; ownerCode?: string;
  id: number; transferNo: string; fromWarehouseId: number; fromWarehouseCode: string; toWarehouseId: number; toWarehouseCode: string;
  status: string; requiredDate?: string | null; lineCount: number; outboundOrderNo?: string | null; inboundOrderNo?: string | null;
  shippedAt?: string | null; receivedAt?: string | null; createdAt: string;
};
export type TransferLine = {
  id: number; lineNo: number; productId: number; sku: string; productName: string; uomId: number; uomCode: string;
  qty: number; baseQty: number; shippedQty: number; receivedQty: number; inTransitQty: number; lostQty: number;
};
export type TransferView = {
  ownerId?: number; ownerCode?: string;
  id: number; transferNo: string; fromWarehouseId: number; fromWarehouseCode: string; fromWarehouseName: string;
  toWarehouseId: number; toWarehouseCode: string; toWarehouseName: string; status: string; requiredDate?: string | null; note?: string | null;
  outboundOrderId?: number | null; outboundOrderNo?: string | null; outboundStatus?: string | null;
  inboundOrderId?: number | null; inboundOrderNo?: string | null; inboundStatus?: string | null;
  shippedAt?: string | null; receivedAt?: string | null; createdAt: string; version: number;
  lines: TransferLine[]; allowedActions: string[];
};

// Integration (SYS-06)
export type ApiClientView = {
  ownerId?: number; ownerCode?: string;
  id: number; code: string; name: string; userId: number; keyPrefix: string; scopes: string[]; warehouseIds: number[];
  active: boolean; expiresAt?: string | null; lastUsedAt?: string | null; createdAt: string; version: number; webhooks: number;
  rateLimitPerMinute?: number | null;
};
export type ApiClientWithKey = { client: ApiClientView; apiKey: string };
export type WebhookView = {
  id: number; clientId: number; clientCode: string; url: string; events: string[]; description?: string | null; active: boolean;
  createdAt: string; version: number; pending: number; dead: number; lastSuccessAt?: string | null;
};
export type WebhookWithSecret = { webhook: WebhookView; secret: string };
export type DeliveryView = {
  id: number; webhookId: number; event: string; eventId: string; status: "PENDING" | "SUCCEEDED" | "FAILED" | "DEAD"; attempts: number;
  createdAt: string; nextAttemptAt?: string | null; lastAttemptAt?: string | null; responseCode?: number | null; lastError?: string | null; payload: unknown;
};

export type SerialRow = {
  id: number; serialNo: string; productId: number; sku: string; productName: string; status: string; warehouseId: number;
  warehouseCode: string; lotNo?: string | null; orderNo?: string | null; customerName?: string | null; receivedAt?: string | null;
  shippedAt?: string | null;
};
export type SerialEvent = {
  id: number; event: string; fromStatus?: string | null; toStatus?: string | null; warehouseCode: string; refType?: string | null;
  refId?: number | null; refNo?: string | null; at: string; by?: string | null;
};
export type SerialDetail = { serial: SerialRow; packageNo?: string | null; receiptNo?: string | null; returnNo?: string | null; events: SerialEvent[] };

export type LpnContent = {
  productId: number; sku: string; productName: string; uomCode?: string | null; lotId?: number | null; lotNo?: string | null;
  expiryDate?: string | null; qty: number;
};
export type Lpn = {
  id: number; lpnNo: string; warehouseId: number; warehouseCode: string; locationId?: number | null; locationCode?: string | null;
  status: "NEW" | "ACTIVE" | "EMPTY" | "SHIPPED"; totalQty: number; contents: LpnContent[];
  putaway: { taskId: number; taskNo: string; status: string; qty: number; suggestedLocationCode?: string | null }[];
  receiving: boolean; createdAt: string; updatedAt?: string | null; version: number;
  /** SSCC-18 when a GS1 company prefix is configured; the order it was picked whole for. */
  sscc?: string | null; outboundOrderId?: number | null; orderNo?: string | null;
};
export type LpnRow = {
  id: number; lpnNo: string; locationCode?: string | null; status: string; productCount: number; totalQty: number;
  firstSku?: string | null; updatedAt: string;
};
