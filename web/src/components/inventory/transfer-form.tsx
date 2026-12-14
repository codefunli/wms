"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { ProductPicker, UomSelect, type Product, type Uom } from "@/components/inbound/order-form";
import { Button, Card, ErrorText, Field, inputClass } from "@/components/ui";
import { api, ApiError, errorText, type PageResponse } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { TransferView } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerField } from "@/components/owner-select";
import { useOwnerMode } from "@/lib/owner";

type WarehouseRef = { id: number; code: string; name: string };
type Line = { key: number; product?: Product; uomId?: number; qty: string };
type Summary = { productId: number; qtyAvailable: number };

let seq = 0;
const emptyLine = (): Line => ({ key: ++seq, qty: "" });

/** Available stock of one product at the source warehouse, shown next to the line so shortages are visible up front. */
function Available({ warehouseId, product }: { warehouseId: number; product?: Product }) {
  const format = useFormatter();
  const { data } = useQuery({
    queryKey: ["stock-summary", warehouseId, product?.id],
    enabled: !!product,
    queryFn: () => api<PageResponse<Summary>>(`/inventory/summary?warehouseId=${warehouseId}&q=${encodeURIComponent(product!.sku)}&size=20`),
  });
  if (!product) return <span className="text-slate-300">—</span>;
  const row = data?.content.find((s) => s.productId === product.id);
  return <span className={row && row.qtyAvailable > 0 ? "" : "text-red-600"}>{format.number(row?.qtyAvailable ?? 0, "qty")}</span>;
}

/** Create / edit form of a warehouse transfer: source (a warehouse the user works in), destination and lines. */
export function TransferForm({ transfer }: { transfer?: TransferView }) {
  const t = useTranslations("transfer");
  const tc = useTranslations("common");
  const ti = useTranslations("inbound");
  const router = useRouter();
  const qc = useQueryClient();
  const current = useWarehouseId();
  const mine = getUser()?.warehouses ?? [];
  const [fromId, setFromId] = useState<number | null>(transfer?.fromWarehouseId ?? null);
  const [toId, setToId] = useState(transfer ? String(transfer.toWarehouseId) : "");
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(transfer?.ownerId ?? selectedOwner);
  const [requiredDate, setRequiredDate] = useState(transfer?.requiredDate ?? "");
  const [note, setNote] = useState(transfer?.note ?? "");
  const [lines, setLines] = useState<Line[]>(() =>
    transfer
      ? transfer.lines.map((l) => ({
          key: ++seq, uomId: l.uomId, qty: String(l.qty),
          product: { id: l.productId, sku: l.sku, name: l.productName, baseUomId: -1, trackLot: false, trackExpiry: false },
        }))
      : [emptyLine()],
  );
  const [error, setError] = useState<string | null>(null);
  const [fieldErrors, setFieldErrors] = useState<Record<string, string>>({});
  const [saving, setSaving] = useState(false);
  const from = fromId ?? current;

  const { data: destinations } = useQuery({ queryKey: ["transfer-destinations"], queryFn: () => api<WarehouseRef[]>("/transfers/destinations") });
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

  async function save() {
    setError(null);
    setFieldErrors({});
    const body = {
      fromWarehouseId: from, ownerId, toWarehouseId: toId ? Number(toId) : null, requiredDate: requiredDate || null, note: note || null,
      version: transfer?.version,
      lines: lines.filter((l) => l.product).map((l) => ({
        productId: l.product!.id, uomId: l.uomId ?? l.product!.baseUomId, qty: l.qty === "" ? null : Number(l.qty),
      })),
    };
    setSaving(true);
    try {
      const saved = await api<TransferView>(transfer ? `/transfers/${transfer.id}` : "/transfers", {
        method: transfer ? "PUT" : "POST", body: JSON.stringify(body),
      });
      await qc.invalidateQueries({ queryKey: ["transfers"] });
      qc.setQueryData(["transfer", saved.id], saved);
      router.push(`/inventory/transfers/${saved.id}`);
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
        <OwnerField value={ownerId} disabled={!!transfer} onChange={setOwnerId} />
        <Field label={t("from")}>
          <select className={inputClass} value={from ?? ""} onChange={(e) => setFromId(Number(e.target.value))}>
            {mine.map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
          </select>
        </Field>
        <Field label={t("to")}>
          <select className={inputClass} value={toId} onChange={(e) => setToId(e.target.value)}>
            <option value="">—</option>
            {destinations?.filter((w) => w.id !== from).map((w) => <option key={w.id} value={w.id}>{w.code} · {w.name}</option>)}
          </select>
        </Field>
        <Field label={t("requiredDate")}>
          <input type="date" className={inputClass} value={requiredDate} onChange={(e) => setRequiredDate(e.target.value)} />
        </Field>
        <Field label={t("note")}>
          <input className={inputClass} value={note} onChange={(e) => setNote(e.target.value)} />
        </Field>
      </Card>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-left text-slate-500">
            <tr>
              <th className="w-10 px-3 py-2">#</th>
              <th className="min-w-72 px-3 py-2">{t("product")}</th>
              <th className="w-56 px-3 py-2">{t("uom")}</th>
              <th className="w-36 px-3 py-2 text-right">{t("qty")}</th>
              <th className="w-36 px-3 py-2 text-right">{t("availableAtSource")}</th>
              <th className="w-10 px-3 py-2" />
            </tr>
          </thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={l.key} className="border-t border-slate-100 align-top">
                <td className="px-3 py-2 text-slate-400">{i + 1}</td>
                <td className="px-3 py-2">
                  <ProductPicker ownerId={ownerId} value={l.product} placeholder={ti("productPlaceholder")} onChange={(p) => update(l.key, { product: p, uomId: p.baseUomId })} />
                </td>
                <td className="px-3 py-2"><UomSelect product={l.product} value={l.uomId} uoms={uoms} onChange={(id) => update(l.key, { uomId: id })} /></td>
                <td className="px-3 py-2">
                  <input type="number" min="0" step="any" className={`${inputClass} text-right`} value={l.qty} onChange={(e) => update(l.key, { qty: e.target.value })} />
                  {fieldErrors[`lines[${i}].qty`] && <p className="mt-1 text-xs text-red-600">{fieldErrors[`lines[${i}].qty`]}</p>}
                </td>
                <td className="px-3 py-2 pt-4 text-right">{from && <Available warehouseId={from} product={l.product} />}</td>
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
        <Button variant="primary" disabled={saving || !from || !toId} onClick={save}>{saving ? tc("saving") : tc("save")}</Button>
        <Button onClick={() => router.back()}>{tc("cancel")}</Button>
      </div>
    </div>
  );
}
