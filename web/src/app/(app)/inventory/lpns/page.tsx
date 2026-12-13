"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { Suspense, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, openPdf, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { Lpn, LpnRow } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const STATUSES = ["", "NEW", "ACTIVE", "EMPTY"];

/**
 * License plates (design doc 8.26): pallets and cases with their contents and location. Labels can be printed
 * ahead for receiving; a pallet is moved here or, usually, on the PDA with two scans.
 */
function Lpns() {
  const t = useTranslations("lpn");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const qc = useQueryClient();
  const perms = getUser()?.permissions ?? [];
  const warehouseId = useWarehouseId();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [count, setCount] = useState("10");
  const [error, setError] = useState<string | null>(null);
  const query = new URLSearchParams({ warehouseId: String(warehouseId), page: String(page), size: "50" });
  if (q.trim()) query.set("q", q.trim());
  if (status) query.set("status", status);
  const { data } = useQuery({
    queryKey: ["lpns", query.toString()],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<LpnRow>>(`/lpns?${query}`),
  });

  async function printNew() {
    setError(null);
    try {
      const made = await api<Lpn[]>("/lpns", { method: "POST", body: JSON.stringify({ warehouseId, count: Number(count) || 1 }) });
      await openPdf(`/lpns/labels?ids=${made.map((l) => l.id).join(",")}&format=pdf`);
      setStatus("NEW");
      await qc.invalidateQueries({ queryKey: ["lpns"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <div>
      <div className="mb-3 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {(perms.includes("INBOUND_RECEIVE") || perms.includes("INVENTORY_MOVE")) && (
          <div className="flex items-center gap-2 text-sm">
            <input aria-label={t("labelCount")} inputMode="numeric" className={`${inputClass} w-20 text-right`} value={count} onChange={(e) => setCount(e.target.value)} />
            <Button variant="primary" onClick={printNew}>🖨 {t("printNew")}</Button>
          </div>
        )}
      </div>
      <ErrorText>{error}</ErrorText>
      <div className="mb-3 flex flex-wrap items-end gap-3 text-sm">
        <input className={`${inputClass} w-72`} placeholder={t("searchPlaceholder")} value={q} onChange={(e) => { setQ(e.target.value); setPage(0); }} />
        <select aria-label={t("status")} className={inputClass} value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }}>
          {STATUSES.map((x) => <option key={x} value={x}>{x ? label(x) : t("inUse")}</option>)}
        </select>
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>LPN</Th><Th>{t("status")}</Th><Th>{t("location")}</Th><Th>{t("contents")}</Th><Th right>{t("totalQty")}</Th><Th>{t("updatedAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((x) => (
              <tr key={x.id} className="cursor-pointer border-t border-slate-100 hover:bg-slate-50" onClick={() => setOpenId(x.id)}>
                <Td mono className="font-semibold">{x.lpnNo}</Td>
                <Td><StatusBadge value={x.status} /></Td>
                <Td mono>{x.locationCode ?? "—"}</Td>
                <Td>{x.productCount === 0 ? "—" : x.productCount === 1 ? <span className="font-mono">{x.firstSku}</span> : t("products", { n: x.productCount })}</Td>
                <Td right>{x.totalQty > 0 ? format.number(x.totalQty, "qty") : "—"}</Td>
                <Td className="whitespace-nowrap">{format.dateTime(new Date(x.updatedAt), "dateTime")}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {openId != null && <LpnDialog id={openId} onClose={() => setOpenId(null)} />}
    </div>
  );
}

function LpnDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const t = useTranslations("lpn");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const perms = getUser()?.permissions ?? [];
  const [to, setTo] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: l } = useQuery({ queryKey: ["lpn", id], queryFn: () => api<Lpn>(`/lpns/${id}`) });

  async function move() {
    setBusy(true);
    setError(null);
    try {
      const v = await api<Lpn>(`/lpns/${id}/move`, { method: "POST", body: JSON.stringify({ toLocation: to }) });
      qc.setQueryData(["lpn", id], v);
      setTo("");
      await qc.invalidateQueries({ queryKey: ["lpns"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal wide title={l ? `LPN ${l.lpnNo}` : tc("loading")} onClose={onClose}>
      {l && (
        <div className="space-y-4 text-sm">
          <div className="flex flex-wrap items-center gap-3">
            <StatusBadge value={l.status} />
            <span>{t("location")}: <b className="font-mono">{l.locationCode ?? "—"}</b></span>
            <span className="text-slate-500">{l.warehouseCode}</span>
            <Button className="ml-auto" onClick={() => openPdf(`/lpns/labels?ids=${l.id}&format=pdf`)}>🖨 {t("printLabel")}</Button>
          </div>
          <table className="w-full">
            <thead className="text-slate-500"><tr><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th right>{t("qty")}</Th></tr></thead>
            <tbody>
              {l.contents.length === 0 && <tr><td colSpan={3} className="px-2 py-3 text-center text-slate-400">{t("noContents")}</td></tr>}
              {l.contents.map((c) => (
                <tr key={`${c.productId}-${c.lotId}`} className="border-t border-slate-100">
                  <Td><span className="font-mono">{c.sku}</span> · {c.productName}</Td>
                  <Td mono>{c.lotNo ?? "—"}{c.expiryDate && <span className="ml-1 font-sans text-xs text-slate-500">{format.dateTime(new Date(c.expiryDate), "date")}</span>}</Td>
                  <Td right><b>{format.number(c.qty, "qty")}</b> {c.uomCode}</Td>
                </tr>
              ))}
            </tbody>
          </table>
          {l.receiving && <p className="rounded bg-amber-50 p-2 text-amber-900">{t("stillReceiving")}</p>}
          {l.putaway.length > 0 && (
            <div>
              <div className="mb-1 text-xs font-semibold uppercase text-slate-500">{t("putawayTasks")}</div>
              <ul className="space-y-0.5">
                {l.putaway.map((p) => <li key={p.taskId}><span className="font-mono">{p.taskNo}</span> · {format.number(p.qty, "qty")} → <b className="font-mono">{p.suggestedLocationCode ?? "?"}</b></li>)}
              </ul>
            </div>
          )}
          {l.status === "ACTIVE" && !l.receiving && (perms.includes("INVENTORY_MOVE") || perms.includes("TASK_EXECUTE")) && (
            <div className="flex items-end gap-2">
              <label className="flex-1">
                <span className="text-slate-500">{l.putaway.length ? t("putawayTo") : t("moveTo")}</span>
                <input className={`${inputClass} font-mono`} value={to} onChange={(e) => setTo(e.target.value.toUpperCase())} placeholder={l.putaway[0]?.suggestedLocationCode ?? ""} />
              </label>
              <Button variant="primary" disabled={busy || !to.trim()} onClick={move}>{l.putaway.length ? t("putaway") : t("move")}</Button>
            </div>
          )}
          <ErrorText>{error}</ErrorText>
        </div>
      )}
    </Modal>
  );
}

export default function Page() {
  return <Suspense><Lpns /></Suspense>;
}
