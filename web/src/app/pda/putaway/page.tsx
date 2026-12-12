"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { api, errorText, type PageResponse } from "@/lib/api";
import type { Task } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Putaway queue on the PDA: pick a pallet from the dock, or let the system choose (next task). */
export default function PdaPutawayList() {
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const poll = usePollInterval();
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({
    queryKey: ["tasks", "pda-putaway-list", warehouseId],
    enabled: warehouseId != null,
    refetchInterval: poll(15_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${warehouseId}&taskType=PUTAWAY&status=PENDING&size=50`),
  });
  async function claim(task: Task) {
    setError(null);
    try {
      await api(`/tasks/${task.id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      router.push(`/pda/tasks/${task.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  return (
    <div className="space-y-2">
      <h1 className="text-lg font-semibold">{t("tile.putaway")}</h1>
      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {data?.content.length === 0 && <p className="rounded-xl bg-white p-4 text-slate-500">{t("noTask")}</p>}
      {data?.content.map((k) => (
        <button key={k.id} onClick={() => claim(k)} className="block w-full rounded-xl bg-white p-3 text-left shadow-sm active:bg-slate-50">
          <div className="flex items-center justify-between text-sm text-slate-500"><span>{k.taskNo}</span><StatusBadge value={k.stockStatus} /></div>
          <div className="font-medium">{k.sku} · {k.productName}</div>
          <div className="text-sm">{k.fromLocationCode} → <b className="font-mono text-base">{k.toLocationCode ?? "?"}</b> · {k.qty - k.doneQty} {k.uomCode}</div>
        </button>
      ))}
    </div>
  );
}
