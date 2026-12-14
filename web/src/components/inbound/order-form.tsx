"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { Button, Card, ErrorText, Field, inputClass } from "@/components/ui";
import { api, ApiError, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { InboundOrder } from "@/lib/types";
import { OwnerField, useOwnerCode } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";
import { useWarehouseId } from "@/lib/warehouse";

export type Product = { id: number; ownerId?: number; sku: string; name: string; baseUomId: number; barcode?: string; trackLot: boolean; trackExpiry: boolean };
export type Uom = { id: number; code: string; name: string };
type ProductUom = { uomId: number; conversionFactor: number };
export type Partner = { id: number; code: string; name: string };
type Line = { key: number; product?: Product; uomId?: number; expectedQty: string; lotNo: string; expiryDate: string };

let seq = 0;
const emptyLine = (): Line => ({ key: ++seq, expectedQty: "", lotNo: "", expiryDate: "" });

/**
 * Product picker: type a SKU, name or scan a barcode; picks the first match on Enter. With several owners it lists
 * the given owner's products (by default the owner chosen in the top bar) and shows each product's owner.
 */
export function ProductPicker({ value, onChange, placeholder, ownerId }: {
  value?: Product; onChange: (p: Product) => void; placeholder: string; ownerId?: number | null;
}) {
  const { multi, ownerId: selected } = useOwnerMode();
  const owner = ownerId === undefined ? selected : ownerId;
  const ownerCode = useOwnerCode();
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  const { data } = useQuery({
    queryKey: ["products", "pick", q, owner],
    enabled: open && q.length > 0,
    queryFn: () => api<PageResponse<Product>>(`/products?${new URLSearchParams(withOwner({ q, size: "8", isActive: "true" }, owner))}`),
  });
  useEffect(() => {
    const close = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false); };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);
  return (
    <div ref={box} className="relative">
      <input
        className={inputClass}
        placeholder={placeholder}
        value={open ? q : value ? `${value.sku} · ${value.name}` : ""}
        onFocus={() => { setOpen(true); setQ(""); }}
        onChange={(e) => setQ(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === "Enter") {
            e.preventDefault();
            if (data?.content[0]) { onChange(data.content[0]); setOpen(false); }
          }
        }}
      />
      {open && data && data.content.length > 0 && (
        <ul className="absolute z-20 mt-1 max-h-64 w-full overflow-auto rounded-md border border-slate-200 bg-white shadow-lg">
          {data.content.map((p) => (
            <li key={p.id}>
              <button type="button" className="block w-full px-3 py-2 text-left text-sm hover:bg-slate-50" onClick={() => { onChange(p); setOpen(false); }}>
                {multi && !owner && <span className="mr-1 rounded bg-slate-100 px-1 font-mono text-xs text-slate-500">{ownerCode(p.ownerId)}</span>}
                <span className="font-mono">{p.sku}</span> · {p.name}
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

export function UomSelect({ product, value, onChange, uoms }: { product?: Product; value?: number; onChange: (id: number) => void; uoms: Map<number, Uom> }) {
  const { data } = useQuery({
    queryKey: ["product-uoms", product?.id],
    enabled: !!product,
    queryFn: () => api<ProductUom[]>(`/products/${product!.id}/uoms`),
  });
  if (!product) return <select disabled className={inputClass}><option /></select>;
  const options = [{ uomId: product.baseUomId, conversionFactor: 1 }, ...(data ?? []).filter((u) => u.uomId !== product.baseUomId)];
  const base = uoms.get(product.baseUomId)?.code ?? "";
  return (
    <select className={inputClass} value={value ?? product.baseUomId} onChange={(e) => onChange(Number(e.target.value))}>
      {options.map((o) => (
        <option key={o.uomId} value={o.uomId}>
          {uoms.get(o.uomId)?.code ?? o.uomId}{o.conversionFactor !== 1 ? ` (= ${o.conversionFactor} ${base})` : ""}
        </option>
      ))}
    </select>
  );
}

/** Create / edit form of an inbound order (header + lines), design doc 9.2 /inbound/orders/new and /[id]/edit. */
export function OrderForm({ order }: { order?: InboundOrder }) {
  const t = useTranslations("inbound");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const router = useRouter();
  const qc = useQueryClient();
  const currentWarehouse = useWarehouseId();
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(order?.ownerId ?? selectedOwner);
  const [supplierId, setSupplierId] = useState<string>(order?.supplierId ? String(order.supplierId) : "");
  const [orderType, setOrderType] = useState(order?.orderType ?? "PURCHASE");
  const [externalRef, setExternalRef] = useState(order?.externalRef ?? "");
  const [expectedDate, setExpectedDate] = useState(order?.expectedDate ?? "");
  const [note, setNote] = useState(order?.note ?? "");
  const [lines, setLines] = useState<Line[]>(() =>
    order
      ? order.lines.map((l) => ({
          key: ++seq,
          product: { id: l.productId, sku: l.sku, name: l.productName, baseUomId: l.conversionFactor === 1 ? l.uomId : -1, trackLot: false, trackExpiry: false },
          uomId: l.uomId, expectedQty: String(l.expectedQty), lotNo: l.lotNo ?? "", expiryDate: l.expiryDate ?? "",
        }))
      : [emptyLine()],
  );
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);

  const { data: suppliers } = useQuery({
    queryKey: ["partners", "SUPPLIER", ownerId],
    queryFn: () => api<PageResponse<Partner>>(`/partners?${new URLSearchParams(withOwner({ type: "SUPPLIER", isActive: "true", size: "200" }, ownerId))}`),
  });
  const { data: uomList } = useQuery({ queryKey: ["uoms"], queryFn: () => api<PageResponse<Uom> | Uom[]>("/uoms?size=200") });
  const uoms = new Map<number, Uom>((Array.isArray(uomList) ? uomList : (uomList?.content ?? [])).map((u) => [u.id, u]));

  // Lines loaded from an existing order lack the product's base unit; fetch the products once
  useEffect(() => {
    lines.forEach((l) => {
      if (l.product && l.product.baseUomId === -1) {
        api<Product>(`/products/${l.product.id}`).then((p) => setLines((ls) => ls.map((x) => (x.key === l.key ? { ...x, product: p } : x))));
      }
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const update = (key: number, patch: Partial<Line>) => setLines((ls) => ls.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  async function save() {
    setError(null);
    setFieldErrors({});
    const warehouseId = order?.warehouseId ?? currentWarehouse;
    const body = {
      warehouseId,
      ownerId,
      supplierId: supplierId ? Number(supplierId) : null,
      orderType,
      externalRef: externalRef || null,
      expectedDate: expectedDate || null,
      note: note || null,
      version: order?.version,
      lines: lines.filter((l) => l.product).map((l) => ({
        productId: l.product!.id,
        uomId: l.uomId ?? l.product!.baseUomId,
        expectedQty: l.expectedQty === "" ? null : Number(l.expectedQty),
        lotNo: l.lotNo || null,
        expiryDate: l.expiryDate || null,
      })),
    };
    setSaving(true);
    try {
      const saved = await api<InboundOrder>(order ? `/inbound-orders/${order.id}` : "/inbound-orders", {
        method: order ? "PUT" : "POST",
        body: JSON.stringify(body),
      });
      await qc.invalidateQueries({ queryKey: ["inbound-orders"] });
      qc.setQueryData(["inbound-order", saved.id], saved);
      router.push(`/inbound/orders/${saved.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
      if (e instanceof ApiError) setFieldErrors(Object.fromEntries((e.problem.errors ?? []).map((x) => [x.field, x.message])));
    } finally {
      setSaving(false);
    }
  }

  return (
    <div className="space-y-4">
      <ErrorText>{error}</ErrorText>
      <Card className="grid grid-cols-1 gap-4 p-4 md:grid-cols-3">
        <OwnerField value={ownerId} disabled={!!order} onChange={(id) => { setOwnerId(id); setSupplierId(""); }} />
        <Field label={t("supplier")}>
          <select className={inputClass} value={supplierId} onChange={(e) => setSupplierId(e.target.value)}>
            <option value="">—</option>
            {suppliers?.content.map((s) => <option key={s.id} value={s.id}>{s.code} · {s.name}</option>)}
          </select>
        </Field>
        <Field label={t("type")}>
          <select className={inputClass} value={orderType} onChange={(e) => setOrderType(e.target.value)}>
            {["PURCHASE", "TRANSFER", "CUSTOMER_RETURN"].map((v) => <option key={v} value={v}>{label(v)}</option>)}
          </select>
        </Field>
        <Field label={t("externalRef")}>
          <input className={inputClass} value={externalRef} onChange={(e) => setExternalRef(e.target.value)} placeholder="PO-2026-0456" />
        </Field>
        <Field label={t("expectedDate")}>
          <input type="date" className={inputClass} value={expectedDate} onChange={(e) => setExpectedDate(e.target.value)} />
        </Field>
        <Field label={t("note")} className="md:col-span-2">
          <input className={inputClass} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
      </Card>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-left text-slate-500">
            <tr>
              <th className="w-10 px-3 py-2">#</th>
              <th className="min-w-72 px-3 py-2">{t("product")}</th>
              <th className="w-48 px-3 py-2">{t("uom")}</th>
              <th className="w-32 px-3 py-2 text-right">{t("expected")}</th>
              <th className="w-40 px-3 py-2">{t("lotNo")}</th>
              <th className="w-44 px-3 py-2">{t("expiry")}</th>
              <th className="w-10 px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={l.key} className="border-t border-slate-100 align-top">
                <td className="px-3 py-2 text-slate-400">{i + 1}</td>
                <td className="px-3 py-2">
                  <ProductPicker ownerId={ownerId} value={l.product} placeholder={t("productPlaceholder")} onChange={(p) => update(l.key, { product: p, uomId: p.baseUomId })} />
                  {fieldErrors[`lines[${i}].productId`] && <p className="mt-1 text-xs text-red-600">{fieldErrors[`lines[${i}].productId`]}</p>}
                </td>
                <td className="px-3 py-2"><UomSelect product={l.product} value={l.uomId} uoms={uoms} onChange={(id) => update(l.key, { uomId: id })} /></td>
                <td className="px-3 py-2">
                  <input type="number" min="0" step="any" className={`${inputClass} text-right`} value={l.expectedQty} onChange={(e) => update(l.key, { expectedQty: e.target.value })} />
                  {fieldErrors[`lines[${i}].expectedQty`] && <p className="mt-1 text-xs text-red-600">{fieldErrors[`lines[${i}].expectedQty`]}</p>}
                </td>
                <td className="px-3 py-2"><input className={inputClass} value={l.lotNo} onChange={(e) => update(l.key, { lotNo: e.target.value })} /></td>
                <td className="px-3 py-2"><input type="date" className={inputClass} value={l.expiryDate} onChange={(e) => update(l.key, { expiryDate: e.target.value })} /></td>
                <td className="px-3 py-2">
                  <button type="button" aria-label={tc("remove")} className="text-slate-400 hover:text-red-600" onClick={() => setLines((ls) => ls.length > 1 ? ls.filter((x) => x.key !== l.key) : ls)}>✕</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        <div className="border-t border-slate-100 p-3">
          <Button type="button" variant="ghost" onClick={() => setLines((ls) => [...ls, emptyLine()])}>+ {t("addLine")}</Button>
        </div>
      </Card>

      <div className="flex gap-2">
        <Button variant="primary" disabled={saving || !(order?.warehouseId ?? currentWarehouse)} onClick={save}>{saving ? tc("saving") : tc("save")}</Button>
        <Button onClick={() => router.back()}>{tc("cancel")}</Button>
      </div>
    </div>
  );
}
