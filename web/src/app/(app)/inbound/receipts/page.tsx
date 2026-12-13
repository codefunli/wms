"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { QcButtons } from "@/components/inbound/qc-buttons";
import { LabelMenu } from "@/components/inbound/label-menu";
import { StatusBadge } from "@/components/status-badge";
import { Card, LinkButton, Tabs, Td, Th } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { Receipt } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

type View = "qc" | "open" | "all";

/** Receiving sessions and the QC inspection queue (lines waiting for a QC decision). */
export default function ReceiptsPage() {
  const t = useTranslations("inbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const perms = getUser()?.permissions ?? [];
  const [view, setView] = useState<View>("qc");

  const { data, isLoading } = useQuery({
    queryKey: ["receipts", "list", warehouseId, view],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<Receipt>>(`/receipts?${new URLSearchParams({
      warehouseId: String(warehouseId), size: "100", ...(view === "open" ? { status: "IN_PROGRESS" } : {}),
    })}`),
  });
  const queue = (data?.content ?? []).flatMap((r) => r.lines.filter((l) => l.qcStatus === "PENDING" || l.qcStatus === "QUARANTINE").map((l) => ({ ...l, r })));

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("receipts")}</h1>
      <Tabs<View> value={view} onChange={setView} tabs={[
        { key: "qc", label: `${t("qcQueue")}${view === "qc" && data ? ` (${queue.length})` : ""}` },
        { key: "open", label: t("openReceipts") },
        { key: "all", label: tc("all") },
      ]} />
      {isLoading && <p className="mt-4 text-slate-400">{tc("loading")}</p>}

      {view === "qc" && data && (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500"><tr><Th>{t("receiptNo")}</Th><Th>{t("orderNo")}</Th><Th>{t("product")}</Th><Th>{t("lotExpiry")}</Th><Th>{t("location")}</Th><Th right>{t("qty")}</Th><Th>QC</Th><Th /></tr></thead>
            <tbody>
              {queue.length === 0 && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{t("qcEmpty")}</td></tr>}
              {queue.map((l) => (
                <tr key={l.id} className="border-t border-slate-100">
                  <Td mono>{l.r.receiptNo}</Td>
                  <Td mono><Link className="text-blue-700 hover:underline" href={`/inbound/orders/${l.r.inboundOrderId}`}>{l.r.orderNo}</Link></Td>
                  <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                  <Td>{l.lotNo ?? "—"}{l.expiryDate && <span className="text-slate-500"> · {format.dateTime(new Date(l.expiryDate), "date")}</span>}</Td>
                  <Td mono>{l.locationCode}</Td>
                  <Td right>{format.number(l.qty - l.damagedQty, "qty")}</Td>
                  <Td><StatusBadge value={l.qcStatus} /></Td>
                  <Td>{perms.includes("INBOUND_QC") && <QcButtons receiptId={l.r.id} lineId={l.id} current={l.qcStatus} onDone={() => qc.invalidateQueries({ queryKey: ["receipts"] })} />}</Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      {view !== "qc" && data && (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500"><tr><Th>{t("receiptNo")}</Th><Th>{t("orderNo")}</Th><Th right>{t("scanLines")}</Th><Th right>{t("qty")}</Th><Th>{t("receivedAt")}</Th><Th>{t("status")}</Th><Th /></tr></thead>
            <tbody>
              {data.content.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
              {data.content.map((r) => (
                <tr key={r.id} className="border-t border-slate-100">
                  <Td mono>{r.receiptNo}</Td>
                  <Td mono><Link className="text-blue-700 hover:underline" href={`/inbound/orders/${r.inboundOrderId}`}>{r.orderNo}</Link></Td>
                  <Td right>{r.lines.length}</Td>
                  <Td right>{format.number(r.lines.reduce((s, l) => s + l.qty, 0), "qty")}</Td>
                  <Td>{r.receivedAt ? format.dateTime(new Date(r.receivedAt), "dateTime") : "—"}</Td>
                  <Td><StatusBadge value={r.status} /></Td>
                  <Td className="text-right">
                    <div className="flex justify-end gap-2">
                      {r.status === "IN_PROGRESS" && perms.includes("INBOUND_RECEIVE") && <LinkButton href={`/pda/receive/${r.id}`}>{t("continueReceiving")}</LinkButton>}
                      {perms.includes("INBOUND_RECEIVE") && <LabelMenu receiptId={r.id} receiptNo={r.receiptNo} compact />}
                    </div>
                  </Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}
    </div>
  );
}
