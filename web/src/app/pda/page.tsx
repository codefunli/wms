"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { feedback } from "@/components/scan-input";
import { api, errorText, type PageResponse } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { Receipt, Task } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { taskHref } from "@/lib/task-route";

/** PDA home: function tiles with pending counts and a big "Get next task" button. */
export default function PdaHome() {
  const t = useTranslations("pda");
  const tp = useTranslations("pin");
  const tc = useTranslations("common");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const poll = usePollInterval();
  const perms = getUser()?.permissions ?? [];
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const wh = String(warehouseId ?? "");

  const { data: open } = useQuery({
    queryKey: ["receipts", "pda-open", wh],
    enabled: !!wh && perms.includes("INBOUND_VIEW"),
    queryFn: () => api<PageResponse<Receipt>>(`/receipts?warehouseId=${wh}&status=IN_PROGRESS&size=1`),
  });
  const { data: putaway } = useQuery({
    queryKey: ["tasks", "pda-putaway", wh],
    enabled: !!wh && perms.includes("TASK_VIEW"),
    refetchInterval: 20_000,
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${wh}&taskType=PUTAWAY&status=PENDING&size=1`),
  });
  const { data: picks } = useQuery({
    queryKey: ["tasks", "pda-pick", wh],
    enabled: !!wh && perms.includes("TASK_VIEW"),
    refetchInterval: poll(20_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${wh}&taskType=PICK&status=PENDING&size=1`),
  });
  const { data: replenish } = useQuery({
    queryKey: ["tasks", "pda-replenish", wh],
    enabled: !!wh && perms.includes("TASK_VIEW"),
    refetchInterval: poll(20_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${wh}&taskType=REPLENISH&status=PENDING&size=1`),
  });
  const { data: countTasks } = useQuery({
    queryKey: ["tasks", "pda-count", wh],
    enabled: !!wh && perms.includes("TASK_VIEW"),
    refetchInterval: poll(20_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?warehouseId=${wh}&taskType=COUNT&status=PENDING&size=1`),
  });
  const { data: returns } = useQuery({
    queryKey: ["returns", "pda-count", wh],
    enabled: !!wh && perms.includes("RETURN_EDIT"),
    refetchInterval: poll(20_000),
    queryFn: async () => {
      const n = (status: string) => api<PageResponse<unknown>>(`/return-orders?warehouseId=${wh}&status=${status}&size=1`).then((p) => p.totalElements);
      return (await n("REQUESTED")) + (await n("RECEIVING"));
    },
  });
  const { data: mine } = useQuery({
    queryKey: ["tasks", "my"],
    enabled: perms.includes("TASK_EXECUTE"),
    queryFn: () => api<Task[]>("/tasks/my"),
  });

  async function next() {
    setBusy(true);
    setError(null);
    try {
      const res = await api<Task | undefined>(`/tasks/next?warehouseId=${wh}`, { method: "POST" });
      if (!res) {
        feedback(false);
        setError(t("noTask"));
      } else {
        feedback(true);
        router.push(taskHref(res));
      }
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  const tiles = [
    { key: "receive", href: "/pda/receive", count: open?.totalElements, ready: perms.includes("INBOUND_RECEIVE") },
    { key: "putaway", href: "/pda/putaway", count: putaway?.totalElements, ready: perms.includes("TASK_EXECUTE") },
    { key: "pick", href: "/pda/pick", count: picks?.totalElements, ready: perms.includes("TASK_EXECUTE") },
    { key: "pack", ready: false },
    { key: "count", href: "/pda/count", count: countTasks?.totalElements, ready: perms.includes("COUNT_EXECUTE") },
    { key: "return", href: "/pda/returns", count: returns, ready: perms.includes("RETURN_EDIT") },
    { key: "replenish", href: "/pda/replenish", count: replenish?.totalElements, ready: perms.includes("TASK_EXECUTE") },
    { key: "lpn", href: "/pda/lpn", ready: perms.includes("TASK_EXECUTE") || perms.includes("INVENTORY_MOVE") },
    { key: "move", ready: false }, { key: "lookup", ready: false },
  ];

  const user = getUser();
  return (
    <div className="space-y-4">
      {user && !user.hasPin && (user.pdaLockMinutes ?? 10) > 0 && (
        <Link href="/pda/pin" className="block rounded-xl bg-amber-50 p-3 text-sm text-amber-900 shadow-sm">
          🔒 {tp("hint", { minutes: user.pdaLockMinutes ?? 10 })} <span className="font-medium underline">{tp("setNow")}</span>
        </Link>
      )}
      <div className="grid grid-cols-2 gap-3">
        {tiles.map((tile) =>
          tile.ready && tile.href ? (
            <Link key={tile.key} href={tile.href} className="flex h-24 flex-col justify-between rounded-xl bg-white p-3 shadow-sm active:bg-slate-50">
              <span className="font-medium">{t(`tile.${tile.key}`)}</span>
              <span className="text-3xl font-semibold tabular-nums">{tile.count ?? "·"}</span>
            </Link>
          ) : (
            <div key={tile.key} className="flex h-24 flex-col justify-between rounded-xl bg-white/50 p-3 text-slate-400">
              <span className="font-medium">{t(`tile.${tile.key}`)}</span>
              <span className="text-xs uppercase">{tc("soon")}</span>
            </div>
          ),
        )}
      </div>
      {perms.includes("TASK_EXECUTE") && (
        <button disabled={busy || !wh} onClick={next} className="h-16 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white shadow active:bg-emerald-700 disabled:opacity-50">
          {t("getNext")}
        </button>
      )}
      {error && <p className="rounded-lg bg-amber-100 p-3 text-amber-900">{error}</p>}
      {mine && mine.length > 0 && (
        <div>
          <h2 className="mb-2 text-sm font-semibold uppercase text-slate-500">{t("myTasks")}</h2>
          <div className="space-y-2">
            {mine.map((k) => (
              <Link key={k.id} href={taskHref(k)} className="block rounded-xl bg-white p-3 shadow-sm">
                <div className="flex justify-between text-sm text-slate-500"><span>{k.taskNo}</span><span>{k.taskType}</span></div>
                <div className="font-medium">{k.sku} · {k.productName}</div>
                <div className="text-sm">{k.fromLocationCode} → <b className="font-mono">{k.toLocationCode ?? "?"}</b> · {k.qty - k.doneQty} {k.uomCode}</div>
              </Link>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}
