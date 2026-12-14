"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { ProductPicker, type Partner, type Product } from "@/components/inbound/order-form";
import { Button, ErrorText, Field, inputClass, Modal, Td, Th } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import type { ReturnableLine, ReturnView, ShippedOrder } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerField } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

type ManualLine = { key: number; product?: Product; qty: string };

/**
 * New / edit return (design doc 8.17). Against a shipped order the lines come from what was shipped, per lot, with
 * what is still returnable; without an order any product can be listed.
 */
export function ReturnForm({ onClose, existing }: { onClose: () => void; existing?: ReturnView }) {
  const t = useTranslations("returns");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const [mode, setMode] = useState<"order" | "manual">(existing && !existing.outboundOrderId ? "manual" : "order");
  const [q, setQ] = useState("");
  const [order, setOrder] = useState<ShippedOrder | null>(existing?.outboundOrderId
    ? { id: existing.outboundOrderId, orderNo: existing.orderNo ?? "", customerId: existing.customerId, customerName: existing.customerName } : null);
  // Return quantity per "orderLineId:lotId" of the returnable table
  const [qtys, setQtys] = useState<Record<string, string>>(() => Object.fromEntries((existing?.outboundOrderId ? existing.lines : [])
    .map((l) => [`${l.outboundOrderLineId}:${l.lotId ?? ""}`, String(l.qty)])));
  const [manual, setManual] = useState<ManualLine[]>(existing && !existing.outboundOrderId
    ? existing.lines.map((l, i) => ({ key: i, product: { id: l.productId, sku: l.sku, name: l.productName } as Product, qty: String(l.qty) }))
    : [{ key: 0, qty: "" }]);
  const { ownerId: selectedOwner } = useOwnerMode();
  const [ownerId, setOwnerId] = useState<number | null>(existing?.ownerId ?? selectedOwner);
  const [customerId, setCustomerId] = useState(existing?.customerId ? String(existing.customerId) : "");
  const [externalRef, setExternalRef] = useState(existing?.externalRef ?? "");
  const [reason, setReason] = useState(existing?.reason ?? "");
  const [note, setNote] = useState(existing?.note ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const { data: orders } = useQuery({
    queryKey: ["shipped-orders", warehouseId, q],
    enabled: mode === "order" && !order && warehouseId != null,
    queryFn: () => api<ShippedOrder[]>(`/return-orders/shipped-orders?${new URLSearchParams({ warehouseId: String(warehouseId), q })}`),
  });
  const { data: returnable } = useQuery({
    queryKey: ["returnable", order?.id, existing?.id],
    enabled: !!order,
    queryFn: () => api<ReturnableLine[]>(`/return-orders/returnable?outboundOrderId=${order!.id}${existing ? `&excludeReturnId=${existing.id}` : ""}`),
  });
  const { data: customers } = useQuery({
    queryKey: ["partners", "CUSTOMER", ownerId],
    enabled: mode === "manual",
    queryFn: () => api<PageResponse<Partner>>(`/partners?${new URLSearchParams(withOwner({ type: "CUSTOMER", isActive: "true", size: "200" }, ownerId))}`),
  });

  async function save() {
    setBusy(true);
    setError(null);
    try {
      const lines = mode === "order"
        ? (returnable ?? []).map((r) => ({ r, qty: Number(qtys[`${r.outboundOrderLineId}:${r.lotId ?? ""}`] || 0) })).filter((x) => x.qty > 0)
          .map(({ r, qty }) => ({ outboundOrderLineId: r.outboundOrderLineId, productId: r.productId, lotId: r.lotId ?? null, qty }))
        : manual.filter((m) => m.product && Number(m.qty) > 0).map((m) => ({ productId: m.product!.id, qty: Number(m.qty) }));
      const body = JSON.stringify({
        warehouseId, ownerId: mode === "manual" ? ownerId : null, outboundOrderId: mode === "order" ? order?.id : null, customerId: mode === "manual" && customerId ? Number(customerId) : null,
        externalRef: externalRef || null, reason: reason || null, note: note || null, lines, version: existing?.version,
      });
      const r = await api<ReturnView>(existing ? `/return-orders/${existing.id}` : "/return-orders", { method: existing ? "PUT" : "POST", body });
      await qc.invalidateQueries({ queryKey: ["returns"] });
      onClose();
      router.push(`/inbound/returns/${r.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  const hasLines = mode === "order"
    ? Object.values(qtys).some((v) => Number(v) > 0)
    : manual.some((m) => m.product && Number(m.qty) > 0);

  return (
    <Modal wide title={existing ? `${t("editReturn")} ${existing.returnNo}` : t("newReturn")} onClose={onClose}>
      {!existing && (
        <div className="mb-3 flex gap-1">
          {(["order", "manual"] as const).map((m) => (
            <button key={m} type="button" onClick={() => setMode(m)}
              className={`rounded-full px-3 py-1 text-sm ${mode === m ? "bg-slate-900 text-white" : "bg-white text-slate-600 ring-1 ring-slate-200"}`}>
              {m === "order" ? t("fromOrder") : t("manual")}
            </button>
          ))}
        </div>
      )}

      {mode === "order" && !order && (
        <div className="mb-3">
          <input className={inputClass} placeholder={t("findOrder")} value={q} onChange={(e) => setQ(e.target.value)} autoFocus />
          <ul className="mt-2 max-h-64 divide-y divide-slate-100 overflow-y-auto text-sm">
            {orders?.length === 0 && <li className="py-2 text-slate-400">{t("noOrders")}</li>}
            {orders?.map((o) => (
              <li key={o.id} className="flex items-center justify-between py-1.5">
                <span><span className="font-mono">{o.orderNo}</span> · {o.customerName ?? "—"}
                  {o.shippedAt && <span className="text-slate-400"> · {format.dateTime(new Date(o.shippedAt), "dateTime")}</span>}</span>
                <Button type="button" onClick={() => setOrder(o)}>{t("chooseOrder")}</Button>
              </li>
            ))}
          </ul>
        </div>
      )}

      {mode === "order" && order && (
        <div className="mb-3">
          <div className="mb-2 flex items-center gap-3 text-sm">
            <span>{t("order")}: <b className="font-mono">{order.orderNo}</b> · {order.customerName ?? "—"}</span>
            {!existing && <button type="button" className="text-sky-700 hover:underline" onClick={() => { setOrder(null); setQtys({}); }}>{t("changeOrder")}</button>}
          </div>
          <table className="w-full text-sm">
            <thead className="text-slate-500">
              <tr><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th right>{t("shipped")}</Th><Th right>{t("alreadyReturned")}</Th><Th right>{t("returnable")}</Th><Th right>{t("returnQty")}</Th></tr>
            </thead>
            <tbody>
              {returnable?.map((r) => {
                const key = `${r.outboundOrderLineId}:${r.lotId ?? ""}`;
                return (
                  <tr key={key} className="border-t border-slate-100">
                    <Td><span className="font-mono">{r.sku}</span> · {r.productName}</Td>
                    <Td mono>{r.lotNo ?? "—"}</Td>
                    <Td right>{format.number(r.shippedQty, "qty")}</Td>
                    <Td right>{format.number(r.returnedQty, "qty")}</Td>
                    <Td right><b>{format.number(r.returnableQty, "qty")}</b></Td>
                    <Td right>
                      <input type="number" min={0} max={r.returnableQty} disabled={r.returnableQty <= 0} className={`${inputClass} w-24 text-right`}
                        value={qtys[key] ?? ""} onChange={(e) => setQtys((s) => ({ ...s, [key]: e.target.value }))} />
                    </Td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}

      {mode === "manual" && (
        <div className="mb-3 space-y-2">
          <OwnerField value={ownerId} disabled={!!existing} onChange={(id) => { setOwnerId(id); setCustomerId(""); }} />
          <Field label={t("customer")}>
            <select className={inputClass} value={customerId} onChange={(e) => setCustomerId(e.target.value)}>
              <option value="">—</option>
              {customers?.content.map((c) => <option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
            </select>
          </Field>
          {manual.map((m) => (
            <div key={m.key} className="flex items-center gap-2">
              <div className="flex-1">
                <ProductPicker ownerId={ownerId} value={m.product} placeholder={t("product")}
                  onChange={(p) => setManual((ms) => ms.map((x) => (x.key === m.key ? { ...x, product: p } : x)))} />
              </div>
              <input type="number" min={0} className={`${inputClass} w-28 text-right`} placeholder={t("qty")} value={m.qty}
                onChange={(e) => setManual((ms) => ms.map((x) => (x.key === m.key ? { ...x, qty: e.target.value } : x)))} />
              <button type="button" className="text-red-600" aria-label={t("removeLine")} onClick={() => setManual((ms) => ms.filter((x) => x.key !== m.key))}>✕</button>
            </div>
          ))}
          <Button type="button" onClick={() => setManual((ms) => [...ms, { key: Date.now(), qty: "" }])}>+ {t("addLine")}</Button>
        </div>
      )}

      <div className="grid grid-cols-2 gap-3">
        <Field label={t("externalRef")}><input className={inputClass} value={externalRef} onChange={(e) => setExternalRef(e.target.value)} /></Field>
        <Field label={t("reason")}><input className={inputClass} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
        <Field label={t("note")} className="col-span-2"><textarea className={inputClass} rows={2} value={note} onChange={(e) => setNote(e.target.value)} /></Field>
      </div>
      <div className="mt-3"><ErrorText>{error}</ErrorText></div>
      <div className="mt-3 flex justify-end gap-2">
        <Button onClick={onClose}>{t("cancel")}</Button>
        <Button variant="primary" disabled={busy || !hasLines || (mode === "order" && !order)} onClick={save}>{existing ? t("save") : t("create")}</Button>
      </div>
    </Modal>
  );
}
