"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useEffect, useState } from "react";
import { ShippingLabelMenu } from "@/components/outbound/print-menu";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, openPdf } from "@/lib/api";
import type { OutboundOrder, PackingView, Resolved, ShippingPackage } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/**
 * Packing station (design doc 8.17): scan the order (or marketplace reference) from the pick list, open a carton,
 * scan every unit or case into it, close it with its weight and print the shipping label. The server checks each
 * scan against what was picked, so nothing unpicked or extra can go into a box.
 */
function PackingStation() {
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const params = useSearchParams();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const code = params.get("order") ?? "";
  const [orderId, setOrderId] = useState<number | null>(null);
  const [boxId, setBoxId] = useState<number | null>(null);
  const [multiplier, setMultiplier] = useState("1");
  const [weight, setWeight] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [last, setLast] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  // Serial-tracked item waiting for its serials (one per unit) before it goes into the carton
  const [serialFor, setSerialFor] = useState<{ barcode: string; qty: number; sku: string; needed: number; serials: string[] } | null>(null);

  useEffect(() => {
    if (!code || warehouseId == null) { setOrderId(null); return; }
    setError(null);
    api<OutboundOrder>(`/outbound-orders/by-code?${new URLSearchParams({ warehouseId: String(warehouseId), code })}`)
      .then((o) => { setOrderId(o.id); feedback(true); })
      .catch((e) => { setOrderId(null); feedback(false); setError(errorText(e, tc("error"))); });
  }, [code, warehouseId, tc]);

  const { data: view } = useQuery({
    queryKey: ["outbound-order", orderId, "packing"],
    enabled: orderId != null,
    queryFn: () => api<PackingView>(`/outbound-orders/${orderId}/packing`),
  });
  const openBox = view?.packages.find((p) => p.id === boxId && !p.closed) ?? view?.packages.find((p) => !p.closed);

  const refresh = async () => {
    await qc.invalidateQueries({ queryKey: ["outbound-order", orderId] });
    await qc.invalidateQueries({ queryKey: ["outbound-orders"] });
  };
  async function run(fn: () => Promise<unknown>) {
    setBusy(true); setError(null);
    try { await fn(); await refresh(); return true; } catch (e) { feedback(false); setError(errorText(e, tc("error"))); return false; } finally { setBusy(false); }
  }

  const newBox = () => run(async () => {
    const p = await api<ShippingPackage>(`/outbound-orders/${orderId}/packages`, { method: "POST" });
    setBoxId(p.id);
    setWeight("");
  });

  async function scanItem(barcode: string) {
    if (!openBox) return;
    const qty = Number(multiplier) || 1;
    if (view?.lines.some((l) => l.trackSerial)) {
      // Serial-tracked products need one serial per unit: collect them first (a GS1 label may carry the first one)
      let r: Resolved;
      try {
        r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code: barcode })}`);
      } catch (e) {
        feedback(false); setError(errorText(e, tc("error"))); return;
      }
      if (r.trackSerial) {
        const units = qty * (r.factor || 1);
        const first = r.serial ? [r.serial.toUpperCase()] : [];
        setError(null);
        feedback(true);
        if (first.length >= units) return submit(barcode, qty, first);
        setSerialFor({ barcode, qty, sku: r.sku, needed: units, serials: first });
        return;
      }
    }
    await submit(barcode, qty, undefined);
  }

  async function submit(barcode: string, qty: number, serials: string[] | undefined) {
    if (!openBox) return;
    const ok = await run(async () => {
      const p = await api<ShippingPackage>(`/packages/${openBox.id}/scan`, { method: "POST", body: JSON.stringify({ barcode, qty, serials }) });
      const item = p.items[p.items.length - 1];
      setLast(`${barcode} × ${qty}${item ? ` → ${item.sku}` : ""}${serials ? ` · ${serials.join(", ")}` : ""}`);
    });
    setSerialFor(null);
    if (ok) { feedback(true); setMultiplier("1"); }
  }

  async function scanSerial(code: string) {
    if (!serialFor) return;
    const s = code.trim().toUpperCase();
    if (!s) return;
    if (serialFor.serials.includes(s)) { feedback(false); setError(t("serialTwice", { serial: s })); return; }
    setError(null);
    const serials = [...serialFor.serials, s];
    if (serials.length >= serialFor.needed) return submit(serialFor.barcode, serialFor.qty, serials);
    feedback(true);
    setSerialFor({ ...serialFor, serials });
  }

  /** A pallet picked whole becomes one closed package (weight from the field, if any). */
  async function packPallet(code: string) {
    const ok = await run(async () => {
      const p = await api<ShippingPackage>(`/outbound-orders/${orderId}/pallets`, {
        method: "POST", body: JSON.stringify({ lpnCode: code, weightKg: weight ? Number(weight) : null }),
      });
      setLast(`${p.lpnNo} → ${p.packageNo}`);
      openPdf(`/packages/${p.id}/label?format=pdf`).catch(() => undefined);
    });
    if (ok) { feedback(true); setWeight(""); }
  }

  async function close(p: ShippingPackage) {
    const ok = await run(() => api(`/packages/${p.id}/close`, { method: "POST", body: JSON.stringify({ weightKg: weight ? Number(weight) : null }) }));
    if (ok) {
      feedback(true);
      setBoxId(null);
      openPdf(`/packages/${p.id}/label?format=pdf`).catch(() => undefined);
    }
  }

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("packingStation")}</h1>
        {view && <Link href={`/outbound/orders/${view.orderId}`} className="text-sm text-blue-700 hover:underline">{t("openOrder")} ›</Link>}
      </div>

      <Card className="mb-4 p-4">
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">1 · {t("scanOrder")}</div>
        <div className="flex items-center gap-3">
          <div className="w-96">
            <ScanInput onScan={(c) => { setBoxId(null); setLast(null); router.replace(`/outbound/packing?order=${encodeURIComponent(c)}`); }} placeholder={`▮▮▮  ${t("scanOrderPlaceholder")}`} autoRefocus={!view} />
          </div>
          {view && (
            <div className="flex items-center gap-3 text-sm">
              <span className="font-mono text-lg font-semibold">{view.orderNo}</span>
              <StatusBadge value={view.status} />
              <span className="text-slate-600">{view.customerName ?? view.shipToName}</span>
              {view.carrierName && <span className="rounded bg-slate-100 px-2 py-0.5">{view.carrierName}</span>}
            </div>
          )}
        </div>
      </Card>

      <ErrorText>{error}</ErrorText>

      {view && (
        <div className="mt-3 grid gap-4 xl:grid-cols-[1fr_30rem]">
          <div className="space-y-4">
            <Card className="overflow-x-auto">
              <table className="w-full text-sm">
                <thead className="bg-slate-50 text-slate-500">
                  <tr><Th>#</Th><Th>{t("product")}</Th><Th right>{t("picked")}</Th><Th right>{t("packed")}</Th><Th right>{t("toPack")}</Th></tr>
                </thead>
                <tbody>
                  {view.lines.map((l) => (
                    <tr key={l.lineId} className={`border-t border-slate-100 ${l.toPackQty === 0 && l.pickedQty > 0 ? "bg-emerald-50/60" : ""}`}>
                      <Td className="text-slate-400">{l.lineNo}</Td>
                      <Td>
                        <span className="font-mono">{l.sku}</span> · {l.productName}
                        {l.pickedSerials.length > 0 && (
                          <div className="mt-0.5 text-xs text-slate-500">
                            {t("pickedSerials")}: <span className="font-mono">{l.pickedSerials.join(", ")}</span>
                          </div>
                        )}
                      </Td>
                      <Td right>{format.number(l.pickedQty, "qty")} {l.baseUomCode}</Td>
                      <Td right>{format.number(l.packedQty, "qty")}</Td>
                      <Td right className={l.toPackQty > 0 ? "text-lg font-semibold" : "text-emerald-600"}>{l.toPackQty > 0 ? format.number(l.toPackQty, "qty") : "✓"}</Td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </Card>
            {view.complete && !openBox && (
              <p className="rounded-md bg-emerald-50 px-4 py-3 font-medium text-emerald-800">✓ {t("packingComplete")}</p>
            )}
            <div className="grid gap-3 md:grid-cols-2">
              {view.packages.filter((p) => p.closed).map((p) => (
                <Card key={p.id} className="p-3 text-sm">
                  <div className="mb-1 flex items-center justify-between">
                    <span className="font-mono font-medium">
                      {p.packageNo}
                      {p.lpnNo && <span className="ml-2 rounded bg-violet-50 px-1.5 py-0.5 font-sans text-xs text-violet-700">{t("palletBadge", { lpn: p.lpnNo })}</span>}
                    </span>
                    <span className="text-slate-500">{p.weightKg != null ? `${p.weightKg} kg` : ""}</span>
                  </div>
                  <ul className="mb-2 space-y-0.5 text-slate-600">
                    {p.items.map((i) => (
                      <li key={i.id}>
                        <span className="font-mono">{i.sku}</span>{i.lotNo && ` · ${i.lotNo}`} × {format.number(i.qty, "qty")}
                        {i.serials.length > 0 && <span className="block font-mono text-xs text-slate-500">SN: {i.serials.join(", ")}</span>}
                      </li>
                    ))}
                  </ul>
                  <div className="flex gap-2">
                    <ShippingLabelMenu path={`/packages/${p.id}/label`} name={p.packageNo} />
                    {!p.shipmentId && !p.lpnId && <Button disabled={busy} onClick={() => run(() => api(`/packages/${p.id}/reopen`, { method: "POST" }).then(() => setBoxId(p.id)))}>{t("reopen")}</Button>}
                    {!p.shipmentId && p.lpnId && <Button disabled={busy} onClick={() => run(() => api(`/packages/${p.id}`, { method: "DELETE" }))}>{t("unpackPallet")}</Button>}
                  </div>
                </Card>
              ))}
            </div>
          </div>

          <Card className="h-fit p-4">
            {view.pallets.length > 0 && (
              <div className="mb-4 space-y-2 rounded-md border border-violet-200 bg-violet-50 p-3">
                <div className="text-xs font-semibold uppercase text-violet-800">{t("palletsToPack")}</div>
                <ul className="space-y-1 text-sm">
                  {view.pallets.map((x) => (
                    <li key={x.lpnId} className="flex items-center justify-between gap-2">
                      <span>
                        <span className="font-mono font-medium">{x.lpnNo}</span>
                        <span className="text-slate-500"> · {format.number(x.totalQty, "qty")}{x.sscc ? ` · SSCC ${x.sscc}` : ""}</span>
                      </span>
                      <Button disabled={busy} onClick={() => packPallet(x.lpnNo)}>{t("packPallet")}</Button>
                    </li>
                  ))}
                </ul>
                <ScanInput onScan={packPallet} placeholder={`▮▮▮  ${t("scanPallet")}`} disabled={busy} />
              </div>
            )}
            <div className="mb-2 text-xs font-semibold uppercase text-slate-500">2 · {t("carton")}</div>
            {!openBox ? (
              <Button variant="primary" className="h-14 w-full text-lg" disabled={busy || view.complete || !["PICKED", "PICKING", "PACKED"].includes(view.status)} onClick={newBox}>
                + {t("newCarton")}
              </Button>
            ) : (
              <div className="space-y-3">
                <div className="flex items-center justify-between">
                  <span className="font-mono text-lg font-semibold">{openBox.packageNo}</span>
                  {openBox.items.length === 0 && (
                    <button className="text-sm text-slate-500 underline" onClick={() => run(() => api(`/packages/${openBox.id}`, { method: "DELETE" }))}>{t("discard")}</button>
                  )}
                </div>
                {serialFor ? (
                  <div className="space-y-2 rounded-lg border-2 border-amber-400 bg-amber-50 p-3">
                    <div className="text-sm font-medium text-amber-900">
                      {t("scanSerialFor", { sku: serialFor.sku, n: serialFor.serials.length + 1, total: serialFor.needed })}
                    </div>
                    <ScanInput onScan={scanSerial} placeholder={`▮▮▮  ${t("scanSerial")}`} disabled={busy} state={error ? "error" : "idle"} />
                    {serialFor.serials.length > 0 && <div className="font-mono text-xs text-slate-600">{serialFor.serials.join(" · ")}</div>}
                    <button className="text-sm text-slate-500 underline" onClick={() => { setSerialFor(null); setError(null); }}>{tc("cancel")}</button>
                  </div>
                ) : (
                <div className="flex gap-2">
                  <div className="w-20 shrink-0">
                    <input aria-label={t("qtyPerScan")} title={t("qtyPerScan")} inputMode="numeric" value={multiplier} onChange={(e) => setMultiplier(e.target.value)} className={`${inputClass} text-center`} />
                  </div>
                  <div className="min-w-0 flex-1"><ScanInput onScan={scanItem} placeholder={`▮▮▮  ${t("scanItem")}`} disabled={busy} state={error ? "error" : "idle"} /></div>
                </div>
                )}
                <p className="text-xs text-slate-500">{t("scanItemHint")}</p>
                {last && <p className="text-sm text-emerald-700">✓ {last}</p>}
                <ul className="divide-y divide-slate-100 rounded border border-slate-200 text-sm">
                  {openBox.items.length === 0 && <li className="px-3 py-3 text-center text-slate-400">{t("emptyCarton")}</li>}
                  {openBox.items.map((i) => (
                    <li key={i.id} className="flex items-center justify-between px-3 py-2">
                      <span>
                        <span className="font-mono">{i.sku}</span>{i.lotNo && <span className="text-slate-500"> · {i.lotNo}</span>}
                        {i.serials.length > 0 && <span className="block font-mono text-xs text-slate-500">SN: {i.serials.join(", ")}</span>}
                      </span>
                      <span className="flex items-center gap-3">
                        <b>{format.number(i.qty, "qty")}</b>
                        <button aria-label={tc("remove")} className="text-slate-400 hover:text-red-600" onClick={() => run(() => api(`/packages/${openBox.id}/items/${i.id}`, { method: "DELETE" }))}>✕</button>
                      </span>
                    </li>
                  ))}
                </ul>
                <div className="flex items-end gap-2">
                  <label className="flex-1 text-sm">
                    <span className="text-slate-500">{t("weightKg")}</span>
                    <input inputMode="decimal" value={weight} onChange={(e) => setWeight(e.target.value)} className={inputClass} />
                  </label>
                  <Button variant="primary" className="h-10" disabled={busy || openBox.items.length === 0} onClick={() => close(openBox)}>{t("closeCarton")}</Button>
                </div>
              </div>
            )}
          </Card>
        </div>
      )}
    </div>
  );
}

export default function PackingPage() {
  return <Suspense><PackingStation /></Suspense>;
}
