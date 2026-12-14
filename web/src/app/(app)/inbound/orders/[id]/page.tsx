"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { QcButtons } from "@/components/inbound/qc-buttons";
import { LabelMenu } from "@/components/inbound/label-menu";
import { StatusBadge } from "@/components/status-badge";
import { TaskTable } from "@/components/task-table";
import { Button, Card, ErrorText, Field, LinkButton, Modal, Progress, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import { useOwnerMode } from "@/lib/owner";
import type { Dock, InboundOrder, OrderLine, Receipt, Task } from "@/lib/types";

type Tab = "lines" | "receipts" | "tasks";

/** Document detail page (design doc 9.5, inbound detail wireframe). */
export default function InboundOrderDetailPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("inbound");
  const tc = useTranslations("common");
  const { multi: multiOwner } = useOwnerMode();
  const format = useFormatter();
  const label = useEnumLabel();
  const router = useRouter();
  const qc = useQueryClient();
  const perms = getUser()?.permissions ?? [];
  const [tab, setTab] = useState<Tab>("lines");
  const [selected, setSelected] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [receiveOpen, setReceiveOpen] = useState(false);

  const { data: order, error: loadError } = useQuery({
    queryKey: ["inbound-order", Number(id)],
    queryFn: () => api<InboundOrder>(`/inbound-orders/${id}`),
  });
  const { data: receipts } = useQuery({
    queryKey: ["receipts", "order", Number(id)],
    queryFn: () => api<PageResponse<Receipt>>(`/receipts?inboundOrderId=${id}&size=100`),
  });
  const { data: tasks } = useQuery({
    queryKey: ["inbound-order-tasks", Number(id)],
    queryFn: () => api<Task[]>(`/inbound-orders/${id}/tasks`),
  });

  const refresh = () => Promise.all([
    qc.invalidateQueries({ queryKey: ["inbound-order", Number(id)] }),
    qc.invalidateQueries({ queryKey: ["receipts"] }),
    qc.invalidateQueries({ queryKey: ["inbound-order-tasks", Number(id)] }),
    qc.invalidateQueries({ queryKey: ["inbound-orders"] }),
  ]);

  async function act(action: "confirm" | "cancel" | "close" | "delete", ask?: string) {
    if (!order || (ask && !window.confirm(ask))) return;
    setError(null);
    setBusy(true);
    try {
      if (action === "delete") {
        await api(`/inbound-orders/${order.id}?version=${order.version}`, { method: "DELETE" });
        await qc.invalidateQueries({ queryKey: ["inbound-orders"] });
        router.replace("/inbound/orders");
        return;
      }
      await api<InboundOrder>(`/inbound-orders/${order.id}/${action}`, { method: "POST", body: JSON.stringify({ version: order.version }) });
      await refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!order) return <p className="text-slate-400">{tc("loading")}</p>;

  const allLines = receipts?.content.flatMap((r) => r.lines.map((l) => ({ ...l, receipt: r }))) ?? [];
  const openReceipt = receipts?.content.find((r) => r.status === "IN_PROGRESS");
  const can = (a: string) => order.allowedActions.includes(a);
  const qcOf = (line: OrderLine) => {
    const ls = allLines.filter((l) => l.orderLineId === line.id);
    if (!ls.length) return null;
    if (ls.some((l) => l.qcStatus === "PENDING" || l.qcStatus === "QUARANTINE")) return "PENDING";
    if (ls.some((l) => l.qcStatus === "FAILED")) return "FAILED";
    return "PASSED";
  };
  const selectedLine = order.lines.find((l) => l.id === selected);

  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/inbound/orders" className="hover:underline">{t("orders")}</Link> / <span className="font-mono">{order.orderNo}</span>
      </nav>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <div className="flex items-center gap-3">
          <h1 className="font-mono text-2xl font-semibold">{order.orderNo}</h1>
          <StatusBadge value={order.status} large />
        </div>
        <div className="flex flex-wrap gap-2">
          {receipts && receipts.content.length > 0 && perms.includes("INBOUND_RECEIVE") && (
            <LabelMenu receiptId={(openReceipt ?? receipts.content[0]).id} receiptNo={(openReceipt ?? receipts.content[0]).receiptNo} />
          )}
          {can("edit") && perms.includes("INBOUND_EDIT") && <LinkButton href={`/inbound/orders/${order.id}/edit`}>{tc("edit")}</LinkButton>}
          {can("delete") && perms.includes("INBOUND_EDIT") && <Button variant="danger" disabled={busy} onClick={() => act("delete", t("askDelete"))}>{tc("delete")}</Button>}
          {can("cancel") && perms.includes("INBOUND_EDIT") && <Button variant="danger" disabled={busy} onClick={() => act("cancel", t("askCancel"))}>{t("cancelOrder")}</Button>}
          {can("close") && perms.includes("INBOUND_EDIT") && <Button disabled={busy} onClick={() => act("close", t("askClose"))}>{t("closeOrder")}</Button>}
          {can("confirm") && perms.includes("INBOUND_EDIT") && <Button variant="primary" disabled={busy} onClick={() => act("confirm")}>{t("confirm")}</Button>}
          {can("receive") && perms.includes("INBOUND_RECEIVE") && (openReceipt
            ? <LinkButton variant="primary" href={`/pda/receive/${openReceipt.id}`}>{t("continueReceiving")} ({openReceipt.receiptNo})</LinkButton>
            : <Button variant="primary" onClick={() => setReceiveOpen(true)}>{t("receive")}</Button>)}
        </div>
      </div>
      <div className="mb-4"><ErrorText>{error}</ErrorText></div>

      <Card className="mb-4 grid grid-cols-2 gap-x-6 gap-y-3 p-4 text-sm md:grid-cols-4">
        {multiOwner && <Info k={tc("owner")} v={order.ownerCode} />}
        <Info k={t("supplier")} v={order.supplierName} />
        <Info k={t("type")} v={label(order.orderType)} />
        <Info k={t("externalRef")} v={order.externalRef} mono />
        <Info k={t("expectedDate")} v={order.expectedDate ? format.dateTime(new Date(order.expectedDate), "date") : null} />
        <Info k={t("warehouse")} v={order.warehouseCode} />
        <Info k={t("createdAt")} v={format.dateTime(new Date(order.createdAt), "dateTime")} />
        <Info k={t("note")} v={order.note} className="col-span-2" />
      </Card>

      <Tabs<Tab>
        value={tab}
        onChange={setTab}
        tabs={[
          { key: "lines", label: `${t("lines")} (${order.lines.length})` },
          { key: "receipts", label: `${t("receipts")} (${receipts?.totalElements ?? 0})` },
          { key: "tasks", label: `${t("putawayTasks")} (${tasks?.length ?? 0})` },
        ]}
      />

      {tab === "lines" && (
        <div className="mt-3 grid gap-4 xl:grid-cols-[1fr_28rem]">
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-slate-500">
                <tr><Th>#</Th><Th>{t("product")}</Th><Th>{t("uom")}</Th><Th>{t("lotExpiry")}</Th><Th right>{t("expected")}</Th><Th right>{t("received")}</Th><Th>{t("progress")}</Th><Th>QC</Th></tr>
              </thead>
              <tbody>
                {order.lines.map((l) => (
                  <tr key={l.id} onClick={() => setSelected(l.id)} className={`cursor-pointer border-t border-slate-100 ${selected === l.id ? "bg-blue-50" : "hover:bg-slate-50"}`}>
                    <Td className="text-slate-400">{l.lineNo}</Td>
                    <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                    <Td>{l.uomCode}{l.conversionFactor !== 1 && <span className="text-slate-400"> ×{format.number(l.conversionFactor, "qty")}</span>}</Td>
                    <Td>{l.lotNo ?? "—"}{l.expiryDate && <span className="text-slate-500"> · {format.dateTime(new Date(l.expiryDate), "date")}</span>}</Td>
                    <Td right>{format.number(l.expectedBaseQty, "qty")}</Td>
                    <Td right>{format.number(l.receivedQty, "qty")}</Td>
                    <Td><Progress value={l.expectedBaseQty ? Math.floor((l.receivedQty * 100) / l.expectedBaseQty) : 0} /></Td>
                    <Td>{qcOf(l) ? <StatusBadge value={qcOf(l)} /> : "—"}</Td>
                  </tr>
                ))}
              </tbody>
            </table>
            <p className="border-t border-slate-100 px-3 py-2 text-xs text-slate-400">{t("baseUnitHint")}</p>
          </Card>
          <Card className="p-4">
            {!selectedLine ? (
              <p className="text-sm text-slate-400">{t("pickLineHint")}</p>
            ) : (
              <div>
                <h3 className="mb-3 font-medium">{t("lineScans", { no: selectedLine.lineNo })} · <span className="font-mono">{selectedLine.sku}</span></h3>
                <div className="space-y-2">
                  {allLines.filter((l) => l.orderLineId === selectedLine.id).length === 0 && <p className="text-sm text-slate-400">{t("noScans")}</p>}
                  {allLines.filter((l) => l.orderLineId === selectedLine.id).map((l) => (
                    <div key={l.id} className="rounded-md border border-slate-200 p-3 text-sm">
                      <div className="flex justify-between">
                        <span className="text-slate-500">{l.scannedAt ? format.dateTime(new Date(l.scannedAt), "dateTime") : ""} · {l.scannedBy}</span>
                        <StatusBadge value={l.qcStatus} />
                      </div>
                      <div className="mt-1">
                        {l.locationCode} · {t("lotNo")}: {l.lotNo ?? "—"} · <b>{format.number(l.qty, "qty")}</b>
                        {l.damagedQty > 0 && <span className="text-red-600"> ({t("damaged")}: {format.number(l.damagedQty, "qty")})</span>}
                      </div>
                      {perms.includes("INBOUND_QC") && (l.qcStatus === "PENDING" || l.qcStatus === "QUARANTINE") && (
                        <div className="mt-2"><QcButtons receiptId={l.receipt.id} lineId={l.id} current={l.qcStatus} onDone={refresh} /></div>
                      )}
                    </div>
                  ))}
                </div>
              </div>
            )}
          </Card>
        </div>
      )}

      {tab === "receipts" && (
        <Card className="mt-3 overflow-x-auto">
          <table className="w-full text-sm">
            <thead className="bg-slate-50 text-slate-500"><tr><Th>{t("receiptNo")}</Th><Th>{t("dock")}</Th><Th right>{t("scanLines")}</Th><Th>{t("receivedAt")}</Th><Th>{t("status")}</Th><Th /></tr></thead>
            <tbody>
              {receipts?.content.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
              {receipts?.content.map((r) => (
                <tr key={r.id} className="border-t border-slate-100">
                  <Td mono>{r.receiptNo}</Td>
                  <Td>{r.lines[0]?.locationCode ?? "—"}</Td>
                  <Td right>{r.lines.length}</Td>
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

      {tab === "tasks" && <TaskTable tasks={tasks ?? []} />}

      {receiveOpen && <StartReceipt order={order} onClose={() => setReceiveOpen(false)} />}
    </div>
  );
}

function Info({ k, v, mono = false, className = "" }: { k: string; v?: string | null; mono?: boolean; className?: string }) {
  return (
    <div className={className}>
      <div className="text-xs text-slate-500">{k}</div>
      <div className={mono ? "font-mono" : ""}>{v || "—"}</div>
    </div>
  );
}

/** Choose the receiving dock, open the receipt and go to the scanning screen. */
function StartReceipt({ order, onClose }: { order: InboundOrder; onClose: () => void }) {
  const t = useTranslations("inbound");
  const tc = useTranslations("common");
  const router = useRouter();
  const [dock, setDock] = useState<string>("");
  const [error, setError] = useState<string | null>(null);
  const { data: docks } = useQuery({
    queryKey: ["docks", order.warehouseId],
    queryFn: () => api<Dock[]>(`/inbound/docks?warehouseId=${order.warehouseId}`),
  });
  async function start() {
    setError(null);
    try {
      const r = await api<Receipt>(`/inbound-orders/${order.id}/receipts`, { method: "POST", body: JSON.stringify({ dockLocationId: Number(dock || docks?.[0]?.id) }) });
      router.push(`/pda/receive/${r.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }
  return (
    <Modal title={t("startReceipt")} onClose={onClose}>
      <div className="space-y-3">
        <Field label={t("dock")}>
          <select className={inputClass} value={dock} onChange={(e) => setDock(e.target.value)}>
            {docks?.map((d) => <option key={d.id} value={d.id}>{d.code} · {d.zoneCode}</option>)}
          </select>
        </Field>
        {docks?.length === 0 && <ErrorText>{t("noDock")}</ErrorText>}
        <ErrorText>{error}</ErrorText>
        <div className="flex justify-end gap-2">
          <Button onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" disabled={!docks?.length} onClick={start}>{t("startAndScan")}</Button>
        </div>
      </div>
    </Modal>
  );
}
