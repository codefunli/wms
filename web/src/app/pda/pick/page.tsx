"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { api, errorText, type PageResponse } from "@/lib/api";
import type { Task } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Pick queue on the PDA, in the route order the wave release created (task number order). */
export default function PdaPickList() {
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const poll = usePollInterval();
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({
    queryKey: ["tasks", "pda-pick-list", warehouseId],
    enabled: warehouseId != null,
    refetchInterval: poll(15_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${warehouseId}&taskType=PICK&status=PENDING&size=100&sort=id,asc`),
  });
  async function claim(task: Task) {
    setError(null);
    try {
      await api(`/tasks/${task.id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      router.push(`/pda/pick/${task.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  async function next() {
    setError(null);
    try {
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${warehouseId}&taskType=PICK`, { method: "POST" });
      if (n) router.push(`/pda/pick/${n.id}`);
      else setError(t("noTask"));
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  return (
    <div className="space-y-2">
      <h1 className="text-lg font-semibold">{t("tile.pick")}</h1>
      <button onClick={next} disabled={!data?.content.length} className="h-14 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("getNext")}</button>
      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {data?.content.length === 0 && <p className="rounded-xl bg-white p-4 text-slate-500">{t("noTask")}</p>}
      {data?.content.map((k) => (
        <button key={k.id} onClick={() => claim(k)} className="block w-full rounded-xl bg-white p-3 text-left shadow-sm active:bg-slate-50">
          <div className="flex items-center justify-between text-sm text-slate-500"><span>{k.taskNo}</span><span>P{k.priority}</span></div>
          <div className="font-mono text-xl font-bold">{k.fromLocationCode}</div>
          <div className="font-medium">{k.sku} · {k.productName}</div>
          <div className="text-sm">{k.lotNo && <>{t("lot")} {k.lotNo} · </>}<b>{k.qty - k.doneQty}</b> {k.uomCode}</div>
        </button>
      ))}
    </div>
  );
}
