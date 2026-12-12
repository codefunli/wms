"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { ImportDialog } from "@/components/master/import-dialog";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, download, errorText, openPdf, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { Location, Zone } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const inlineInput = inputClass.replace("w-full ", "");
const TYPES = ["BIN", "PALLET", "FLOOR", "DOCK"] as const;

/** Locations of the working warehouse (MD-05, MD-07): list, edit, generate by range, block, labels, Excel import. */
export default function LocationsPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const canEdit = getUser()?.permissions.includes("WAREHOUSE_MANAGE") ?? false;
  const [q, setQ] = useState("");
  const [filter, setFilter] = useState({ q: "", zoneId: "", status: "" });
  const [page, setPage] = useState(0);
  const [picked, setPicked] = useState<Set<number>>(new Set());
  const [editing, setEditing] = useState<Location | "new" | null>(null);
  const [bulk, setBulk] = useState(false);
  const [importing, setImporting] = useState(false);
  const [deleting, setDeleting] = useState<Location | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  const { data: zones } = useQuery({
    queryKey: ["zones", warehouseId], enabled: !!warehouseId,
    queryFn: () => api<Zone[]>(`/warehouses/${warehouseId}/zones`),
  });
  const { data } = useQuery({
    queryKey: ["locations", warehouseId, filter, page], enabled: !!warehouseId,
    queryFn: () => api<PageResponse<Location>>(`/locations?${new URLSearchParams({ warehouseId: String(warehouseId), ...filter, page: String(page), size: "50" })}`),
  });
  const zoneCode = (id: number) => zones?.find((z) => z.id === id)?.code ?? "";
  const refresh = () => qc.invalidateQueries({ queryKey: ["locations"] });
  const rows = data?.content ?? [];
  const allPicked = rows.length > 0 && rows.every((l) => picked.has(l.id));

  const run = async (fn: () => Promise<unknown>) => {
    setError(null);
    setNotice(null);
    try {
      await fn();
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  const toggle = (id: number) => { const s = new Set(picked); if (s.has(id)) s.delete(id); else s.add(id); setPicked(s); };
  const labels = (format: "pdf" | "zpl") => run(async () => {
    const path = `/locations/labels?${new URLSearchParams({ ids: [...picked].join(","), format })}`;
    if (format === "pdf") await openPdf(path);
    else await download(path, "locations.zpl");
  });

  if (!warehouseId) return <p className="text-sm text-slate-500">{tm("pickWarehouse")}</p>;
  return (
    <div>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-2xl font-semibold">{tm("locations")}</h1>
        {canEdit && (
          <div className="flex gap-2">
            <Button onClick={() => setImporting(true)}>{tm("importExcel")}</Button>
            <Button onClick={() => setBulk(true)}>{tm("generate")}</Button>
            <Button variant="primary" onClick={() => setEditing("new")}>{tm("newLocation")}</Button>
          </div>
        )}
      </div>
      <form className="mb-3 flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter({ ...filter, q }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={tm("searchLocations")} className={`${inlineInput} w-56`} />
        <select className={`${inlineInput} w-48`} value={filter.zoneId} onChange={(e) => { setPage(0); setFilter({ ...filter, zoneId: e.target.value }); }}>
          <option value="">{tm("anyZone")}</option>
          {zones?.map((z) => <option key={z.id} value={z.id}>{z.code}{z.name ? ` · ${z.name}` : ""}</option>)}
        </select>
        <select className={`${inlineInput} w-40`} value={filter.status} onChange={(e) => { setPage(0); setFilter({ ...filter, status: e.target.value }); }}>
          <option value="">{tc("all")}</option>
          <option value="AVAILABLE">{label("AVAILABLE")}</option>
          <option value="BLOCKED">{label("BLOCKED")}</option>
        </select>
        <Button type="submit">{tc("search")}</Button>
      </form>
      {picked.size > 0 && (
        <div className="mb-3 flex items-center gap-2 rounded-md bg-slate-100 px-3 py-2 text-sm">
          <span>{tm("selected", { count: picked.size })}</span>
          <Button onClick={() => labels("pdf")}>{tm("printLabels")}</Button>
          <Button onClick={() => labels("zpl")}>ZPL</Button>
          <Button variant="ghost" onClick={() => setPicked(new Set())}>{tm("clearSelection")}</Button>
        </div>
      )}
      <ErrorText>{error}</ErrorText>
      {notice && <p className="mb-2 rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{notice}</p>}

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>
              <th className="w-8 px-3"><input type="checkbox" aria-label={tm("selectAll")} checked={allPicked}
                     onChange={() => { const s = new Set(picked); rows.forEach((l) => (allPicked ? s.delete(l.id) : s.add(l.id))); setPicked(s); }} /></th>
              <Th>{tm("code")}</Th><Th>{tm("zone")}</Th><Th>{tm("locationType")}</Th><Th right>{tm("maxWeightKg")}</Th>
              <Th right>{tm("maxVolumeM3")}</Th><Th right>{tm("pickSequence")}</Th><Th>{tm("status")}</Th><Th />
            </tr>
          </thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={9} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
            {rows.map((l) => (
              <tr key={l.id} className="border-t border-slate-100">
                <td className="px-3"><input type="checkbox" aria-label={l.code} checked={picked.has(l.id)} onChange={() => toggle(l.id)} /></td>
                <Td mono className="whitespace-nowrap">{l.code}</Td>
                <Td mono>{zoneCode(l.zoneId)}</Td>
                <Td>{label(l.locationType)}</Td>
                <Td right>{l.maxWeightKg ?? "—"}</Td>
                <Td right>{l.maxVolumeM3 ?? "—"}</Td>
                <Td right>{l.pickSequence ?? "—"}</Td>
                <Td><StatusBadge value={l.status} /></Td>
                <Td className="whitespace-nowrap text-right">
                  {canEdit && (
                    <>
                      <Button variant="ghost" onClick={() => setEditing(l)}>{tc("edit")}</Button>
                      {l.status === "AVAILABLE"
                        ? <Button variant="ghost" onClick={() => run(() => api(`/locations/${l.id}/block`, { method: "POST" }))}>{tm("block")}</Button>
                        : <Button variant="ghost" onClick={() => run(() => api(`/locations/${l.id}/unblock`, { method: "POST" }))}>{tm("unblock")}</Button>}
                      <Button variant="ghost" onClick={() => setDeleting(l)}>{tc("delete")}</Button>
                    </>
                  )}
                </Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}

      {editing && <LocationDialog location={editing === "new" ? null : editing} warehouseId={warehouseId} zones={zones ?? []}
                                  onClose={() => setEditing(null)} onSaved={() => { setEditing(null); refresh(); }} />}
      {bulk && <BulkDialog warehouseId={warehouseId} zones={zones ?? []} onClose={() => setBulk(false)}
                           onDone={(created, skipped) => { setBulk(false); setNotice(tm("generated", { created, skipped })); refresh(); }} />}
      {importing && <ImportDialog title={tm("importLocations")} endpoint="/locations/import" template="/locations/import/template"
                                  templateName="locations-template.xlsx" params={{ warehouseId: String(warehouseId) }}
                                  onClose={() => setImporting(false)} onDone={refresh} />}
      {deleting && (
        <Modal title={tc("delete")} onClose={() => setDeleting(null)}>
          <p className="mb-4 text-sm">{tm("confirmDelete", { name: deleting.code })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setDeleting(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={() => { const l = deleting; setDeleting(null); run(() => api(`/locations/${l.id}`, { method: "DELETE" })); }}>{tc("delete")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function LocationDialog({ location, warehouseId, zones, onClose, onSaved }: {
  location: Location | null; warehouseId: number; zones: Zone[]; onClose: () => void; onSaved: () => void;
}) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const s = (v?: string | number | null) => (v == null ? "" : String(v));
  const [f, setF] = useState({
    code: s(location?.code), zoneId: s(location?.zoneId ?? zones[0]?.id), aisle: s(location?.aisle), rack: s(location?.rack),
    level: s(location?.level), bin: s(location?.bin), locationType: location?.locationType ?? "BIN",
    maxWeightKg: s(location?.maxWeightKg), maxVolumeM3: s(location?.maxVolumeM3), pickSequence: s(location?.pickSequence),
  });
  const [error, setError] = useState<string | null>(null);
  const n = (v: string) => (v.trim() === "" ? null : Number(v.replace(",", ".")));
  const save = async () => {
    setError(null);
    const body = {
      ...f, warehouseId, zoneId: Number(f.zoneId), aisle: f.aisle || null, rack: f.rack || null, level: f.level || null, bin: f.bin || null,
      maxWeightKg: n(f.maxWeightKg), maxVolumeM3: n(f.maxVolumeM3), pickSequence: n(f.pickSequence),
    };
    try {
      await api(location ? `/locations/${location.id}` : "/locations", { method: location ? "PUT" : "POST", body: JSON.stringify(body) });
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  const input = (k: keyof typeof f, lbl: string, upper = false) => (
    <Field label={lbl}><input className={inputClass} value={f[k]} onChange={(e) => setF({ ...f, [k]: upper ? e.target.value.toUpperCase() : e.target.value })} /></Field>
  );
  return (
    <Modal title={location ? location.code : tm("newLocation")} onClose={onClose} wide>
      <div className="grid grid-cols-2 gap-3">
        {input("code", tm("code"), true)}
        <Field label={tm("zone")}>
          <select className={inputClass} value={f.zoneId} onChange={(e) => setF({ ...f, zoneId: e.target.value })}>
            {zones.map((z) => <option key={z.id} value={z.id}>{z.code}{z.name ? ` · ${z.name}` : ""}</option>)}
          </select>
        </Field>
        <div className="col-span-2 grid grid-cols-4 gap-3">
          {input("aisle", tm("aisle"), true)}{input("rack", tm("rack"))}{input("level", tm("level"))}{input("bin", tm("bin"))}
        </div>
        <Field label={tm("locationType")}>
          <select className={inputClass} value={f.locationType} onChange={(e) => setF({ ...f, locationType: e.target.value })}>
            {TYPES.map((x) => <option key={x} value={x}>{label(x)}</option>)}
          </select>
        </Field>
        {input("pickSequence", tm("pickSequence"))}
        {input("maxWeightKg", tm("maxWeightKg"))}
        {input("maxVolumeM3", tm("maxVolumeM3"))}
      </div>
      <div className="mt-4"><ErrorText>{error}</ErrorText></div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={!f.code.trim() || !f.zoneId} onClick={save}>{tc("save")}</Button>
      </div>
    </Modal>
  );
}

function BulkDialog({ warehouseId, zones, onClose, onDone }: { warehouseId: number; zones: Zone[]; onClose: () => void; onDone: (created: number, skipped: number) => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const [f, setF] = useState({ zoneId: String(zones.find((z) => z.zoneType === "STORAGE")?.id ?? zones[0]?.id ?? ""), aisleFrom: "A", aisleTo: "A",
    rackFrom: "1", rackTo: "10", levelFrom: "1", levelTo: "4", binFrom: "1", binTo: "1", locationType: "BIN" });
  const [error, setError] = useState<string | null>(null);
  const len = (a: string, b: string) => Math.abs(Number(b) - Number(a)) + 1;
  const aisles = Math.abs((f.aisleTo.charCodeAt(0) || 65) - (f.aisleFrom.charCodeAt(0) || 65)) + 1;
  const total = aisles * len(f.rackFrom, f.rackTo) * len(f.levelFrom, f.levelTo) * len(f.binFrom, f.binTo);
  const pad = (v: string) => String(Number(v) || 0).padStart(2, "0");
  const save = async () => {
    setError(null);
    try {
      const res = await api<{ created: number; skipped: number }>("/locations/bulk", { method: "POST", body: JSON.stringify({
        warehouseId, zoneId: Number(f.zoneId), aisleFrom: f.aisleFrom, aisleTo: f.aisleTo, locationType: f.locationType,
        rackFrom: Number(f.rackFrom), rackTo: Number(f.rackTo), levelFrom: Number(f.levelFrom), levelTo: Number(f.levelTo),
        binFrom: Number(f.binFrom), binTo: Number(f.binTo),
      }) });
      onDone(res.created, res.skipped);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };
  const range = (from: keyof typeof f, to: keyof typeof f, lbl: string, upper = false) => (
    <Field label={lbl}>
      <div className="flex items-center gap-1">
        <input className={inputClass} value={f[from]} maxLength={upper ? 1 : 2} onChange={(e) => setF({ ...f, [from]: upper ? e.target.value.toUpperCase() : e.target.value })} />
        <span className="text-slate-400">–</span>
        <input className={inputClass} value={f[to]} maxLength={upper ? 1 : 2} onChange={(e) => setF({ ...f, [to]: upper ? e.target.value.toUpperCase() : e.target.value })} />
      </div>
    </Field>
  );
  return (
    <Modal title={tm("generate")} onClose={onClose} wide>
      <div className="grid grid-cols-2 gap-3">
        <Field label={tm("zone")}>
          <select className={inputClass} value={f.zoneId} onChange={(e) => setF({ ...f, zoneId: e.target.value })}>
            {zones.map((z) => <option key={z.id} value={z.id}>{z.code}{z.name ? ` · ${z.name}` : ""}</option>)}
          </select>
        </Field>
        <Field label={tm("locationType")}>
          <select className={inputClass} value={f.locationType} onChange={(e) => setF({ ...f, locationType: e.target.value })}>
            {TYPES.map((x) => <option key={x} value={x}>{label(x)}</option>)}
          </select>
        </Field>
        {range("aisleFrom", "aisleTo", tm("aisle"), true)}
        {range("rackFrom", "rackTo", tm("rack"))}
        {range("levelFrom", "levelTo", tm("level"))}
        {range("binFrom", "binTo", tm("bin"))}
      </div>
      <p className="mt-4 rounded-md bg-slate-50 px-3 py-2 text-sm text-slate-700">
        {tm("generatePreview", { count: total, first: `${f.aisleFrom}-${pad(f.rackFrom)}-${pad(f.levelFrom)}-${pad(f.binFrom)}`, last: `${f.aisleTo}-${pad(f.rackTo)}-${pad(f.levelTo)}-${pad(f.binTo)}` })}
      </p>
      <div className="mt-3"><ErrorText>{error}</ErrorText></div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={!f.zoneId || !/^[A-Z]$/.test(f.aisleFrom) || !/^[A-Z]$/.test(f.aisleTo) || total > 5000} onClick={save}>{tm("generate")}</Button>
      </div>
    </Modal>
  );
}
