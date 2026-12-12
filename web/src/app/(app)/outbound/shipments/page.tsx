"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, Modal, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { Shipment, ShipmentSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const STATUSES = ["", "PACKING", "READY", "SHIPPED", "DELIVERED"];
type Partner = { id: number; code: string; name: string };

/** Shipments (dispatch): one per truck / carrier pickup; cartons are scanned onto it at the dock. */
export default function ShipmentsPage() {
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const canManage = getUser()?.permissions.includes("SHIPMENT_MANAGE");
  const [status, setStatus] = useState("");
  const [open, setOpen] = useState(false);
  const [carrierId, setCarrierId] = useState("");
  const [trackingNo, setTrackingNo] = useState("");
  const [error, setError] = useState<string | null>(null);

  const { data, isLoading, error: loadError } = useQuery({
    queryKey: ["shipments", warehouseId, status],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<ShipmentSummary>>(`/shipments?${new URLSearchParams({ warehouseId: String(warehouseId), status, size: "50" })}`),
  });
  const { data: carriers } = useQuery({
    queryKey: ["partners", "CARRIER"], enabled: open,
    queryFn: () => api<PageResponse<Partner>>("/partners?type=CARRIER&isActive=true&size=200"),
  });

  async function create() {
    setError(null);
    try {
      const s = await api<Shipment>("/shipments", {
        method: "POST", body: JSON.stringify({ warehouseId, carrierId: carrierId ? Number(carrierId) : null, trackingNo: trackingNo || null }),
      });
      router.push(`/outbound/shipments/${s.id}`);
    } catch (e) { setError(errorText(e, tc("error"))); }
  }

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("shipments")}</h1>
        {canManage && <Button variant="primary" onClick={() => setOpen(true)}>+ {t("newShipment")}</Button>}
      </div>
      <div className="mb-3 flex flex-wrap gap-1 border-b border-slate-200">
        {STATUSES.map((s) => (
          <button key={s || "all"} onClick={() => setStatus(s)}
            className={`-mb-px border-b-2 px-3 py-2 text-sm ${status === s ? "border-slate-900 font-medium" : "border-transparent text-slate-500 hover:text-slate-800"}`}>
            {s ? label(s) : tc("all")}
          </button>
        ))}
      </div>
      <ErrorText>{loadError ? errorText(loadError, tc("error")) : null}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("shipmentNo")}</Th><Th>{t("carrier")}</Th><Th>{t("trackingNo")}</Th><Th right>{t("orderCount")}</Th><Th right>{t("packages")}</Th><Th>{t("shippedAt")}</Th><Th>{t("status")}</Th></tr>
          </thead>
          <tbody>
            {isLoading && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{tc("loading")}</td></tr>}
            {data?.content.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
            {data?.content.map((s) => (
              <tr key={s.id} className="border-t border-slate-100 hover:bg-slate-50">
                <Td mono><Link href={`/outbound/shipments/${s.id}`} className="font-medium text-blue-700 hover:underline">{s.shipmentNo}</Link></Td>
                <Td>{s.carrierName ?? "—"}</Td>
                <Td mono>{s.trackingNo ?? "—"}</Td>
                <Td right>{s.orderCount}</Td>
                <Td right>{s.packageCount}</Td>
                <Td>{s.shippedAt ? format.dateTime(new Date(s.shippedAt), "dateTime") : "—"}</Td>
                <Td><StatusBadge value={s.status} /></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {open && (
        <Modal title={t("newShipment")} onClose={() => setOpen(false)}>
          <div className="space-y-3">
            <ErrorText>{error}</ErrorText>
            <Field label={t("carrier")}>
              <select className={inputClass} value={carrierId} onChange={(e) => setCarrierId(e.target.value)}>
                <option value="">—</option>
                {carriers?.content.map((c) => <option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
              </select>
            </Field>
            <Field label={t("trackingNo")}><input className={inputClass} value={trackingNo} onChange={(e) => setTrackingNo(e.target.value)} /></Field>
            <div className="flex justify-end gap-2">
              <Button onClick={() => setOpen(false)}>{tc("cancel")}</Button>
              <Button variant="primary" onClick={create}>{tc("save")}</Button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  );
}
