"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { SerialCapture } from "@/components/serial-capture";
import { StatusBadge } from "@/components/status-badge";
import { api, errorText } from "@/lib/api";
import type { Resolved, ReturnView } from "@/lib/types";

type Bin = { id: number; code: string };

/**
 * Receiving a customer return on the PDA (design doc 8.17): 1 scan the return location, 2 scan each item and confirm
 * the quantity (lot from the GS1 label or typed), 3 "Finish receiving". Goods are booked as QC pending.
 */
export default function PdaReturnReceive({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const [bin, setBin] = useState<Bin | null>(null);
  const [item, setItem] = useState<Resolved | null>(null);
  const [lotNo, setLotNo] = useState("");
  const [expiry, setExpiry] = useState("");
  const [qty, setQty] = useState("");
  const [serials, setSerials] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: r } = useQuery({ queryKey: ["return", Number(id)], queryFn: () => api<ReturnView>(`/return-orders/${id}`) });

  function bad(text: string) {
    feedback(false);
    setError(text);
  }

  async function scanLocation(code: string) {
    setError(null);
    if (!r) return;
    const c = code.trim().toUpperCase();
    // Once the return has a receiving location every scan must be there; the server checks it too
    if (r.receiveLocationCode && c !== r.receiveLocationCode.toUpperCase()) return bad(t("wrongBin", { expected: r.receiveLocationCode }));
    try {
      const l = await api<Bin>(`/locations/lookup?${new URLSearchParams({ warehouseId: String(r.warehouseId), code: c })}`);
      feedback(true);
      setBin(l);
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function scanItem(code: string) {
    setError(null);
    setNotice(null);
    try {
      const x = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      feedback(true);
      const add = (x.count ?? 1) * (x.factor || 1);
      const sn = x.trackSerial && x.serial ? x.serial.toUpperCase() : null;
      if (item && item.productId === x.productId && (!x.lotNo || x.lotNo === lotNo)) {
        setQty((q) => String((Number(q) || 0) + add));
        if (sn) setSerials((s) => (s.includes(sn) ? s : [...s, sn]));
      } else {
        setSerials(sn ? [sn] : []);
        setItem(x);
        // Without a lot on the label, suggest the one lot this return expects for the product
        const lotsHere = [...new Set(r?.lines.filter((l) => l.productId === x.productId && l.lotNo).map((l) => l.lotNo!))];
        setLotNo(x.lotNo ?? (lotsHere.length === 1 ? lotsHere[0] : ""));
        setExpiry(x.expiryDate ?? "");
        setQty(String(add));
      }
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function save() {
    if (!r || !item || !bin) return;
    setBusy(true);
    setError(null);
    try {
      const res = await api<{ warnings: string[] }>(`/return-orders/${r.id}/receive`, {
        method: "POST",
        body: JSON.stringify({ locationId: bin.id, productId: item.productId, lotNo: lotNo || null, expiryDate: expiry || null, qty: Number(qty),
          serials: item.trackSerial ? serials : undefined }),
      });
      feedback(true);
      setNotice([res.warnings.includes("UNPLANNED") && t("returnUnplanned"), res.warnings.includes("OVER_REQUESTED") && t("returnOver"),
        res.warnings.includes("SERIAL_UNKNOWN") && t("returnSerialUnknown")]
        .filter(Boolean).join(" ") || null);
      setItem(null);
      setSerials([]);
      setQty("");
      setLotNo("");
      setExpiry("");
      await qc.invalidateQueries({ queryKey: ["return", Number(id)] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function finish() {
    if (!r || !window.confirm(t("returnFinish") + "?")) return;
    setBusy(true);
    try {
      await api(`/return-orders/${r.id}/finish-receiving`, { method: "POST", body: JSON.stringify({ version: r.version }) });
      feedback(true);
      await qc.invalidateQueries({ queryKey: ["returns"] });
      router.push("/pda/returns");
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!r) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  const open = r.status === "REQUESTED" || r.status === "RECEIVING";
  const step = !open ? 3 : !bin ? 1 : 2;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;
  const needsLot = item?.trackLot && !lotNo;
  const needsExpiry = item && !item.trackLot && item.trackExpiry && !expiry;

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/returns" className="text-2xl leading-none text-slate-500">‹</Link>
        <div>
          <div className="font-semibold">{t("tile.return")} · <span className="font-mono">{r.returnNo}</span></div>
          <div className="text-sm text-slate-500">{[r.orderNo, r.customerName].filter(Boolean).join(" · ") || "—"}</div>
        </div>
        <div className="ml-auto"><StatusBadge value={r.status} /></div>
      </div>
      {error && <p role="alert" className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {notice && <p className="rounded-lg bg-amber-100 p-3 text-amber-900">{notice}</p>}

      {open && (
        <div className={stepClass(1)}>
          <div className="text-xs uppercase text-slate-500">1 · {t("returnScanLocation")}</div>
          {bin ? <div className="font-mono text-2xl font-bold">{bin.code}</div>
            : r.receiveLocationCode && <div className="font-mono text-2xl font-bold text-slate-400">{r.receiveLocationCode}</div>}
          {step === 1 && <div className="mt-2"><ScanInput onScan={scanLocation} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
        </div>
      )}

      {open && (
        <div className={stepClass(2)}>
          <div className="text-xs uppercase text-slate-500">2 · {t("returnScanItem")}</div>
          {step === 2 && (
            <div className="mt-2 space-y-2">
              <ScanInput onScan={scanItem} placeholder={`▮▮▮  ${t("scanGoods")}`} state={error ? "error" : "idle"} autoRefocus={!item} />
              {item && (
                <div className="space-y-2 rounded-lg bg-slate-50 p-2">
                  <div className="font-medium">{item.sku} · {item.name}</div>
                  {item.trackLot && (
                    <input className="h-11 w-full rounded-lg border border-slate-300 px-3 font-mono" placeholder={t("lotNo")}
                      value={lotNo} onChange={(e) => setLotNo(e.target.value.toUpperCase())} />
                  )}
                  {!item.trackLot && item.trackExpiry && (
                    <label className="flex items-center gap-2 text-sm">{t("expiry")}
                      <input type="date" className="h-11 flex-1 rounded-lg border border-slate-300 px-3" value={expiry} onChange={(e) => setExpiry(e.target.value)} />
                    </label>
                  )}
                  <div className="flex items-center gap-2">
                    <input type="number" inputMode="decimal" min={0} className="h-12 w-28 rounded-lg border border-slate-300 px-3 text-xl font-semibold tabular-nums"
                      aria-label={t("countQty")} value={qty} onChange={(e) => setQty(e.target.value)} />
                    <span className="text-slate-500">{item.baseUomCode}</span>
                  </div>
                  {item.trackSerial && <SerialCapture serials={serials} needed={Number(qty) || 0} disabled={busy} onChange={setSerials} />}
                  <button onClick={save} disabled={busy || !(Number(qty) > 0) || needsLot || !!needsExpiry || (item.trackSerial && serials.length !== Number(qty))}
                    className="h-12 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("confirm")}</button>
                </div>
              )}
            </div>
          )}
        </div>
      )}

      <div className="rounded-xl bg-white p-3 shadow-sm">
        <ul className="divide-y divide-slate-100">
          {r.lines.map((l) => (
            <li key={l.id} className="flex items-center justify-between py-1.5 text-sm">
              <span>
                <span className="font-medium">{l.sku}</span>{l.lotNo && <span className="text-slate-500"> · {l.lotNo}</span>}
                {l.serials.length > 0 && <span className="block font-mono text-xs text-slate-500">SN: {l.serials.join(", ")}</span>}
              </span>
              <span className="tabular-nums">
                <b className={l.receivedQty > l.qty ? "text-amber-700" : l.receivedQty === l.qty ? "text-emerald-700" : ""}>{format.number(l.receivedQty, "qty")}</b>
                <span className="text-slate-400"> / {format.number(l.qty, "qty")}</span>
              </span>
            </li>
          ))}
        </ul>
      </div>

      {r.status === "RECEIVING" && (
        <button onClick={finish} disabled={busy} className="h-14 w-full rounded-xl bg-slate-900 text-lg font-semibold text-white disabled:opacity-50">
          {t("returnFinish")}
        </button>
      )}
    </div>
  );
}
