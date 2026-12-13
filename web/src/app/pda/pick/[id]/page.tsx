"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { SerialCapture } from "@/components/serial-capture";
import { api, errorText, newIdempotencyKey } from "@/lib/api";
import type { Resolved, ShortResult, Task } from "@/lib/types";
import { TaskCancelled } from "../../task-cancelled";

/**
 * Picking on the PDA (design doc 9.6): 1 go to the bin and scan it, 2 scan the goods (each scan adds one unit,
 * or the case quantity / GS1 count), 3 confirm. The server repeats every check: bin, product, lot (FEFO), qty.
 * "Short" reports that the bin holds less than expected; the system holds the rest and re-allocates elsewhere.
 * Serial-tracked goods (task.serialsRequired) need one serial scanned per unit picked (design doc 8.25).
 * Cluster picking (design doc 8.29): the task lists the cart slots of its orders; once picked, the PDA asks to
 * scan each slot's tote label (the order barcode, or the slot number) as the goods go in.
 * "Whole pallet" picks a pallet in the bin with one scan of its label when it holds only what the order needs
 * here (design doc 8.26); the pallet goes to the packing area as it is.
 */
export default function PdaPick({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const [location, setLocation] = useState<string | null>(null);
  const [barcode, setBarcode] = useState<string | null>(null);
  const [lotNo, setLotNo] = useState<string | null>(null);
  const [count, setCount] = useState(0);
  const [serials, setSerials] = useState<string[]>([]);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [key, setKey] = useState(newIdempotencyKey);
  const [shortOpen, setShortOpen] = useState(false);
  const [shortResult, setShortResult] = useState<ShortResult | null>(null);
  const [palletMode, setPalletMode] = useState(false);
  const [palletDone, setPalletDone] = useState<string | null>(null);
  const [putDone, setPutDone] = useState<number[]>([]);

  const { data: task } = useQuery({ queryKey: ["task", Number(id)], queryFn: () => api<Task>(`/tasks/${id}`) });
  const remaining = task ? task.qty - task.doneQty : 0;

  function bad(text: string) {
    feedback(false);
    setError(text);
  }

  function scanLocation(code: string) {
    setError(null);
    if (task?.fromLocationCode && code.trim().toUpperCase() !== task.fromLocationCode.toUpperCase()) {
      return bad(t("wrongBin", { expected: task.fromLocationCode }));
    }
    feedback(true);
    setLocation(code.trim().toUpperCase());
  }

  async function scanGoods(code: string) {
    setError(null);
    try {
      const r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      if (r.productId !== task?.productId) return bad(t("wrongGoods", { expected: task?.sku ?? "" }));
      if (r.lotNo) setLotNo(r.lotNo);
      feedback(true);
      setBarcode(code);
      setCount((c) => c + (r.count ?? 1) * (r.factor || 1));
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function ensureMine(): Promise<Task> {
    let fresh = await api<Task>(`/tasks/${id}`);
    if (fresh.status === "PENDING") {
      await api(`/tasks/${id}/claim`, { method: "POST", body: JSON.stringify({ version: fresh.version }) });
      fresh = await api<Task>(`/tasks/${id}`);
    }
    return fresh;
  }

  async function confirm() {
    if (!task || !location) return;
    setBusy(true);
    setError(null);
    try {
      const fresh = await ensureMine();
      const done = await api<Task>(`/tasks/${id}/confirm`, {
        method: "POST", idempotencyKey: key,
        body: JSON.stringify({
          version: fresh.version, scannedLocation: location, qty: count, force: false, scannedBarcode: barcode, lotNo,
          serials: task.serialsRequired ? serials : undefined,
        }),
      });
      feedback(true);
      setKey(newIdempotencyKey());
      setCount(0);
      setSerials([]);
      setBarcode(null);
      qc.setQueryData(["task", task.id], done);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      setKey(newIdempotencyKey());
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function reportShort() {
    if (!task) return;
    setBusy(true);
    setError(null);
    try {
      const fresh = await ensureMine();
      const r = await api<ShortResult>(`/tasks/${id}/short`, { method: "POST", body: JSON.stringify({
        version: fresh.version, pickedQty: count, serials: task.serialsRequired ? serials : undefined,
      }) });
      setSerials([]);
      setShortResult(r);
      setShortOpen(false);
      feedback(true);
      qc.setQueryData(["task", task.id], await api<Task>(`/tasks/${id}`));
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function pickPallet(code: string) {
    if (!task || !location) return;
    setBusy(true);
    setError(null);
    try {
      const fresh = await ensureMine();
      const r = await api<{ lpnNo: string; qty: number; taskIds: number[] }>(`/tasks/${id}/pick-lpn`, {
        method: "POST", body: JSON.stringify({ version: fresh.version, scannedLocation: location, lpnCode: code }),
      });
      feedback(true);
      setPalletMode(false);
      setPalletDone(t("palletPicked", { lpn: r.lpnNo, n: r.taskIds.length }));
      qc.setQueryData(["task", task.id], await api<Task>(`/tasks/${id}`));
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function nextTask() {
    try {
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${task?.warehouseId}&taskType=PICK`, { method: "POST" });
      router.push(n ? `/pda/pick/${n.id}` : "/pda/pick");
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  /** Cluster picking: a tote label (order number) or a slot number confirms the put into that slot. */
  function scanSlot(code: string) {
    const c = code.trim().toUpperCase();
    const p = (task?.cartPuts ?? []).find((x) => x.doneQty > 0 && !putDone.includes(x.orderId)
      && (x.orderNo.toUpperCase() === c || String(x.slot) === c.replace(/^0+/, "")));
    if (!p) {
      bad(t("wrongSlot", { code }));
      return;
    }
    setError(null);
    feedback(true);
    setPutDone((d) => [...d, p.orderId]);
  }

  if (!task) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  if (task.status === "CANCELLED") return <TaskCancelled taskNo={task.taskNo} back="/pda/pick" />;
  const done = task.status === "DONE";
  const step = done ? 4 : !location ? 1 : 2;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;
  const over = count > remaining;
  // Serial goods: as many serials as units, before confirming or reporting a shortage
  const serialsOk = !task.serialsRequired || serials.length === count;
  const puts = task.cartPuts ?? null;
  const toPut = done && puts ? puts.filter((p) => p.doneQty > 0 && !putDone.includes(p.orderId)) : [];

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/pick" className="text-2xl leading-none text-slate-500">‹</Link>
        <div>
          <div className="font-semibold">{t("pickTitle")}</div>
          <div className="text-sm text-slate-500">{task.taskNo}</div>
          {puts ? <div className="text-sm font-medium text-sky-700">{t("clusterPick", { n: puts.length })}</div>
            : task.batchOrders ? <div className="text-sm font-medium text-violet-700">{t("batchPick", { n: task.batchOrders })}</div> : null}
        </div>
      </div>

      <div className={stepClass(1)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">1 · {t("stepBin")} {location && <span className="text-emerald-600">✓</span>}</div>
        <div className="text-center font-mono text-4xl font-bold tracking-wider">{task.fromLocationCode}</div>
        {step === 1 && <div className="mt-2"><ScanInput onScan={scanLocation} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
      </div>

      <div className={stepClass(2)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">2 · {t("stepPick")}</div>
        <div className="text-lg font-semibold">{task.sku} · {task.productName}</div>
        <div className="text-sm text-slate-600">
          {task.lotNo && <>{t("lot")} <b>{task.lotNo}</b></>}
          {task.expiryDate && <> · {t("expiry")} {format.dateTime(new Date(task.expiryDate), "date")}</>}
          {" → "}<span className="font-mono">{task.toLocationCode}</span>
        </div>
        <div className="mt-2 flex items-baseline justify-center gap-2 tabular-nums">
          <span className={`text-5xl font-bold ${over ? "text-red-600" : count === remaining ? "text-emerald-600" : ""}`}>{format.number(done ? task.doneQty : count, "qty")}</span>
          {!done && <span className="text-2xl text-slate-400">/ {format.number(remaining, "qty")}</span>}
          <span className="text-base">{task.uomCode}</span>
        </div>
        {lotNo && lotNo !== task.lotNo && !done && <p className="text-center text-sm text-amber-700">{t("otherLot", { lot: lotNo })}</p>}
        {puts && !done && (
          <div className="mt-2 flex flex-wrap gap-1.5 text-sm">
            {puts.map((p) => (
              <span key={p.orderId} className="rounded-md bg-sky-50 px-2 py-1 text-sky-900"><b>#{p.slot}</b> × {format.number(p.qty - p.doneQty, "qty")}</span>
            ))}
          </div>
        )}
        {step === 2 && (
          <div className="mt-2 space-y-2">
            {palletMode ? (
              <div className="space-y-2 rounded-lg border border-violet-300 bg-violet-50 p-2">
                <p className="text-sm text-violet-900">{t("palletHint")}</p>
                <ScanInput onScan={pickPallet} placeholder={`▮▮▮  ${t("scanPallet")}`} disabled={busy} state={error ? "error" : "idle"} />
                <button onClick={() => setPalletMode(false)} className="h-10 w-full rounded-lg border border-slate-300 bg-white text-sm">{tc("cancel")}</button>
              </div>
            ) : (
              <ScanInput onScan={scanGoods} placeholder={`▮▮▮  ${t("scanGoods")}`} state={error ? "error" : "idle"} />
            )}
            <div className="flex items-center gap-2">
              <button onClick={() => setCount((c) => Math.max(0, c - 1))} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">−</button>
              <input inputMode="decimal" value={count} onChange={(e) => setCount(Number(e.target.value) || 0)} className="pda-input text-center text-2xl font-bold" />
              <button onClick={() => setCount((c) => c + 1)} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">+</button>
            </div>
            {!palletMode && !task.batchOrders && !puts && count === 0 && (
              <button onClick={() => { setError(null); setPalletMode(true); }} className="h-11 w-full rounded-lg border-2 border-violet-400 bg-white font-medium text-violet-800">
                ▦ {t("wholePallet")}
              </button>
            )}
            {task.serialsRequired && <SerialCapture serials={serials} needed={count} onChange={setSerials} disabled={busy} />}
            <div className="grid grid-cols-3 gap-2">
              <button onClick={() => setShortOpen(true)} className="h-14 rounded-lg border-2 border-amber-500 bg-amber-50 font-medium text-amber-900">{t("short")}</button>
              <button disabled={busy || !(count > 0) || over || !serialsOk} onClick={confirm} className="col-span-2 h-14 rounded-lg bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("confirm")}</button>
            </div>
          </div>
        )}
      </div>

      {shortOpen && (
        <div className="space-y-2 rounded-xl border-2 border-amber-400 bg-amber-50 p-3">
          <p className="font-medium text-amber-900">{t("askShort", { found: count, expected: remaining })}</p>
          <p className="text-sm text-amber-800">{t("shortHint")}</p>
          <div className="grid grid-cols-2 gap-2">
            <button onClick={() => setShortOpen(false)} className="h-12 rounded-lg border border-slate-300 bg-white">{tc("cancel")}</button>
            <button disabled={busy || !serialsOk} onClick={reportShort} className="h-12 rounded-lg bg-amber-600 font-semibold text-white">{t("confirmShort")}</button>
          </div>
        </div>
      )}

      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}

      {shortResult && (
        <div className="rounded-xl bg-amber-50 p-3 text-sm text-amber-900">
          {t("shortDone", { held: shortResult.heldQty, re: shortResult.reallocatedQty, short: shortResult.shortQty })}
        </div>
      )}

      {done && puts && (
        <div className={`space-y-2 rounded-xl bg-white p-3 shadow-sm ${toPut.length ? "ring-2 ring-sky-600" : ""}`}>
          <div className="text-xs font-semibold uppercase text-slate-500">3 · {t("stepPut")} {toPut.length === 0 && <span className="text-emerald-600">✓</span>}</div>
          <ul className="space-y-1">
            {puts.filter((p) => p.doneQty > 0).map((p) => {
              const ok = putDone.includes(p.orderId);
              return (
                <li key={p.orderId} className={`flex items-center gap-3 rounded-lg px-2 py-1 ${ok ? "bg-emerald-50 text-emerald-800" : "bg-sky-50"}`}>
                  <span className="w-14 text-center text-4xl font-bold tabular-nums">{p.slot}</span>
                  <span className="flex-1">
                    <span className="text-lg font-semibold tabular-nums">× {format.number(p.doneQty, "qty")}</span>
                    <span className="block font-mono text-xs text-slate-500">{p.orderNo}</span>
                  </span>
                  {ok && <span className="text-xl">✓</span>}
                </li>
              );
            })}
          </ul>
          {toPut.length > 0 && <ScanInput onScan={scanSlot} placeholder={`▮▮▮  ${t("scanSlot")}`} state={error ? "error" : "idle"} />}
        </div>
      )}

      {done && toPut.length === 0 && (
        <div className="space-y-2 rounded-xl bg-emerald-50 p-4">
          <p className="font-semibold text-emerald-800">✓ {puts ? t("putDone") : t("pickDone", { code: task.toLocationCode ?? "" })}</p>
          {palletDone && <p className="text-sm text-emerald-800">{palletDone}</p>}
          <button onClick={nextTask} className="h-14 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white">{t("nextPick")}</button>
          <Link href="/pda" className="flex h-12 w-full items-center justify-center rounded-xl border border-slate-300 bg-white font-medium">{t("home")}</Link>
        </div>
      )}
    </div>
  );
}
