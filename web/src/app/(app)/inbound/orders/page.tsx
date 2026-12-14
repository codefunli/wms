"use client";

import { useQueries, useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Card, ErrorText, LinkButton, Progress, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { OrderSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "DRAFT", "CONFIRMED", "RECEIVING", "RECEIVED", "COMPLETED", "CANCELLED"];

/** List page (design doc 9.3): status tabs with counts kept in the URL, search, table, pagination. */
function InboundOrdersList() {
  const t = useTranslations("inbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const params = useSearchParams();
  const status = params.get("status") ?? "";
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const [q, setQ] = useState(params.get("q") ?? "");
  const search = params.get("q") ?? "";
  const page = Number(params.get("page") ?? 0);
  const canEdit = getUser()?.permissions.includes("INBOUND_EDIT");

  const go = (next: Record<string, string>) => {
    const p = new URLSearchParams(params);
    Object.entries(next).forEach(([k, v]) => (v ? p.set(k, v) : p.delete(k)));
    router.replace(`/inbound/orders?${p}`);
  };

  const base = withOwner({ warehouseId: String(warehouseId ?? ""), q: search }, ownerId);
  const counts = useQueries({
    queries: STATUSES.map((s) => ({
      queryKey: ["inbound-orders", "count", ownerId, warehouseId, search, s],
      enabled: warehouseId != null,
      queryFn: () => api<PageResponse<OrderSummary>>(`/inbound-orders?${new URLSearchParams({ ...base, status: s, size: "1" })}`),
    })),
  });
  const { data, isLoading, error } = useQuery({
    queryKey: ["inbound-orders", ownerId, warehouseId, status, search, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<OrderSummary>>(`/inbound-orders?${new URLSearchParams({ ...base, status, page: String(page), size: "20" })}`),
  });

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("orders")}</h1>
        {canEdit && <LinkButton href="/inbound/orders/new" variant="primary">+ {t("newOrder")}</LinkButton>}
      </div>

      <div className="mb-3 flex flex-wrap gap-1 border-b border-slate-200">
        {STATUSES.map((s, i) => (
          <button
            key={s || "all"}
            onClick={() => go({ status: s, page: "" })}
            className={`-mb-px border-b-2 px-3 py-2 text-sm ${status === s ? "border-slate-900 font-medium" : "border-transparent text-slate-500 hover:text-slate-800"}`}
          >
            {s ? label(s) : tc("all")}
            <span className="ml-1.5 rounded-full bg-slate-100 px-1.5 text-xs text-slate-600">{counts[i].data?.totalElements ?? "·"}</span>
          </button>
        ))}
      </div>

      <form className="mb-3 flex gap-2" onSubmit={(e) => { e.preventDefault(); go({ q, page: "" }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("searchPlaceholder")} className={`${inputClass} w-80`} />
        <button className="rounded-md bg-slate-900 px-4 text-sm text-white">{tc("search")}</button>
      </form>

      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr>
              <Th>{t("orderNo")}</Th><OwnerTh /><Th>{t("supplier")}</Th><Th>{t("type")}</Th><Th>{t("externalRef")}</Th>
              <Th>{t("expectedDate")}</Th><Th right>{t("lines")}</Th><Th>{t("progress")}</Th><Th>{t("status")}</Th>
            </tr>
          </thead>
          <tbody>
            {isLoading && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{tc("loading")}</td></tr>}
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
            {data?.content.map((o) => (
              <tr key={o.id} className="cursor-pointer border-t border-slate-100 hover:bg-slate-50" onClick={() => router.push(`/inbound/orders/${o.id}`)}>
                <Td mono><Link href={`/inbound/orders/${o.id}`} className="font-medium text-blue-700 hover:underline">{o.orderNo}</Link></Td><OwnerTd id={o.ownerId} />
                <Td>{o.supplierName ?? "—"}</Td>
                <Td>{label(o.orderType)}</Td>
                <Td mono className="text-slate-500">{o.externalRef ?? "—"}</Td>
                <Td>{o.expectedDate ? format.dateTime(new Date(o.expectedDate), "date") : "—"}</Td>
                <Td right>{o.lineCount}</Td>
                <Td><Progress value={o.progressPercent} /></Td>
                <Td><StatusBadge value={o.status} /></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {data && data.totalElements > 0 && (
        <div className="mt-3 flex items-center justify-between text-sm text-slate-500">
          <span>{tc("showing", { from: data.page * data.size + 1, to: data.page * data.size + data.content.length, total: data.totalElements })}</span>
          <div className="flex gap-2">
            <button disabled={page === 0} onClick={() => go({ page: String(page - 1) })} className="rounded border px-3 py-1 disabled:opacity-40">{tc("prev")}</button>
            <button disabled={page + 1 >= data.totalPages} onClick={() => go({ page: String(page + 1) })} className="rounded border px-3 py-1 disabled:opacity-40">{tc("next")}</button>
          </div>
        </div>
      )}
    </div>
  );
}

export default function InboundOrdersPage() {
  return <Suspense><InboundOrdersList /></Suspense>;
}
