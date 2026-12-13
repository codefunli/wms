"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { Fragment, use, useState } from "react";
import { ReturnForm } from "@/components/inbound/return-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, inputClass, Modal, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { ReturnLine, ReturnResult, ReturnView } from "@/lib/types";

/** One return: requested vs received per line, inspection results and the actions of its lifecycle. */
export default function ReturnDetail({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("returns");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("RETURN_EDIT");
  const [editing, setEditing] = useState(false);
  const [inspecting, setInspecting] = useState<ReturnLine | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: r } = useQuery({ queryKey: ["return", Number(id)], queryFn: () => api<ReturnView>(`/return-orders/${id}`), refetchInterval: 15_000 });

  async function act(path: string, confirmText?: string, body?: unknown) {
    if (!r || (confirmText && !window.confirm(confirmText))) return;
    setBusy(true);
    setError(null);
    try {
      const v = await api<ReturnView>(`/return-orders/${id}/${path}`, { method: "POST", body: JSON.stringify(body ?? { version: r.version }) });
      qc.setQueryData(["return", Number(id)], v);
      await qc.invalidateQueries({ queryKey: ["returns"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!r) return <p className="text-slate-400">{tc("loading")}</p>;
  const canInspect = canEdit && (r.status === "RECEIVED" || r.status === "INSPECTED");

  return (
    <div>
      <div className="mb-1 text-sm"><Link href="/inbound/returns" className="text-sky-700 hover:underline">‹ {t("title")}</Link></div>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <h1 className="font-mono text-2xl font-semibold">{r.returnNo}</h1>
        <StatusBadge value={r.status} large />
        <div className="ml-auto flex flex-wrap gap-2">
          {canEdit && r.status === "REQUESTED" && (
            <>
              <Button onClick={() => setEditing(true)}>{tc("edit")}</Button>
              <Button disabled={busy} onClick={() => act("cancel", t("confirmCancel"))}>{t("cancelReturn")}</Button>
            </>
          )}
          {canEdit && r.status === "RECEIVING" && (
            <Button variant="primary" disabled={busy} onClick={() => act("finish-receiving", t("confirmFinish"))}>{t("finishReceiving")}</Button>
          )}
          {canEdit && r.status === "INSPECTED" && (
            <Button variant="primary" disabled={busy} onClick={() => act("close", t("confirmClose"))}>{t("closeReturn")}</Button>
          )}
        </div>
      </div>
      {(r.status === "REQUESTED" || r.status === "RECEIVING") && (
        <p className="mb-3 rounded-md bg-blue-50 px-3 py-2 text-sm text-blue-800">{t("receiveOnPda")} {t("quarantineNote")}</p>
      )}
      <ErrorText>{error}</ErrorText>

      <div className="mb-4 grid gap-3 md:grid-cols-4">
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("order")}</div>
          {r.orderNo ? <Link href={`/outbound/orders/${r.outboundOrderId}`} className="font-mono text-sky-700 hover:underline">{r.orderNo}</Link> : "—"}
          <div className="text-sm">{r.customerName ?? "—"}</div>
        </Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("reason")}</div><div className="text-sm">{r.reason ?? "—"}</div>
          {r.externalRef && <div className="text-xs text-slate-500">{t("externalRef")}: {r.externalRef}</div>}
        </Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("receiveLocation")}</div><div className="font-mono">{r.receiveLocationCode ?? "—"}</div>
          {r.receivedAt && <div className="text-xs text-slate-500">{r.receivedByName} · {format.dateTime(new Date(r.receivedAt), "dateTime")}</div>}
        </Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("createdBy")}</div><div>{r.createdByName ?? "—"}</div>
          <div className="text-xs text-slate-500">{format.dateTime(new Date(r.createdAt), "dateTime")}</div>
          {r.closedAt && <div className="text-xs text-slate-500">{t("closedAt")}: {format.dateTime(new Date(r.closedAt), "dateTime")}</div>}
        </Card>
      </div>
      {r.note && <p className="mb-3 text-sm text-slate-600">{r.note}</p>}

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th right>{t("requested")}</Th><Th right>{t("received")}</Th><Th>{t("location")}</Th><Th>{t("results")}</Th><Th /></tr>
          </thead>
          <tbody>
            {r.lines.map((l) => {
              const diff = l.receivedQty - l.qty;
              const received = r.status !== "REQUESTED";
              return (
                <tr key={l.id} className="border-t border-slate-100 align-top">
                  <Td>
                    <span className="font-mono">{l.sku}</span> · {l.productName}
                    {l.qty === 0 && <div className="text-xs text-amber-700">{t("unplanned")}</div>}
                    {l.serials.length > 0 && <div className="font-mono text-xs text-slate-500">SN: {l.serials.join(", ")}</div>}
                  </Td>
                  <Td mono>{l.lotNo ?? "—"}</Td>
                  <Td right>{format.number(l.qty, "qty")}</Td>
                  <Td right>
                    <b>{format.number(l.receivedQty, "qty")}</b> <span className="text-xs text-slate-500">{l.uomCode}</span>
                    {received && l.qty > 0 && diff !== 0 && (
                      <div className={`text-xs ${diff < 0 ? "text-red-700" : "text-amber-700"}`}>
                        {diff < 0 ? t("short", { qty: format.number(-diff, "qty") }) : t("over", { qty: format.number(diff, "qty") })}
                      </div>
                    )}
                  </Td>
                  <Td mono>{l.locationCode ?? "—"}</Td>
                  <Td>
                    {l.results.length === 0 ? (l.receivedQty > 0 && received ? <span className="text-xs text-slate-400">{t("notInspected")}</span> : "—") : (
                      <ul className="space-y-0.5">
                        {l.results.map((x) => (
                          <li key={x.id} className="flex flex-wrap items-center gap-1.5">
                            <b className="tabular-nums">{format.number(x.qty, "qty")}</b>
                            <StatusBadge value={x.condition} /> → <span>{label(x.disposition)}</span>
                            {x.taskNo && <span className="text-xs text-slate-500">· {x.taskNo} <StatusBadge value={x.taskStatus ?? ""} /></span>}
                            {x.serials.length > 0 && <span className="w-full font-mono text-xs text-slate-500">SN: {x.serials.join(", ")}</span>}
                          </li>
                        ))}
                        {l.inspectedByName && <li className="text-xs text-slate-400">{l.inspectedByName}{l.inspectedAt && ` · ${format.dateTime(new Date(l.inspectedAt), "dateTime")}`}</li>}
                        {l.note && <li className="text-xs text-slate-500">{l.note}</li>}
                      </ul>
                    )}
                  </Td>
                  <Td>
                    <div className="flex justify-end gap-2">
                      {canInspect && l.receivedQty > 0 && <Button onClick={() => setInspecting(l)}>{l.results.length ? t("reinspect") : t("inspect")}</Button>}
                      {canEdit && r.status === "RECEIVING" && l.receivedQty > 0 && (
                        <button className="text-xs text-red-600 hover:underline" disabled={busy} onClick={() => act(`lines/${l.id}/reset`, t("confirmReset"), {})}>{t("reset")}</button>
                      )}
                    </div>
                  </Td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>

      {editing && <ReturnForm existing={r} onClose={() => { setEditing(false); qc.invalidateQueries({ queryKey: ["return", Number(id)] }); }} />}
      {inspecting && <InspectDialog r={r} line={inspecting} onClose={() => setInspecting(null)} />}
    </div>
  );
}

type Part = { key: number; qty: string; condition: ReturnResult["condition"]; disposition: ReturnResult["disposition"]; serials: string[] };

/** Splits the received quantity of a line into parts with a condition and a disposition each. */
function InspectDialog({ r, line, onClose }: { r: ReturnView; line: ReturnLine; onClose: () => void }) {
  const t = useTranslations("returns");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const [parts, setParts] = useState<Part[]>(line.results.length
    ? line.results.map((x, i) => ({ key: i, qty: String(x.qty), condition: x.condition, disposition: x.disposition, serials: x.serials }))
    : [{ key: 0, qty: String(line.receivedQty), condition: "GOOD", disposition: "RESTOCK", serials: [] }]);
  // Serial-tracked line split into several parts: each part names its units (design doc 8.25)
  const bySerial = line.trackSerial && line.serials.length > 0 && parts.length > 1;
  const toggleSerial = (key: number, s: string) => setParts((ps) => ps.map((p) => {
    const serials = p.key === key ? (p.serials.includes(s) ? p.serials.filter((x) => x !== s) : [...p.serials, s]) : p.serials.filter((x) => x !== s);
    return { ...p, serials, qty: String(serials.length) };
  }));
  const [note, setNote] = useState(line.note ?? "");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const sum = parts.reduce((s, p) => s + (Number(p.qty) || 0), 0);
  const set = (key: number, patch: Partial<Part>) => setParts((ps) => ps.map((p) => (p.key === key ? { ...p, ...patch } : p)));

  async function save() {
    setBusy(true);
    setError(null);
    try {
      const v = await api<ReturnView>(`/return-orders/${r.id}/lines/${line.id}/inspect`, {
        method: "POST",
        body: JSON.stringify({
          results: parts.map((p) => ({ qty: Number(p.qty), condition: p.condition, disposition: p.disposition, serials: bySerial ? p.serials : undefined })),
          note: note || null,
        }),
      });
      qc.setQueryData(["return", r.id], v);
      onClose();
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal title={t("inspectTitle", { sku: line.sku })} onClose={onClose}>
      <p className="mb-3 text-sm text-slate-500">{t("inspectHint", { qty: format.number(line.receivedQty, "qty") })}</p>
      <table className="mb-2 w-full text-sm">
        <thead className="text-slate-500"><tr><Th>{t("qty")}</Th><Th>{t("condition")}</Th><Th>{t("disposition")}</Th><Th /></tr></thead>
        <tbody>
          {parts.map((p) => (
            <Fragment key={p.key}>
            <tr>
              <Td><input type="number" min={0} readOnly={bySerial} className={`${inputClass} w-24 text-right`} value={p.qty} onChange={(e) => set(p.key, { qty: e.target.value })} /></Td>
              <Td>
                <select className={inputClass} value={p.condition} onChange={(e) => set(p.key, { condition: e.target.value as Part["condition"] })}>
                  {(["GOOD", "DAMAGED"] as const).map((c) => <option key={c} value={c}>{label(c)}</option>)}
                </select>
              </Td>
              <Td>
                <select className={inputClass} value={p.disposition} onChange={(e) => set(p.key, { disposition: e.target.value as Part["disposition"] })}>
                  {(["RESTOCK", "SCRAP", "RETURN_TO_VENDOR"] as const).map((d) => <option key={d} value={d}>{label(d)}</option>)}
                </select>
              </Td>
              <Td>{parts.length > 1 && <button className="text-red-600" aria-label={t("removeLine")} onClick={() => setParts((ps) => ps.filter((x) => x.key !== p.key))}>✕</button>}</Td>
            </tr>
            {bySerial && (
              <tr>
                <td colSpan={4} className="px-2 pb-2">
                  <div className="flex flex-wrap gap-1">
                    {line.serials.map((s) => (
                      <button key={s} type="button" onClick={() => toggleSerial(p.key, s)}
                        className={`rounded px-2 py-0.5 font-mono text-xs ${p.serials.includes(s) ? "bg-slate-900 text-white" : "bg-slate-100 text-slate-600"}`}>{s}</button>
                    ))}
                  </div>
                </td>
              </tr>
            )}
            </Fragment>
          ))}
        </tbody>
      </table>
      <div className="mb-3 flex items-center justify-between text-sm">
        <Button onClick={() => setParts((ps) => [...ps, { key: Date.now(), qty: "", condition: "DAMAGED", disposition: "SCRAP", serials: [] }])}>+ {t("addPart")}</Button>
        <span className={sum === line.receivedQty ? "text-emerald-700" : "text-red-700"}>
          {t("total", { sum: format.number(sum, "qty"), qty: format.number(line.receivedQty, "qty") })}
        </span>
      </div>
      <input className={inputClass} placeholder={t("note")} value={note} onChange={(e) => setNote(e.target.value)} />
      <div className="mt-3"><ErrorText>{error}</ErrorText></div>
      <div className="mt-3 flex justify-end gap-2">
        <Button onClick={onClose}>{t("cancel")}</Button>
        <Button variant="primary" disabled={busy || sum !== line.receivedQty || parts.some((p) => !(Number(p.qty) > 0))} onClick={save}>{t("save")}</Button>
      </div>
    </Modal>
  );
}
