"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { LotView } from "@/lib/types";

const inlineInput = inputClass.replace("w-full ", "");

/** Lots (IN-03): search by lot or SKU, expiring soon, correct dates, put on hold and release. */
export default function LotsPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("INVENTORY_ADJUST") ?? false;
  const [q, setQ] = useState("");
  const [filter, setFilter] = useState({ q: "", status: "", expiryBefore: "", onHandOnly: "true" });
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<LotView | null>(null);

  const { data, error } = useQuery({
    queryKey: ["lots", filter, page],
    queryFn: () => api<PageResponse<LotView>>(`/lots?${new URLSearchParams({ ...filter, page: String(page), size: "50" })}`),
  });
  const date = (d?: string) => (d ? format.dateTime(new Date(`${d}T00:00:00`), { dateStyle: "short" }) : "—");
  const days = (l: LotView) => {
    if (l.daysLeft == null) return null;
    const cls = l.daysLeft < 0 ? "text-red-700" : l.daysLeft <= 30 ? "text-amber-700" : "text-slate-500";
    return <span className={`text-xs ${cls}`}>{l.daysLeft < 0 ? tm("expiredDays", { days: -l.daysLeft }) : tm("daysLeft", { days: l.daysLeft })}</span>;
  };

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{tm("lots")}</h1>
      <form className="mb-4 flex flex-wrap items-center gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter({ ...filter, q }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={tm("searchLots")} className={`${inlineInput} w-64`} />
        <select className={`${inlineInput} w-40`} value={filter.status} onChange={(e) => { setPage(0); setFilter({ ...filter, status: e.target.value }); }}>
          <option value="">{tc("all")}</option>
          {["ACTIVE", "HOLD", "EXPIRED"].map((s) => <option key={s} value={s}>{label(s)}</option>)}
        </select>
        <label className="flex items-center gap-1 text-sm text-slate-600">
          {tm("expiryBefore")}
          <input type="date" className={`${inlineInput} w-40`} value={filter.expiryBefore} onChange={(e) => { setPage(0); setFilter({ ...filter, expiryBefore: e.target.value }); }} />
        </label>
        <label className="flex items-center gap-1 text-sm text-slate-600">
          <input type="checkbox" checked={filter.onHandOnly === "true"} onChange={(e) => { setPage(0); setFilter({ ...filter, onHandOnly: String(e.target.checked) }); }} />
          {tm("onHandOnly")}
        </label>
        <Button type="submit">{tc("search")}</Button>
      </form>
      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{tm("lotNo")}</Th><Th>{tm("product")}</Th><Th>{tm("mfgDate")}</Th><Th>{tm("expiryDate")}</Th><Th>{tm("supplier")}</Th><Th right>{tm("onHand")}</Th><Th>{tm("status")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
            {data?.content.map((l) => (
              <tr key={l.id} className="border-t border-slate-100 align-top">
                <Td mono className="whitespace-nowrap">{l.lotNo}</Td>
                <Td><span className="font-mono text-xs text-slate-500">{l.sku}</span> {l.productName}</Td>
                <Td className="whitespace-nowrap">{date(l.mfgDate)}</Td>
                <Td className="whitespace-nowrap"><div>{date(l.expiryDate)}</div>{days(l)}</Td>
                <Td>{l.supplierName ?? "—"}</Td>
                <Td right>{format.number(l.qtyOnHand, "qty")}</Td>
                <Td><StatusBadge value={l.status} /></Td>
                <Td className="text-right">{canEdit && <Button variant="ghost" onClick={() => setEditing(l)}>{tc("edit")}</Button>}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {editing && <LotDialog lot={editing} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); qc.invalidateQueries({ queryKey: ["lots"] }); }} />}
    </div>
  );
}

function LotDialog({ lot, onClose, onSaved }: { lot: LotView; onClose: () => void; onSaved: () => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const [mfgDate, setMfg] = useState(lot.mfgDate ?? "");
  const [expiryDate, setExpiry] = useState(lot.expiryDate ?? "");
  const [status, setStatus] = useState(lot.status);
  const [error, setError] = useState<string | null>(null);
  const save = async () => {
    setError(null);
    try {
      await api(`/lots/${lot.id}`, { method: "PUT", body: JSON.stringify({ mfgDate: mfgDate || null, expiryDate: expiryDate || null, status }) });
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  return (
    <Modal title={`${tm("lot")} ${lot.lotNo} · ${lot.sku}`} onClose={onClose}>
      <div className="space-y-3">
        <Field label={tm("mfgDate")}><input type="date" className={inputClass} value={mfgDate} onChange={(e) => setMfg(e.target.value)} /></Field>
        <Field label={tm("expiryDate")}><input type="date" className={inputClass} value={expiryDate} onChange={(e) => setExpiry(e.target.value)} /></Field>
        <Field label={tm("status")}>
          <select className={inputClass} value={status} onChange={(e) => setStatus(e.target.value as LotView["status"])}>
            {["ACTIVE", "HOLD", "EXPIRED"].map((s) => <option key={s} value={s}>{label(s)}</option>)}
          </select>
          <p className="mt-1 text-xs text-slate-500">{tm("holdHelp")}</p>
        </Field>
        <ErrorText>{error}</ErrorText>
      </div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" onClick={save}>{tc("save")}</Button>
      </div>
    </Modal>
  );
}
