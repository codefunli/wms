"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useState } from "react";
import { AdjustmentForm } from "@/components/inventory/adjustment-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, inputClass, Modal, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { AdjustmentView } from "@/lib/types";

/** One stock adjustment: lines before / after, and the maker-checker actions (submit, approve, reject). */
export default function AdjustmentDetail({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const router = useRouter();
  const user = getUser();
  const canEdit = user?.permissions.includes("INVENTORY_ADJUST");
  const [editing, setEditing] = useState(false);
  const [rejecting, setRejecting] = useState(false);
  const [reason, setReason] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: a } = useQuery({ queryKey: ["adjustment", Number(id)], queryFn: () => api<AdjustmentView>(`/stock-adjustments/${id}`) });

  async function act(path: string, body: unknown, confirmText?: string) {
    if (!a || (confirmText && !window.confirm(confirmText))) return;
    setBusy(true);
    setError(null);
    try {
      const v = await api<AdjustmentView>(`/stock-adjustments/${id}/${path}`, { method: "POST", body: JSON.stringify(body) });
      qc.setQueryData(["adjustment", Number(id)], v);
      setRejecting(false);
      await qc.invalidateQueries({ queryKey: ["adjustments"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    if (!a || !window.confirm(t("deleteDraft") + "?")) return;
    try {
      await api(`/stock-adjustments/${id}?version=${a.version}`, { method: "DELETE" });
      await qc.invalidateQueries({ queryKey: ["adjustments"] });
      router.push("/inventory/adjustments");
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  if (!a) return <p className="text-slate-400">{tc("loading")}</p>;
  const pending = a.status === "PENDING_APPROVAL";
  const mine = user?.id === a.createdBy;

  return (
    <div>
      <div className="mb-1 text-sm"><Link href="/inventory/adjustments" className="text-sky-700 hover:underline">‹ {t("adjustmentsTitle")}</Link></div>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <h1 className="font-mono text-2xl font-semibold">{a.adjNo}</h1>
        <StatusBadge value={a.status} large />
        <span className="text-slate-500">{label(a.reasonCode)}</span>
        <div className="ml-auto flex flex-wrap gap-2">
          {canEdit && a.status === "DRAFT" && (
            <>
              <Button onClick={() => setEditing(true)}>{tc("edit")}</Button>
              <Button onClick={remove}>{t("deleteDraft")}</Button>
              <Button variant="primary" disabled={busy} onClick={() => act("submit", { version: a.version })}>{t("submitApproval")}</Button>
            </>
          )}
          {a.canApprove && (
            <>
              <Button disabled={busy} onClick={() => setRejecting(true)}>{t("reject")}</Button>
              <Button variant="primary" disabled={busy} onClick={() => act("approve", { version: a.version }, t("confirmApprove"))}>{t("approve")}</Button>
            </>
          )}
        </div>
      </div>
      {pending && mine && <p className="mb-3 rounded-md bg-blue-50 px-3 py-2 text-sm text-blue-800">{t("selfApproveHint")}</p>}
      <ErrorText>{error}</ErrorText>

      <div className="mb-4 grid gap-3 md:grid-cols-4">
        <Card className="p-3"><div className="text-xs text-slate-500">{t("createdBy")}</div><div>{a.createdByName ?? "—"}</div><div className="text-xs text-slate-400">{format.dateTime(new Date(a.createdAt), "dateTime")}</div></Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("approvedBy")}</div><div>{a.approvedByName ?? "—"}</div>
          {a.approvedAt && <div className="text-xs text-slate-400">{format.dateTime(new Date(a.approvedAt), "dateTime")}</div>}
        </Card>
        <Card className="p-3"><div className="text-xs text-slate-500">{t("fromCount")}</div>{a.countNo ? <Link href={`/inventory/counts/${a.cycleCountId}`} className="font-mono text-sky-700 hover:underline">{a.countNo}</Link> : "—"}</Card>
        <Card className="p-3"><div className="text-xs text-slate-500">{t("note")}</div><div className="text-sm">{a.note || "—"}</div></Card>
      </div>
      {a.rejectReason && <p className="mb-3 rounded-md bg-red-50 px-3 py-2 text-sm text-red-800">{t("rejectReason")}: {a.rejectReason}</p>}

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("location")}</Th><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th>{t("status")}</Th><Th right>{t("qtyBefore")}</Th><Th right>{t("qtyAfter")}</Th><Th right>{t("diff")}</Th></tr>
          </thead>
          <tbody>
            {a.lines.map((l) => (
              <tr key={l.id} className="border-t border-slate-100">
                <Td mono>{l.locationCode}</Td>
                <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                <Td mono>{l.lotNo ?? "—"}</Td>
                <Td><StatusBadge value={l.status} /></Td>
                <Td right>{format.number(l.qtyBefore, "qty")}</Td>
                <Td right>{format.number(l.qtyAfter, "qty")}</Td>
                <Td right><b className={l.qtyDiff < 0 ? "text-red-700" : "text-emerald-700"}>{l.qtyDiff > 0 ? "+" : ""}{format.number(l.qtyDiff, "qty")}</b></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {editing && <AdjustmentForm existing={a} onClose={() => { setEditing(false); qc.invalidateQueries({ queryKey: ["adjustment", Number(id)] }); }} />}
      {rejecting && (
        <Modal title={t("reject")} onClose={() => setRejecting(false)}>
          <Field label={t("rejectReason")}><textarea className={inputClass} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} /></Field>
          <div className="mt-3 flex justify-end gap-2">
            <Button onClick={() => setRejecting(false)}>{t("cancel")}</Button>
            <Button variant="primary" disabled={busy || !reason.trim()} onClick={() => act("reject", { version: a.version, reason })}>{t("reject")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}
