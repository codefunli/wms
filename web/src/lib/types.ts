// Response shapes of the inbound, task and ABC endpoints (mirrors the backend records until types are generated).
export type OrderLine = {
  id: number; lineNo: number; productId: number; sku: string; productName: string; uomId: number; uomCode: string;
  conversionFactor: number; expectedQty: number; expectedBaseQty: number; receivedQty: number; remainingQty: number;
  lotNo?: string; expiryDate?: string;
};
export type InboundOrder = {
  id: number; orderNo: string; status: string; version: number; warehouseId: number; warehouseCode?: string;
  supplierId?: number; supplierName?: string; orderType: string; externalRef?: string; expectedDate?: string; note?: string;
  createdAt: string; lines: OrderLine[]; allowedActions: string[];
};
export type OrderSummary = {
  id: number; orderNo: string; status: string; orderType: string; warehouseId: number; warehouseCode?: string;
  supplierId?: number; supplierName?: string; externalRef?: string; expectedDate?: string; createdAt: string;
  lineCount: number; progressPercent: number;
};
export type ReceiptLine = {
  id: number; orderLineId: number; productId: number; sku: string; productName: string; lotId?: number; lotNo?: string;
  expiryDate?: string; locationId: number; locationCode: string; qty: number; damagedQty: number; qcStatus: string;
  scannedAt?: string; scannedBy?: string;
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
};
export type Resolved = {
  productId: number; sku: string; name: string; uomId: number; uomCode: string; baseUomCode: string; factor: number;
  trackLot: boolean; trackExpiry: boolean; requiresQc: boolean; gs1: boolean; lotNo?: string; expiryDate?: string;
  productionDate?: string; count?: number;
};
export type Suggestion = { locationId: number; locationCode: string; zoneType: string; score: number; reasons: string[] };
export type Dock = { id: number; code: string; zoneCode: string };
export type AbcRow = {
  productId: number; sku: string; name: string; abcClass: string; overrideClass?: string; effectiveClass: string;
  pickLines: number; pickQty: number; cumulativePercent: number; calculatedAt: string;
};
