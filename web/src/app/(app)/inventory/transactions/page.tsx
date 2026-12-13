"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Card, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { Txn } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const TYPES = ["", "RECEIPT", "PUTAWAY", "MOVE", "PICK", "SHIP", "ADJUST_IN", "ADJUST_OUT", "RETURN", "STATUS_CHANGE"];

/** Link from a ledger line to the document that caused it, where the web has a screen for it. */
function refHref(t: Txn): string | null {
  switch (t.refType) {
    case "STOCK_ADJUSTMENT": return `/inventory/adjustments/${t.refId}`;
    case "CYCLE_COUNT": return `/inventory/counts/${t.refId}`;
    case "SHIPMENT": return `/outbound/shipments/${t.refId}`;
    default: return null;
  }
}

/** Append-only stock ledger (INV-02): every change of the books with its document and reason. */
function Ledger() {
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const params = useSearchParams();
  const warehouseId = useWarehouseId();
  const [txnType, setTxnType] = useState("");
  const [fromDate, setFromDate] = useState("");
  const [toDate, setToDate] = useState("");
  const [page, setPage] = useState(0);
  const query = new URLSearchParams({ warehouseId: String(warehouseId), page: String(page), size: "50" });
  const productId = params.get("productId");
  if (productId) query.set("productId", productId);
  if (txnType) query.set("txnType", txnType);
  if (fromDate) query.set("fromDate", fromDate);
  if (toDate) query.set("toDate", toDate);
  const { data } = useQuery({
    queryKey: ["ledger", query.toString()],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<Txn>>(`/inventory/transactions?${query}`),
  });

  return (
    <div>
      <h1 className="mb-3 text-2xl font-semibold">{t("ledgerTitle")}</h1>
      <div className="mb-3 flex flex-wrap items-end gap-3 text-sm">
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("txnType")}</span>
          <select className={inputClass} value={txnType} onChange={(e) => { setTxnType(e.target.value); setPage(0); }}>
            {TYPES.map((x) => <option key={x} value={x}>{x ? label(x) : t("all")}</option>)}
          </select>
        </label>
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("fromDate")}</span>
          <input type="date" className={inputClass} value={fromDate} onChange={(e) => { setFromDate(e.target.value); setPage(0); }} />
        </label>
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("toDate")}</span>
          <input type="date" className={inputClass} value={toDate} onChange={(e) => { setToDate(e.target.value); setPage(0); }} />
        </label>
        {productId && <Link href="/inventory/transactions" className="pb-2 text-sky-700 hover:underline">✕ {data?.content[0]?.sku ?? productId}</Link>}
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("performedAt")}</Th><Th>{t("txnNo")}</Th><Th>{t("txnType")}</Th><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th>{t("from")}</Th><Th>{t("to")}</Th><Th right>{t("qty")}</Th><Th>{t("ref")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={9} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((x) => {
              const href = refHref(x);
              const sign = x.txnType === "ADJUST_OUT" || x.txnType === "SHIP" ? "−" : x.txnType === "ADJUST_IN" || x.txnType === "RECEIPT" || x.txnType === "RETURN" ? "+" : "";
              return (
                <tr key={x.id} className="border-t border-slate-100">
                  <Td className="whitespace-nowrap">{format.dateTime(new Date(x.performedAt), "dateTime")}</Td>
                  <Td mono>{x.txnNo}</Td>
                  <Td>{label(x.txnType)}</Td>
                  <Td mono>{x.sku}</Td>
                  <Td mono>{x.lotNo ?? "—"}</Td>
                  <Td>{x.fromLocationCode ? <span className="font-mono">{x.fromLocationCode}</span> : "—"} {x.fromStatus && x.fromStatus !== x.toStatus && <StatusBadge value={x.fromStatus} />}</Td>
                  <Td>{x.toLocationCode ? <span className="font-mono">{x.toLocationCode}</span> : "—"} {x.toStatus && x.fromStatus !== x.toStatus && <StatusBadge value={x.toStatus} />}</Td>
                  <Td right><b className={sign === "−" ? "text-red-700" : sign === "+" ? "text-emerald-700" : ""}>{sign}{format.number(x.qty, "qty")}</b></Td>
                  <Td className="text-xs">
                    {x.refType && (href ? <Link className="text-sky-700 hover:underline" href={href}>{x.refType} #{x.refId}</Link> : <span>{x.refType} #{x.refId}</span>)}
                    {x.reasonCode && <div className="text-slate-500">{label(x.reasonCode)}</div>}
                  </Td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
    </div>
  );
}

export default function Page() {
  return <Suspense><Ledger /></Suspense>;
}
