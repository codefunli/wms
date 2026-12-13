"use client";

import { useFormatter, useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { ProductPicker, type Product } from "@/components/inbound/order-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, ErrorText, Field, inputClass, Modal, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { AdjustmentView, Balance } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Reasons a user may choose; COUNT_DIFF only comes from a completed stock count. */
export const MANUAL_REASONS = ["DAMAGE", "LOSS", "FOUND", "EXPIRED", "DATA_ERROR"];

type Row = { key: number; locationId: number; locationCode: string; productId: number; sku: string; lotId?: number | null; lotNo?: string | null; status: string; current: number; qtyAfter: string };

/**
 * New / edit adjustment: pick a bin, then the stock rows found there (product, lot, status) appear with their
 * current quantity; enter the correct quantity. Products not yet at the bin can be added with quantity 0.
 */
export function AdjustmentForm({ onClose, existing }: { onClose: () => void; existing?: AdjustmentView }) {
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const [reason, setReason] = useState(existing?.reasonCode ?? "DAMAGE");
  const [note, setNote] = useState(existing?.note ?? "");
  const [rows, setRows] = useState<Row[]>(existing?.lines.map((l, i) => ({
    key: i, locationId: l.locationId, locationCode: l.locationCode, productId: l.productId, sku: l.sku, lotId: l.lotId, lotNo: l.lotNo,
    status: l.status, current: l.qtyBefore, qtyAfter: String(l.qtyAfter),
  })) ?? []);
  const [code, setCode] = useState("");
  const [bin, setBin] = useState<{ id: number; code: string; balances: Balance[] } | null>(null);
  const [extra, setExtra] = useState<Product | undefined>();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function lookup() {
    setError(null);
    try {
      const l = await api<{ id: number; code: string }>(`/locations/lookup?${new URLSearchParams({ warehouseId: String(warehouseId), code: code.trim() })}`);
      setBin({ id: l.id, code: l.code, balances: await api<Balance[]>(`/inventory/by-location/${l.id}`) });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  function add(r: Omit<Row, "key" | "qtyAfter">) {
    if (rows.some((x) => x.locationId === r.locationId && x.productId === r.productId && (x.lotId ?? null) === (r.lotId ?? null) && x.status === r.status)) return;
    setRows((rs) => [...rs, { ...r, key: Date.now() + Math.random(), qtyAfter: String(r.current) }]);
  }

  async function save() {
    setBusy(true);
    setError(null);
    try {
      const body = JSON.stringify({
        warehouseId, reasonCode: reason, note: note || null, version: existing?.version,
        lines: rows.map((r) => ({ locationId: r.locationId, productId: r.productId, lotId: r.lotId ?? null, status: r.status, qtyAfter: Number(r.qtyAfter) })),
      });
      const a = await api<AdjustmentView>(existing ? `/stock-adjustments/${existing.id}` : "/stock-adjustments", { method: existing ? "PUT" : "POST", body });
      onClose();
      router.push(`/inventory/adjustments/${a.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal wide title={existing ? existing.adjNo : t("newAdjustment")} onClose={onClose}>
      <div className="mb-3 grid grid-cols-2 gap-3">
        <Field label={t("reasonCode")}>
          <select className={inputClass} value={reason} onChange={(e) => setReason(e.target.value)}>
            {MANUAL_REASONS.map((r) => <option key={r} value={r}>{label(r)}</option>)}
          </select>
        </Field>
        <Field label={t("note")}><input className={inputClass} value={note} onChange={(e) => setNote(e.target.value)} /></Field>
      </div>
      <fieldset className="mb-3 rounded-md border border-slate-200 p-3">
        <legend className="px-1 text-xs font-semibold uppercase text-slate-500">{t("addLine")}</legend>
        <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); lookup(); }}>
          <input className={`${inputClass} font-mono`} placeholder={t("lookupLocation")} value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} />
          <Button type="submit">↵</Button>
        </form>
        {bin && (
          <div className="mt-2 space-y-1 text-sm">
            {bin.balances.filter((b) => b.qtyOnHand > 0).map((b) => (
              <button key={b.id} type="button" onClick={() => add({ locationId: bin.id, locationCode: bin.code, productId: b.productId, sku: b.sku, lotId: b.lotId, lotNo: b.lotNo, status: b.status, current: b.qtyOnHand })}
                className="flex w-full items-center justify-between rounded px-2 py-1 text-left hover:bg-slate-50">
                <span><span className="font-mono">{b.sku}</span>{b.lotNo && ` · ${b.lotNo}`} · {label(b.status)}</span>
                <span className="tabular-nums">{format.number(b.qtyOnHand, "qty")} +</span>
              </button>
            ))}
            <div className="flex items-center gap-2 pt-1">
              <div className="flex-1"><ProductPicker value={extra} placeholder={t("product")} onChange={setExtra} /></div>
              <Button type="button" disabled={!extra || extra.trackLot} onClick={() => extra && add({ locationId: bin.id, locationCode: bin.code, productId: extra.id, sku: extra.sku, status: "AVAILABLE", current: 0 })}>+</Button>
            </div>
          </div>
        )}
      </fieldset>
      {rows.length > 0 && (
        <table className="mb-3 w-full text-sm">
          <thead className="text-slate-500"><tr><Th>{t("location")}</Th><Th>{t("product")}</Th><Th>{t("status")}</Th><Th right>{t("currentQty")}</Th><Th right>{t("newQty")}</Th><Th /></tr></thead>
          <tbody>
            {rows.map((r) => (
              <tr key={r.key} className="border-t border-slate-100">
                <Td mono>{r.locationCode}</Td>
                <Td><span className="font-mono">{r.sku}</span>{r.lotNo && <span className="text-slate-500"> · {r.lotNo}</span>}</Td>
                <Td><StatusBadge value={r.status} /></Td>
                <Td right>{format.number(r.current, "qty")}</Td>
                <Td right>
                  <input type="number" min={0} className={`${inputClass} w-24 text-right`} value={r.qtyAfter}
                    onChange={(e) => setRows((rs) => rs.map((x) => (x.key === r.key ? { ...x, qtyAfter: e.target.value } : x)))} />
                </Td>
                <Td><button type="button" className="text-red-600" aria-label={t("removeLine")} onClick={() => setRows((rs) => rs.filter((x) => x.key !== r.key))}>✕</button></Td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
      <ErrorText>{error}</ErrorText>
      <div className="mt-3 flex justify-end gap-2">
        <Button onClick={onClose}>{t("cancel")}</Button>
        <Button variant="primary" disabled={busy || rows.length === 0 || rows.some((r) => r.qtyAfter === "" || Number(r.qtyAfter) < 0)} onClick={save}>{t("save")}</Button>
      </div>
    </Modal>
  );
}
