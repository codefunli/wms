"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useCallback, useEffect, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { api, errorText, openPdf } from "@/lib/api";
import type { Lpn } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/**
 * Pallet (LPN) screen on the PDA (design doc 8.26): 1 scan the LPN label, see what it holds and where it should go,
 * 2 scan the destination bin. An LPN waiting for putaway completes all its putaway tasks at once; any other LPN
 * is moved as a whole.
 */
function PdaLpn() {
  const t = useTranslations("lpn");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const params = useSearchParams();
  const warehouseId = useWarehouseId();
  const [lpn, setLpn] = useState<Lpn | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(async (code: string) => {
    if (warehouseId == null) return;
    setError(null);
    setDone(null);
    try {
      const l = await api<Lpn>(`/lpns/by-code?${new URLSearchParams({ warehouseId: String(warehouseId), code: code.trim() })}`);
      feedback(true);
      setLpn(l);
    } catch (e) {
      feedback(false);
      setLpn(null);
      setError(errorText(e, tc("error")));
    }
  }, [warehouseId, tc]);

  const initial = params.get("code");
  useEffect(() => { if (initial) void load(initial); }, [initial, load]);

  async function moveTo(code: string) {
    if (!lpn) return;
    setBusy(true);
    setError(null);
    try {
      const l = await api<Lpn>(`/lpns/${lpn.id}/move`, { method: "POST", body: JSON.stringify({ toLocation: code.trim() }) });
      feedback(true);
      setDone(t("movedTo", { lpn: l.lpnNo, location: l.locationCode ?? "" }));
      setLpn(null);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      feedback(false);
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  const suggested = lpn?.putaway.find((p) => p.suggestedLocationCode)?.suggestedLocationCode;
  const step = lpn ? 2 : 1;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda" className="text-2xl leading-none text-slate-500">‹</Link>
        <h1 className="text-lg font-semibold">{t("pdaTitle")}</h1>
      </div>
      {error && <p role="alert" className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {done && <p className="rounded-lg bg-emerald-100 p-3 font-medium text-emerald-900">✓ {done}</p>}

      <div className={stepClass(1)}>
        <div className="text-xs uppercase text-slate-500">1 · {t("scanLpn")}</div>
        {lpn ? (
          <div className="mt-1 space-y-2">
            <div className="flex items-center justify-between">
              <span className="font-mono text-2xl font-bold">{lpn.lpnNo}</span>
              <StatusBadge value={lpn.status} />
            </div>
            <div className="text-sm text-slate-600">{t("at")} <b className="font-mono">{lpn.locationCode ?? "—"}</b> · {format.number(lpn.totalQty, "qty")}</div>
            <ul className="divide-y divide-slate-100 rounded-lg bg-slate-50 text-sm">
              {lpn.contents.map((c) => (
                <li key={`${c.productId}-${c.lotId}`} className="flex justify-between px-2 py-1.5">
                  <span><span className="font-mono">{c.sku}</span>{c.lotNo && <span className="text-slate-500"> · {c.lotNo}</span>}</span>
                  <b className="tabular-nums">{format.number(c.qty, "qty")} {c.uomCode}</b>
                </li>
              ))}
            </ul>
            {lpn.receiving && <p className="rounded bg-amber-100 p-2 text-sm text-amber-900">{t("stillReceiving")}</p>}
            <button className="text-sm text-slate-500 underline" onClick={() => { setLpn(null); setError(null); }}>{t("other")}</button>
          </div>
        ) : (
          <div className="mt-2"><ScanInput onScan={load} placeholder={`▮▮▮  ${t("scanLpn")}`} state={error ? "error" : "idle"} /></div>
        )}
      </div>

      <div className={stepClass(2)}>
        <div className="text-xs uppercase text-slate-500">2 · {lpn?.putaway.length ? t("scanPutaway") : t("scanDestination")}</div>
        {lpn && (
          <div className="mt-2 space-y-2">
            {suggested && <div className="text-sm">{t("suggested")} <b className="font-mono text-2xl">{suggested}</b></div>}
            <ScanInput onScan={moveTo} placeholder={`▮▮▮  ${t("scanLocation")}`} disabled={busy || lpn.receiving || lpn.status !== "ACTIVE"} state={error ? "error" : "idle"} />
          </div>
        )}
      </div>

      {lpn && (
        <button onClick={() => openPdf(`/lpns/labels?ids=${lpn.id}&format=pdf`)} className="h-12 w-full rounded-lg border border-slate-300 bg-white font-medium">
          🖨 {t("printLabel")}
        </button>
      )}
    </div>
  );
}

export default function Page() {
  return <Suspense><PdaLpn /></Suspense>;
}
