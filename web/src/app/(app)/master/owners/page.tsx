"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button, Card, ErrorText, Field, Modal, Td, Th, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { type Owner, useOwners } from "@/lib/owner";
import { getUser } from "@/lib/session";

/** Clients (stock owners) of a 3PL warehouse: each has its own products, partners, documents and settings. */
export default function OwnersPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("MASTER_EDIT") ?? false;
  const { data, error } = useOwners();
  const [editing, setEditing] = useState<Owner | "new" | null>(null);

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <div>
          <h1 className="text-2xl font-semibold">{tm("owners")}</h1>
          <p className="text-sm text-slate-500">{tm("ownersHint")}</p>
        </div>
        {canEdit && <Button variant="primary" onClick={() => setEditing("new")}>{tm("newOwner")}</Button>}
      </div>
      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th>{tm("taxCode")}</Th><Th>{tm("contact")}</Th><Th>{tm("address")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.length === 0 && <tr><td colSpan={6} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
            {data?.map((o) => (
              <tr key={o.id} className={`border-t border-slate-100 align-top ${o.isActive ? "" : "text-slate-400"}`}>
                <Td mono>{o.code}</Td>
                <Td>{o.name}{!o.isActive && <span className="ml-2 text-xs">({tm("inactive")})</span>}</Td>
                <Td mono>{o.taxCode ?? "—"}</Td>
                <Td>{[o.phone, o.email].filter(Boolean).join(" · ") || "—"}</Td>
                <Td className="max-w-xs text-slate-600">{o.address ?? "—"}</Td>
                <Td className="text-right">{canEdit && <Button variant="ghost" onClick={() => setEditing(o)}>{tc("edit")}</Button>}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {editing && <OwnerDialog owner={editing === "new" ? null : editing} onClose={() => setEditing(null)}
                               onSaved={() => { setEditing(null); qc.invalidateQueries({ queryKey: ["owners"] }); }} />}
    </div>
  );
}

function OwnerDialog({ owner, onClose, onSaved }: { owner: Owner | null; onClose: () => void; onSaved: () => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const [f, setF] = useState({
    code: owner?.code ?? "", name: owner?.name ?? "", taxCode: owner?.taxCode ?? "", phone: owner?.phone ?? "",
    email: owner?.email ?? "", address: owner?.address ?? "", note: owner?.note ?? "", isActive: owner?.isActive ?? true,
  });
  const [error, setError] = useState<string | null>(null);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const save = async () => {
    setError(null);
    const body = {
      ...f, taxCode: f.taxCode || null, phone: f.phone || null, email: f.email || null, address: f.address || null,
      note: f.note || null, version: owner?.version,
    };
    try {
      await api(owner ? `/owners/${owner.id}` : "/owners", { method: owner ? "PUT" : "POST", body: JSON.stringify(body) });
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  const remove = async () => {
    setError(null);
    try {
      await api(`/owners/${owner!.id}`, { method: "DELETE" });
      onSaved();
    } catch (e) {
      setConfirmDelete(false);
      setError(errorText(e, tc("error")));
    }
  };
  return (
    <Modal title={owner ? owner.name : tm("newOwner")} onClose={onClose} wide>
      <div className="grid grid-cols-2 gap-3">
        <Field label={tm("code")}>
          <input className={inputClass} value={f.code} disabled={!!owner} title={owner ? tm("ownerCodeFixed") : undefined}
                 onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} />
        </Field>
        <Field label={tm("taxCode")}><input className={inputClass} value={f.taxCode} onChange={(e) => setF({ ...f, taxCode: e.target.value })} /></Field>
        <Field label={tm("name")} className="col-span-2"><input className={inputClass} value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
        <Field label={tm("phone")}><input className={inputClass} value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></Field>
        <Field label="Email"><input className={inputClass} type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></Field>
        <Field label={tm("address")} className="col-span-2"><textarea className={inputClass} rows={2} value={f.address} onChange={(e) => setF({ ...f, address: e.target.value })} /></Field>
        <Field label={tm("note")} className="col-span-2"><textarea className={inputClass} rows={2} value={f.note} onChange={(e) => setF({ ...f, note: e.target.value })} /></Field>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={f.isActive} onChange={(e) => setF({ ...f, isActive: e.target.checked })} />{tm("active")}</label>
      </div>
      <div className="mt-4"><ErrorText>{error}</ErrorText></div>
      <div className="mt-4 flex items-center justify-between gap-2">
        <div>
          {owner && !confirmDelete && <Button variant="ghost" onClick={() => setConfirmDelete(true)}>{tc("delete")}</Button>}
          {owner && confirmDelete && (
            <span className="flex items-center gap-2 text-sm text-red-700">
              {tm("deleteOwnerConfirm")}
              <Button variant="danger" onClick={remove}>{tc("delete")}</Button>
              <Button variant="ghost" onClick={() => setConfirmDelete(false)}>{tc("cancel")}</Button>
            </span>
          )}
        </div>
        <div className="flex gap-2">
          <Button onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" disabled={!f.code.trim() || !f.name.trim()} onClick={save}>{tc("save")}</Button>
        </div>
      </div>
    </Modal>
  );
}
