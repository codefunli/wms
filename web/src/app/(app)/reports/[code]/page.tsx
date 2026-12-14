"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useState } from "react";
import { Button, Card, ErrorText, Field, Td, Th, inputClass } from "@/components/ui";
import { api, download, errorText } from "@/lib/api";
import type { ReportColumnType, ReportResult } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { useOwnerMode } from "@/lib/owner";

const PERIOD = ["stock-movement", "inventory-accuracy", "on-time-shipping", "productivity"];
const DAYS: Record<string, number> = { expiring: 30, "slow-moving": 90 };

type Params = { fromDate: string; toDate: string; groupBy: string; days: string };

/** One report (RPT-02 … RPT-05): parameters, a table formatted by column type, Excel and PDF export. */
const OWNER_REPORTS = ["stock-movement", "abc", "expiring", "slow-moving", "on-time-shipping"];

export default function ReportPage({ params }: { params: Promise<{ code: string }> }) {
  const { code } = use(params);
  const t = useTranslations("reports");
  const format = useFormatter();
  const warehouseId = useWarehouseId();
  // Reports about goods and orders follow the client chosen in the top bar; counts and staff work are warehouse-wide
  const { ownerId: selectedOwner } = useOwnerMode();
  const ownerId = OWNER_REPORTS.includes(code) ? selectedOwner : null;
  const period = PERIOD.includes(code);
  const [form, setForm] = useState<Params>(() => ({ ...range("last30"), groupBy: "product", days: String(DAYS[code] ?? "") }));
  const [applied, setApplied] = useState<Params>(form);
  const [busy, setBusy] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);

  const query = (p: Params, fmt?: string) => {
    const q = new URLSearchParams({ warehouseId: String(warehouseId) });
    if (period) { q.set("fromDate", p.fromDate); q.set("toDate", p.toDate); }
    if (code === "stock-movement") q.set("groupBy", p.groupBy);
    if (code in DAYS && p.days) q.set("days", p.days);
    if (ownerId) q.set("ownerId", String(ownerId));
    if (fmt) q.set("format", fmt);
    return `/reports/${code}?${q}`;
  };
  const { data, error: loadError, isFetching } = useQuery({
    queryKey: ["report", code, warehouseId, ownerId, applied],
    enabled: warehouseId != null,
    queryFn: () => api<ReportResult>(query(applied)),
  });

  const exportAs = async (fmt: "xlsx" | "pdf") => {
    setBusy(fmt);
    setError(null);
    try {
      await download(query(applied, fmt), `${code}-${applied.toDate.replaceAll("-", "")}.${fmt}`);
    } catch (e) {
      setError(errorText(e, "Export failed"));
    } finally {
      setBusy(null);
    }
  };

  const cell = (v: string | number | null, type: ReportColumnType) => {
    if (v == null || v === "") return "";
    switch (type) {
      case "QTY": return format.number(Number(v), { maximumFractionDigits: 3 });
      case "INT": return format.number(Number(v));
      case "DECIMAL": return format.number(Number(v), { maximumFractionDigits: 2 });
      case "PERCENT": return `${format.number(Number(v), { minimumFractionDigits: 1, maximumFractionDigits: 1 })}%`;
      case "DATE": return format.dateTime(new Date(String(v).length === 10 ? `${v}T00:00:00` : String(v)), "date");
      case "DATETIME": return format.dateTime(new Date(String(v)), { dateStyle: "short", timeStyle: "short" });
      default: return String(v);
    }
  };
  const numeric = (type: ReportColumnType) => ["QTY", "INT", "DECIMAL", "PERCENT"].includes(type);

  return (
    <div>
      <div className="mb-1 text-sm"><Link href="/reports" className="text-slate-500 hover:text-slate-800">← {t("back")}</Link></div>
      <h1 className="text-2xl font-semibold">{data?.title ?? "…"}</h1>
      <p className="mb-4 text-sm text-slate-500">{data?.subtitle}</p>

      <Card className="mb-4 p-4">
        <form className="flex flex-wrap items-end gap-3" onSubmit={(e) => { e.preventDefault(); setApplied(form); }}>
          {period && (
            <>
              <Field label={t("fromDate")}><input type="date" className={inputClass} value={form.fromDate} onChange={(e) => setForm({ ...form, fromDate: e.target.value })} /></Field>
              <Field label={t("toDate")}><input type="date" className={inputClass} value={form.toDate} onChange={(e) => setForm({ ...form, toDate: e.target.value })} /></Field>
              <div className="flex gap-1 pb-0.5">
                {(["last7", "last30", "thisMonth", "lastMonth"] as const).map((k) => (
                  <button key={k} type="button" className="rounded border border-slate-200 px-2 py-1 text-xs text-slate-600 hover:bg-slate-50"
                          onClick={() => { const f = { ...form, ...range(k) }; setForm(f); setApplied(f); }}>
                    {t(`quick.${k}`)}
                  </button>
                ))}
              </div>
            </>
          )}
          {code === "stock-movement" && (
            <Field label={t("groupBy")}>
              <select className={inputClass} value={form.groupBy} onChange={(e) => setForm({ ...form, groupBy: e.target.value })}>
                <option value="product">{t("byProduct")}</option>
                <option value="category">{t("byCategory")}</option>
              </select>
            </Field>
          )}
          {code in DAYS && (
            <Field label={t("days")}><input type="number" min={1} max={3650} className={`${inputClass} w-24`} value={form.days} onChange={(e) => setForm({ ...form, days: e.target.value })} /></Field>
          )}
          <Button variant="primary" type="submit" disabled={isFetching}>{t("run")}</Button>
          <div className="ml-auto flex gap-2">
            <Button type="button" disabled={!data || busy != null} onClick={() => exportAs("xlsx")}>{t("excel")}</Button>
            <Button type="button" disabled={!data || busy != null} onClick={() => exportAs("pdf")}>{t("pdf")}</Button>
          </div>
        </form>
        <ErrorText>{error ?? (loadError ? errorText(loadError, "Error") : null)}</ErrorText>
      </Card>

      {data && data.summary.length > 0 && (
        <div className="mb-4 flex flex-wrap gap-3">
          {data.summary.map((s) => (
            <Card key={s.key} className="min-w-36 px-4 py-3">
              <div className="text-xs text-slate-500">{s.label}</div>
              <div className="text-xl font-semibold tabular-nums">{cell(s.value, s.type) || "—"}</div>
            </Card>
          ))}
        </div>
      )}

      {data && (
        <Card className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50">
              <tr>{data.columns.map((c) => <Th key={c.key} right={numeric(c.type)}>{c.label}</Th>)}</tr>
            </thead>
            <tbody>
              {data.rows.map((r, i) => (
                <tr key={i} className="border-t border-slate-100 hover:bg-slate-50">
                  {data.columns.map((c, j) => (
                    <Td key={c.key} right={numeric(c.type)} mono={c.type === "CODE"} className={c.type === "TEXT" ? "" : "whitespace-nowrap"}>{cell(r[j], c.type)}</Td>
                  ))}
                </tr>
              ))}
              {data.rows.length === 0 && (
                <tr><td colSpan={data.columns.length} className="px-3 py-6 text-center text-slate-500">{t("empty")}</td></tr>
              )}
            </tbody>
          </table>
          {data.rows.length > 0 && <div className="border-t border-slate-100 px-3 py-2 text-xs text-slate-500">{t("rows", { count: data.rows.length })}</div>}
        </Card>
      )}
    </div>
  );
}

/** Quick periods in the browser's calendar (the warehouse runs in one time zone, so local days match). */
function range(k: "last7" | "last30" | "thisMonth" | "lastMonth"): { fromDate: string; toDate: string } {
  const today = new Date();
  const iso = (d: Date) => `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
  const ago = (n: number) => new Date(today.getFullYear(), today.getMonth(), today.getDate() - n);
  switch (k) {
    case "last7": return { fromDate: iso(ago(6)), toDate: iso(today) };
    case "last30": return { fromDate: iso(ago(29)), toDate: iso(today) };
    case "thisMonth": return { fromDate: iso(new Date(today.getFullYear(), today.getMonth(), 1)), toDate: iso(today) };
    case "lastMonth": return {
      fromDate: iso(new Date(today.getFullYear(), today.getMonth() - 1, 1)),
      toDate: iso(new Date(today.getFullYear(), today.getMonth(), 0)),
    };
  }
}
