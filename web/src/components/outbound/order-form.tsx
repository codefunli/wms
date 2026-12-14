"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { ProductPicker, UomSelect, type Product, type Uom } from "@/components/inbound/order-form";
import { Button, Card, ErrorText, Field, inputClass } from "@/components/ui";
import { api, ApiError, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { OutboundOrder } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerField } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

type Partner = { id: number; code: string; name: string; phone?: string; address?: string };
type Line = { key: number; product?: Product; uomId?: number; orderedQty: string };

let seq = 0;
const emptyLine = (): Line => ({ key: ++seq, orderedQty: "" });

/** Create / edit form of an outbound order: customer, carrier, priority, ship-to and lines (design doc 9.2). */
export function OutboundOrderForm({ order }: { order?: OutboundOrder }) {
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const ti = useTranslations("inbound");
  const label = useEnumLabel();
  const router = useRouter();
  const qc = useQueryClient();
  const currentWarehouse = useWarehouseId();
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(order?.ownerId ?? selectedOwner);
  const [customerId, setCustomerId] = useState(order?.customerId ? String(order.customerId) : "");
  const [carrierId, setCarrierId] = useState(order?.carrierId ? String(order.carrierId) : "");
  const [orderType, setOrderType] = useState(order?.orderType ?? "SALES");
  const [externalRef, setExternalRef] = useState(order?.externalRef ?? "");
  const [priority, setPriority] = useState(String(order?.priority ?? 5));
  const [requiredDate, setRequiredDate] = useState(order?.requiredDate ?? "");
  const [shipToName, setShipToName] = useState(order?.shipToName ?? "");
  const [shipToPhone, setShipToPhone] = useState(order?.shipToPhone ?? "");
  const [shipToAddress, setShipToAddress] = useState(order?.shipToAddress ?? "");
  const [note, setNote] = useState(order?.note ?? "");
  const [lines, setLines] = useState<Line[]>(() =>
    order
      ? order.lines.map((l) => ({
          key: ++seq, uomId: l.uomId, orderedQty: String(l.orderedQty),
          product: { id: l.productId, sku: l.sku, name: l.productName, baseUomId: -1, trackLot: false, trackExpiry: false },
        }))
      : [emptyLine()],
  );
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);

  const { data: customers } = useQuery({
    queryKey: ["partners", "CUSTOMER", ownerId],
    queryFn: () => api<PageResponse<Partner>>(`/partners?${new URLSearchParams(withOwner({ type: "CUSTOMER", isActive: "true", size: "200" }, ownerId))}`),
  });
  const { data: carriers } = useQuery({ queryKey: ["partners", "CARRIER"], queryFn: () => api<PageResponse<Partner>>("/partners?type=CARRIER&isActive=true&size=200") });
  const { data: uomList } = useQuery({ queryKey: ["uoms"], queryFn: () => api<PageResponse<Uom> | Uom[]>("/uoms?size=200") });
  const uoms = new Map<number, Uom>((Array.isArray(uomList) ? uomList : (uomList?.content ?? [])).map((u) => [u.id, u]));

  useEffect(() => {
    lines.forEach((l) => {
      if (l.product && l.product.baseUomId === -1) {
        api<Product>(`/products/${l.product.id}`).then((p) => setLines((ls) => ls.map((x) => (x.key === l.key ? { ...x, product: p } : x))));
      }
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, []);

  const update = (key: number, patch: Partial<Line>) => setLines((ls) => ls.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  function pickCustomer(id: string) {
    setCustomerId(id);
    const c = customers?.content.find((x) => String(x.id) === id);
    // Ship-to defaults to the customer's own contact; marketplace orders overwrite it per order
    if (c) {
      if (!shipToName) setShipToName(c.name);
      if (!shipToPhone && c.phone) setShipToPhone(c.phone);
      if (!shipToAddress && c.address) setShipToAddress(c.address);
    }
  }

  async function save() {
    setError(null);
    setFieldErrors({});
    const body = {
      warehouseId: order?.warehouseId ?? currentWarehouse,
      ownerId,
      customerId: customerId ? Number(customerId) : null,
      carrierId: carrierId ? Number(carrierId) : null,
      orderType, externalRef: externalRef || null, priority: Number(priority), requiredDate: requiredDate || null,
      shipToName: shipToName || null, shipToPhone: shipToPhone || null, shipToAddress: shipToAddress || null, note: note || null,
      version: order?.version,
      lines: lines.filter((l) => l.product).map((l) => ({
        productId: l.product!.id, uomId: l.uomId ?? l.product!.baseUomId, orderedQty: l.orderedQty === "" ? null : Number(l.orderedQty),
      })),
    };
    setSaving(true);
    try {
      const saved = await api<OutboundOrder>(order ? `/outbound-orders/${order.id}` : "/outbound-orders", {
        method: order ? "PUT" : "POST", body: JSON.stringify(body),
      });
      await qc.invalidateQueries({ queryKey: ["outbound-orders"] });
      qc.setQueryData(["outbound-order", saved.id], saved);
      router.push(`/outbound/orders/${saved.id}`);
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
      <Card className="grid grid-cols-1 gap-4 p-4 md:grid-cols-4">
        <OwnerField value={ownerId} disabled={!!order} onChange={(id) => { setOwnerId(id); setCustomerId(""); }} />
        <Field label={t("customer")}>
          <select className={inputClass} value={customerId} onChange={(e) => pickCustomer(e.target.value)}>
            <option value="">—</option>
            {customers?.content.map((s) => <option key={s.id} value={s.id}>{s.code} · {s.name}</option>)}
          </select>
        </Field>
        <Field label={t("type")}>
          <select className={inputClass} value={orderType} onChange={(e) => setOrderType(e.target.value)}>
            {["SALES", "TRANSFER", "RETURN_TO_VENDOR"].map((v) => <option key={v} value={v}>{label(v)}</option>)}
          </select>
        </Field>
        <Field label={t("externalRef")}>
          <input className={inputClass} value={externalRef} onChange={(e) => setExternalRef(e.target.value)} placeholder="SO-2026-1234" />
        </Field>
        <Field label={t("carrier")}>
          <select className={inputClass} value={carrierId} onChange={(e) => setCarrierId(e.target.value)}>
            <option value="">—</option>
            {carriers?.content.map((s) => <option key={s.id} value={s.id}>{s.code} · {s.name}</option>)}
          </select>
        </Field>
        <Field label={t("priority")}>
          <select className={inputClass} value={priority} onChange={(e) => setPriority(e.target.value)}>
            {[1, 2, 3, 4, 5, 6, 7, 8, 9].map((p) => <option key={p} value={p}>{p}{p === 1 ? ` · ${t("urgent")}` : p === 5 ? ` · ${t("normal")}` : ""}</option>)}
          </select>
        </Field>
        <Field label={t("requiredDate")}>
          <input type="date" className={inputClass} value={requiredDate} onChange={(e) => setRequiredDate(e.target.value)} />
        </Field>
        <Field label={t("note")} className="md:col-span-2">
          <input className={inputClass} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
        <Field label={t("shipToName")}>
          <input className={inputClass} value={shipToName} onChange={(e) => setShipToName(e.target.value)} />
        </Field>
        <Field label={t("shipToPhone")}>
          <input className={inputClass} value={shipToPhone} onChange={(e) => setShipToPhone(e.target.value)} />
        </Field>
        <Field label={t("shipToAddress")} className="md:col-span-2">
          <input className={inputClass} value={shipToAddress} onChange={(e) => setShipToAddress(e.target.value)} />
        </Field>
      </Card>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-left text-slate-500">
            <tr>
              <th className="w-10 px-3 py-2">#</th>
              <th className="min-w-72 px-3 py-2">{t("product")}</th>
              <th className="w-56 px-3 py-2">{t("uom")}</th>
              <th className="w-36 px-3 py-2 text-right">{t("ordered")}</th>
              <th className="w-10 px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={l.key} className="border-t border-slate-100 align-top">
                <td className="px-3 py-2 text-slate-400">{i + 1}</td>
                <td className="px-3 py-2">
                  <ProductPicker ownerId={ownerId} value={l.product} placeholder={ti("productPlaceholder")} onChange={(p) => update(l.key, { product: p, uomId: p.baseUomId })} />
                  {fieldErrors[`lines[${i}].productId`] && <p className="mt-1 text-xs text-red-600">{fieldErrors[`lines[${i}].productId`]}</p>}
                </td>
                <td className="px-3 py-2"><UomSelect product={l.product} value={l.uomId} uoms={uoms} onChange={(id) => update(l.key, { uomId: id })} /></td>
                <td className="px-3 py-2">
                  <input type="number" min="0" step="any" className={`${inputClass} text-right`} value={l.orderedQty} onChange={(e) => update(l.key, { orderedQty: e.target.value })} />
                  {fieldErrors[`lines[${i}].orderedQty`] && <p className="mt-1 text-xs text-red-600">{fieldErrors[`lines[${i}].orderedQty`]}</p>}
                </td>
                <td className="px-3 py-2">
                  <button type="button" aria-label={tc("remove")} className="text-slate-400 hover:text-red-600" onClick={() => setLines((ls) => ls.length > 1 ? ls.filter((x) => x.key !== l.key) : ls)}>✕</button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
        <div className="border-t border-slate-100 p-3">
          <Button type="button" variant="ghost" onClick={() => setLines((ls) => [...ls, emptyLine()])}>+ {ti("addLine")}</Button>
        </div>
      </Card>

      <div className="flex gap-2">
        <Button variant="primary" disabled={saving || !(order?.warehouseId ?? currentWarehouse)} onClick={save}>{saving ? tc("saving") : tc("save")}</Button>
        <Button onClick={() => router.back()}>{tc("cancel")}</Button>
      </div>
    </div>
  );
}
