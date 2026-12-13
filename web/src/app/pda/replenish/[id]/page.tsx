"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { api, errorText, newIdempotencyKey } from "@/lib/api";
import type { Resolved, Task } from "@/lib/types";
import { TaskCancelled } from "../../task-cancelled";

/**
 * Replenishment on the PDA (TSK-04), one question per step: 1 go to the storage bin and scan it, 2 take the goods
 * and scan them, 3 go to the pick face and scan it, 4 confirm the quantity. The server checks the pick face and lot again.
 */
export default function PdaReplenish({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const [binOk, setBinOk] = useState(false);
  const [goodsOk, setGoodsOk] = useState(false);
  const [scannedLot, setScannedLot] = useState<string | null>(null);
  const [face, setFace] = useState<string | null>(null);
  const [qty, setQty] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [key, setKey] = useState(newIdempotencyKey);

  const { data: task } = useQuery({ queryKey: ["task", Number(id)], queryFn: () => api<Task>(`/tasks/${id}`) });
  const remaining = task ? task.qty - task.doneQty : 0;

  function bad(text: string) {
    feedback(false);
    setError(text);
  }

  function scanBin(code: string) {
    setError(null);
    if (code.trim().toUpperCase() !== task?.fromLocationCode) return bad(t("wrongBin", { expected: task?.fromLocationCode ?? "" }));
    feedback(true);
    setBinOk(true);
  }

  async function scanGoods(code: string) {
    setError(null);
    try {
      const r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      if (r.productId !== task?.productId) return bad(t("wrongGoods", { expected: task?.sku ?? "" }));
      if (task?.lotNo && r.lotNo && r.lotNo !== task.lotNo) return bad(t("wrongLot", { expected: task.lotNo }));
      feedback(true);
      setScannedLot(r.lotNo ?? null);
      setGoodsOk(true);
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  function scanFace(code: string) {
    setError(null);
    const c = code.trim().toUpperCase();
    if (c !== task?.toLocationCode) return bad(t("wrongFace", { expected: task?.toLocationCode ?? "" }));
    feedback(true);
    setFace(c);
    setQty(String(remaining));
  }

  async function confirm() {
    if (!task || !face) return;
    setBusy(true);
    setError(null);
    try {
      if (task.status === "PENDING") {
        await api(`/tasks/${task.id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      }
      const fresh = await api<Task>(`/tasks/${task.id}`);
      const done = await api<Task>(`/tasks/${task.id}/confirm`, {
        method: "POST", idempotencyKey: key,
        body: JSON.stringify({ version: fresh.version, scannedLocation: face, qty: Number(qty), lotNo: scannedLot }),
      });
      feedback(true);
      setKey(newIdempotencyKey());
      qc.setQueryData(["task", task.id], done);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
      if (done.status !== "DONE") {
        // Part delivered: go back to the storage bin for the rest
        setBinOk(false);
        setGoodsOk(false);
        setFace(null);
      }
    } catch (e) {
      setKey(newIdempotencyKey());
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function nextTask() {
    try {
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${task?.warehouseId}&taskType=REPLENISH`, { method: "POST" });
      router.push(n ? `/pda/replenish/${n.id}` : "/pda");
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function release() {
    if (!task) return;
    try {
      await api(`/tasks/${task.id}/release`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      router.push("/pda/replenish");
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  if (!task) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  if (task.status === "CANCELLED") return <TaskCancelled taskNo={task.taskNo} back="/pda/replenish" />;
  const done = task.status === "DONE";
  const step = done ? 5 : !binOk ? 1 : !goodsOk ? 2 : !face ? 3 : 4;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;
  const tick = (ok: boolean) => ok && <span className="text-emerald-600">✓</span>;

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/replenish" className="text-2xl leading-none text-slate-500">‹</Link>
        <div className="flex-1">
          <div className="font-semibold">{t("replenishTitle")}</div>
          <div className="text-sm text-slate-500">{task.taskNo}</div>
        </div>
        {task.priority <= 2 && <span className="rounded bg-red-100 px-2 py-0.5 text-xs font-semibold text-red-700">{t("urgent")}</span>}
      </div>

      <div className="rounded-xl bg-slate-900 p-3 text-white">
        <div className="text-lg font-semibold">{task.sku} · {task.productName}</div>
        <div className="text-sm text-slate-300">
          {task.lotNo && <>{t("lot")} {task.lotNo}</>}
          {task.expiryDate && <> · {t("expiry")} {format.dateTime(new Date(task.expiryDate), "date")}</>}
        </div>
        <div className="mt-1 text-2xl font-bold tabular-nums">{format.number(done ? task.doneQty : remaining, "qty")} <span className="text-base font-normal">{task.uomCode}</span></div>
      </div>

      <div className={stepClass(1)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">1 · {t("stepBin")} {tick(binOk)}</div>
        <div className="text-center font-mono text-4xl font-bold tracking-wider">{task.fromLocationCode}</div>
        {step === 1 && <div className="mt-2"><ScanInput onScan={scanBin} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
      </div>

      <div className={stepClass(2)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">2 · {t("stepPick")} {tick(goodsOk)}</div>
        {step === 2 && (
          <div className="space-y-2">
            <ScanInput onScan={scanGoods} placeholder={`▮▮▮  ${t("scanGoods")}`} state={error ? "error" : "idle"} />
            <button onClick={() => { setGoodsOk(true); setError(null); }} className="text-sm text-slate-500 underline">{t("noLabel")}</button>
          </div>
        )}
      </div>

      <div className={stepClass(3)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">3 · {t("stepFace")} {tick(!!face)}</div>
        <div className="text-center font-mono text-4xl font-bold tracking-wider">{task.toLocationCode}</div>
        {step === 3 && <div className="mt-2"><ScanInput onScan={scanFace} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
      </div>

      <div className={stepClass(4)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">4 · {t("stepQty")}</div>
        {step === 4 && (
          <div className="space-y-2">
            <div className="flex items-center gap-2">
              <button onClick={() => setQty(String(Math.max(0, Number(qty) - 1)))} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">−</button>
              <input inputMode="decimal" value={qty} onChange={(e) => setQty(e.target.value)} className="pda-input text-center text-2xl font-bold" />
              <button onClick={() => setQty(String(Math.min(remaining, Number(qty) + 1)))} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">+</button>
            </div>
            <div className="grid grid-cols-3 gap-2">
              <button onClick={() => setFace(null)} className="h-14 rounded-lg border border-slate-300 bg-white font-medium">{t("rescan")}</button>
              <button disabled={busy || !(Number(qty) > 0) || Number(qty) > remaining} onClick={confirm} className="col-span-2 h-14 rounded-lg bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("confirm")}</button>
            </div>
          </div>
        )}
      </div>

      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}

      {done ? (
        <div className="space-y-2 rounded-xl bg-emerald-50 p-4">
          <p className="font-semibold text-emerald-800">✓ {t("replenishDone", { code: task.toLocationCode ?? "" })}</p>
          <button onClick={nextTask} className="h-14 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white">{t("nextReplenish")}</button>
          <Link href="/pda" className="flex h-12 w-full items-center justify-center rounded-xl border border-slate-300 bg-white font-medium">{t("home")}</Link>
        </div>
      ) : (
        (task.status === "ASSIGNED" || task.status === "IN_PROGRESS") && (
          <button onClick={release} className="w-full text-center text-sm text-slate-500 underline">{t("releaseTask")}</button>
        )
      )}
    </div>
  );
}
