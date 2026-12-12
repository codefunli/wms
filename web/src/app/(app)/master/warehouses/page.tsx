"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button, Card, ErrorText, Field, Modal, Td, Th, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import type { Warehouse, Zone } from "@/lib/types";

const ZONE_TYPES = ["RECEIVING", "STORAGE", "PICKING", "STAGING", "SHIPPING", "QUARANTINE", "DAMAGE"] as const;

type Editing = { kind: "warehouse"; item: Warehouse | null } | { kind: "zone"; item: Zone | null };

/** Warehouses and their zones (MD-05). */
export default function WarehousesPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const [selected, setSelected] = useState<number | null>(null);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [deleting, setDeleting] = useState<Zone | null>(null);
  const [error, setError] = useState<string | null>(null);

  const { data: warehouses } = useQuery({ queryKey: ["warehouses"], queryFn: () => api<Warehouse[]>("/warehouses") });
  const current = warehouses?.find((w) => w.id === selected) ?? warehouses?.[0];
  const { data: zones } = useQuery({
    queryKey: ["zones", current?.id],
    enabled: !!current,
    queryFn: () => api<Zone[]>(`/warehouses/${current!.id}/zones`),
  });
  const refresh = () => { qc.invalidateQueries({ queryKey: ["warehouses"] }); qc.invalidateQueries({ queryKey: ["zones"] }); };

  const removeZone = async () => {
    if (!deleting) return;
    setError(null);
    try {
      await api(`/warehouses/${deleting.warehouseId}/zones/${deleting.id}`, { method: "DELETE" });
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
    setDeleting(null);
  };

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{tm("warehouses")}</h1>
        <Button variant="primary" onClick={() => setEditing({ kind: "warehouse", item: null })}>{tm("newWarehouse")}</Button>
      </div>
      <ErrorText>{error}</ErrorText>
      <div className="mt-2 grid gap-4 lg:grid-cols-[minmax(0,2fr)_minmax(0,3fr)]">
        <Card className="overflow-hidden">
          <table className="w-full text-sm">
            <thead className="bg-slate-50"><tr><Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th /></tr></thead>
            <tbody>
              {warehouses?.map((w) => (
                <tr key={w.id} onClick={() => setSelected(w.id)}
                    className={`cursor-pointer border-t border-slate-100 align-top ${current?.id === w.id ? "bg-sky-50" : "hover:bg-slate-50"} ${w.isActive ? "" : "text-slate-400"}`}>
                  <Td mono>{w.code}</Td>
                  <Td>
                    <div>{w.name}{!w.isActive && <span className="ml-2 text-xs">({tm("inactive")})</span>}</div>
                    {w.address && <div className="text-xs text-slate-500">{w.address}</div>}
                  </Td>
                  <Td className="text-right"><Button variant="ghost" onClick={(e) => { e.stopPropagation(); setEditing({ kind: "warehouse", item: w }); }}>{tc("edit")}</Button></Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
        {current && (
          <Card className="overflow-hidden">
            <div className="flex items-center justify-between border-b border-slate-100 px-3 py-2">
              <h2 className="font-medium">{tm("zonesOf", { name: current.name })}</h2>
              <Button onClick={() => setEditing({ kind: "zone", item: null })}>+ {tm("newZone")}</Button>
            </div>
            <table className="w-full text-sm">
              <thead className="bg-slate-50"><tr><Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th>{tm("zoneType")}</Th><Th /></tr></thead>
              <tbody>
                {zones?.length === 0 && <tr><td colSpan={4} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
                {zones?.map((z) => (
                  <tr key={z.id} className="border-t border-slate-100">
                    <Td mono>{z.code}</Td>
                    <Td>{z.name ?? "—"}</Td>
                    <Td>{tm(`zoneTypes.${z.zoneType}`)}</Td>
                    <Td className="whitespace-nowrap text-right">
                      <Button variant="ghost" onClick={() => setEditing({ kind: "zone", item: z })}>{tc("edit")}</Button>
                      <Button variant="ghost" onClick={() => setDeleting(z)}>{tc("delete")}</Button>
                    </Td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        )}
      </div>

      {editing && <WarehouseDialog editing={editing} warehouseId={current?.id} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); refresh(); }} />}
      {deleting && (
        <Modal title={tc("delete")} onClose={() => setDeleting(null)}>
          <p className="mb-4 text-sm">{tm("confirmDelete", { name: deleting.code })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setDeleting(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={removeZone}>{tc("delete")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function WarehouseDialog({ editing, warehouseId, onClose, onSaved }: { editing: Editing; warehouseId?: number; onClose: () => void; onSaved: () => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const w = editing.kind === "warehouse" ? editing.item : null;
  const z = editing.kind === "zone" ? editing.item : null;
  const [code, setCode] = useState(w?.code ?? z?.code ?? "");
  const [name, setName] = useState(w?.name ?? z?.name ?? "");
  const [address, setAddress] = useState(w?.address ?? "");
  const [isActive, setActive] = useState(w?.isActive ?? true);
  const [zoneType, setZoneType] = useState(z?.zoneType ?? "STORAGE");
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    setError(null);
    try {
      if (editing.kind === "warehouse") {
        await api(w ? `/warehouses/${w.id}` : "/warehouses", { method: w ? "PUT" : "POST", body: JSON.stringify({ code, name, address: address || null, isActive }) });
      } else {
        const base = `/warehouses/${warehouseId}/zones`;
        await api(z ? `${base}/${z.id}` : base, { method: z ? "PUT" : "POST", body: JSON.stringify({ code, name: name || null, zoneType }) });
      }
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };

  const title = editing.kind === "warehouse" ? (w ? w.name : tm("newWarehouse")) : (z ? z.code : tm("newZone"));
  return (
    <Modal title={title} onClose={onClose}>
      <div className="space-y-3">
        <Field label={tm("code")}><input className={inputClass} value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} /></Field>
        <Field label={tm("name")}><input className={inputClass} value={name} onChange={(e) => setName(e.target.value)} /></Field>
        {editing.kind === "warehouse" ? (
          <>
            <Field label={tm("address")}><textarea className={inputClass} rows={2} value={address} onChange={(e) => setAddress(e.target.value)} /></Field>
            <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={isActive} onChange={(e) => setActive(e.target.checked)} />{tm("active")}</label>
          </>
        ) : (
          <Field label={tm("zoneType")}>
            <select className={inputClass} value={zoneType} onChange={(e) => setZoneType(e.target.value)}>
              {ZONE_TYPES.map((x) => <option key={x} value={x}>{tm(`zoneTypes.${x}`)}</option>)}
            </select>
            <p className="mt-1 text-xs text-slate-500">{tm(`zoneTypeHelp.${zoneType}`)}</p>
          </Field>
        )}
        <ErrorText>{error}</ErrorText>
      </div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={!code.trim() || (editing.kind === "warehouse" && !name.trim())} onClick={save}>{tc("save")}</Button>
      </div>
    </Modal>
  );
}
