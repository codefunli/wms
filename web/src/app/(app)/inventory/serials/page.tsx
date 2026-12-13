"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import { ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { Card, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { SerialDetail, SerialEvent, SerialRow } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const STATUSES = ["", "IN_STOCK", "PACKED", "SHIPPED", "IN_RETURN", "SCRAPPED", "RETURNED_TO_VENDOR"];

/** Link from a serial event to its document, where the web has a screen for it. */
function refHref(e: SerialEvent): string | null {
  switch (e.refType) {
    case "SHIPMENT": return `/outbound/shipments/${e.refId}`;
    case "RETURN_ORDER": return `/inbound/returns/${e.refId}`;
    default: return null;
  }
}

/**
 * Serial lookup (design doc 8.25): scan or type a serial to see where the unit is, which order and customer it
 * went to, and its history. A search with a serial looks across every warehouse the user may see; without one the
 * list shows the current warehouse.
 */
function Serials() {
  const t = useTranslations("serials");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const params = useSearchParams();
  const warehouseId = useWarehouseId();
  const q = params.get("q") ?? "";
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const query = new URLSearchParams({ page: String(page), size: "50" });
  if (q) query.set("q", q);
  else if (warehouseId != null) query.set("warehouseId", String(warehouseId));
  if (status) query.set("status", status);
  const { data } = useQuery({
    queryKey: ["serials", query.toString()],
    enabled: warehouseId != null || !!q,
    queryFn: () => api<PageResponse<SerialRow>>(`/serials?${query}`),
  });

  function search(code: string) {
    setPage(0);
    router.replace(code.trim() ? `/inventory/serials?q=${encodeURIComponent(code.trim())}` : "/inventory/serials");
  }

  return (
    <div>
      <h1 className="mb-3 text-2xl font-semibold">{t("title")}</h1>
      <div className="mb-3 flex flex-wrap items-end gap-3 text-sm">
        <div className="w-80"><ScanInput onScan={search} placeholder={`▮▮▮  ${t("searchPlaceholder")}`} autoRefocus={false} /></div>
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("status")}</span>
          <select className={inputClass} value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }}>
            {STATUSES.map((x) => <option key={x} value={x}>{x ? label(x) : t("all")}</option>)}
          </select>
        </label>
        {q && <Link href="/inventory/serials" className="pb-2 text-sky-700 hover:underline">✕ {q}</Link>}
        <span className="pb-2 text-xs text-slate-500">{q ? t("allWarehouses") : t("thisWarehouse")}</span>
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("serial")}</Th><Th>{t("product")}</Th><Th>{t("status")}</Th><Th>{t("warehouse")}</Th><Th>{t("lot")}</Th><Th>{t("order")}</Th><Th>{t("customer")}</Th><Th>{t("receivedAt")}</Th><Th>{t("shippedAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={9} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((x) => (
              <tr key={x.id} className="cursor-pointer border-t border-slate-100 hover:bg-slate-50" onClick={() => setOpenId(x.id)}>
                <Td mono className="font-semibold">{x.serialNo}</Td>
                <Td><span className="font-mono">{x.sku}</span> · {x.productName}</Td>
                <Td><StatusBadge value={x.status} /></Td>
                <Td mono>{x.warehouseCode}</Td>
                <Td mono>{x.lotNo ?? "—"}</Td>
                <Td mono>{x.orderNo ?? "—"}</Td>
                <Td>{x.customerName ?? "—"}</Td>
                <Td className="whitespace-nowrap">{x.receivedAt ? format.dateTime(new Date(x.receivedAt), "dateTime") : "—"}</Td>
                <Td className="whitespace-nowrap">{x.shippedAt ? format.dateTime(new Date(x.shippedAt), "dateTime") : "—"}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {openId != null && <SerialDialog id={openId} onClose={() => setOpenId(null)} />}
    </div>
  );
}

function SerialDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const t = useTranslations("serials");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const { data } = useQuery({ queryKey: ["serial", id], queryFn: () => api<SerialDetail>(`/serials/${id}`) });
  const s = data?.serial;
  return (
    <Modal wide title={s ? `${s.serialNo} · ${s.sku}` : tc("loading")} onClose={onClose}>
      {data && s && (
        <div className="space-y-4 text-sm">
          <dl className="grid grid-cols-2 gap-x-4 gap-y-1">
            <dt className="text-slate-500">{t("product")}</dt><dd>{s.productName}</dd>
            <dt className="text-slate-500">{t("status")}</dt><dd><StatusBadge value={s.status} /> <span className="font-mono">{s.warehouseCode}</span></dd>
            {s.lotNo && <><dt className="text-slate-500">{t("lot")}</dt><dd className="font-mono">{s.lotNo}</dd></>}
            {data.receiptNo && <><dt className="text-slate-500">{t("receipt")}</dt><dd className="font-mono">{data.receiptNo}</dd></>}
            {s.orderNo && <><dt className="text-slate-500">{t("order")}</dt><dd className="font-mono">{s.orderNo}{s.customerName && <span className="font-sans"> · {s.customerName}</span>}</dd></>}
            {data.packageNo && <><dt className="text-slate-500">{t("package")}</dt><dd className="font-mono">{data.packageNo}</dd></>}
            {data.returnNo && <><dt className="text-slate-500">{t("return")}</dt><dd className="font-mono">{data.returnNo}</dd></>}
          </dl>
          <div>
            <h3 className="mb-1 text-xs font-semibold uppercase text-slate-500">{t("history")}</h3>
            <ol className="space-y-1 border-l-2 border-slate-200 pl-3">
              {data.events.map((e) => {
                const href = refHref(e);
                return (
                  <li key={e.id}>
                    <div className="flex flex-wrap items-center gap-2">
                      <b>{t(`event.${e.event}`)}</b>
                      {e.toStatus && <StatusBadge value={e.toStatus} />}
                      {e.refNo && (href ? <Link className="font-mono text-sky-700 hover:underline" href={href}>{e.refNo}</Link> : <span className="font-mono">{e.refNo}</span>)}
                    </div>
                    <div className="text-xs text-slate-500">
                      {format.dateTime(new Date(e.at), "dateTime")} · {e.warehouseCode}{e.by && ` · ${e.by}`}
                      {e.fromStatus && <span> · {label(e.fromStatus)} → {e.toStatus ? label(e.toStatus) : ""}</span>}
                    </div>
                  </li>
                );
              })}
            </ol>
          </div>
        </div>
      )}
    </Modal>
  );
}

export default function Page() {
  return <Suspense><Serials /></Suspense>;
}
