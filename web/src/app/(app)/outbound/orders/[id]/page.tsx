"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { ShippingLabelMenu } from "@/components/outbound/print-menu";
import { StatusBadge } from "@/components/status-badge";
import { TaskTable } from "@/components/task-table";
import { Button, Card, ErrorText, Field, LinkButton, Modal, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, openPdf, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import { useOwnerMode } from "@/lib/owner";
import type { AllocationResult, OutboundOrder, PackingView, ReservationRow, Task } from "@/lib/types";

type Tab = "lines" | "reservations" | "tasks" | "packages";

/** Outbound order detail (design doc 9.5): header, per-line progress, reservations, pick tasks, cartons, actions. */
export default function OutboundOrderDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const { multi: multiOwner } = useOwnerMode();
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const qc = useQueryClient();
  const perms = getUser()?.permissions ?? [];
  const [tab, setTab] = useState<Tab>("lines");
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [allocOpen, setAllocOpen] = useState(false);
  const [strategy, setStrategy] = useState("");
  const [allowPartial, setAllowPartial] = useState(false);

  const { data: order, error: loadError } = useQuery({
    queryKey: ["outbound-order", Number(id)],
    queryFn: () => api<OutboundOrder>(`/outbound-orders/${id}`),
  });
  const { data: reservations } = useQuery({
    queryKey: ["outbound-order", Number(id), "reservations"],
    queryFn: () => api<ReservationRow[]>(`/outbound-orders/${id}/reservations`),
  });
  const { data: tasks } = useQuery({
    queryKey: ["outbound-order", Number(id), "tasks"],
    queryFn: () => api<PageResponse<Task>>(`/tasks?refType=OUTBOUND_ORDER&refId=${id}&size=200`),
  });
  const { data: packing } = useQuery({
    queryKey: ["outbound-order", Number(id), "packing"],
    enabled: !!order && ["PICKED", "PACKED", "SHIPPED", "PICKING"].includes(order.status),
    queryFn: () => api<PackingView>(`/outbound-orders/${id}/packing`),
  });

  const refresh = () => Promise.all([
    qc.invalidateQueries({ queryKey: ["outbound-order", Number(id)] }),
    qc.invalidateQueries({ queryKey: ["outbound-orders"] }),
  ]);

  async function run(fn: () => Promise<unknown>, ask?: string) {
    if (ask && !window.confirm(ask)) return;
    setError(null); setNotice(null); setBusy(true);
    try { await fn(); await refresh(); } catch (e) { setError(errorText(e, tc("error"))); } finally { setBusy(false); }
  }
  const post = (action: string, body: object = { version: order?.version }) =>
    api(`/outbound-orders/${id}/${action}`, { method: "POST", body: JSON.stringify(body) });

  async function allocate() {
    setAllocOpen(false);
    await run(async () => {
      const r = await api<AllocationResult>(`/outbound-orders/${id}/allocate`, {
        method: "POST", body: JSON.stringify({ version: order?.version, strategy: strategy || null, allowPartial }),
      });
      setNotice(r.fullyAllocated ? t("fullyAllocated") : t("partlyAllocated"));
      setTab("reservations");
    });
  }

  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!order) return <p className="text-slate-400">{tc("loading")}</p>;
  const can = (a: string) => order.actions.includes(a);
  const n = (v: number) => format.number(v, "qty");

  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/outbound/orders" className="hover:underline">{t("orders")}</Link> / <span className="font-mono">{order.orderNo}</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <h1 className="font-mono text-2xl font-semibold">{order.orderNo}</h1>
          <StatusBadge value={order.status} large />
          {order.priority <= 2 && <span className="rounded bg-red-50 px-2 py-0.5 text-sm font-medium text-red-700">{t("priority")} {order.priority}</span>}
        </div>
        <div className="flex flex-wrap gap-2">
          {packing && packing.packages.length > 0 && <ShippingLabelMenu path={`/outbound-orders/${order.id}/labels`} name={order.orderNo} />}
          {packing && packing.packages.length > 0 && (
            <Button onClick={() => openPdf(`/outbound-orders/${order.id}/delivery-note`).catch((e) => setError(errorText(e, tc("error"))))}>
              🖨 {t("deliveryNote")}
            </Button>
          )}
          {can("edit") && perms.includes("OUTBOUND_EDIT") && <LinkButton href={`/outbound/orders/${order.id}/edit`}>{tc("edit")}</LinkButton>}
          {can("delete") && perms.includes("OUTBOUND_EDIT") && (
            <Button variant="danger" disabled={busy} onClick={() => run(async () => {
              await api(`/outbound-orders/${order.id}?version=${order.version}`, { method: "DELETE" });
              router.replace("/outbound/orders");
            }, t("askDelete"))}>{tc("delete")}</Button>
          )}
          {can("cancel") && perms.includes("OUTBOUND_EDIT") && (
            <Button variant="danger" disabled={busy} onClick={() => run(async () => {
              const moves = await post("cancel") as Task[];
              if (moves.length) setNotice(t("cancelMoves", { n: moves.length }));
            }, ["PICKED", "PACKED"].includes(order.status) ? t("askCancelPicked") : t("askCancel"))}>{t("cancelOrder")}</Button>
          )}
          {can("deallocate") && perms.includes("OUTBOUND_ALLOCATE") && <Button disabled={busy} onClick={() => run(() => post("deallocate"), t("askDeallocate"))}>{t("deallocate")}</Button>}
          {can("confirm") && perms.includes("OUTBOUND_EDIT") && <Button variant="primary" disabled={busy} onClick={() => run(() => post("confirm"))}>{t("confirm")}</Button>}
          {can("allocate") && perms.includes("OUTBOUND_ALLOCATE") && <Button variant={order.status === "CONFIRMED" ? "primary" : "secondary"} disabled={busy} onClick={() => setAllocOpen(true)}>{t("allocate")}</Button>}
          {can("release") && perms.includes("WAVE_MANAGE") && (
            <Button variant="primary" disabled={busy} onClick={() => run(async () => {
              const r = await post("release", {}) as { tasksCreated: number };
              setNotice(t("released", { n: r.tasksCreated }));
              setTab("tasks");
            })}>{t("releaseToPick")}</Button>
          )}
          {can("pack") && perms.includes("OUTBOUND_PACK") && <LinkButton variant="primary" href={`/outbound/packing?order=${encodeURIComponent(order.orderNo)}`}>{t("pack")}</LinkButton>}
          {can("ship") && perms.includes("SHIPMENT_MANAGE") && <LinkButton variant="primary" href="/outbound/shipments">{t("ship")}</LinkButton>}
        </div>
      </div>
      <div className="mb-4 space-y-2">
        <ErrorText>{error}</ErrorText>
        {notice && <p className="rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{notice}</p>}
      </div>

      <Card className="mb-4 grid grid-cols-2 gap-x-6 gap-y-3 p-4 text-sm md:grid-cols-4">
        {multiOwner && <Info k={tc("owner")} v={order.ownerCode} />}
        <Info k={t("customer")} v={order.customerName} />
        <Info k={t("type")} v={label(order.orderType)} />
        <Info k={t("externalRef")} v={order.externalRef} mono />
        <Info k={t("requiredDate")} v={order.requiredDate ? format.dateTime(new Date(order.requiredDate), "date") : null} />
        <Info k={t("carrier")} v={order.carrierName} />
        <Info k={t("wave")} v={order.waveNo ? <Link href={`/outbound/waves/${order.waveId}`} className="font-mono text-blue-700 hover:underline">{order.waveNo}</Link> : null} />
        <Info k={t("warehouse")} v={order.warehouseCode} />
        <Info k={t("createdAt")} v={format.dateTime(new Date(order.createdAt), "dateTime")} />
        <Info k={t("shipTo")} v={[order.shipToName, order.shipToPhone].filter(Boolean).join(" · ") || null} />
        <Info k={t("shipToAddress")} v={order.shipToAddress} className="col-span-2" />
        <Info k={t("note")} v={order.note} />
      </Card>

      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { key: "lines", label: `${t("lines")} (${order.lines.length})` },
          { key: "reservations", label: `${t("reservations")} (${reservations?.length ?? 0})` },
          { key: "tasks", label: `${t("tasks")} (${tasks?.totalElements ?? 0})` },
          { key: "packages", label: `${t("packages")} (${packing?.packages.length ?? 0})` },
        ]}
      />

      {tab === "lines" && (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500">
              <tr>
                <Th>#</Th><Th>{t("product")}</Th><Th right>{t("ordered")}</Th><Th right>{t("allocated")}</Th><Th right>{t("picked")}</Th>
                <Th right>{t("packed")}</Th><Th right>{t("shipped")}</Th><Th right>{t("short")}</Th>
              </tr>
            </thead>
            <tbody>
              {order.lines.map((l) => (
                <tr key={l.id} className="border-t border-slate-100">
                  <Td className="text-slate-400">{l.lineNo}</Td>
                  <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                  <Td right>
                    {n(l.orderedQty)} {l.uomCode}
                    {l.conversionFactor !== 1 && <div className="text-xs text-slate-400">= {n(l.orderedBaseQty)} {l.baseUomCode}</div>}
                  </Td>
                  <Td right className={l.allocatedQty < l.orderedBaseQty - l.shortQty ? "text-amber-700" : ""}>{n(l.allocatedQty)}</Td>
                  <Td right>{n(l.pickedQty)}</Td>
                  <Td right>{n(l.packedQty)}</Td>
                  <Td right>{n(l.shippedQty)}</Td>
                  <Td right className={l.shortQty > 0 ? "font-medium text-red-600" : "text-slate-400"}>{n(l.shortQty)}</Td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className="border-t border-slate-100 px-4 py-2 text-xs text-slate-400">{t("baseUnitHint")}</p>
        </Card>
      )}

      {tab === "reservations" && (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500">
              <tr><Th>#</Th><Th>SKU</Th><Th>{t("location")}</Th><Th>{t("lot")}</Th><Th>{t("expiry")}</Th><Th right>{t("qty")}</Th><Th>{t("status")}</Th></tr>
            </thead>
            <tbody>
              {reservations?.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
              {reservations?.map((r) => (
                <tr key={r.id} className="border-t border-slate-100">
                  <Td className="text-slate-400">{r.lineNo}</Td>
                  <Td mono>{r.sku}</Td>
                  <Td mono>{r.locationCode}</Td>
                  <Td mono>{r.lotNo ?? "—"}</Td>
                  <Td>{r.expiryDate ? format.dateTime(new Date(r.expiryDate), "date") : "—"}</Td>
                  <Td right>{n(r.qty)}</Td>
                  <Td><StatusBadge value={r.status} /></Td>
                </tr>
              ))}
            </tbody>
          </table>
        </Card>
      )}

      {tab === "tasks" && <div className="mt-3"><TaskTable tasks={tasks?.content ?? []} /></div>}

      {tab === "packages" && (
        <div className="mt-3 grid gap-3 md:grid-cols-2">
          {packing?.packages.length === 0 && <p className="text-sm text-slate-400">{tc("empty")}</p>}
          {packing?.packages.map((p) => (
            <Card key={p.id} className="p-3 text-sm">
              <div className="mb-2 flex items-center justify-between">
                <span className="font-mono font-medium">{p.packageNo}</span>
                <span className="text-slate-500">
                  {p.closed ? `${p.weightKg ?? "—"} kg` : t("open")}{p.shipmentNo && <> · <span className="font-mono">{p.shipmentNo}</span></>}
                </span>
              </div>
              <ul className="space-y-0.5">
                {p.items.map((i) => <li key={i.id}><span className="font-mono">{i.sku}</span>{i.lotNo && <span className="text-slate-500"> · {i.lotNo}</span>} × <b>{n(i.qty)}</b></li>)}
              </ul>
            </Card>
          ))}
        </div>
      )}

      {allocOpen && (
        <Modal title={t("allocate")} onClose={() => setAllocOpen(false)}>
          <div className="space-y-3">
            <Field label={t("strategy")}>
              <select className={inputClass} value={strategy} onChange={(e) => setStrategy(e.target.value)}>
                <option value="">{t("strategyDefault")}</option>
                {["FEFO", "FIFO", "LIFO"].map((s) => <option key={s} value={s}>{label(s)}</option>)}
              </select>
            </Field>
            <label className="flex items-center gap-2 text-sm">
              <input type="checkbox" checked={allowPartial} onChange={(e) => setAllowPartial(e.target.checked)} />
              {t("allowPartial")}
            </label>
            <p className="text-xs text-slate-500">{t("allocateHint")}</p>
            <div className="flex justify-end gap-2">
              <Button onClick={() => setAllocOpen(false)}>{tc("cancel")}</Button>
              <Button variant="primary" onClick={allocate}>{t("allocate")}</Button>
            </div>
          </div>
        </Modal>
      )}
    </div>
  );
}

function Info({ k, v, mono = false, className = "" }: { k: string; v?: React.ReactNode; mono?: boolean; className?: string }) {
  return (
    <div className={className}>
      <div className="text-xs text-slate-500">{k}</div>
      <div className={mono ? "font-mono" : ""}>{v ?? "—"}</div>
    </div>
  );
}
