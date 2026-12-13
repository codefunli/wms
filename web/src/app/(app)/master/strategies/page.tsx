"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { ProductPicker, type Partner, type Product } from "@/components/inbound/order-form";
import { Button, Card, ErrorText, Field, inputClass, Modal, Tabs, Td, Th } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { AllocationPreview, AllocationRule, PickFace, PutawayRule, PutawaySimulation } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

type Zone = { id: number; code: string; name?: string; zoneType: string };
type Category = { id: number; code: string; name: string };
type Tab = "putaway" | "allocation" | "faces";
type Form = Record<string, string | boolean>;

const PUTAWAY_METHODS = ["FIXED_LOCATION", "CONSOLIDATE", "EMPTY_LOCATION", "NEXT_AVAILABLE", "ABC_SLOTTING"];
const STOCK_STATUSES = ["AVAILABLE", "QUARANTINE", "HOLD", "DAMAGED"];
const ROTATIONS = ["FEFO", "FIFO", "LIFO"];
const LOCATION_ORDERS = ["PICK_FACE_FIRST", "FEWEST_PICKS", "CLEAN_UP", "WALK_PATH"];
const ORDER_TYPES = ["SALES", "TRANSFER", "RETURN_TO_VENDOR"];

/** Empty strings become null, numeric fields become numbers, tri-state selects become booleans. */
function payload(f: Form, numbers: string[], tri: string[]): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(f)) {
    if (typeof v === "boolean") out[k] = v;
    else if (v === "") out[k] = null;
    else if (tri.includes(k)) out[k] = v === "true";
    else if (numbers.includes(k)) out[k] = Number(v);
    else out[k] = v;
  }
  return out;
}

const str = (v: unknown) => (v == null ? "" : String(v));

/** Putaway and allocation strategies, fixed pick locations and rule simulators (design doc 8.4, 8.5). */
export default function StrategiesPage() {
  const t = useTranslations("strategy");
  const [tab, setTab] = useState<Tab>("putaway");
  return (
    <div>
      <h1 className="mb-2 text-2xl font-semibold">{t("title")}</h1>
      <p className="mb-4 max-w-4xl text-sm text-slate-500">{t("explain")}</p>
      <Tabs<Tab> value={tab} onChange={setTab} tabs={[
        { key: "putaway", label: t("tabPutaway") },
        { key: "allocation", label: t("tabAllocation") },
        { key: "faces", label: t("tabFaces") },
      ]} />
      <div className="mt-4">
        {tab === "putaway" && <PutawayTab />}
        {tab === "allocation" && <AllocationTab />}
        {tab === "faces" && <FacesTab />}
      </div>
    </div>
  );
}

function useLookups() {
  const warehouseId = useWarehouseId();
  const zones = useQuery({
    queryKey: ["zones", warehouseId],
    enabled: warehouseId != null,
    queryFn: () => api<Zone[]>(`/warehouses/${warehouseId}/zones`),
  });
  const categories = useQuery({ queryKey: ["categories"], queryFn: () => api<Category[]>("/categories") });
  return { warehouseId, zones: zones.data ?? [], categories: categories.data ?? [] };
}

function Select({ value, onChange, options, any }: { value: string; onChange: (v: string) => void; options: { value: string; label: string }[]; any?: string }) {
  return (
    <select className={inputClass} value={value} onChange={(e) => onChange(e.target.value)}>
      {any != null && <option value="">{any}</option>}
      {options.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}
    </select>
  );
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return (
    <fieldset className="mb-3 rounded-md border border-slate-200 p-3">
      <legend className="px-1 text-xs font-semibold uppercase tracking-wide text-slate-500">{title}</legend>
      <div className="grid grid-cols-2 gap-3">{children}</div>
    </fieldset>
  );
}

function Pill({ children, muted = false }: { children: ReactNode; muted?: boolean }) {
  return <span className={`mr-1 inline-block rounded px-1.5 py-0.5 text-xs ${muted ? "bg-slate-100 text-slate-500" : "bg-sky-50 text-sky-800"}`}>{children}</span>;
}

