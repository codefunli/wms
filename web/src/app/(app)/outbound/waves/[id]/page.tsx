"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { TaskTable } from "@/components/task-table";
import { Button, Card, ErrorText, LinkButton, Progress, Td, Th } from "@/components/ui";
import { api, errorText, openPdf, type PageResponse } from "@/lib/api";
import { getUser } from "@/lib/session";
import { useEnumLabel } from "@/lib/enums";
import type { ReleaseResult, Task, Wave } from "@/lib/types";

/** Wave detail: its orders, release to the floor, pick list for paper picking, live task progress. */
export default function WaveDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const poll = usePollInterval();
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const perms = getUser()?.permissions ?? [];
  const label = useEnumLabel();
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const { data: wave, error: loadError } = useQuery({
    queryKey: ["wave", Number(id)], refetchInterval: poll(15_000),
    queryFn: () => api<Wave>(`/waves/${id}`),
  });
  const { data: tasks } = useQuery({
    queryKey: ["wave", Number(id), "tasks", wave?.orders.map((o) => o.id).join(",")],
    enabled: !!wave && wave.status !== "PLANNED",
    refetchInterval: poll(15_000),
    queryFn: async () => {
      const own = (await Promise.all(wave!.orders.map((o) =>
        api<PageResponse<Task>>(`/tasks?refType=OUTBOUND_ORDER&refId=${o.id}&taskType=PICK&size=200`)))).flatMap((p) => p.content);
      if (wave!.pickMethod === "DISCRETE") return own;
      // Batch and cluster waves: show each batch pick once instead of its per-order parts
      const batches = (await api<PageResponse<Task>>(`/tasks?refType=WAVE&refId=${wave!.id}&taskType=PICK&size=200`)).content;
      return [...batches, ...own.filter((k) => !k.parentTaskId)];
    },
  });

  async function release() {
    if (!wave) return;
    setBusy(true); setError(null);
    try {
      const r = await api<ReleaseResult>(`/waves/${wave.id}/release`, { method: "POST", body: JSON.stringify({ version: wave.version }) });
      setNotice(t("released", { n: r.tasksCreated }));
      await qc.invalidateQueries({ queryKey: ["wave", Number(id)] });
      await qc.invalidateQueries({ queryKey: ["waves"] });
    } catch (e) { setError(errorText(e, tc("error"))); } finally { setBusy(false); }
  }

  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!wave) return <p className="text-slate-400">{tc("loading")}</p>;
  const sorted = [...(tasks ?? [])].sort((a, b) => a.taskNo.localeCompare(b.taskNo));

  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/outbound/waves" className="hover:underline">{t("waves")}</Link> / <span className="font-mono">{wave.waveNo}</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <h1 className="font-mono text-2xl font-semibold">{wave.waveNo}</h1>
          <StatusBadge value={wave.status} large />
          <span className="rounded-full bg-slate-100 px-2.5 py-0.5 text-sm text-slate-700">{label(wave.pickMethod)}</span>
        </div>
        <div className="flex gap-2">
          {wave.status !== "PLANNED" && (
            <Button onClick={() => openPdf(`/waves/${wave.id}/pick-list`).catch((e) => setError(errorText(e, tc("error"))))}>🖨 {t("pickList")}</Button>
          )}
          {wave.pickMethod !== "DISCRETE" && wave.status !== "PLANNED" && (
            <Button onClick={() => openPdf(`/waves/${wave.id}/cart-labels`).catch((e) => setError(errorText(e, tc("error"))))}>🏷 {t("cartLabels")}</Button>
          )}
          {wave.pickMethod === "BATCH" && wave.status !== "PLANNED" && (
            <LinkButton href={`/outbound/waves/${wave.id}/sort`} variant="primary">{t("sortStation")}</LinkButton>
          )}
          {wave.status === "PLANNED" && perms.includes("WAVE_MANAGE") && <Button variant="primary" disabled={busy} onClick={release}>{t("releaseWave")}</Button>}
        </div>
      </div>
      <div className="mb-4 space-y-2">
        <ErrorText>{error}</ErrorText>
        {notice && <p className="rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{notice}</p>}
      </div>
      <Card className="mb-4 grid grid-cols-2 gap-4 p-4 text-sm md:grid-cols-4">
        <div><div className="text-xs text-slate-500">{t("orderCount")}</div><div className="text-xl font-semibold">{wave.orderCount}</div></div>
        <div><div className="text-xs text-slate-500">{t("tasks")}</div><div className="text-xl font-semibold">{wave.tasksDone}/{wave.taskCount}</div></div>
        <div><div className="text-xs text-slate-500">{t("picked")}</div><div className="pt-2"><Progress value={wave.taskCount ? Math.round((100 * wave.tasksDone) / wave.taskCount) : 0} /></div></div>
        <div><div className="text-xs text-slate-500">{t("releasedAt")}</div><div>{wave.releasedAt ? format.dateTime(new Date(wave.releasedAt), "dateTime") : "—"}</div></div>
      </Card>

      <h2 className="mb-2 font-semibold">{t("orders")}</h2>
      <Card className="mb-4 overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("orderNo")}</Th><Th>{t("customer")}</Th><Th>{t("priority")}</Th><Th right>{t("lines")}</Th><Th>{t("picked")}</Th><Th>{t("status")}</Th></tr>
          </thead>
          <tbody>
            {wave.orders.map((o) => (
              <tr key={o.id} className="border-t border-slate-100">
                <Td mono><Link href={`/outbound/orders/${o.id}`} className="text-blue-700 hover:underline">{o.orderNo}</Link></Td>
                <Td>{o.customerName ?? "—"}</Td>
                <Td>{o.priority}</Td>
                <Td right>{o.lineCount}</Td>
                <Td><Progress value={o.pickedPercent} /></Td>
                <Td><StatusBadge value={o.status} /></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {wave.status !== "PLANNED" && (
        <>
          <h2 className="mb-2 font-semibold">{t("pickTasks")}</h2>
          <TaskTable tasks={sorted} />
        </>
      )}
    </div>
  );
}
