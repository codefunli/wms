"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { ReturnForm } from "@/components/inbound/return-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, inputClass, Pager, Td, Th } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { ReturnSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "REQUESTED", "RECEIVING", "RECEIVED", "INSPECTED", "CLOSED", "CANCELLED"];

/** Customer returns (IN-08): requests, receiving progress and disposition. */
export default function ReturnsPage() {
  const t = useTranslations("returns");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const canEdit = getUser()?.permissions.includes("RETURN_EDIT");
  const [status, setStatus] = useState("");
  const [q, setQ] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const { data } = useQuery({
    queryKey: ["returns", ownerId, warehouseId, status, search, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<ReturnSummary>>(`/return-orders?${new URLSearchParams(withOwner({ warehouseId: String(warehouseId), status, q: search, page: String(page), size: "30" }, ownerId))}`),
  });

  return (
    <div>
      <div className="mb-3 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {canEdit && <Button variant="primary" onClick={() => setCreating(true)}>{t("newReturn")}</Button>}
      </div>
      <div className="mb-3 flex flex-wrap items-center gap-2">
        <form onSubmit={(e) => { e.preventDefault(); setSearch(q); setPage(0); }}>
          <input className={`${inputClass} w-64`} placeholder={t("search")} value={q} onChange={(e) => setQ(e.target.value)} />
        </form>
        <div className="flex flex-wrap gap-1">
          {STATUSES.map((s) => (
            <button key={s} onClick={() => { setStatus(s); setPage(0); }}
              className={`rounded-full px-3 py-1 text-sm ${status === s ? "bg-slate-900 text-white" : "bg-white text-slate-600 ring-1 ring-slate-200"}`}>
              {s ? label(s) : t("all")}
            </button>
          ))}
        </div>
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("returnNo")}</Th><OwnerTh /><Th>{t("order")}</Th><Th>{t("customer")}</Th><Th>{t("reason")}</Th><Th>{t("status")}</Th><Th right>{t("lines")}</Th><Th right>{t("requested")}</Th><Th right>{t("received")}</Th><Th>{t("createdAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={9} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((r) => (
              <tr key={r.id} className="border-t border-slate-100">
                <Td>
                  <Link href={`/inbound/returns/${r.id}`} className="font-mono text-sky-700 hover:underline">{r.returnNo}</Link>
                  {r.externalRef && <div className="text-xs text-slate-500">{r.externalRef}</div>}
                </Td><OwnerTd id={r.ownerId} />
                <Td mono>{r.orderNo ?? "—"}</Td>
                <Td>{r.customerName ?? "—"}</Td>
                <Td className="max-w-56 truncate">{r.reason ?? "—"}</Td>
                <Td><StatusBadge value={r.status} /></Td>
                <Td right>{r.lineCount}</Td>
                <Td right>{format.number(r.requestedQty, "qty")}</Td>
                <Td right><b className={r.receivedQty > 0 && r.receivedQty !== r.requestedQty ? "text-amber-700" : ""}>{format.number(r.receivedQty, "qty")}</b></Td>
                <Td className="whitespace-nowrap">{format.dateTime(new Date(r.createdAt), "dateTime")}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {creating && <ReturnForm onClose={() => setCreating(false)} />}
    </div>
  );
}
