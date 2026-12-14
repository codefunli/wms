"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useState, type InputHTMLAttributes } from "react";
import { ImportDialog } from "@/components/master/import-dialog";
import { Button, Card, ErrorText, Field, Modal, Pager, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { getUser } from "@/lib/session";
import { OwnerField, useOwnerCode } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";
import type { Category, Product, ProductUom, Uom } from "@/lib/types";

const inlineInput = inputClass.replace("w-full ", "");

/** Products (MD-01…MD-03, MD-07): list with filters, create / edit with pack units, Excel import. */
export default function ProductsPage() {
  const t = useTranslations("products");
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("MASTER_EDIT") ?? false;
  const [q, setQ] = useState("");
  const [filter, setFilter] = useState({ q: "", categoryId: "", isActive: "" });
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<Product | "new" | null>(null);
  const [importing, setImporting] = useState(false);
  const { multi, ownerId } = useOwnerMode();
  const ownerCode = useOwnerCode();

  const { data, isLoading, error } = useQuery({
    queryKey: ["products", filter, page, ownerId],
    queryFn: () => api<PageResponse<Product>>(`/products?${new URLSearchParams(withOwner({ ...filter, page: String(page), size: "20" }, ownerId))}`),
  });
  const { data: categories } = useQuery({ queryKey: ["categories"], queryFn: () => api<Category[]>("/categories") });
  const { data: uoms } = useQuery({ queryKey: ["uoms"], queryFn: () => api<Uom[]>("/uoms") });
  const uomCode = (id: number) => uoms?.find((u) => u.id === id)?.code ?? "";
  const catName = (id?: number) => (id ? categories?.find((c) => c.id === id)?.name ?? "" : "—");
  const flags = (p: Product) =>
    [p.trackLot && t("lot"), p.trackExpiry && t("expiry"), p.trackSerial && t("serial"), p.requiresQc && "QC"].filter(Boolean).join(" · ") || "—";
  const refresh = () => qc.invalidateQueries({ queryKey: ["products"] });

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {canEdit && (
          <div className="flex gap-2">
            <Button onClick={() => setImporting(true)}>{tm("importExcel")}</Button>
            <Button variant="primary" onClick={() => setEditing("new")}>{tm("newProduct")}</Button>
          </div>
        )}
      </div>
      <form className="mb-4 flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter({ ...filter, q }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("searchPlaceholder")} className={`${inlineInput} w-72`} />
        <select className={`${inlineInput} w-52`} value={filter.categoryId} onChange={(e) => { setPage(0); setFilter({ ...filter, categoryId: e.target.value }); }}>
          <option value="">{tm("anyCategory")}</option>
          {categories?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
        </select>
        <select className={`${inlineInput} w-40`} value={filter.isActive} onChange={(e) => { setPage(0); setFilter({ ...filter, isActive: e.target.value }); }}>
          <option value="">{tc("all")}</option>
          <option value="true">{t("active")}</option>
          <option value="false">{t("inactive")}</option>
        </select>
        <Button type="submit">{tc("search")}</Button>
      </form>
      <ErrorText>{error ? errorText(error, tc("error")) : null}</ErrorText>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>
              {multi && <Th>{tc("owner")}</Th>}<Th>{t("sku")}</Th><Th>{t("name")}</Th><Th>{tm("category")}</Th><Th>{tm("baseUom")}</Th><Th>{t("barcode")}</Th>
              <Th>{t("tracking")}</Th><Th right>{t("minStock")}</Th><Th>{t("status")}</Th><Th />
            </tr>
          </thead>
          <tbody>
            {isLoading && <tr><td colSpan={multi ? 10 : 9} className="px-3 py-6 text-center text-slate-400">{tc("loading")}</td></tr>}
            {data?.content.length === 0 && <tr><td colSpan={multi ? 10 : 9} className="px-3 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
            {data?.content.map((p) => (
              <tr key={p.id} className={`border-t border-slate-100 ${p.isActive ? "" : "text-slate-400"}`}>
                {multi && <Td mono>{ownerCode(p.ownerId)}</Td>}
                <Td mono className="whitespace-nowrap">{p.sku}</Td>
                <Td>{p.name}</Td>
                <Td>{catName(p.categoryId)}</Td>
                <Td mono>{uomCode(p.baseUomId)}</Td>
                <Td mono className="whitespace-nowrap text-slate-500">{p.barcode ?? "—"}</Td>
                <Td>{flags(p)}</Td>
                <Td right>{p.minStock == null ? "—" : format.number(p.minStock, "qty")}</Td>
                <Td>{p.isActive ? t("active") : t("inactive")}</Td>
                <Td className="text-right">{canEdit && <Button variant="ghost" onClick={() => setEditing(p)}>{tc("edit")}</Button>}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && (
        <div className="mt-3 flex items-center justify-between text-sm text-slate-500">
          <span>{data.totalElements > 0 && tc("showing", { from: format.number(data.page * data.size + 1), to: format.number(data.page * data.size + data.content.length), total: format.number(data.totalElements) })}</span>
          <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />
        </div>
      )}

      {editing && (
        <ProductDialog product={editing === "new" ? null : editing} categories={categories ?? []} uoms={uoms ?? []}
                       onClose={() => setEditing(null)} onSaved={() => { setEditing(null); refresh(); }} />
      )}
      {importing && (
        <ImportDialog title={tm("importProducts")} endpoint="/products/import" template="/products/import/template"
                      templateName="products-template.xlsx" params={withOwner({}, ownerId)} onClose={() => setImporting(false)} onDone={refresh} />
      )}
    </div>
  );
}

type Form = Record<"sku" | "name" | "barcode" | "shelfLifeDays" | "lengthCm" | "widthCm" | "heightCm" | "weightKg" | "minStock" | "maxStock" | "imageUrl" | "categoryId" | "baseUomId", string>
  & Record<"trackLot" | "trackExpiry" | "trackSerial" | "requiresQc" | "isActive", boolean>;
type UnitRow = { uomId: string; conversionFactor: string; barcode: string };

const str = (v?: number | string | null) => (v == null ? "" : String(v));
const num = (v: string) => (v.trim() === "" ? null : Number(v.replace(",", ".")));

function ProductDialog({ product, categories, uoms, onClose, onSaved }: {
  product: Product | null; categories: Category[]; uoms: Uom[]; onClose: () => void; onSaved: () => void;
}) {
  const t = useTranslations("products");
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const [tab, setTab] = useState<"general" | "units">("general");
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(product?.ownerId ?? selectedOwner);
  const [form, setForm] = useState<Form>({
    sku: product?.sku ?? "", name: product?.name ?? "", barcode: str(product?.barcode), shelfLifeDays: str(product?.shelfLifeDays),
    lengthCm: str(product?.lengthCm), widthCm: str(product?.widthCm), heightCm: str(product?.heightCm), weightKg: str(product?.weightKg),
    minStock: str(product?.minStock), maxStock: str(product?.maxStock), imageUrl: str(product?.imageUrl),
    categoryId: str(product?.categoryId), baseUomId: str(product?.baseUomId),
    trackLot: product?.trackLot ?? false, trackExpiry: product?.trackExpiry ?? false, trackSerial: product?.trackSerial ?? false,
    requiresQc: product?.requiresQc ?? false, isActive: product?.isActive ?? true,
  });
  const [units, setUnits] = useState<UnitRow[] | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);

  useQuery({
    queryKey: ["product-uoms", product?.id],
    enabled: !!product,
    queryFn: async () => {
      const rows = await api<ProductUom[]>(`/products/${product!.id}/uoms`);
      setUnits(rows.map((r) => ({ uomId: String(r.uomId), conversionFactor: String(r.conversionFactor), barcode: r.barcode ?? "" })));
      return rows;
    },
  });

  const set = <K extends keyof Form>(k: K, v: Form[K]) => setForm({ ...form, [k]: v });
  const text = (k: keyof Form, label: string, props: InputHTMLAttributes<HTMLInputElement> = {}) => (
    <Field label={label}><input className={inputClass} value={form[k] as string} onChange={(e) => set(k, e.target.value as never)} {...props} /></Field>
  );
  const check = (k: keyof Form, label: string) => (
    <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={form[k] as boolean} onChange={(e) => set(k, e.target.checked as never)} />{label}</label>
  );

  const save = async () => {
    setSaving(true);
    setError(null);
    try {
      const body = {
        ownerId, sku: form.sku.trim(), name: form.name.trim(), barcode: form.barcode.trim() || null, imageUrl: form.imageUrl.trim() || null,
        categoryId: form.categoryId ? Number(form.categoryId) : null, baseUomId: form.baseUomId ? Number(form.baseUomId) : null,
        shelfLifeDays: num(form.shelfLifeDays), lengthCm: num(form.lengthCm), widthCm: num(form.widthCm), heightCm: num(form.heightCm),
        weightKg: num(form.weightKg), minStock: num(form.minStock), maxStock: num(form.maxStock),
        trackLot: form.trackLot, trackExpiry: form.trackExpiry, trackSerial: form.trackSerial, requiresQc: form.requiresQc, isActive: form.isActive,
      };
      const saved = await api<Product>(product ? `/products/${product.id}` : "/products", { method: product ? "PUT" : "POST", body: JSON.stringify(body) });
      if (units) {
        const items = units.filter((u) => u.uomId).map((u) => ({ uomId: Number(u.uomId), conversionFactor: num(u.conversionFactor), barcode: u.barcode.trim() || null }));
        await api(`/products/${saved.id}/uoms`, { method: "PUT", body: JSON.stringify({ items }) });
      }
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setSaving(false);
    }
  };

  const rows = units ?? [];
  return (
    <Modal title={product ? `${product.sku} · ${product.name}` : tm("newProduct")} onClose={onClose} wide>
      <Tabs tabs={[{ key: "general", label: tm("general") }, { key: "units", label: tm("units") }]} value={tab} onChange={setTab} />
      <div className="mt-4">
        {tab === "general" ? (
          <div className="grid grid-cols-2 gap-3">
            <OwnerField value={ownerId} onChange={setOwnerId} disabled={!!product} className="col-span-2" />
            {text("sku", t("sku"), { required: true })}
            {text("barcode", t("barcode"))}
            <div className="col-span-2">{text("name", t("name"), { required: true })}</div>
            <Field label={tm("category")}>
              <select className={inputClass} value={form.categoryId} onChange={(e) => set("categoryId", e.target.value)}>
                <option value="">—</option>
                {categories.map((c) => <option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
              </select>
            </Field>
            <Field label={tm("baseUom")}>
              <select className={inputClass} value={form.baseUomId} onChange={(e) => set("baseUomId", e.target.value)}>
                <option value="">—</option>
                {uoms.map((u) => <option key={u.id} value={u.id}>{u.code} · {u.name}</option>)}
              </select>
            </Field>
            <div className="col-span-2 flex flex-wrap gap-x-5 gap-y-2 rounded-md bg-slate-50 px-3 py-2">
              {check("trackLot", tm("trackLot"))}
              {check("trackExpiry", tm("trackExpiry"))}
              {check("trackSerial", tm("trackSerial"))}
              {check("requiresQc", tm("requiresQc"))}
              {check("isActive", t("active"))}
            </div>
            {text("shelfLifeDays", tm("shelfLifeDays"), { inputMode: "numeric" })}
            {text("imageUrl", tm("imageUrl"), { placeholder: "https://" })}
            <div className="col-span-2 grid grid-cols-4 gap-3">
              {text("lengthCm", tm("lengthCm"), { inputMode: "decimal" })}
              {text("widthCm", tm("widthCm"), { inputMode: "decimal" })}
              {text("heightCm", tm("heightCm"), { inputMode: "decimal" })}
              {text("weightKg", tm("weightKg"), { inputMode: "decimal" })}
            </div>
            {text("minStock", t("minStock"), { inputMode: "decimal" })}
            {text("maxStock", tm("maxStock"), { inputMode: "decimal" })}
          </div>
        ) : (
          <div>
            <p className="mb-3 text-sm text-slate-500">{tm("unitsHelp")}</p>
            <table className="w-full text-sm">
              <thead className="text-left text-slate-500"><tr><Th>{tm("uom")}</Th><Th>{tm("factor")}</Th><Th>{t("barcode")}</Th><Th /></tr></thead>
              <tbody>
                {rows.map((u, i) => {
                  const upd = (patch: Partial<UnitRow>) => setUnits(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
                  return (
                    <tr key={i}>
                      <td className="p-1">
                        <select className={inputClass} value={u.uomId} onChange={(e) => upd({ uomId: e.target.value })}>
                          <option value="">—</option>
                          {uoms.map((o) => <option key={o.id} value={o.id}>{o.code} · {o.name}</option>)}
                        </select>
                      </td>
                      <td className="p-1"><input className={inputClass} inputMode="decimal" value={u.conversionFactor} onChange={(e) => upd({ conversionFactor: e.target.value })} /></td>
                      <td className="p-1"><input className={inputClass} value={u.barcode} onChange={(e) => upd({ barcode: e.target.value })} /></td>
                      <td className="p-1 text-right"><Button variant="ghost" onClick={() => setUnits(rows.filter((_, j) => j !== i))}>✕</Button></td>
                    </tr>
                  );
                })}
              </tbody>
            </table>
            <Button className="mt-2" onClick={() => setUnits([...rows, { uomId: "", conversionFactor: "", barcode: "" }])}>+ {tm("addUnit")}</Button>
          </div>
        )}
      </div>
      <div className="mt-4"><ErrorText>{error}</ErrorText></div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={saving || !form.sku.trim() || !form.name.trim() || !form.baseUomId} onClick={save}>{saving ? tc("saving") : tc("save")}</Button>
      </div>
    </Modal>
  );
}
