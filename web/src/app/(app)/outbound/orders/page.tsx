"use client";

import { useQueries, useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, LinkButton, Progress, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { BulkAllocationItem, OutboundSummary, Wave } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "DRAFT", "CONFIRMED", "ALLOCATED", "PICKING", "PICKED", "PACKED", "SHIPPED", "CANCELLED"];

/**
 * Order pool (design doc 9.3): status tabs, search, and bulk actions on the selected orders, the way planners
 * work in a WMS: allocate the confirmed ones by priority, then group allocated ones into a pick wave.
 */
function OutboundOrdersList() {
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const qc = useQueryClient();
  const params = useSearchParams();
  const status = params.get("status") ?? "";
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const [q, setQ] = useState(params.get("q") ?? "");
  const search = params.get("q") ?? "";
  const page = Number(params.get("page") ?? 0);
  const perms = getUser()?.permissions ?? [];
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [results, setResults] = useState<BulkAllocationItem[] | null>(null);

  const go = (next: Record<string, string>) => {
    const p = new URLSearchParams(params);
    Object.entries(next).forEach(([k, v]) => (v ? p.set(k, v) : p.delete(k)));
    setSelected(new Set());
    router.replace(`/outbound/orders?${p}`);
  };

  const base = withOwner({ warehouseId: String(warehouseId ?? ""), q: search }, ownerId);
  const counts = useQueries({
    queries: STATUSES.map((s) => ({
      queryKey: ["outbound-orders", "count", ownerId, warehouseId, search, s],
      enabled: warehouseId != null,
      queryFn: () => api<PageResponse<OutboundSummary>>(`/outbound-orders?${new URLSearchParams({ ...base, status: s, size: "1" })}`),
    })),
  });
  const { data, isLoading, error: loadError } = useQuery({
    queryKey: ["outbound-orders", ownerId, warehouseId, status, search, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<OutboundSummary>>(`/outbound-orders?${new URLSearchParams({ ...base, status, page: String(page), size: "20", sort: "priority,asc" })}`),
  });

  const rows = data?.content ?? [];
  const chosen = rows.filter((o) => selected.has(o.id));
  const toggle = (id: number) => setSelected((s) => { const n = new Set(s); if (n.has(id)) n.delete(id); else n.add(id); return n; });

  async function bulkAllocate() {
    setBusy(true); setError(null); setResults(null);
    try {
      const r = await api<BulkAllocationItem[]>("/outbound-orders/allocate", {
        method: "POST", body: JSON.stringify({ orderIds: chosen.filter((o) => o.status === "CONFIRMED" || o.status === "ALLOCATED").map((o) => o.id), allowPartial: true }),
      });
      setResults(r);
      setSelected(new Set());
      await qc.invalidateQueries({ queryKey: ["outbound-orders"] });
    } catch (e) { setError(errorText(e, tc("error"))); } finally { setBusy(false); }
  }

  const [pickMethod, setPickMethod] = useState<"DISCRETE" | "BATCH" | "CLUSTER">("DISCRETE");

  async function createWave() {
    setBusy(true); setError(null);
    try {
      const w = await api<Wave>("/waves", { method: "POST", body: JSON.stringify({ warehouseId, orderIds: chosen.map((o) => o.id), pickMethod }) });
      await qc.invalidateQueries({ queryKey: ["outbound-orders"] });
      router.push(`/outbound/waves/${w.id}`);
    } catch (e) { setError(errorText(e, tc("error"))); } finally { setBusy(false); }
  }

  const canAllocate = perms.includes("OUTBOUND_ALLOCATE") && chosen.length > 0 && chosen.every((o) => o.status === "CONFIRMED" || o.status === "ALLOCATED");
  const canWave = perms.includes("WAVE_MANAGE") && chosen.length > 0 && chosen.every((o) => o.status === "ALLOCATED" && !o.waveNo);

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("orders")}</h1>
        {perms.includes("OUTBOUND_EDIT") && <LinkButton href="/outbound/orders/new" variant="primary">+ {t("newOrder")}</LinkButton>}
      </div>

      <div className="mb-3 flex flex-wrap gap-1 border-b border-slate-200">
        {STATUSES.map((s, i) => (
          <button key={s || "all"} onClick={() => go({ status: s, page: "" })}
            className={`-mb-px border-b-2 px-3 py-2 text-sm ${status === s ? "border-slate-900 font-medium" : "border-transparent text-slate-500 hover:text-slate-800"}`}>
            {s ? label(s) : tc("all")}
            <span className="ml-1.5 rounded-full bg-slate-100 px-1.5 text-xs text-slate-600">{counts[i].data?.totalElements ?? "·"}</span>
          </button>
        ))}
      </div>

      <div className="mb-3 flex flex-wrap items-center gap-2">
        <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); go({ q, page: "" }); }}>
          <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("searchPlaceholder")} className={`${inputClass} w-80`} />
          <button className="rounded-md bg-slate-900 px-4 text-sm text-white">{tc("search")}</button>
        </form>
        {chosen.length > 0 && (
          <div className="ml-auto flex items-center gap-2 rounded-md bg-blue-50 px-3 py-1.5 text-sm">
            <span className="text-blue-800">{t("selected", { n: chosen.length })}</span>
            <Button disabled={busy || !canAllocate} onClick={bulkAllocate}>{t("allocateSelected")}</Button>
            <select value={pickMethod} onChange={(e) => setPickMethod(e.target.value as "DISCRETE" | "BATCH" | "CLUSTER")} disabled={!canWave}
              title={t("pickMethodHint")} className="rounded-md border border-slate-300 bg-white px-2 py-1.5 text-sm disabled:opacity-50">
              <option value="DISCRETE">{label("DISCRETE")}</option>
              <option value="BATCH">{label("BATCH")}</option>
              <option value="CLUSTER">{label("CLUSTER")}</option>
            </select>
            <Button variant="primary" disabled={busy || !canWave} onClick={createWave}>{t("createWave")}</Button>
          </div>
        )}
      </div>

      <ErrorText>{error ?? (loadError ? errorText(loadError, tc("error")) : null)}</ErrorText>
      {results && (
        <Card className="mb-3 p-3 text-sm">
          <div className="mb-1 font-medium">{t("allocationResults")}</div>
          <ul className="space-y-0.5">
            {results.map((r) => (
              <li key={r.orderId} className={r.ok ? (r.fullyAllocated ? "text-emerald-700" : "text-amber-700") : "text-red-700"}>
                <span className="font-mono">{r.orderNo}</span>: {r.ok ? (r.fullyAllocated ? t("fullyAllocated") : t("partlyAllocated")) : r.errorMessage}
              </li>
            ))}
          </ul>
        </Card>
      )}

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr>
              <th className="w-8 px-3 py-2">
                <input type="checkbox" aria-label={tc("all")} checked={rows.length > 0 && chosen.length === rows.length}
                  onChange={(e) => setSelected(e.target.checked ? new Set(rows.map((o) => o.id)) : new Set())} />
              </th>
              <Th>{t("orderNo")}</Th><OwnerTh /><Th>{t("customer")}</Th><Th>{t("priority")}</Th><Th>{t("requiredDate")}</Th>
              <Th>{t("carrier")}</Th><Th>{t("wave")}</Th><Th right>{t("lines")}</Th><Th>{t("allocated")}</Th><Th>{t("picked")}</Th><Th>{t("status")}</Th>
            </tr>
          </thead>
          <tbody>
            {isLoading && <tr><td colSpan={11} className="px-4 py-6 text-center text-slate-400">{tc("loading")}</td></tr>}
            {data?.content.length === 0 && <tr><td colSpan={11} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
            {rows.map((o) => {
              const late = o.requiredDate && o.status !== "SHIPPED" && o.status !== "CANCELLED" && new Date(o.requiredDate) < new Date(new Date().toDateString());
              return (
                <tr key={o.id} className={`border-t border-slate-100 hover:bg-slate-50 ${selected.has(o.id) ? "bg-blue-50/50" : ""}`}>
                  <td className="px-3 py-2"><input type="checkbox" aria-label={o.orderNo} checked={selected.has(o.id)} onChange={() => toggle(o.id)} /></td>
                  <Td mono>
                    <Link href={`/outbound/orders/${o.id}`} className="font-medium text-blue-700 hover:underline">{o.orderNo}</Link>
                    {o.externalRef && <div className="text-xs text-slate-400">{o.externalRef}</div>}
                  </Td><OwnerTd id={o.ownerId} />
                  <Td>{o.customerName ?? "—"}</Td>
                  <Td>{o.priority <= 2 ? <span className="rounded bg-red-50 px-1.5 font-medium text-red-700">{o.priority}</span> : o.priority}</Td>
                  <Td className={late ? "font-medium text-red-600" : ""}>{o.requiredDate ? format.dateTime(new Date(o.requiredDate), "date") : "—"}</Td>
                  <Td>{o.carrierName ?? "—"}</Td>
                  <Td mono className="text-slate-500">{o.waveNo ?? "—"}</Td>
                  <Td right>{o.lineCount}</Td>
                  <Td><Progress value={o.allocatedPercent} /></Td>
                  <Td><Progress value={o.pickedPercent} /></Td>
                  <Td><StatusBadge value={o.status} /></Td>
                </tr>
              );
            })}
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

export default function OutboundOrdersPage() {
  return <Suspense><OutboundOrdersList /></Suspense>;
}