/** Shared table + edit dialog for both rule kinds. */
function useRuleEditor(path: string, queryKey: string, toForm: (r?: { [k: string]: unknown }) => Form, numbers: string[], tri: string[]) {
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const [form, setForm] = useState<Form | null>(null);
  const [editing, setEditing] = useState<{ id: number; version: number } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function open(r?: { id: number; version: number }) {
    setError(null);
    setEditing(r ? { id: r.id, version: r.version } : null);
    setForm(toForm(r as { [k: string]: unknown } | undefined));
  }
  async function save() {
    if (!form) return;
    setBusy(true);
    setError(null);
    try {
      const body = { ...payload(form, numbers, tri), warehouseId, version: editing?.version };
      await api(editing ? `${path}/${editing.id}` : path, { method: editing ? "PUT" : "POST", body: JSON.stringify(body) });
      setForm(null);
      await qc.invalidateQueries({ queryKey: [queryKey] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }
  async function remove(r: { id: number; version: number }, confirmText: string) {
    if (!window.confirm(confirmText)) return;
    setError(null);
    try {
      await api(`${path}/${r.id}?version=${r.version}`, { method: "DELETE" });
      await qc.invalidateQueries({ queryKey: [queryKey] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  const set = (k: string) => (v: string | boolean) => setForm((f) => (f ? { ...f, [k]: v } : f));
  return { warehouseId, form, editing, error, busy, open, save, remove, set, close: () => setForm(null) };
}

// ---------- putaway

function PutawayTab() {
  const t = useTranslations("strategy");
  const label = useEnumLabel();
  const { zones, categories } = useLookups();
  const canEdit = getUser()?.permissions.includes("WAREHOUSE_MANAGE");
  const [product, setProduct] = useState<Product | undefined>();
  const ed = useRuleEditor("/putaway-rules", "putawayRules", (r) => ({
    seq: str(r?.seq ?? 10), name: str(r?.name), productId: str(r?.productId), categoryId: str(r?.categoryId), abcClass: str(r?.abcClass),
    stockStatus: str(r?.stockStatus), targetZoneId: str(r?.targetZoneId), method: str(r?.method ?? "CONSOLIDATE"),
    maxFillPercent: str(r?.maxFillPercent), allowMixedProducts: str(r?.allowMixedProducts), allowMixedLots: str(r?.allowMixedLots),
    active: r ? Boolean(r.active) : true,
  }), ["seq", "productId", "categoryId", "targetZoneId", "maxFillPercent"], ["allowMixedProducts", "allowMixedLots"]);
  const { data } = useQuery({
    queryKey: ["putawayRules", ed.warehouseId],
    enabled: ed.warehouseId != null,
    queryFn: () => api<PutawayRule[]>(`/putaway-rules?warehouseId=${ed.warehouseId}`),
  });
  const triOptions = [{ value: "true", label: t("yes") }, { value: "false", label: t("no") }];
  const f = ed.form;

  function edit(r?: PutawayRule) {
    setProduct(r?.productId ? { id: r.productId, sku: r.sku ?? "", name: "" } as Product : undefined);
    ed.open(r);
  }

  return (
    <div className="grid gap-4 xl:grid-cols-[1fr_380px]">
      <div>
        <div className="mb-2 flex items-center justify-between">
          <p className="text-xs text-slate-500">{t("defaultPutaway")}</p>
          {canEdit && <Button variant="primary" onClick={() => edit()}>{t("add")}</Button>}
        </div>
        <ErrorText>{!f ? ed.error : null}</ErrorText>
        <Card className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500">
              <tr><Th right>{t("seq")}</Th><Th>{t("name")}</Th><Th>{t("conditions")}</Th><Th>{t("action")}</Th><Th>{t("options")}</Th><Th /></tr>
            </thead>
            <tbody>
              {data?.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
              {data?.map((r) => (
                <tr key={r.id} className={`border-t border-slate-100 ${r.active ? "" : "opacity-50"}`}>
                  <Td right>{r.seq}</Td>
                  <Td>{r.name}{!r.active && <> <Pill muted>{t("inactive")}</Pill></>}</Td>
                  <Td>
                    {r.sku && <Pill>{r.sku}</Pill>}
                    {r.categoryName && <Pill>{r.categoryName}</Pill>}
                    {r.abcClass && <Pill>ABC {r.abcClass}</Pill>}
                    {r.stockStatus && <Pill>{label(r.stockStatus)}</Pill>}
                    {!r.sku && !r.categoryName && !r.abcClass && !r.stockStatus && <Pill muted>{t("any")}</Pill>}
                  </Td>
                  <Td>{label(r.method)}{r.targetZoneCode && <span className="text-slate-500"> → {r.targetZoneCode}</span>}</Td>
                  <Td>
                    {r.maxFillPercent != null && <Pill muted>≤ {r.maxFillPercent}%</Pill>}
                    {r.allowMixedProducts != null && <Pill muted>{t("mixedProducts")}: {r.allowMixedProducts ? t("yes") : t("no")}</Pill>}
                    {r.allowMixedLots != null && <Pill muted>{t("mixedLots")}: {r.allowMixedLots ? t("yes") : t("no")}</Pill>}
                  </Td>
                  <Td>
                    {canEdit && (
                      <div className="flex justify-end gap-2 text-xs">
                        <button className="text-sky-700 hover:underline" onClick={() => edit(r)}>{t("edit")}</button>
                        <button className="text-red-600 hover:underline" onClick={() => ed.remove(r, t("confirmDelete"))}>{t("remove")}</button>
                      </div>
                    )}
                  </Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      </div>
      <PutawaySimulator />

      {f && (
        <Modal wide title={ed.editing ? t("edit") : t("add")} onClose={ed.close}>
          <div className="mb-3 grid grid-cols-[100px_1fr] gap-3">
            <Field label={t("seq")}><input type="number" className={inputClass} value={str(f.seq)} onChange={(e) => ed.set("seq")(e.target.value)} /></Field>
            <Field label={t("name")}><input className={inputClass} value={str(f.name)} onChange={(e) => ed.set("name")(e.target.value)} /></Field>
          </div>
          <Section title={t("conditions")}>
            <Field label={t("product")}>
              <div className="flex gap-1">
                <div className="flex-1"><ProductPicker value={product} placeholder={t("any")} onChange={(p) => { setProduct(p); ed.set("productId")(String(p.id)); }} /></div>
                {product && <Button onClick={() => { setProduct(undefined); ed.set("productId")(""); }}>✕</Button>}
              </div>
            </Field>
            <Field label={t("category")}><Select any={t("any")} value={str(f.categoryId)} onChange={ed.set("categoryId")} options={categories.map((c) => ({ value: String(c.id), label: `${c.code} · ${c.name}` }))} /></Field>
            <Field label={t("abcClass")}><Select any={t("any")} value={str(f.abcClass)} onChange={ed.set("abcClass")} options={["A", "B", "C"].map((c) => ({ value: c, label: label(c) }))} /></Field>
            <Field label={t("stockStatus")}><Select any={t("any")} value={str(f.stockStatus)} onChange={ed.set("stockStatus")} options={STOCK_STATUSES.map((s) => ({ value: s, label: label(s) }))} /></Field>
          </Section>
          <Section title={t("action")}>
            <Field label={t("method")}><Select value={str(f.method)} onChange={ed.set("method")} options={PUTAWAY_METHODS.map((m) => ({ value: m, label: label(m) }))} /></Field>
            <Field label={t("targetZone")}><Select any={t("any")} value={str(f.targetZoneId)} onChange={ed.set("targetZoneId")} options={zones.filter((z) => !["RECEIVING", "STAGING", "SHIPPING"].includes(z.zoneType)).map((z) => ({ value: String(z.id), label: `${z.code} (${z.zoneType})` }))} /></Field>
          </Section>
          <Section title={t("options")}>
            <Field label={t("maxFill")}><input type="number" min={1} max={100} className={inputClass} value={str(f.maxFillPercent)} onChange={(e) => ed.set("maxFillPercent")(e.target.value)} /></Field>
            <div />
            <Field label={t("mixedProducts")}><Select any={t("inherit")} value={str(f.allowMixedProducts)} onChange={ed.set("allowMixedProducts")} options={triOptions} /></Field>
            <Field label={t("mixedLots")}><Select any={t("inherit")} value={str(f.allowMixedLots)} onChange={ed.set("allowMixedLots")} options={triOptions} /></Field>
          </Section>
          <label className="mb-3 flex items-center gap-2 text-sm"><input type="checkbox" checked={Boolean(f.active)} onChange={(e) => ed.set("active")(e.target.checked)} /> {t("active")}</label>
          <ErrorText>{ed.error}</ErrorText>
          <div className="mt-3 flex justify-end gap-2">
            <Button onClick={ed.close}>{t("cancel")}</Button>
            <Button variant="primary" disabled={ed.busy || !str(f.name).trim()} onClick={ed.save}>{t("save")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function PutawaySimulator() {
  const t = useTranslations("strategy");
  const tp = useTranslations("pda");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const [product, setProduct] = useState<Product | undefined>();
  const [qty, setQty] = useState("1");
  const [status, setStatus] = useState("AVAILABLE");
  const [result, setResult] = useState<PutawaySimulation | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function run() {
    if (!product) return;
    setError(null);
    try {
      setResult(await api<PutawaySimulation>(`/putaway-rules/simulate?${new URLSearchParams({ warehouseId: String(warehouseId), productId: String(product.id), qty, status })}`));
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <Card className="h-fit p-4">
      <h2 className="mb-3 font-semibold">{t("simulate")}</h2>
      <div className="space-y-3">
        <Field label={t("product")}><ProductPicker value={product} placeholder={t("simProduct")} onChange={setProduct} /></Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label={t("qty")}><input type="number" min={1} className={inputClass} value={qty} onChange={(e) => setQty(e.target.value)} /></Field>
          <Field label={t("stockStatus")}><Select value={status} onChange={setStatus} options={STOCK_STATUSES.map((s) => ({ value: s, label: label(s) }))} /></Field>
        </div>
        <Button variant="primary" disabled={!product || !(Number(qty) > 0)} onClick={run}>{t("run")}</Button>
      </div>
      <ErrorText>{error}</ErrorText>
      {result && (
        <div className="mt-4 space-y-3 text-sm">
          <div>
            <div className="mb-1 text-xs font-semibold uppercase text-slate-500">{t("matched")}</div>
            {result.matchedRules.length === 0 ? <p className="text-slate-500">{t("noRule")}</p> : (
              <ol className="list-inside list-decimal">{result.matchedRules.map((r) => <li key={r.id}>{r.name} <span className="text-slate-500">· {label(r.method)}</span></li>)}</ol>
            )}
          </div>
          <div>
            <div className="mb-1 text-xs font-semibold uppercase text-slate-500">{t("suggestions")}</div>
            {result.suggestions.length === 0 && <p className="text-slate-500">{t("noSuggestion")}</p>}
            <ul className="divide-y divide-slate-100">
              {result.suggestions.map((s, i) => (
                <li key={s.locationId} className="py-1.5">
                  <span className="mr-2 text-slate-400">{i + 1}.</span>
                  <span className="font-mono font-medium">{s.locationCode}</span>
                  <span className="ml-2 text-xs text-slate-500">{s.zoneType}</span>
                  <div className="ml-5 text-xs text-slate-500">{s.rule ?? t("defaultRule")} · {s.reasons.map((r) => tp(`reason.${r}`)).join(" · ")}</div>
                </li>
              ))}
            </ul>
          </div>
        </div>
      )}
    </Card>
  );
}

// ---------- allocation

function AllocationTab() {
  const t = useTranslations("strategy");
  const label = useEnumLabel();
  const { zones, categories } = useLookups();
  const canEdit = getUser()?.permissions.includes("WAREHOUSE_MANAGE");
  const [product, setProduct] = useState<Product | undefined>();
  const { data: customers } = useQuery({ queryKey: ["partners", "CUSTOMER"], queryFn: () => api<PageResponse<Partner>>("/partners?type=CUSTOMER&isActive=true&size=200") });
  const ed = useRuleEditor("/allocation-rules", "allocationRules", (r) => ({
    seq: str(r?.seq ?? 10), name: str(r?.name), customerId: str(r?.customerId), productId: str(r?.productId), categoryId: str(r?.categoryId),
    orderType: str(r?.orderType), rotation: str(r?.rotation ?? "FEFO"), locationOrder: str(r?.locationOrder ?? "PICK_FACE_FIRST"),
    sourceZoneId: str(r?.sourceZoneId), minShelfLifeDays: str(r?.minShelfLifeDays), minShelfLifePercent: str(r?.minShelfLifePercent),
    singleLot: r ? Boolean(r.singleLot) : false, active: r ? Boolean(r.active) : true,
  }), ["seq", "customerId", "productId", "categoryId", "sourceZoneId", "minShelfLifeDays", "minShelfLifePercent"], []);
  const { data } = useQuery({
    queryKey: ["allocationRules", ed.warehouseId],
    enabled: ed.warehouseId != null,
    queryFn: () => api<AllocationRule[]>(`/allocation-rules?warehouseId=${ed.warehouseId}`),
  });
  const f = ed.form;

  function edit(r?: AllocationRule) {
    setProduct(r?.productId ? { id: r.productId, sku: r.sku ?? "", name: "" } as Product : undefined);
    ed.open(r);
  }

  return (
    <div className="grid gap-4 xl:grid-cols-[1fr_420px]">
      <div>
        <div className="mb-2 flex items-center justify-between">
          <p className="text-xs text-slate-500">{t("defaultAllocation")}</p>
          {canEdit && <Button variant="primary" onClick={() => edit()}>{t("add")}</Button>}
        </div>
        <ErrorText>{!f ? ed.error : null}</ErrorText>
        <Card className="overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500">
              <tr><Th right>{t("seq")}</Th><Th>{t("name")}</Th><Th>{t("conditions")}</Th><Th>{t("action")}</Th><Th>{t("options")}</Th><Th /></tr>
            </thead>
            <tbody>
              {data?.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
              {data?.map((r) => (
                <tr key={r.id} className={`border-t border-slate-100 ${r.active ? "" : "opacity-50"}`}>
                  <Td right>{r.seq}</Td>
                  <Td>{r.name}{!r.active && <> <Pill muted>{t("inactive")}</Pill></>}</Td>
                  <Td>
                    {r.customerName && <Pill>{r.customerName}</Pill>}
                    {r.sku && <Pill>{r.sku}</Pill>}
                    {r.categoryName && <Pill>{r.categoryName}</Pill>}
                    {r.orderType && <Pill>{label(r.orderType)}</Pill>}
                    {!r.customerName && !r.sku && !r.categoryName && !r.orderType && <Pill muted>{t("any")}</Pill>}
                  </Td>
                  <Td>{r.rotation} · {label(r.locationOrder)}{r.sourceZoneCode && <span className="text-slate-500"> ← {r.sourceZoneCode}</span>}</Td>
                  <Td>
                    {r.minShelfLifeDays != null && <Pill muted>≥ {r.minShelfLifeDays}d</Pill>}
                    {r.minShelfLifePercent != null && <Pill muted>≥ {r.minShelfLifePercent}%</Pill>}
                    {r.singleLot && <Pill muted>{t("singleLot")}</Pill>}
                  </Td>
                  <Td>
                    {canEdit && (
                      <div className="flex justify-end gap-2 text-xs">
                        <button className="text-sky-700 hover:underline" onClick={() => edit(r)}>{t("edit")}</button>
                        <button className="text-red-600 hover:underline" onClick={() => ed.remove(r, t("confirmDelete"))}>{t("remove")}</button>
                      </div>
                    )}
                  </Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      </div>
      <AllocationSimulator customers={customers?.content ?? []} />

      {f && (
        <Modal wide title={ed.editing ? t("edit") : t("add")} onClose={ed.close}>
          <div className="mb-3 grid grid-cols-[100px_1fr] gap-3">
            <Field label={t("seq")}><input type="number" className={inputClass} value={str(f.seq)} onChange={(e) => ed.set("seq")(e.target.value)} /></Field>
            <Field label={t("name")}><input className={inputClass} value={str(f.name)} onChange={(e) => ed.set("name")(e.target.value)} /></Field>
          </div>
          <Section title={t("conditions")}>
            <Field label={t("customer")}><Select any={t("any")} value={str(f.customerId)} onChange={ed.set("customerId")} options={(customers?.content ?? []).map((c) => ({ value: String(c.id), label: `${c.code} · ${c.name}` }))} /></Field>
            <Field label={t("orderType")}><Select any={t("any")} value={str(f.orderType)} onChange={ed.set("orderType")} options={ORDER_TYPES.map((o) => ({ value: o, label: label(o) }))} /></Field>
            <Field label={t("product")}>
              <div className="flex gap-1">
                <div className="flex-1"><ProductPicker value={product} placeholder={t("any")} onChange={(p) => { setProduct(p); ed.set("productId")(String(p.id)); }} /></div>
                {product && <Button onClick={() => { setProduct(undefined); ed.set("productId")(""); }}>✕</Button>}
              </div>
            </Field>
            <Field label={t("category")}><Select any={t("any")} value={str(f.categoryId)} onChange={ed.set("categoryId")} options={categories.map((c) => ({ value: String(c.id), label: `${c.code} · ${c.name}` }))} /></Field>
          </Section>
          <Section title={t("action")}>
            <Field label={t("rotation")}><Select value={str(f.rotation)} onChange={ed.set("rotation")} options={ROTATIONS.map((r) => ({ value: r, label: label(r) }))} /></Field>
            <Field label={t("locationOrder")}><Select value={str(f.locationOrder)} onChange={ed.set("locationOrder")} options={LOCATION_ORDERS.map((o) => ({ value: o, label: label(o) }))} /></Field>
            <Field label={t("sourceZone")}><Select any={t("any")} value={str(f.sourceZoneId)} onChange={ed.set("sourceZoneId")} options={zones.filter((z) => ["PICKING", "STORAGE"].includes(z.zoneType)).map((z) => ({ value: String(z.id), label: `${z.code} (${z.zoneType})` }))} /></Field>
          </Section>
          <Section title={t("options")}>
            <Field label={t("shelfDays")}><input type="number" min={0} className={inputClass} value={str(f.minShelfLifeDays)} onChange={(e) => ed.set("minShelfLifeDays")(e.target.value)} /></Field>
            <Field label={t("shelfPercent")}><input type="number" min={0} max={100} className={inputClass} value={str(f.minShelfLifePercent)} onChange={(e) => ed.set("minShelfLifePercent")(e.target.value)} /></Field>
            <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={Boolean(f.singleLot)} onChange={(e) => ed.set("singleLot")(e.target.checked)} /> {t("singleLot")}</label>
          </Section>
          <label className="mb-3 flex items-center gap-2 text-sm"><input type="checkbox" checked={Boolean(f.active)} onChange={(e) => ed.set("active")(e.target.checked)} /> {t("active")}</label>
          <ErrorText>{ed.error}</ErrorText>
          <div className="mt-3 flex justify-end gap-2">
            <Button onClick={ed.close}>{t("cancel")}</Button>
            <Button variant="primary" disabled={ed.busy || !str(f.name).trim()} onClick={ed.save}>{t("save")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function AllocationSimulator({ customers }: { customers: Partner[] }) {
  const t = useTranslations("strategy");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const format = useFormatter();
  const warehouseId = useWarehouseId();
  const [product, setProduct] = useState<Product | undefined>();
  const [qty, setQty] = useState("1");
  const [customerId, setCustomerId] = useState("");
  const [orderType, setOrderType] = useState("SALES");
  const [result, setResult] = useState<AllocationPreview | null>(null);
  const [error, setError] = useState<string | null>(null);

  async function run() {
    if (!product) return;
    setError(null);
    const q = new URLSearchParams({ warehouseId: String(warehouseId), productId: String(product.id), qty, orderType });
    if (customerId) q.set("customerId", customerId);
    try {
      setResult(await api<AllocationPreview>(`/allocation-rules/preview?${q}`));
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <Card className="h-fit p-4">
      <h2 className="mb-3 font-semibold">{t("simulate")}</h2>
      <div className="space-y-3">
        <Field label={t("product")}><ProductPicker value={product} placeholder={t("simProduct")} onChange={setProduct} /></Field>
        <div className="grid grid-cols-2 gap-3">
          <Field label={t("customer")}><Select any={t("any")} value={customerId} onChange={setCustomerId} options={customers.map((c) => ({ value: String(c.id), label: c.name }))} /></Field>
          <Field label={t("orderType")}><Select value={orderType} onChange={setOrderType} options={ORDER_TYPES.map((o) => ({ value: o, label: label(o) }))} /></Field>
          <Field label={t("qty")}><input type="number" min={1} className={inputClass} value={qty} onChange={(e) => setQty(e.target.value)} /></Field>
        </div>
        <Button variant="primary" disabled={!product || !(Number(qty) > 0)} onClick={run}>{t("run")}</Button>
      </div>
      <ErrorText>{error}</ErrorText>
      {result && (
        <div className="mt-4 space-y-2 text-sm">
          <div><span className="text-slate-500">{t("ruleApplied")}:</span> <b>{result.ruleName ?? t("defaultRule")}</b></div>
          <div className="text-xs text-slate-500">
            {result.rotation} · {label(result.locationOrder)} · {t("minExpiry")} {format.dateTime(new Date(result.minExpiryDate), "date")}
            {result.singleLot && <> · {t("singleLot")}</>}
          </div>
          <div className={result.coveredQty < result.requestedQty ? "text-amber-700" : "text-emerald-700"}>
            {t("covered")}: {format.number(result.coveredQty, "qty")} / {format.number(result.requestedQty, "qty")}
          </div>
          <table className="w-full text-xs">
            <thead className="text-slate-500"><tr><Th>{t("location")}</Th><Th>{t("lot")}</Th><Th>{t("expiry")}</Th><Th right>{t("available")}</Th><Th right>{t("take")}</Th></tr></thead>
            <tbody>
              {result.rows.map((r) => (
                <tr key={r.balanceId} className={`border-t border-slate-100 ${r.take > 0 ? "" : "text-slate-400"}`}>
                  <Td mono>{r.locationCode}</Td>
                  <Td mono>{r.lotNo ?? "—"}</Td>
                  <Td>{r.expiryDate ? format.dateTime(new Date(r.expiryDate), "date") : "—"}</Td>
                  <Td right>{format.number(r.available, "qty")}</Td>
                  <Td right>{r.take > 0 ? <b>{format.number(r.take, "qty")}</b> : "—"}</Td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
    </Card>
  );
}

// ---------- fixed pick locations

function FacesTab() {
  const t = useTranslations("strategy");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const canEdit = getUser()?.permissions.includes("WAREHOUSE_MANAGE");
  const [form, setForm] = useState<{ id?: number; product?: Product; locationCode: string; minQty: string; maxQty: string; priority: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({
    queryKey: ["pickFaces", warehouseId],
    enabled: warehouseId != null,
    queryFn: () => api<PickFace[]>(`/pick-faces?warehouseId=${warehouseId}`),
  });

  async function save() {
    if (!form?.product) return;
    setError(null);
    try {
      const loc = await api<{ id: number }>(`/locations/lookup?${new URLSearchParams({ warehouseId: String(warehouseId), code: form.locationCode.trim() })}`);
      const body = {
        warehouseId, productId: form.product.id, locationId: loc.id, priority: Number(form.priority || 1),
        minQty: form.minQty === "" ? null : Number(form.minQty), maxQty: form.maxQty === "" ? null : Number(form.maxQty),
      };
      await api(form.id ? `/pick-faces/${form.id}` : "/pick-faces", { method: form.id ? "PUT" : "POST", body: JSON.stringify(body) });
      setForm(null);
      await qc.invalidateQueries({ queryKey: ["pickFaces"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  async function remove(id: number) {
    if (!window.confirm(t("confirmDelete"))) return;
    try {
      await api(`/pick-faces/${id}`, { method: "DELETE" });
      await qc.invalidateQueries({ queryKey: ["pickFaces"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <div>
      <div className="mb-2 flex items-center justify-between">
        <p className="max-w-3xl text-xs text-slate-500">{t("facesExplain")}</p>
        {canEdit && <Button variant="primary" onClick={() => { setError(null); setForm({ locationCode: "", minQty: "", maxQty: "", priority: "1" }); }}>{t("addFace")}</Button>}
      </div>
      <ErrorText>{!form ? error : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("product")}</Th><Th>{t("location")}</Th><Th right>{t("minQty")}</Th><Th right>{t("maxQty")}</Th><Th right>{t("priority")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("facesEmpty")}</td></tr>}
            {data?.map((f) => (
              <tr key={f.id} className="border-t border-slate-100">
                <Td><span className="font-mono">{f.sku}</span> · {f.productName}</Td>
                <Td mono>{f.locationCode}</Td>
                <Td right>{f.minQty != null ? format.number(f.minQty, "qty") : "—"}</Td>
                <Td right>{f.maxQty != null ? format.number(f.maxQty, "qty") : "—"}</Td>
                <Td right>{f.priority}</Td>
                <Td>
                  {canEdit && (
                    <div className="flex justify-end gap-2 text-xs">
                      <button className="text-sky-700 hover:underline" onClick={() => { setError(null); setForm({ id: f.id, product: { id: f.productId, sku: f.sku, name: f.productName } as Product, locationCode: f.locationCode, minQty: str(f.minQty), maxQty: str(f.maxQty), priority: String(f.priority) }); }}>{t("edit")}</button>
                      <button className="text-red-600 hover:underline" onClick={() => remove(f.id)}>{t("remove")}</button>
                    </div>
                  )}
                </Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {form && (
        <Modal title={form.id ? t("edit") : t("addFace")} onClose={() => setForm(null)}>
          <div className="space-y-3">
            <Field label={t("product")}><ProductPicker value={form.product} placeholder={t("simProduct")} onChange={(p) => setForm({ ...form, product: p })} /></Field>
            <Field label={t("location")}><input className={`${inputClass} font-mono`} value={form.locationCode} onChange={(e) => setForm({ ...form, locationCode: e.target.value })} /></Field>
            <div className="grid grid-cols-3 gap-3">
              <Field label={t("minQty")}><input type="number" min={0} className={inputClass} value={form.minQty} onChange={(e) => setForm({ ...form, minQty: e.target.value })} /></Field>
              <Field label={t("maxQty")}><input type="number" min={0} className={inputClass} value={form.maxQty} onChange={(e) => setForm({ ...form, maxQty: e.target.value })} /></Field>
              <Field label={t("priority")}><input type="number" min={1} max={99} className={inputClass} value={form.priority} onChange={(e) => setForm({ ...form, priority: e.target.value })} /></Field>
            </div>
            <ErrorText>{error}</ErrorText>
            <div className="flex justify-end gap-2">
              <Button onClick={() => setForm(null)}>{t("cancel")}</Button>
              <Button variant="primary" disabled={!form.product || !form.locationCode.trim()} onClick={save}>{t("save")}</Button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  );
}
