"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { api, errorText, type PageResponse } from "@/lib/api";
import type { Dock, OrderSummary, Receipt } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Receiving on the PDA: continue an open receipt, or open one for an expected order at a dock. */
export default function PdaReceiveList() {
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const [dock, setDock] = useState("");
  const [error, setError] = useState<string | null>(null);
  const wh = String(warehouseId ?? "");
  const { data: open } = useQuery({
    queryKey: ["receipts", "pda-open-list", wh], enabled: !!wh,
    queryFn: () => api<PageResponse<Receipt>>(`/receipts?warehouseId=${wh}&status=IN_PROGRESS&size=50`),
  });
  const { data: confirmed } = useQuery({
    queryKey: ["inbound-orders", "pda", wh, "CONFIRMED"], enabled: !!wh,
    queryFn: () => api<PageResponse<OrderSummary>>(`/inbound-orders?warehouseId=${wh}&status=CONFIRMED&size=50`),
  });
  const { data: receiving } = useQuery({
    queryKey: ["inbound-orders", "pda", wh, "RECEIVING"], enabled: !!wh,
    queryFn: () => api<PageResponse<OrderSummary>>(`/inbound-orders?warehouseId=${wh}&status=RECEIVING&size=50`),
  });
  const { data: docks } = useQuery({ queryKey: ["docks", wh], enabled: !!wh, queryFn: () => api<Dock[]>(`/inbound/docks?warehouseId=${wh}`) });

  async function start(orderId: number) {
    setError(null);
    try {
      const r = await api<Receipt>(`/inbound-orders/${orderId}/receipts`, { method: "POST", body: JSON.stringify({ dockLocationId: Number(dock || docks?.[0]?.id) }) });
      router.push(`/pda/receive/${r.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  const openOrderIds = new Set(open?.content.map((r) => r.inboundOrderId));
  const orders = [...(receiving?.content ?? []), ...(confirmed?.content ?? [])].filter((o) => !openOrderIds.has(o.id));
  return (
    <div className="space-y-4">
      <h1 className="text-lg font-semibold">{t("tile.receive")}</h1>
      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {open && open.content.length > 0 && (
        <section>
          <h2 className="mb-2 text-sm font-semibold uppercase text-slate-500">{t("openReceipts")}</h2>
          <div className="space-y-2">
            {open.content.map((r) => (
              <Link key={r.id} href={`/pda/receive/${r.id}`} className="block rounded-xl bg-white p-3 shadow-sm">
                <div className="font-mono font-medium">{r.receiptNo}</div>
                <div className="text-sm text-slate-500">{r.orderNo} · {t("scanCount", { n: r.lines.length })}</div>
              </Link>
            ))}
          </div>
        </section>
      )}
      <section>
        <h2 className="mb-2 text-sm font-semibold uppercase text-slate-500">{t("expectedOrders")}</h2>
        <select value={dock} onChange={(e) => setDock(e.target.value)} className="mb-2 h-12 w-full rounded-lg border border-slate-300 bg-white px-3">
          {docks?.map((d) => <option key={d.id} value={d.id}>{t("dock")}: {d.code}</option>)}
        </select>
        {docks?.length === 0 && <p className="rounded-lg bg-amber-100 p-3 text-amber-900">{t("noDock")}</p>}
        <div className="space-y-2">
          {orders.length === 0 && <p className="rounded-xl bg-white p-4 text-slate-500">{tc("empty")}</p>}
          {orders.map((o) => (
            <button key={o.id} disabled={!docks?.length} onClick={() => start(o.id)} className="block w-full rounded-xl bg-white p-3 text-left shadow-sm active:bg-slate-50 disabled:opacity-50">
              <div className="flex justify-between"><span className="font-mono font-medium">{o.orderNo}</span><span className="text-sm text-slate-500">{o.progressPercent}%</span></div>
              <div className="text-sm text-slate-500">{o.supplierName ?? "—"}{o.externalRef ? ` · ${o.externalRef}` : ""}</div>
            </button>
          ))}
        </div>
      </section>
    </div>
  );
}
