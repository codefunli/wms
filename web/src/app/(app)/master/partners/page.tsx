"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button, Card, ErrorText, Field, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { Partner } from "@/lib/types";
import { OwnerField, useOwnerCode } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const inlineInput = inputClass.replace("w-full ", "");
const TYPES = ["SUPPLIER", "CUSTOMER", "CARRIER"] as const;

/** Partners (MD-06): suppliers, customers and carriers. */
export default function PartnersPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("MASTER_EDIT") ?? false;
  const [q, setQ] = useState("");
  const [filter, setFilter] = useState({ q: "", type: "" });
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<Partner | "new" | null>(null);
  const { multi, ownerId } = useOwnerMode();
  const ownerCode = useOwnerCode();

  const { data, error } = useQuery({
    queryKey: ["partners", filter, page, ownerId],
    queryFn: () => api<PageResponse<Partner>>(`/partners?${new URLSearchParams(withOwner({ ...filter, page: String(page), size: "50", sort: "code" }, ownerId))}`),
  });

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{tm("partners")}</h1>
        {canEdit && <Button variant="primary" onClick={() => setEditing("new")}>{tm("newPartner")}</Button>}
      </div>
      <form className="mb-4 flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter({ ...filter, q }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={tm("searchPartners")} className={`${inlineInput} w-72`} />
        <select className={`${inlineInput} w-52`} value={filter.type} onChange={(e) => { setPage(0); setFilter({ ...filter, type: e.target.value }); }}>
          <option value="">{tm("anyType")}</option>
          {TYPES.map((x) => <option key={x} value={x}>{label(x)}</option>)}
        </select>
        <Button type="submit">{tc("search")}</Button>
      </form>
      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>{multi && <Th>{tc("owner")}</Th>}<Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th>{tm("type")}</Th><Th>{tm("taxCode")}</Th><Th>{tm("contact")}</Th><Th>{tm("address")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={multi ? 8 : 7} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
            {data?.content.map((p) => (
              <tr key={p.id} className={`border-t border-slate-100 align-top ${p.isActive ? "" : "text-slate-400"}`}>
                {multi && <Td mono>{p.ownerId ? ownerCode(p.ownerId) : <span className="text-slate-400">{tm("sharedPartner")}</span>}</Td>}
                <Td mono>{p.code}</Td>
                <Td>{p.name}{!p.isActive && <span className="ml-2 text-xs">({tm("inactive")})</span>}</Td>
                <Td>{label(p.type)}</Td>
                <Td mono>{p.taxCode ?? "—"}</Td>
                <Td>{[p.phone, p.email].filter(Boolean).join(" · ") || "—"}</Td>
                <Td className="max-w-xs text-slate-600">{p.address ?? "—"}</Td>
                <Td className="text-right">{canEdit && <Button variant="ghost" onClick={() => setEditing(p)}>{tc("edit")}</Button>}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {editing && <PartnerDialog partner={editing === "new" ? null : editing} onClose={() => setEditing(null)}
                                 onSaved={() => { setEditing(null); qc.invalidateQueries({ queryKey: ["partners"] }); }} />}
    </div>
  );
}

function PartnerDialog({ partner, onClose, onSaved }: { partner: Partner | null; onClose: () => void; onSaved: () => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const [f, setF] = useState({
    code: partner?.code ?? "", name: partner?.name ?? "", type: partner?.type ?? "SUPPLIER", taxCode: partner?.taxCode ?? "",
    phone: partner?.phone ?? "", email: partner?.email ?? "", address: partner?.address ?? "", isActive: partner?.isActive ?? true,
  });
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(partner ? partner.ownerId ?? null : selectedOwner);
  const [error, setError] = useState<string | null>(null);
  const save = async () => {
    setError(null);
    // Carriers serve every client; suppliers and customers belong to one
    const body = { ...f, ownerId: f.type === "CARRIER" ? null : ownerId, taxCode: f.taxCode || null, phone: f.phone || null, email: f.email || null, address: f.address || null };
    try {
      await api(partner ? `/partners/${partner.id}` : "/partners", { method: partner ? "PUT" : "POST", body: JSON.stringify(body) });
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  return (
    <Modal title={partner ? partner.name : tm("newPartner")} onClose={onClose} wide>
      <div className="grid grid-cols-2 gap-3">
        {f.type !== "CARRIER" && <OwnerField value={ownerId} onChange={setOwnerId} className="col-span-2" />}
        <Field label={tm("code")}><input className={inputClass} value={f.code} onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} /></Field>
        <Field label={tm("type")}>
          <select className={inputClass} value={f.type} onChange={(e) => setF({ ...f, type: e.target.value as Partner["type"] })}>
            {TYPES.map((x) => <option key={x} value={x}>{label(x)}</option>)}
          </select>
        </Field>
        <Field label={tm("name")} className="col-span-2"><input className={inputClass} value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
        <Field label={tm("taxCode")}><input className={inputClass} value={f.taxCode} onChange={(e) => setF({ ...f, taxCode: e.target.value })} /></Field>
        <Field label={tm("phone")}><input className={inputClass} value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></Field>
        <Field label="Email" className="col-span-2"><input className={inputClass} type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></Field>
        <Field label={tm("address")} className="col-span-2"><textarea className={inputClass} rows={2} value={f.address} onChange={(e) => setF({ ...f, address: e.target.value })} /></Field>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} />{tm("active")}</label>
      </div>
      <div className="mt-4"><ErrorText>{error}</ErrorText></div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={!f.code.trim() || !f.name.trim()} onClick={save}>{tc("save")}</Button>
      </div>
    </Modal>
  );
}
