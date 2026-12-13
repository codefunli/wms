"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { TransferForm } from "@/components/inventory/transfer-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { TransferView } from "@/lib/types";

const STEPS = ["DRAFT", "CONFIRMED", "IN_TRANSIT", "COMPLETED"];

/** One warehouse transfer: progress, the generated outbound / inbound orders and quantities per line. */
export default function TransferDetail({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("transfer");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const router = useRouter();
  const user = getUser();
  const canEdit = user?.permissions.includes("TRANSFER_CREATE");
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: x } = useQuery({ queryKey: ["transfer", Number(id)], queryFn: () => api<TransferView>(`/transfers/${id}`) });

  async function act(path: string, confirmText?: string) {
    if (!x || (confirmText && !window.confirm(confirmText))) return;
    setBusy(true);
    setError(null);
    try {
      const v = await api<TransferView>(`/transfers/${id}/${path}`, { method: "POST", body: JSON.stringify({ version: x.version }) });
      qc.setQueryData(["transfer", Number(id)], v);
      await qc.invalidateQueries({ queryKey: ["transfers"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (!x || !window.confirm(t("deleteConfirm"))) return;
    try {
      await api(`/transfers/${id}?version=${x.version}`, { method: "DELETE" });
      await qc.invalidateQueries({ queryKey: ["transfers"] });
      router.push("/inventory/transfers");
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  if (!x) return <p className="text-slate-400">{tc("loading")}</p>;
  if (editing) {
    return (
      <div>
        <h1 className="mb-4 font-mono text-2xl font-semibold">{x.transferNo}</h1>
        <TransferForm transfer={x} />
      </div>
    );
  }
  const can = (a: string) => canEdit && x.allowedActions.includes(a);
  const step = STEPS.indexOf(x.status);
  const totals = x.lines.reduce((s, l) => ({ inTransit: s.inTransit + l.inTransitQty, lost: s.lost + l.lostQty }), { inTransit: 0, lost: 0 });

  return (
    <div>
      <div className="mb-1 text-sm"><Link href="/inventory/transfers" className="text-sky-700 hover:underline">‹ {t("title")}</Link></div>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <h1 className="font-mono text-2xl font-semibold">{x.transferNo}</h1>
        <StatusBadge value={x.status} large />
        <span className="font-mono text-slate-500">{x.fromWarehouseCode} → {x.toWarehouseCode}</span>
        <div className="ml-auto flex flex-wrap gap-2">
          {can("edit") && <Button onClick={() => setEditing(true)}>{tc("edit")}</Button>}
          {can("delete") && <Button onClick={remove}>{t("delete")}</Button>}
          {can("cancel") && <Button variant="danger" disabled={busy} onClick={() => act("cancel", t("cancelConfirm"))}>{t("cancel")}</Button>}
          {can("confirm") && <Button variant="primary" disabled={busy} onClick={() => act("confirm", t("confirmConfirm"))}>{t("confirm")}</Button>}
        </div>
      </div>
      <ErrorText>{error}</ErrorText>

      {x.status !== "CANCELLED" && (
        <ol className="mb-4 flex flex-wrap gap-2 text-sm">
          {STEPS.map((s, i) => (
            <li key={s} className={`flex items-center gap-2 rounded-full px-3 py-1 ring-1 ${i < step ? "bg-emerald-50 text-emerald-700 ring-emerald-200" : i === step ? "bg-slate-900 text-white ring-slate-900" : "bg-white text-slate-400 ring-slate-200"}`}>
              <span className="font-semibold">{i + 1}</span> {t(`step.${s}`)}
            </li>
          ))}
        </ol>
      )}
      {x.status === "CONFIRMED" && <p className="mb-3 rounded-md bg-blue-50 px-3 py-2 text-sm text-blue-800">{t("hintConfirmed")}</p>}
      {x.status === "IN_TRANSIT" && <p className="mb-3 rounded-md bg-amber-50 px-3 py-2 text-sm text-amber-800">{t("hintInTransit")}</p>}
      {totals.lost > 0 && <p className="mb-3 rounded-md bg-red-50 px-3 py-2 text-sm text-red-800">{t("hintLost", { qty: format.number(totals.lost, "qty") })}</p>}

      <div className="mb-4 grid gap-3 md:grid-cols-4">
        <Card className="p-3"><div className="text-xs text-slate-500">{t("from")}</div><div className="font-mono">{x.fromWarehouseCode}</div><div className="text-sm text-slate-600">{x.fromWarehouseName}</div></Card>
        <Card className="p-3"><div className="text-xs text-slate-500">{t("to")}</div><div className="font-mono">{x.toWarehouseCode}</div><div className="text-sm text-slate-600">{x.toWarehouseName}</div></Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("outboundOrder")}</div>
          {x.outboundOrderId ? (
            <div className="flex items-center gap-2"><Link href={`/outbound/orders/${x.outboundOrderId}`} className="font-mono text-sky-700 hover:underline">{x.outboundOrderNo}</Link><StatusBadge value={x.outboundStatus} /></div>
          ) : "—"}
          {x.shippedAt && <div className="text-xs text-slate-400">{t("shippedAt")}: {format.dateTime(new Date(x.shippedAt), "dateTime")}</div>}
        </Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("inboundOrder")}</div>
          {x.inboundOrderId ? (
            <div className="flex items-center gap-2"><Link href={`/inbound/orders/${x.inboundOrderId}`} className="font-mono text-sky-700 hover:underline">{x.inboundOrderNo}</Link><StatusBadge value={x.inboundStatus} /></div>
          ) : <span className="text-sm text-slate-400">{t("inboundLater")}</span>}
          {x.receivedAt && <div className="text-xs text-slate-400">{t("receivedAt")}: {format.dateTime(new Date(x.receivedAt), "dateTime")}</div>}
        </Card>
      </div>
      {(x.requiredDate || x.note) && (
        <p className="mb-3 text-sm text-slate-600">
          {x.requiredDate && <>{t("requiredDate")}: <b>{format.dateTime(new Date(x.requiredDate), "date")}</b>. </>}
          {x.note}
        </p>
      )}

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>#</Th><Th>{t("product")}</Th><Th right>{t("qty")}</Th><Th right>{t("shipped")}</Th><Th right>{t("inTransit")}</Th><Th right>{t("received")}</Th><Th right>{t("lost")}</Th></tr>
          </thead>
          <tbody>
            {x.lines.map((l) => (
              <tr key={l.id} className="border-t border-slate-100">
                <Td className="text-slate-400">{l.lineNo}</Td>
                <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                <Td right className="whitespace-nowrap">{format.number(l.qty, "qty")} {l.uomCode}</Td>
                <Td right>{format.number(l.shippedQty, "qty")}</Td>
                <Td right>{l.inTransitQty > 0 ? <b className="text-amber-700">{format.number(l.inTransitQty, "qty")}</b> : "—"}</Td>
                <Td right>{format.number(l.receivedQty, "qty")}</Td>
                <Td right>{l.lostQty > 0 ? <b className="text-red-700">{format.number(l.lostQty, "qty")}</b> : "—"}</Td>
              </tr>
            ))}
          </tbody>
        </table>
        <p className="border-t border-slate-100 px-3 py-2 text-xs text-slate-500">{t("qtyNote")}</p>
      </Card>
    </div>
  );
}
