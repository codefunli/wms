"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Td, Th, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { Shipment } from "@/lib/types";

/** Dispatch at the dock: scan carton labels onto the shipment, check every order is complete, confirm shipping. */
export default function ShipmentDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const canManage = getUser()?.permissions.includes("SHIPMENT_MANAGE");
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [tracking, setTracking] = useState<string | null>(null);

  const { data: s, error: loadError } = useQuery({ queryKey: ["shipment", Number(id)], queryFn: () => api<Shipment>(`/shipments/${id}`) });
  const refresh = () => Promise.all([qc.invalidateQueries({ queryKey: ["shipment", Number(id)] }), qc.invalidateQueries({ queryKey: ["shipments"] })]);

  async function run(fn: () => Promise<unknown>, ok?: string) {
    setBusy(true); setError(null); setNotice(null);
    try { await fn(); await refresh(); feedback(true); if (ok) setNotice(ok); } catch (e) { feedback(false); setError(errorText(e, tc("error"))); } finally { setBusy(false); }
  }

  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!s) return <p className="text-slate-400">{tc("loading")}</p>;
  const editable = canManage && s.status !== "SHIPPED" && s.status !== "CANCELLED";
  const trackingNo = tracking ?? s.trackingNo ?? "";

  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/outbound/shipments" className="hover:underline">{t("shipments")}</Link> / <span className="font-mono">{s.shipmentNo}</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <h1 className="font-mono text-2xl font-semibold">{s.shipmentNo}</h1>
          <StatusBadge value={s.status} large />
        </div>
        {editable && (
          <Button variant="primary" disabled={busy || s.packageCount === 0}
            onClick={() => window.confirm(t("askShip", { n: s.packageCount })) && run(() => api(`/shipments/${s.id}/ship`, {
              method: "POST", body: JSON.stringify({ version: s.version, trackingNo: trackingNo || null }),
            }), t("shippedNotice"))}>
            🚚 {t("confirmShip")}
          </Button>
        )}
      </div>
      <div className="mb-4 space-y-2">
        <ErrorText>{error}</ErrorText>
        {notice && <p className="rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{notice}</p>}
      </div>

      <Card className="mb-4 grid grid-cols-2 gap-4 p-4 text-sm md:grid-cols-5">
        <div><div className="text-xs text-slate-500">{t("carrier")}</div><div>{s.carrierName ?? "—"}</div></div>
        <div>
          <div className="text-xs text-slate-500">{t("trackingNo")}</div>
          {editable ? <input className={inputClass} value={trackingNo} onChange={(e) => setTracking(e.target.value)} /> : <div className="font-mono">{s.trackingNo ?? "—"}</div>}
        </div>
        <div><div className="text-xs text-slate-500">{t("packages")}</div><div className="text-xl font-semibold">{s.packageCount}</div></div>
        <div><div className="text-xs text-slate-500">{t("totalWeight")}</div><div className="text-xl font-semibold">{format.number(s.totalWeightKg ?? 0, "qty")} kg</div></div>
        <div><div className="text-xs text-slate-500">{t("shippedAt")}</div><div>{s.shippedAt ? `${format.dateTime(new Date(s.shippedAt), "dateTime")} · ${s.shippedByName ?? ""}` : "—"}</div></div>
      </Card>

      {editable && (
        <Card className="mb-4 p-4">
          <div className="mb-1 text-xs font-semibold uppercase text-slate-500">{t("scanCartons")}</div>
          <div className="w-96">
            <ScanInput onScan={(c) => run(() => api(`/shipments/${s.id}/packages`, { method: "POST", body: JSON.stringify({ packageNos: [c] }) }), `✓ ${c}`)}
              placeholder={`▮▮▮  ${t("scanCartonPlaceholder")}`} disabled={busy} state={error ? "error" : "idle"} />
          </div>
        </Card>
      )}

      <div className="grid gap-4 xl:grid-cols-2">
        <div>
          <h2 className="mb-2 font-semibold">{t("orders")}</h2>
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-slate-500"><tr><Th>{t("orderNo")}</Th><Th>{t("customer")}</Th><Th right>{t("packages")}</Th><Th>{t("status")}</Th></tr></thead>
              <tbody>
                {s.orders.length === 0 && <tr><td colSpan={4} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
                {s.orders.map((o) => (
                  <tr key={o.id} className="border-t border-slate-100">
                    <Td mono><Link href={`/outbound/orders/${o.id}`} className="text-blue-700 hover:underline">{o.orderNo}</Link></Td>
                    <Td>{o.customerName ?? "—"}</Td>
                    <Td right className={o.packagesOnShipment < o.packageCount ? "font-medium text-amber-700" : "text-emerald-700"}>{o.packagesOnShipment}/{o.packageCount}</Td>
                    <Td><StatusBadge value={o.status} /></Td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </div>
        <div>
          <h2 className="mb-2 font-semibold">{t("packages")}</h2>
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-slate-500"><tr><Th>{t("carton")}</Th><Th>{t("orderNo")}</Th><Th right>{t("weightKg")}</Th><Th right>{t("items")}</Th>{editable && <Th />}</tr></thead>
              <tbody>
                {s.packages.length === 0 && <tr><td colSpan={5} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
                {s.packages.map((p) => (
                  <tr key={p.id} className="border-t border-slate-100">
                    <Td mono>{p.packageNo}</Td>
                    <Td mono>{p.orderNo}</Td>
                    <Td right>{p.weightKg ?? "—"}</Td>
                    <Td right>{p.items.reduce((a, i) => a + i.qty, 0)}</Td>
                    {editable && (
                      <Td right>
                        <button aria-label={tc("remove")} className="text-slate-400 hover:text-red-600" onClick={() => run(() => api(`/shipments/${s.id}/packages/${p.id}`, { method: "DELETE" }))}>✕</button>
                      </Td>
                    )}
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </div>
      </div>
    </div>
  );
}
