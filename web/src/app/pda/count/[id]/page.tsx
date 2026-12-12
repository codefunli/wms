"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useEffect, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { api, errorText } from "@/lib/api";
import type { CountLine, Resolved, Task } from "@/lib/types";

/**
 * Counting one bin on the PDA (design doc 8.10): 1 scan the bin, 2 scan each item (a case scan counts the case
 * quantity), confirm the counted quantity, 3 "Bin done" records unscanned items as 0 and closes the COUNT task.
 * In a blind count the screen never shows the book quantity.
 */
export default function PdaCount({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const [location, setLocation] = useState<string | null>(null);
  const [item, setItem] = useState<Resolved | null>(null);
  const [lotNo, setLotNo] = useState("");
  const [qty, setQty] = useState("");
  const [mode, setMode] = useState<"ADD" | "SET">("ADD");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const { data: task } = useQuery({ queryKey: ["task", Number(id)], queryFn: () => api<Task>(`/tasks/${id}`) });
  const { data: lines } = useQuery({
    queryKey: ["count-lines", task?.refId, task?.fromLocationId],
    enabled: !!task?.refId && !!task?.fromLocationId,
    queryFn: () => api<CountLine[]>(`/cycle-counts/${task!.refId}/locations/${task!.fromLocationId}/lines`),
  });

  // Take the task so the queue shows who is counting the bin
  useEffect(() => {
    if (task?.status === "PENDING") {
      api(`/tasks/${id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) })
        .then(() => qc.invalidateQueries({ queryKey: ["task", Number(id)] }))
        .catch(() => undefined);
    }
  }, [task, id, qc]);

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

  async function scanItem(code: string) {
    setError(null);
    try {
      const r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
      if (task?.productId && r.productId !== task.productId) return bad(t("wrongGoods", { expected: task.sku ?? "" }));
      feedback(true);
      const add = (r.count ?? 1) * (r.factor || 1);
      if (item && item.productId === r.productId && (!r.lotNo || r.lotNo === lotNo)) {
        // Same item again: keep adding, like counting cases one by one
        setQty((q) => String((Number(q) || 0) + add));
      } else {
        setItem(r);
        setLotNo(r.lotNo ?? "");
        setQty(String(add));
      }
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  async function save() {
    if (!task || !item) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/cycle-counts/${task.refId}/count`, {
        method: "POST",
        body: JSON.stringify({ locationId: task.fromLocationId, productId: item.productId, lotNo: lotNo || null, qty: Number(qty), mode }),
      });
      feedback(true);
      setItem(null);
      setQty("");
      setLotNo("");
      await qc.invalidateQueries({ queryKey: ["count-lines"] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function closeBin() {
    if (!task || !window.confirm(t("confirmClose"))) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/cycle-counts/${task.refId}/locations/${task.fromLocationId}/close`, { method: "POST" });
      feedback(true);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${task.warehouseId}&taskType=COUNT`, { method: "POST" });
      router.push(n ? `/pda/count/${n.id}` : "/pda/count");
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!task) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  const done = task.status === "DONE" || task.status === "CANCELLED";
  const step = done ? 3 : !location ? 1 : 2;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;
  const blind = lines?.every((l) => l.systemQty == null) ?? true;
  const needsLot = item?.trackLot && !lotNo;

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/count" className="text-2xl leading-none text-slate-500">‹</Link>
        <div>
          <div className="font-semibold">{t("tile.count")}</div>
          <div className="text-sm text-slate-500">{task.taskNo}</div>
        </div>
        <div className="ml-auto"><StatusBadge value={task.status} /></div>
      </div>
      {error && <p role="alert" className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}

      <div className={stepClass(1)}>
        <div className="text-xs uppercase text-slate-500">1 · {t("countScanLocation")}</div>
        <div className="font-mono text-2xl font-bold">{task.fromLocationCode}</div>
        {step === 1 && <div className="mt-2"><ScanInput onScan={scanLocation} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
      </div>

      {!done && (
        <div className={stepClass(2)}>
          <div className="text-xs uppercase text-slate-500">2 · {t("countScanItem")}</div>
          {blind && <p className="mt-1 text-xs text-slate-500">{t("blindNote")}</p>}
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
                  <div className="flex items-center gap-2">
                    <input type="number" inputMode="decimal" min={0} className="h-12 w-28 shrink-0 rounded-lg border border-slate-300 px-3 text-xl font-semibold tabular-nums"
                      aria-label={t("countQty")} value={qty} onChange={(e) => setQty(e.target.value)} />
                    <span className="text-slate-500">{item.baseUomCode}</span>
                    <div className="ml-auto flex overflow-hidden rounded-lg border border-slate-300 text-sm">
                      {(["ADD", "SET"] as const).map((m) => (
                        <button key={m} onClick={() => setMode(m)} className={`px-3 py-2 ${mode === m ? "bg-slate-900 text-white" : "bg-white"}`}>
                          {t(m === "ADD" ? "countAdd" : "countSet")}
                        </button>
                      ))}
                    </div>
                  </div>
                  <button onClick={save} disabled={busy || qty === "" || Number(qty) < 0 || needsLot}
                    className="h-12 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("confirm")}</button>
                </div>
              )}
            </div>
          )}
        </div>
      )}

      <div className="rounded-xl bg-white p-3 shadow-sm">
        <div className="mb-1 text-xs uppercase text-slate-500">{t("countedHere")}</div>
        {lines?.filter((l) => l.countedQty != null).length === 0 && <p className="text-sm text-slate-400">—</p>}
        <ul className="divide-y divide-slate-100">
          {lines?.filter((l) => l.countedQty != null || !blind).map((l) => (
            <li key={l.id} className="flex items-center justify-between py-1.5 text-sm">
              <span>
                <span className="font-medium">{l.sku}</span>
                {l.lotNo && <span className="text-slate-500"> · {l.lotNo}</span>}
              </span>
              <span className="tabular-nums">
                {l.countedQty != null ? <b>{format.number(l.countedQty, "qty")}</b> : "—"}
                {!blind && l.systemQty != null && <span className="text-slate-400"> / {format.number(l.systemQty, "qty")}</span>}
              </span>
            </li>
          ))}
        </ul>
      </div>

      {done ? (
        <p className="rounded-xl bg-emerald-50 p-3 text-emerald-800">{t("countDone")}</p>
      ) : (
        step === 2 && (
          <button onClick={closeBin} disabled={busy} className="h-14 w-full rounded-xl bg-slate-900 text-lg font-semibold text-white disabled:opacity-50">
            {t("closeLocation")}
          </button>
        )
      )}
    </div>
  );
}
