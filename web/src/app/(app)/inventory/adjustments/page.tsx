"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { AdjustmentForm } from "@/components/inventory/adjustment-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, Pager, Td, Th } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { AdjustmentSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "DRAFT", "PENDING_APPROVAL", "APPROVED", "REJECTED"];

/** Stock adjustments (INV-07): maker-checker documents; approval posts ADJUST_IN / ADJUST_OUT to the ledger. */
export default function AdjustmentsPage() {
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const canEdit = getUser()?.permissions.includes("INVENTORY_ADJUST");
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const { data } = useQuery({
    queryKey: ["adjustments", ownerId, warehouseId, status, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<AdjustmentSummary>>(`/stock-adjustments?${new URLSearchParams(withOwner({ warehouseId: String(warehouseId), status, page: String(page), size: "30" }, ownerId))}`),
  });

  return (
    <div>
      <div className="mb-3 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("adjustmentsTitle")}</h1>
        {canEdit && <Button variant="primary" onClick={() => setCreating(true)}>{t("newAdjustment")}</Button>}
      </div>
      <div className="mb-3 flex flex-wrap gap-1">
        {STATUSES.map((s) => (
          <button key={s} onClick={() => { setStatus(s); setPage(0); }}
            className={`rounded-full px-3 py-1 text-sm ${status === s ? "bg-slate-900 text-white" : "bg-white text-slate-600 ring-1 ring-slate-200"}`}>
            {s ? label(s) : t("all")}
          </button>
        ))}
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("adjNo")}</Th><OwnerTh /><Th>{t("reasonCode")}</Th><Th>{t("fromCount")}</Th><Th>{t("status")}</Th><Th right>{t("lines")}</Th><Th right>{t("qtyIn")}</Th><Th right>{t("qtyOut")}</Th><Th>{t("createdBy")}</Th><Th>{t("createdAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={9} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((a) => (
              <tr key={a.id} className="border-t border-slate-100">
                <Td><Link href={`/inventory/adjustments/${a.id}`} className="font-mono text-sky-700 hover:underline">{a.adjNo}</Link></Td><OwnerTd id={a.ownerId} />
                <Td>{label(a.reasonCode)}</Td>
                <Td>{a.countNo ? <Link href={`/inventory/counts/${a.cycleCountId}`} className="font-mono text-sky-700 hover:underline">{a.countNo}</Link> : "—"}</Td>
                <Td><StatusBadge value={a.status} /></Td>
                <Td right>{a.lineCount}</Td>
                <Td right className="text-emerald-700">{a.qtyIn > 0 ? `+${format.number(a.qtyIn, "qty")}` : "—"}</Td>
                <Td right className="text-red-700">{a.qtyOut > 0 ? `−${format.number(a.qtyOut, "qty")}` : "—"}</Td>
                <Td>{a.createdByName ?? "—"}</Td>
                <Td>{format.dateTime(new Date(a.createdAt), "dateTime")}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {creating && <AdjustmentForm onClose={() => setCreating(false)} />}
    </div>
  );
}
