"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { Fragment, useState } from "react";
import { Button, Card, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import type { AuditEntry, Option } from "@/lib/types";

// Filter fields keep their own width instead of the form-field full width
const inlineInput = inputClass.replace("w-full ", "");

type Filter = { action: string; entityType: string; entityId: string; fromDate: string; toDate: string };

/** Audit log (SYS-03): newest first, filters, and a before / after comparison per entry. */
export default function AuditPage() {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const format = useFormatter();
  const empty: Filter = { action: "", entityType: "", entityId: "", fromDate: "", toDate: "" };
  const [form, setForm] = useState<Filter>(empty);
  const [filter, setFilter] = useState<Filter>(empty);
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<number | null>(null);

  const { data: facets } = useQuery({
    queryKey: ["audit-facets"],
    queryFn: () => api<{ actions: Option[]; entityTypes: Option[] }>("/audit-logs/facets"),
  });
  const { data } = useQuery({
    queryKey: ["audit", filter, page],
    queryFn: () => {
      const q = new URLSearchParams({ page: String(page), size: "50" });
      Object.entries(filter).forEach(([k, v]) => v && q.set(k, v));
      return api<PageResponse<AuditEntry>>(`/audit-logs?${q}`);
    },
  });

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("auditTitle")}</h1>
      <form className="mb-4 flex flex-wrap items-end gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter(form); }}>
        <select className={`${inlineInput} w-52`} value={form.action} onChange={(e) => setForm({ ...form, action: e.target.value })}>
          <option value="">{t("anyAction")}</option>
          {facets?.actions.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
        </select>
        <select className={`${inlineInput} w-44`} value={form.entityType} onChange={(e) => setForm({ ...form, entityType: e.target.value })}>
          <option value="">{t("anyEntity")}</option>
          {facets?.entityTypes.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
        </select>
        <input className={`${inlineInput} w-24`} inputMode="numeric" placeholder="ID" value={form.entityId}
               onChange={(e) => setForm({ ...form, entityId: e.target.value.replace(/\D/g, "") })} />
        <input type="date" className={`${inlineInput} w-40`} value={form.fromDate} onChange={(e) => setForm({ ...form, fromDate: e.target.value })} />
        <input type="date" className={`${inlineInput} w-40`} value={form.toDate} onChange={(e) => setForm({ ...form, toDate: e.target.value })} />
        <Button type="submit">{tc("search")}</Button>
      </form>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("time")}</Th><Th>{t("user")}</Th><Th>{t("action")}</Th><Th>{t("entity")}</Th><Th>{t("ip")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.map((a) => {
              const hasDetails = a.oldValue != null || a.newValue != null;
              return (
                <Fragment key={a.id}>
                  <tr className="border-t border-slate-100">
                    <Td className="whitespace-nowrap">{format.dateTime(new Date(a.createdAt), { dateStyle: "short", timeStyle: "medium" })}</Td>
                    <Td>{a.fullName ?? <span className="text-slate-400">{t("system")}</span>}{a.username && <span className="ml-1 font-mono text-xs text-slate-400">{a.username}</span>}</Td>
                    <Td>{a.actionLabel}</Td>
                    <Td>{a.entityLabel}{a.entityId != null && <span className="ml-1 font-mono text-xs text-slate-500">#{a.entityId}</span>}</Td>
                    <Td mono>{a.ipAddress}</Td>
                    <Td className="text-right">
                      {hasDetails && (
                        <Button variant="ghost" onClick={() => setOpen(open === a.id ? null : a.id)}>{t("details")} {open === a.id ? "▴" : "▾"}</Button>
                      )}
                    </Td>
                  </tr>
                  {open === a.id && (
                    <tr><td colSpan={6} className="bg-slate-50 px-3 py-3"><Diff before={a.oldValue} after={a.newValue} /></td></tr>
                  )}
                </Fragment>
              );
            })}
            {data?.content.length === 0 && <tr><td colSpan={6} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
          </tbody>
        </table>
      </Card>
      {data && data.totalPages > 1 && <div className="mt-3"><Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} /></div>}
    </div>
  );
}

/** Field-by-field comparison; changed fields are marked (not by colour alone). */
function Diff({ before, after }: { before: unknown; after: unknown }) {
  const t = useTranslations("system");
  const obj = (v: unknown) => (v && typeof v === "object" && !Array.isArray(v) ? (v as Record<string, unknown>) : v == null ? {} : { value: v });
  const b = obj(before);
  const a = obj(after);
  const keys = [...new Set([...Object.keys(b), ...Object.keys(a)])];
  const show = (v: unknown) => (v == null ? "—" : typeof v === "object" ? JSON.stringify(v) : String(v));
  return (
    <table className="w-full text-xs">
      <thead><tr className="text-left text-slate-500"><th className="py-1 pr-3">{t("field")}</th><th className="py-1 pr-3">{t("before")}</th><th className="py-1">{t("after")}</th></tr></thead>
      <tbody>
        {keys.map((k) => {
          const changed = show(b[k]) !== show(a[k]);
          return (
            <tr key={k} className={changed ? "font-medium text-slate-900" : "text-slate-500"}>
              <td className="py-0.5 pr-3 font-mono">{changed ? "● " : ""}{k}</td>
              <td className="break-all py-0.5 pr-3 font-mono">{show(b[k])}</td>
              <td className="break-all py-0.5 font-mono">{show(a[k])}</td>
            </tr>
          );
        })}
      </tbody>
    </table>
  );
}
