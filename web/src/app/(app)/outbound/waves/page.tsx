"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Card, ErrorText, LinkButton, Progress, Td, Th } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { Wave } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const STATUSES = ["", "PLANNED", "RELEASED", "COMPLETED", "CANCELLED"];

/** Pick waves: planned ones wait for release, released ones show pick progress. */
export default function WavesPage() {
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const [status, setStatus] = useState("");
  const { data, isLoading, error } = useQuery({
    queryKey: ["waves", warehouseId, status],
    enabled: warehouseId != null,
    refetchInterval: 20_000,
    queryFn: () => api<PageResponse<Wave>>(`/waves?${new URLSearchParams({ warehouseId: String(warehouseId), status, size: "50" })}`),
  });
  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("waves")}</h1>
        <LinkButton href="/outbound/orders?status=ALLOCATED" variant="primary">+ {t("createWave")}</LinkButton>
      </div>
      <div className="mb-3 flex flex-wrap gap-1 border-b border-slate-200">
        {STATUSES.map((s) => (
          <button key={s || "all"} onClick={() => setStatus(s)}
            className={`-mb-px border-b-2 px-3 py-2 text-sm ${status === s ? "border-slate-900 font-medium" : "border-transparent text-slate-500 hover:text-slate-800"}`}>
            {s ? label(s) : tc("all")}
          </button>
        ))}
      </div>
      <p className="mb-3 text-sm text-slate-500">{t("waveHint")}</p>
      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("waveNo")}</Th><Th>{t("pickMethod")}</Th><Th right>{t("orderCount")}</Th><Th right>{t("tasks")}</Th><Th>{t("picked")}</Th><Th>{t("releasedAt")}</Th><Th>{t("createdAt")}</Th><Th>{t("status")}</Th></tr>
          </thead>
          <tbody>
            {isLoading && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{tc("loading")}</td></tr>}
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
            {data?.content.map((w) => (
              <tr key={w.id} className="border-t border-slate-100 hover:bg-slate-50">
                <Td mono><Link href={`/outbound/waves/${w.id}`} className="font-medium text-blue-700 hover:underline">{w.waveNo}</Link></Td>
                <Td>{label(w.pickMethod)}</Td>
                <Td right>{w.orderCount}</Td>
                <Td right>{w.taskCount ? `${w.tasksDone}/${w.taskCount}` : "—"}</Td>
                <Td><Progress value={w.taskCount ? Math.round((100 * w.tasksDone) / w.taskCount) : 0} /></Td>
                <Td>{w.releasedAt ? format.dateTime(new Date(w.releasedAt), "dateTime") : "—"}</Td>
                <Td>{format.dateTime(new Date(w.createdAt), "dateTime")}</Td>
                <Td><StatusBadge value={w.status} /></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
    </div>
  );
}
