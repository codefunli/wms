"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useEffect, useRef, useState } from "react";
import { feedback, ScanInput, type ScanInputHandle } from "@/components/scan-input";
import { SerialCapture } from "@/components/serial-capture";
import { download, errorText, newIdempotencyKey, openPdf, api } from "@/lib/api";
import type { InboundOrder, Lpn, Receipt, Resolved, ScanResult } from "@/lib/types";

type Pending = {
  resolved: Resolved; barcode: string; qty: string; damaged: string; lotNo: string; expiry: string; key: string; serials: string[];
};

/**
 * Receiving screen (design doc 9.6): scan box on top; the green panel shows what was just scanned so qty,
 * lot and expiry can be corrected before recording; below, what is still to receive and the last scans.
 * GS1-128 labels fill lot, expiry and qty by themselves.
 */
export default function PdaReceive({ params }: { params: Promise<{ receiptId: string }> }) {
  const { receiptId } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const scanRef = useRef<ScanInputHandle>(null);
  const [pending, setPending] = useState<Pending | null>(null);
  const [message, setMessage] = useState<{ kind: "ok" | "warn" | "error"; text: string } | null>(null);
  const [scanState, setScanState] = useState<"idle" | "ok" | "error">("idle");
  const [busy, setBusy] = useState(false);
  const [completed, setCompleted] = useState<number | null>(null);
  // Pallet (LPN) the scans go into; kept until changed, per receipt, across reloads of the screen
  const lpnKey = `wms.receive.lpn.${receiptId}`;
  const [lpn, setLpnState] = useState("");
  useEffect(() => { setLpnState(sessionStorage.getItem(lpnKey) ?? ""); }, [lpnKey]);
  const [lpnInput, setLpnInput] = useState("");
  const setLpn = (code: string) => { setLpnState(code); if (code) sessionStorage.setItem(lpnKey, code); else sessionStorage.removeItem(lpnKey); };

  const { data: receipt } = useQuery({ queryKey: ["receipt", Number(receiptId)], queryFn: () => api<Receipt>(`/receipts/${receiptId}`) });
  const { data: order } = useQuery({
    queryKey: ["inbound-order", receipt?.inboundOrderId],
    enabled: !!receipt,
    queryFn: () => api<InboundOrder>(`/inbound-orders/${receipt!.inboundOrderId}`),
  });
  const refresh = () => Promise.all([
    qc.invalidateQueries({ queryKey: ["receipt", Number(receiptId)] }),
    qc.invalidateQueries({ queryKey: ["inbound-order", receipt?.inboundOrderId] }),
  ]);

  function fail(text: string) {
    feedback(false);
    setScanState("error");
    setMessage({ kind: "error", text });
  }

  async function onScan(code: string) {
    setMessage(null);
    try {
      const r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      const line = order?.lines.find((l) => l.productId === r.productId);
      if (!line) return fail(t("notOnOrder", { sku: r.sku }));
      feedback(true);
      setScanState("ok");
      setPending({
        resolved: r, barcode: code, key: newIdempotencyKey(),
        qty: String(r.count ?? 1), damaged: "0",
        lotNo: r.lotNo ?? line.lotNo ?? "", expiry: r.expiryDate ?? line.expiryDate ?? "",
        serials: r.trackSerial && r.serial ? [r.serial.toUpperCase()] : [],
      });
    } catch (e) {
      fail(errorText(e, tc("error")));
    }
  }

  async function record() {
    if (!pending) return;
    setBusy(true);
    try {
      const res = await api<ScanResult>(`/receipts/${receiptId}/scan`, {
        method: "POST",
        idempotencyKey: pending.key,
        body: JSON.stringify({
          barcode: pending.barcode,
          qty: Number(pending.qty),
          damagedQty: Number(pending.damaged || 0),
          lotNo: pending.lotNo || null,
          expiryDate: pending.expiry || null,
          serials: pending.resolved.trackSerial ? pending.serials : undefined,
          lpnCode: lpn || undefined,
        }),
      });
      feedback(true);
      const warn = res.warnings.map((w) => t(`warning.${w}`)).join(" ");
      setMessage({ kind: warn ? "warn" : "ok", text: `${t("recorded", { qty: format.number(res.receiptLine.qty, "qty"), sku: res.receiptLine.sku })} ${warn}` });
      setPending(null);
      await refresh();
    } catch (e) {
      // 4xx: the server rejected it, keep the panel so the user can fix qty / lot and retry with a new key
      setPending((p) => (p ? { ...p, key: newIdempotencyKey() } : p));
      fail(errorText(e, tc("error")));
    } finally {
      setBusy(false);
      scanRef.current?.focus();
    }
  }

  async function newPallet() {
    if (!receipt) return;
    try {
      const [l] = await api<Lpn[]>("/lpns", { method: "POST", body: JSON.stringify({ warehouseId: receipt.warehouseId, count: 1 }) });
      setLpn(l.lpnNo);
      feedback(true);
      openPdf(`/lpns/labels?ids=${l.id}&format=pdf`).catch(() => undefined);
    } catch (e) {
      fail(errorText(e, tc("error")));
    }
  }

  async function undo(lineId: number) {
    if (!window.confirm(t("askUndo"))) return;
    try {
      await api(`/receipts/${receiptId}/lines/${lineId}`, { method: "DELETE" });
      await refresh();
    } catch (e) {
      fail(errorText(e, tc("error")));
    }
  }

  async function complete() {
    if (!window.confirm(t("askComplete"))) return;
    setBusy(true);
    try {
      const res = await api<{ taskIds: number[] }>(`/receipts/${receiptId}/complete`, { method: "POST", idempotencyKey: newIdempotencyKey() });
      setCompleted(res.taskIds.length);
      await refresh();
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      fail(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!receipt || !order) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  const closed = receipt.status !== "IN_PROGRESS";
  const r = pending?.resolved;
  const msgStyle = { ok: "bg-emerald-100 text-emerald-900", warn: "bg-amber-100 text-amber-900", error: "bg-red-100 text-red-800" };

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/receive" className="text-2xl leading-none text-slate-500">‹</Link>
        <div>
          <div className="font-mono font-semibold">{order.orderNo}</div>
          <div className="text-sm text-slate-500">{order.supplierName ?? "—"} · {receipt.receiptNo}</div>
        </div>
      </div>

      {closed ? (
        <div className="space-y-3 rounded-xl bg-white p-4 shadow-sm">
          <p className="font-medium text-emerald-700">✓ {t("receiptDone")}{completed != null ? ` · ${t("tasksCreated", { n: completed })}` : ""}</p>
          <button onClick={() => openPdf(`/receipts/${receiptId}/labels?format=pdf`)} className="h-12 w-full rounded-lg bg-slate-900 font-medium text-white">🖨 {t("printLabels")}</button>
          <button onClick={() => download(`/receipts/${receiptId}/labels?format=zpl`, `${receipt.receiptNo}.zpl`)} className="h-12 w-full rounded-lg border border-slate-300 bg-white font-medium">ZPL</button>
          <Link href="/pda/putaway" className="flex h-12 w-full items-center justify-center rounded-lg bg-emerald-600 font-medium text-white">{t("goPutaway")}</Link>
        </div>
      ) : (
        <>
          <div className="flex items-center gap-2 rounded-xl bg-white p-2 text-sm shadow-sm">
            <span className="text-xs font-semibold uppercase text-slate-500">{t("pallet")}</span>
            {lpn ? (
              <>
                <span className="font-mono font-semibold">{lpn}</span>
                <button onClick={() => setLpn("")} className="ml-auto px-2 text-slate-500 underline">{t("palletDone")}</button>
              </>
            ) : (
              <>
                <form className="min-w-0 flex-1" onSubmit={(e) => { e.preventDefault(); if (lpnInput.trim()) { setLpn(lpnInput.trim().toUpperCase()); setLpnInput(""); scanRef.current?.focus(); } }}>
                  <input value={lpnInput} onChange={(e) => setLpnInput(e.target.value)} placeholder={t("palletScan")} className="h-9 w-full rounded border border-slate-300 px-2 font-mono" />
                </form>
                <button onClick={newPallet} className="h-9 whitespace-nowrap rounded bg-slate-900 px-3 text-white">+ {t("palletNew")}</button>
              </>
            )}
          </div>
          <ScanInput ref={scanRef} onScan={onScan} placeholder={`▮▮▮  ${t("scanBarcode")}`} disabled={busy} state={scanState} autoRefocus={!pending} />
          {message && <p className={`rounded-lg p-3 text-sm ${msgStyle[message.kind]}`}>{message.text}</p>}

          {pending && r && (
            <div className="space-y-3 rounded-xl border-2 border-emerald-500 bg-emerald-50 p-3">
              <div>
                <div className="text-xs font-semibold uppercase text-emerald-700">{t("justScanned")}</div>
                <div className="text-lg font-semibold">{r.sku} · {r.name}</div>
                <div className="text-sm text-slate-600">
                  {r.factor !== 1 ? t("unitInfo", { uom: r.uomCode, factor: format.number(r.factor, "qty"), base: r.baseUomCode }) : r.baseUomCode}
                  {r.gs1 && <span className="ml-2 rounded bg-emerald-200 px-1.5 text-xs">GS1</span>}
                  {r.requiresQc && <span className="ml-2 rounded bg-amber-200 px-1.5 text-xs">QC</span>}
                </div>
              </div>
              <div className="grid grid-cols-2 gap-2">
                <PdaField label={`${t("qty")} (${r.uomCode})`}><input inputMode="decimal" value={pending.qty} onChange={(e) => setPending({ ...pending, qty: e.target.value })} className="pda-input" /></PdaField>
                <PdaField label={t("damaged")}><input inputMode="decimal" value={pending.damaged} onChange={(e) => setPending({ ...pending, damaged: e.target.value })} className="pda-input" /></PdaField>
                {(r.trackLot || r.trackExpiry) && <PdaField label={t("lot")}><input value={pending.lotNo} onChange={(e) => setPending({ ...pending, lotNo: e.target.value.toUpperCase() })} className="pda-input" /></PdaField>}
                {r.trackExpiry && <PdaField label={t("expiry")}><input type="date" value={pending.expiry} onChange={(e) => setPending({ ...pending, expiry: e.target.value })} className="pda-input" /></PdaField>}
              </div>
              {r.trackSerial && (
                <SerialCapture serials={pending.serials} needed={Math.round(Number(pending.qty || 0) * r.factor)} disabled={busy}
                  onChange={(serials) => setPending({ ...pending, serials })} />
              )}
              <div className="grid grid-cols-3 gap-2">
                <button onClick={() => { setPending(null); scanRef.current?.focus(); }} className="h-12 rounded-lg border border-slate-300 bg-white font-medium">{tc("cancel")}</button>
                <button disabled={busy} onClick={record} className="col-span-2 h-12 rounded-lg bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("record")}</button>
              </div>
            </div>
          )}
        </>
      )}

      <section className="rounded-xl bg-white p-3 shadow-sm">
        <h2 className="mb-2 text-sm font-semibold uppercase text-slate-500">{t("stillToReceive")}</h2>
        <ul className="divide-y divide-slate-100">
          {order.lines.map((l) => (
            <li key={l.id} className="flex items-center justify-between py-2">
              <span className="min-w-0 truncate pr-2"><span className="font-mono text-sm">{l.sku}</span> {l.productName}</span>
              {l.remainingQty <= 0
                ? <span className="whitespace-nowrap font-medium text-emerald-600">{t("done")} ✓</span>
                : <span className="whitespace-nowrap tabular-nums">{format.number(l.receivedQty, "qty")} / {format.number(l.expectedBaseQty, "qty")}</span>}
            </li>
          ))}
        </ul>
      </section>

      {receipt.lines.length > 0 && (
        <section className="rounded-xl bg-white p-3 shadow-sm">
          <h2 className="mb-2 text-sm font-semibold uppercase text-slate-500">{t("lastScans")}</h2>
          <ul className="divide-y divide-slate-100">
            {[...receipt.lines].reverse().slice(0, 10).map((l) => (
              <li key={l.id} className="flex items-center justify-between py-2 text-sm">
                <span>
                  <span className="font-mono">{l.sku}</span> · <b>{format.number(l.qty, "qty")}</b>
                  {l.lotNo && <span className="text-slate-500"> · {l.lotNo}</span>}
                  {l.damagedQty > 0 && <span className="text-red-600"> · {t("damaged")} {format.number(l.damagedQty, "qty")}</span>}
                  {l.qcStatus === "PENDING" && <span className="ml-1 rounded bg-amber-100 px-1 text-xs text-amber-800">QC</span>}
                  {l.lpnNo && <span className="ml-1 rounded bg-sky-100 px-1 font-mono text-xs text-sky-800">{l.lpnNo}</span>}
                  {l.serials.length > 0 && <span className="block font-mono text-xs text-slate-500">SN: {l.serials.join(", ")}</span>}
                </span>
                {!closed && <button onClick={() => undo(l.id)} className="px-2 text-slate-400">↶</button>}
              </li>
            ))}
          </ul>
        </section>
      )}

      {!closed && (
        <button disabled={busy || receipt.lines.length === 0} onClick={complete} className="h-14 w-full rounded-xl bg-slate-900 text-lg font-semibold text-white disabled:opacity-40">
          {t("complete")}
        </button>
      )}
    </div>
  );
}

function PdaField({ label, children }: { label: string; children: React.ReactNode }) {
  return (
    <label className="block">
      <span className="mb-1 block text-xs font-medium text-slate-600">{label}</span>
      {children}
    </label>
  );
}
