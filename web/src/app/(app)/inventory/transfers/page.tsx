"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, inputClass, Pager, Td, Th } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { TransferSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "DRAFT", "CONFIRMED", "IN_TRANSIT", "COMPLETED", "CANCELLED"];
const inlineInput = inputClass.replace("w-full ", "");

/** Warehouse transfers (INV-04) leaving or arriving at the current warehouse. */
export default function TransfersPage() {
  const t = useTranslations("transfer");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const canCreate = getUser()?.permissions.includes("TRANSFER_CREATE");
  const [status, setStatus] = useState("");
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const { data } = useQuery({
    queryKey: ["transfers", ownerId, warehouseId, status, q, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<TransferSummary>>(`/transfers?${new URLSearchParams(withOwner({ warehouseId: String(warehouseId), status, q, page: String(page), size: "30" }, ownerId))}`),
  });

  return (
    <div>
      <div className="mb-3 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {canCreate && <Link href="/inventory/transfers/new"><Button variant="primary">{t("new")}</Button></Link>}
      </div>
      <p className="mb-3 max-w-3xl text-sm text-slate-500">{t("intro")}</p>
      <div className="mb-3 flex flex-wrap items-center gap-1">
        {STATUSES.map((s) => (
          <button key={s} onClick={() => { setStatus(s); setPage(0); }}
            className={`rounded-full px-3 py-1 text-sm ${status === s ? "bg-slate-900 text-white" : "bg-white text-slate-600 ring-1 ring-slate-200"}`}>
            {s ? label(s) : t("all")}
          </button>
        ))}
        <input className={`${inlineInput} ml-auto w-56`} placeholder={t("search")} value={q} onChange={(e) => { setQ(e.target.value); setPage(0); }} />
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("transferNo")}</Th><OwnerTh /><Th>{t("direction")}</Th><Th>{t("route")}</Th><Th>{t("status")}</Th><Th right>{t("lines")}</Th><Th>{t("outboundOrder")}</Th><Th>{t("inboundOrder")}</Th><Th>{t("requiredDate")}</Th><Th>{t("createdAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={9} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((x) => {
              const outgoing = x.fromWarehouseId === warehouseId;
              return (
                <tr key={x.id} className="border-t border-slate-100">
                  <Td><Link href={`/inventory/transfers/${x.id}`} className="whitespace-nowrap font-mono text-sky-700 hover:underline">{x.transferNo}</Link></Td><OwnerTd id={x.ownerId} />
                  <Td><span className={`rounded px-1.5 py-0.5 text-xs ${outgoing ? "bg-orange-50 text-orange-700" : "bg-sky-50 text-sky-700"}`}>{outgoing ? t("outgoing") : t("incoming")}</span></Td>
                  <Td mono className="whitespace-nowrap">{x.fromWarehouseCode} → {x.toWarehouseCode}</Td>
                  <Td><StatusBadge value={x.status} /></Td>
                  <Td right>{x.lineCount}</Td>
                  <Td mono>{x.outboundOrderNo ?? "—"}</Td>
                  <Td mono>{x.inboundOrderNo ?? "—"}</Td>
                  <Td>{x.requiredDate ? format.dateTime(new Date(x.requiredDate), "date") : "—"}</Td>
                  <Td className="whitespace-nowrap">{format.dateTime(new Date(x.createdAt), "dateTime")}</Td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
    </div>
  );
}
