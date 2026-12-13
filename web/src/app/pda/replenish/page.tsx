"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { api, errorText, type PageResponse } from "@/lib/api";
import type { Task } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Replenishment queue on the PDA (TSK-04): most urgent first (empty pick faces). */
export default function PdaReplenishList() {
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const poll = usePollInterval();
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({
    queryKey: ["tasks", "pda-replenish-list", warehouseId],
    enabled: warehouseId != null,
    refetchInterval: poll(15_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${warehouseId}&taskType=REPLENISH&status=PENDING&size=50&sort=priority&sort=id`),
  });
  async function claim(task: Task) {
    setError(null);
    try {
      await api(`/tasks/${task.id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      router.push(`/pda/replenish/${task.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  return (
    <div className="space-y-2">
      <h1 className="text-lg font-semibold">{t("tile.replenish")}</h1>
      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {data?.content.length === 0 && <p className="rounded-xl bg-white p-4 text-slate-500">{t("noTask")}</p>}
      {data?.content.map((k) => (
        <button key={k.id} onClick={() => claim(k)} className="block w-full rounded-xl bg-white p-3 text-left shadow-sm active:bg-slate-50">
          <div className="flex items-center justify-between text-sm text-slate-500">
            <span>{k.taskNo}</span>
            {k.priority <= 2 && <span className="rounded bg-red-100 px-2 text-xs font-semibold text-red-700">{t("urgent")}</span>}
          </div>
          <div className="font-medium">{k.sku} · {k.productName}</div>
          <div className="text-sm"><span className="font-mono">{k.fromLocationCode}</span> → <b className="font-mono text-base">{k.toLocationCode}</b> · {k.qty - k.doneQty} {k.uomCode}</div>
        </button>
      ))}
    </div>
  );
}
