"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useEffect, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { api, ApiError, errorText, newIdempotencyKey } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { Resolved, Suggestion, Task } from "@/lib/types";
import { taskHref } from "@/lib/task-route";
import { TaskCancelled } from "../../task-cancelled";

/**
 * Putaway on the PDA, one question per step (design doc 9.6): 1 scan the goods, 2 scan the destination bin
 * (the suggested one or another that passes the zone and capacity checks), 3 confirm the quantity.
 */
export default function PdaTask({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const canForce = getUser()?.permissions.includes("TASK_ASSIGN");
  const [goodsOk, setGoodsOk] = useState(false);
  const [location, setLocation] = useState<string | null>(null);
  const [qty, setQty] = useState<string>("");
  const [error, setError] = useState<string | null>(null);
  const [full, setFull] = useState(false);
  const [busy, setBusy] = useState(false);
  const [key, setKey] = useState(newIdempotencyKey);
  const [showAlt, setShowAlt] = useState(false);

  const { data: task } = useQuery({ queryKey: ["task", Number(id)], queryFn: () => api<Task>(`/tasks/${id}`) });
  const remaining = task ? task.qty - task.doneQty : 0;
  // Pick tasks have their own screen (bin first, then goods)
  useEffect(() => { if (task && (task.taskType === "PICK" || task.taskType === "COUNT" || task.taskType === "REPLENISH")) router.replace(taskHref(task)); }, [task, router]);
  const { data: alternatives } = useQuery({
    queryKey: ["suggestions", id, remaining],
    enabled: showAlt && !!task && remaining > 0 && task.status !== "DONE",
    queryFn: () => api<Suggestion[]>(`/putaway/suggestions?${new URLSearchParams({
      warehouseId: String(task!.warehouseId), productId: String(task!.productId), qty: String(remaining),
      status: task!.stockStatus ?? "AVAILABLE", ...(task!.lotId ? { lotId: String(task!.lotId) } : {}),
    })}`),
  });

  function bad(text: string) {
    feedback(false);
    setError(text);
  }

  async function scanGoods(code: string) {
    setError(null);
    try {
      const r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      if (r.productId !== task?.productId) return bad(t("wrongGoods", { expected: task?.sku ?? "" }));
      if (task?.lotNo && r.lotNo && r.lotNo !== task.lotNo) return bad(t("wrongLot", { expected: task.lotNo }));
      feedback(true);
      setGoodsOk(true);
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  function scanLocation(code: string) {
    setError(null);
    feedback(true);
    setLocation(code.toUpperCase());
    setQty(String(remaining));
  }

  async function confirm(force = false) {
    if (!task || !location) return;
    setBusy(true);
    setError(null);
    try {
      if (task.status === "PENDING") {
        await api(`/tasks/${task.id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      }
      const fresh = await api<Task>(`/tasks/${task.id}`);
      const done = await api<Task>(`/tasks/${task.id}/confirm`, {
        method: "POST", idempotencyKey: key,
        body: JSON.stringify({ version: fresh.version, scannedLocation: location, qty: Number(qty), force }),
      });
      feedback(true);
      setKey(newIdempotencyKey());
      setFull(false);
      qc.setQueryData(["task", task.id], done);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
      if (done.status !== "DONE") {
        setLocation(null);
      }
    } catch (e) {
      setKey(newIdempotencyKey());
      setFull(e instanceof ApiError && e.problem.code === "LOCATION_FULL");
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function nextTask() {
    try {
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${task?.warehouseId}&taskType=PUTAWAY`, { method: "POST" });
      if (n) router.push(`/pda/tasks/${n.id}`);
      else router.push("/pda");
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function release() {
    if (!task) return;
    try {
      await api(`/tasks/${task.id}/release`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      router.push("/pda/putaway");
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  if (!task) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  if (task.status === "CANCELLED") return <TaskCancelled taskNo={task.taskNo} back="/pda/putaway" />;
  const done = task.status === "DONE";
  const step = done ? 4 : !goodsOk ? 1 : !location ? 2 : 3;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;

  return (
    <div className="space-y-3">
      <div className="flex items-center justify-between">
        <div className="flex items-center gap-2">
          <Link href="/pda" className="text-2xl leading-none text-slate-500">‹</Link>
          <div>
            <div className="font-semibold">{t("putawayTitle")}</div>
            <div className="text-sm text-slate-500">{task.taskNo}</div>
          </div>
        </div>
        <StatusBadge value={task.stockStatus} />
      </div>

      <div className={stepClass(1)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">1 · {t("stepGoods")} {goodsOk && <span className="text-emerald-600">✓</span>}</div>
        <div className="text-lg font-semibold">{task.sku} · {task.productName}</div>
        <div className="text-sm text-slate-600">
          {task.lotNo && <>{t("lot")} {task.lotNo}</>}
          {task.expiryDate && <> · {t("expiry")} {format.dateTime(new Date(task.expiryDate), "date")}</>}
          {" · "}{t("from")} <span className="font-mono">{task.fromLocationCode}</span>
        </div>
        <div className="mt-1 text-2xl font-bold tabular-nums">{format.number(done ? task.doneQty : remaining, "qty")} <span className="text-base font-normal">{task.uomCode}</span></div>
        {step === 1 && (
          <div className="mt-2 space-y-2">
            <ScanInput onScan={scanGoods} placeholder={`▮▮▮  ${t("scanGoods")}`} state={error ? "error" : "idle"} />
            <button onClick={() => { setGoodsOk(true); setError(null); }} className="text-sm text-slate-500 underline">{t("noLabel")}</button>
          </div>
        )}
      </div>

      <div className={stepClass(2)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">2 · {t("stepLocation")} {location && <span className="text-emerald-600">✓</span>}</div>
        <div className="text-center font-mono text-4xl font-bold tracking-wider">{location ?? task.toLocationCode ?? "?"}</div>
        {location && task.toLocationCode && location !== task.toLocationCode && <p className="text-center text-sm text-amber-700">{t("otherThanSuggested", { code: task.toLocationCode })}</p>}
        {step === 2 && (
          <div className="mt-2 space-y-2">
            <ScanInput onScan={scanLocation} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} />
            <button onClick={() => setShowAlt(!showAlt)} className="text-sm text-slate-500 underline">{t("otherLocations")}</button>
            {showAlt && alternatives && (
              <ul className="space-y-1">
                {alternatives.map((s) => (
                  <li key={s.locationId} className="flex justify-between rounded bg-slate-50 px-2 py-1 text-sm">
                    <span className="font-mono font-medium">{s.locationCode}</span>
                    <span className="text-slate-500">{s.reasons.map((r) => t(`reason.${r}`)).join(" · ")}</span>
                  </li>
                ))}
                {alternatives.length === 0 && <li className="text-sm text-slate-500">{t("noSuggestion")}</li>}
              </ul>
            )}
          </div>
        )}
      </div>

      <div className={stepClass(3)}>
        <div className="mb-1 text-xs font-semibold uppercase text-slate-500">3 · {t("stepQty")}</div>
        {step === 3 && (
          <div className="space-y-2">
            <div className="flex items-center gap-2">
              <button onClick={() => setQty(String(Math.max(0, Number(qty) - 1)))} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">−</button>
              <input inputMode="decimal" value={qty} onChange={(e) => setQty(e.target.value)} className="pda-input text-center text-2xl font-bold" />
              <button onClick={() => setQty(String(Math.min(remaining, Number(qty) + 1)))} className="h-12 w-12 rounded-lg border border-slate-300 bg-white text-2xl">+</button>
            </div>
            <div className="grid grid-cols-3 gap-2">
              <button onClick={() => setLocation(null)} className="h-14 rounded-lg border border-slate-300 bg-white font-medium">{t("rescan")}</button>
              <button disabled={busy || !(Number(qty) > 0)} onClick={() => confirm(false)} className="col-span-2 h-14 rounded-lg bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("confirm")}</button>
            </div>
            {full && canForce && <button disabled={busy} onClick={() => confirm(true)} className="h-12 w-full rounded-lg border-2 border-amber-500 bg-amber-50 font-medium text-amber-900">{t("force")}</button>}
          </div>
        )}
      </div>

      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}

      {done ? (
        <div className="space-y-2 rounded-xl bg-emerald-50 p-4">
          <p className="font-semibold text-emerald-800">✓ {t("taskDone", { code: task.toLocationCode ?? "" })}</p>
          <button onClick={nextTask} className="h-14 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white">{t("nextPutaway")}</button>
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
