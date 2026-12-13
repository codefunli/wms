// Seeds demo master data, one confirmed inbound order and one confirmed outbound order through the REST API, so
// the receiving and shipping flows can be tried end to end (the outbound order uses stock received earlier). Idempotent: existing codes are reused. Usage: node scripts/seed-demo.mjs
// Reads API_URL, WMS_ADMIN_USERNAME and WMS_ADMIN_PASSWORD from .env (never printed); API_URL in the environment wins
// (API_URL=http://localhost:8000 node scripts/seed-demo.mjs seeds the Docker deployment).
import fs from "node:fs";

const env = Object.fromEntries(fs.readFileSync(new URL("../.env", import.meta.url), "utf8").split(/\r?\n/)
  .filter((l) => l && !l.startsWith("#") && l.includes("=")).map((l) => [l.slice(0, l.indexOf("=")), l.slice(l.indexOf("=") + 1)]));
const API = `${process.env.API_URL ?? env.API_URL ?? "http://localhost:8080"}/api/v1`;
let token;

async function call(method, path, body) {
  const res = await fetch(API + path, {
    method,
    headers: { "Content-Type": "application/json", "Accept-Language": "vi", ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  if (!res.ok) throw new Error(`${method} ${path} → ${res.status} ${text}`);
  return text ? JSON.parse(text) : undefined;
}
const list = (r) => (Array.isArray(r) ? r : r.content);

// EAN-13 with a valid check digit (GS1 prefix 893 = Vietnam)
function ean13(first12) {
  let sum = 0;
  for (let i = 0; i < 12; i++) sum += Number(first12[i]) * (i % 2 ? 3 : 1);
  return first12 + ((10 - (sum % 10)) % 10);
}
function gtin14(indicator, ean) {
  const first13 = indicator + ean.slice(0, 12);
  let sum = 0;
  for (let i = 0; i < 13; i++) sum += Number(first13[12 - i]) * (i % 2 ? 1 : 3);
  return first13 + ((10 - (sum % 10)) % 10);
}

token = (await call("POST", "/auth/login", { username: env.WMS_ADMIN_USERNAME ?? "admin", password: env.WMS_ADMIN_PASSWORD })).accessToken;

let wh = list(await call("GET", "/warehouses?size=200")).find((w) => w.code === "HN01");
wh ??= await call("POST", "/warehouses", { code: "HN01", name: "Kho Hà Nội", address: "KCN Thăng Long, Hà Nội" });
const zones = await call("GET", `/warehouses/${wh.id}/zones`);
async function zone(code, name, zoneType) {
  return zones.find((z) => z.code === code) ?? (await call("POST", `/warehouses/${wh.id}/zones`, { code, name, zoneType }));
}
const rcv = await zone("RCV", "Khu nhận hàng", "RECEIVING");
const sto = await zone("STO", "Kho kệ", "STORAGE");
const pck = await zone("PCK", "Khu soạn hàng", "PICKING");
const qrt = await zone("QRT", "Khu cách ly", "QUARANTINE");
const dmg = await zone("DMG", "Khu hàng lỗi", "DAMAGE");
const pak = await zone("PAK", "Khu đóng gói", "STAGING");

const existing = new Set(list(await call("GET", `/locations?warehouseId=${wh.id}&size=200`)).map((l) => l.code));
for (const [z, code, type] of [[rcv, "RCV-01", "DOCK"], [rcv, "RCV-02", "DOCK"], [qrt, "QRT-01", "FLOOR"], [dmg, "DMG-01", "FLOOR"], [pak, "PACK-01", "FLOOR"]]) {
  if (!existing.has(code)) await call("POST", "/locations", { warehouseId: wh.id, zoneId: z.id, code, locationType: type });
}
await call("POST", "/locations/bulk", { warehouseId: wh.id, zoneId: sto.id, aisleFrom: "A", aisleTo: "B", rackFrom: 1, rackTo: 3, levelFrom: 1, levelTo: 2, binFrom: 1, binTo: 2, locationType: "BIN", maxWeightKg: 500 });
await call("POST", "/locations/bulk", { warehouseId: wh.id, zoneId: pck.id, aisleFrom: "P", aisleTo: "P", rackFrom: 1, rackTo: 2, levelFrom: 1, levelTo: 1, binFrom: 1, binTo: 3, locationType: "BIN" });

const uoms = list(await call("GET", "/uoms"));
async function uom(code, name) {
  return uoms.find((u) => u.code === code) ?? (await call("POST", "/uoms", { code, name }));
}
const hop = await uom("HOP", "Hộp");
const chai = await uom("CHAI", "Chai");
const goi = await uom("GOI", "Gói");
const thung = await uom("THUNG", "Thùng");

const suppliers = list(await call("GET", "/partners?type=SUPPLIER&size=200"));
const supplier = suppliers.find((p) => p.code === "NCC001")
  ?? (await call("POST", "/partners", { code: "NCC001", name: "Công ty CP Sữa ABC", type: "SUPPLIER", phone: "024 3888 1234" }));

async function partner(code, name, type, extra = {}) {
  return list(await call("GET", `/partners?type=${type}&size=200`)).find((p) => p.code === code)
    ?? (await call("POST", "/partners", { code, name, type, ...extra }));
}
const customer = await partner("KH001", "Siêu thị Minh Anh", "CUSTOMER", { phone: "0912 345 678", address: "25 Trần Duy Hưng, Cầu Giấy, Hà Nội" });
const carrier = await partner("GHN", "Giao Hàng Nhanh", "CARRIER", { phone: "1900 636 677" });

async function product(p) {
  const found = list(await call("GET", `/products?q=${encodeURIComponent(p.sku)}&size=5`)).find((x) => x.sku === p.sku);
  return found ?? (await call("POST", "/products", { trackSerial: false, isActive: true, ...p }));
}
const milkEan = ean13("893456700012");
const milk = await product({ sku: "SP-012", name: "Sữa hộp 180ml", baseUomId: hop.id, barcode: milkEan, trackLot: true, trackExpiry: true, requiresQc: false, shelfLifeDays: 365, weightKg: 0.2 });
await call("PUT", `/products/${milk.id}/uoms`, { items: [{ uomId: thung.id, conversionFactor: 48, barcode: gtin14("1", milkEan) }] });
const water = await product({ sku: "SP-015", name: "Nước suối 500ml", baseUomId: chai.id, barcode: ean13("893456700015"), trackLot: false, trackExpiry: false, requiresQc: false, weightKg: 0.52 });
const biscuit = await product({ sku: "SP-031", name: "Bánh quy bơ 300g", baseUomId: goi.id, barcode: ean13("893456700031"), trackLot: true, trackExpiry: true, requiresQc: true, shelfLifeDays: 270, weightKg: 0.3 });

const expiry = new Date(Date.now() + 330 * 86400000).toISOString().slice(0, 10);
const order = await call("POST", "/inbound-orders", {
  warehouseId: wh.id, supplierId: supplier.id, orderType: "PURCHASE", externalRef: `PO-DEMO-${Date.now() % 100000}`,
  expectedDate: new Date().toISOString().slice(0, 10), note: "Giao buổi sáng",
  lines: [
    { productId: milk.id, uomId: thung.id, expectedQty: 5, lotNo: "L2611", expiryDate: expiry },
    { productId: water.id, uomId: water.baseUomId, expectedQty: 24 },
    { productId: biscuit.id, uomId: biscuit.baseUomId, expectedQty: 30 },
  ],
});
await call("POST", `/inbound-orders/${order.id}/confirm`, { version: order.version });

const out = await call("POST", "/outbound-orders", {
  warehouseId: wh.id, customerId: customer.id, carrierId: carrier.id, orderType: "SALES", externalRef: `SO-DEMO-${Date.now() % 100000}`,
  priority: 3, requiredDate: new Date(Date.now() + 86400000).toISOString().slice(0, 10),
  shipToName: customer.name, shipToPhone: customer.phone, shipToAddress: customer.address,
  lines: [
    { productId: milk.id, uomId: milk.baseUomId, orderedQty: 12 },
    { productId: water.id, uomId: water.baseUomId, orderedQty: 6 },
  ],
});
await call("POST", `/outbound-orders/${out.id}/confirm`, { version: out.version });
console.log(JSON.stringify({ warehouse: wh.code, order: order.orderNo, orderId: order.id, outbound: out.orderNo, outboundId: out.id,
  barcodes: { milkUnit: milkEan, milkCarton: gtin14("1", milkEan), water: water.barcode, biscuit: biscuit.barcode } }, null, 2));
