"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Progress, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { CountView } from "@/lib/types";

/**
 * One stock count (design doc 8.10): scope, bins and their COUNT tasks, lines with books at snapshot, books at
 * count time, counted and difference; recount selected lines, review, and complete into stock adjustments.
 * Pallets scanned (or booked in a counted bin and not scanned) and the serials the completion changes are listed
 * below the lines.
 */
export default function CountDetail({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const canManage = getUser()?.permissions.includes("COUNT_MANAGE");
  const [onlyDiff, setOnlyDiff] = useState(false);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: c } = useQuery({ queryKey: ["count", Number(id)], queryFn: () => api<CountView>(`/cycle-counts/${id}`), refetchInterval: 15_000 });

  async function act(path: string, confirmText?: string, body?: unknown) {
    if (!c || (confirmText && !window.confirm(confirmText))) return;
    setBusy(true);
    setError(null);
    try {
      const v = await api<CountView>(`/cycle-counts/${id}/${path}`, { method: "POST", body: JSON.stringify(body ?? { version: c.version }) });
      qc.setQueryData(["count", Number(id)], v);
      setSelected(new Set());
      await qc.invalidateQueries({ queryKey: ["counts"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!c) return <p className="text-slate-400">{tc("loading")}</p>;
  const lines = onlyDiff ? c.lines.filter((l) => l.diffQty != null && l.diffQty !== 0) : c.lines;
  const counted = c.lines.filter((l) => l.status === "COUNTED").length;
  const binsDone = c.locations.filter((l) => l.taskStatus === "DONE").length;
  const canRecount = canManage && (c.status === "REVIEW" || c.status === "IN_PROGRESS");
  const scope = [c.zoneCode, c.locationCode, c.sku, c.abcClass && `ABC ${c.abcClass}`, c.maxLocations && `≤ ${c.maxLocations}`].filter(Boolean).join(" · ");

  return (
    <div>
      <div className="mb-1 text-sm"><Link href="/inventory/counts" className="text-sky-700 hover:underline">‹ {t("countsTitle")}</Link></div>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <h1 className="font-mono text-2xl font-semibold">{c.countNo}</h1>
        <StatusBadge value={c.status} large />
        <span className="text-slate-500">{label(c.countType)}{c.blind && ` · ${t("blind")}`}</span>
        <div className="ml-auto flex flex-wrap gap-2">
          {canManage && c.status === "DRAFT" && <Button variant="primary" disabled={busy} onClick={() => act("start", t("confirmStart"))}>{t("start")}</Button>}
          {canManage && c.status === "IN_PROGRESS" && <Button variant="primary" disabled={busy || binsDone < c.locations.length} onClick={() => act("submit")}>{t("submit")}</Button>}
          {canRecount && selected.size > 0 && <Button disabled={busy} onClick={() => act("recount", undefined, { lineIds: [...selected] })}>{t("recount")} ({selected.size})</Button>}
          {canManage && c.status === "REVIEW" && <Button variant="primary" disabled={busy} onClick={() => act("complete", t("confirmComplete"))}>{t("complete")}</Button>}
          {canManage && ["DRAFT", "IN_PROGRESS", "REVIEW"].includes(c.status) && <Button disabled={busy} onClick={() => act("cancel", t("confirmCancel"))}>{t("cancelCount")}</Button>}
        </div>
      </div>
      <ErrorText>{error}</ErrorText>

      <div className="mb-4 grid gap-3 md:grid-cols-4">
        <Card className="p-3"><div className="text-xs text-slate-500">{t("scope")}</div><div className="font-medium">{scope || t("wholeWarehouse")}</div></Card>
        <Card className="p-3"><div className="text-xs text-slate-500">{t("startedAt")}</div><div>{c.startedAt ? format.dateTime(new Date(c.startedAt), "dateTime") : "—"}</div></Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("locationsDone")}</div>
          <div className="flex items-center gap-2"><Progress value={c.locations.length ? (100 * binsDone) / c.locations.length : 0} /><span className="tabular-nums">{binsDone}/{c.locations.length}</span></div>
        </Card>
        <Card className="p-3">
          <div className="text-xs text-slate-500">{t("adjustmentsCreated")}</div>
          {c.adjustments.length === 0 ? "—" : c.adjustments.map((a) => (
            <div key={a.id} className="flex items-center gap-2">
              <Link href={`/inventory/adjustments/${a.id}`} className="font-mono text-sky-700 hover:underline">{a.adjNo}</Link><StatusBadge value={a.status} />
            </div>
          ))}
        </Card>
      </div>
      {c.note && <p className="mb-3 text-sm text-slate-600">{c.note}</p>}

      {c.locations.length > 0 && (
        <div className="mb-4 flex flex-wrap gap-1.5">
          {c.locations.map((l) => (
            <span key={l.taskId} title={`${l.counted}/${l.lines}`}
              className={`rounded px-2 py-1 font-mono text-xs ${l.taskStatus === "DONE" ? "bg-emerald-100 text-emerald-800" : l.taskStatus === "IN_PROGRESS" ? "bg-amber-100 text-amber-800" : "bg-slate-100 text-slate-600"}`}>
              {l.locationCode}
            </span>
          ))}
        </div>
      )}

      <div className="mb-2 flex items-center justify-between text-sm">
        <span className="text-slate-500">{counted}/{c.lines.length} · {canRecount ? t("selectForRecount") : ""}</span>
        <label className="flex items-center gap-2"><input type="checkbox" checked={onlyDiff} onChange={(e) => setOnlyDiff(e.target.checked)} /> {t("onlyDiff")}</label>
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr>
              {canRecount && <Th />}
              <Th>{t("location")}</Th><Th>{t("product")}</Th><Th>{t("lot")}</Th>
              <Th right>{t("system")}</Th><Th right>{t("expected")}</Th><Th right>{t("counted")}</Th><Th right>{t("diff")}</Th>
              <Th>{t("lineStatus")}</Th><Th>{t("countedBy")}</Th>
            </tr>
          </thead>
          <tbody>
            {lines.length === 0 && <tr><td colSpan={10} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {lines.map((l) => (
              <tr key={l.id} className={`border-t border-slate-100 ${l.needsRecount ? "bg-amber-50" : ""}`}>
                {canRecount && (
                  <Td>
                    <input type="checkbox" disabled={l.status !== "COUNTED"} checked={selected.has(l.id)}
                      onChange={(e) => setSelected((s) => { const n = new Set(s); if (e.target.checked) n.add(l.id); else n.delete(l.id); return n; })} />
                  </Td>
                )}
                <Td mono>{l.locationCode}</Td>
                <Td><span className="font-mono">{l.sku}</span> · {l.productName}</Td>
                <Td mono>{l.lotNo ?? "—"}</Td>
                <Td right>{c.showSystemQty ? format.number(l.systemQty ?? 0, "qty") : <span className="text-xs text-slate-400">{t("hiddenBlind")}</span>}</Td>
                <Td right>{l.expectedQty != null ? format.number(l.expectedQty, "qty") : "—"}</Td>
                <Td right>{l.countedQty != null ? <b>{format.number(l.countedQty, "qty")}</b> : "—"}</Td>
                <Td right>
                  {l.diffQty != null ? (
                    <b className={l.diffQty < 0 ? "text-red-700" : l.diffQty > 0 ? "text-emerald-700" : "text-slate-400"}>{l.diffQty > 0 ? "+" : ""}{format.number(l.diffQty, "qty")}</b>
                  ) : "—"}
                  {l.needsRecount && <div className="text-xs text-amber-700">{t("needsRecount")}</div>}
                </Td>
                <Td><StatusBadge value={l.status} />{l.recountNo > 0 && <span className="ml-1 text-xs text-slate-500">×{l.recountNo}</span>}</Td>
                <Td className="text-xs">{l.countedByName ?? "—"}{l.countedAt && <div className="text-slate-400">{format.dateTime(new Date(l.countedAt), "dateTime")}</div>}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>

      {c.lpns.length > 0 && (
        <>
          <h2 className="mb-2 mt-6 font-semibold">{t("countLpns")}</h2>
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-slate-500">
                <tr><Th>{t("lpnCol")}</Th><Th>{t("location")}</Th><Th>{t("resultCol")}</Th><Th>{t("countedBy")}</Th></tr>
              </thead>
              <tbody>
                {c.lpns.map((l) => (
                  <tr key={l.lpnId} className={`border-t border-slate-100 ${!l.scanned ? "bg-amber-50" : ""}`}>
                    <Td mono>{l.lpnNo}</Td>
                    <Td mono>{l.locationCode}</Td>
                    <Td>
                      {!l.scanned ? <span className="text-amber-800">{t("lpnNotScanned")}</span> : (
                        <div className="flex flex-wrap items-center gap-2">
                          <span>{t(l.intact ? "lpnIntact" : "lpnOpened")}</span>
                          {c.showSystemQty && !l.intact && (
                            <span className={`rounded px-1.5 py-0.5 text-xs ${l.matches ? "bg-emerald-100 text-emerald-800" : "bg-red-100 text-red-800"}`}>
                              {t(l.matches ? "lpnMatches" : "lpnDiffers")}
                            </span>
                          )}
                          {l.moved && <span className="rounded bg-sky-100 px-1.5 py-0.5 text-xs text-sky-800">{t("lpnMovedFrom", { from: l.bookLocationCode ?? "—" })}</span>}
                        </div>
                      )}
                    </Td>
                    <Td className="text-xs">{l.countedByName ?? "—"}{l.countedAt && <div className="text-slate-400">{format.dateTime(new Date(l.countedAt), "dateTime")}</div>}</Td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </>
      )}

      {c.serials.length > 0 && (
        <>
          <h2 className="mb-1 mt-6 font-semibold">{t("countSerials")}</h2>
          <p className="mb-2 text-xs text-slate-500">{t("serialsNote")}</p>
          <Card className="overflow-x-auto">
            <table className="w-full text-sm">
              <thead className="bg-slate-50 text-slate-500">
                <tr><Th>Serial</Th><Th>{t("product")}</Th><Th>{t("resultCol")}</Th><Th>{t("location")}</Th><Th>{t("serialBook")}</Th></tr>
              </thead>
              <tbody>
                {c.serials.map((x) => (
                  <tr key={`${x.productId}-${x.serialNo}-${x.finding}`} className="border-t border-slate-100">
                    <Td mono>{x.serialNo}</Td>
                    <Td mono>{x.sku}</Td>
                    <Td>
                      <span className={`rounded px-1.5 py-0.5 text-xs ${x.finding === "FOUND" ? "bg-emerald-100 text-emerald-800" : "bg-red-100 text-red-800"}`}>
                        {t(x.finding === "FOUND" ? "serialFound" : "serialMissing")}
                      </span>
                    </Td>
                    <Td mono>{x.locationCode ?? "—"}</Td>
                    <Td>{x.bookStatus ? `${label(x.bookStatus)} · ${x.bookWarehouseCode ?? ""}` : <span className="text-slate-500">{t("serialUnknown")}</span>}</Td>
                  </tr>
                ))}
              </tbody>
            </table>
          </Card>
        </>
      )}
    </div>
  );
}
