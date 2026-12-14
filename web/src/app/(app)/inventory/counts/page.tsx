"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { ProductPicker, type Product } from "@/components/inbound/order-form";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, inputClass, Modal, Pager, Progress, Td, Th } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { CountSummary, CountView } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";
import { OwnerField, OwnerTd, OwnerTh } from "@/components/owner-select";
import { useOwnerMode, withOwner } from "@/lib/owner";

const STATUSES = ["", "DRAFT", "IN_PROGRESS", "REVIEW", "COMPLETED", "CANCELLED"];
type Zone = { id: number; code: string; zoneType: string };

/** Stock counts (INV-06): full, cycle (by ABC, oldest-counted bins first) and spot counts. */
export default function CountsPage() {
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  const canManage = getUser()?.permissions.includes("COUNT_MANAGE");
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [creating, setCreating] = useState(false);
  const { data } = useQuery({
    queryKey: ["counts", ownerId, warehouseId, status, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<CountSummary>>(`/cycle-counts?${new URLSearchParams(withOwner({ warehouseId: String(warehouseId), status, page: String(page), size: "30" }, ownerId))}`),
  });

  return (
    <div>
      <div className="mb-3 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("countsTitle")}</h1>
        {canManage && <Button variant="primary" onClick={() => setCreating(true)}>{t("newCount")}</Button>}
      </div>
      <div className="mb-3 flex flex-wrap gap-1">
        {STATUSES.map((s) => (
          <button key={s} onClick={() => { setStatus(s); setPage(0); }}
            className={`rounded-full px-3 py-1 text-sm ${status === s ? "bg-slate-900 text-white" : "bg-white text-slate-600 ring-1 ring-slate-200"}`}>
            {s ? label(s) : t("all")}
          </button>
        ))}
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("countNo")}</Th><OwnerTh /><Th>{t("countType")}</Th><Th>{t("scope")}</Th><Th>{t("status")}</Th><Th>{t("progress")}</Th><Th right>{t("diffLines")}</Th><Th>{t("createdAt")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((c) => (
              <tr key={c.id} className="border-t border-slate-100">
                <Td><Link href={`/inventory/counts/${c.id}`} className="font-mono text-sky-700 hover:underline">{c.countNo}</Link></Td><OwnerTd id={c.ownerId} />
                <Td>{label(c.countType)}{c.blind && <span className="ml-1 text-xs text-slate-400">({t("blind")})</span>}</Td>
                <Td>{c.scope || t("wholeWarehouse")}</Td>
                <Td><StatusBadge value={c.status} /></Td>
                <Td>
                  {c.lineCount > 0 ? (
                    <div className="flex w-40 items-center gap-2">
                      <Progress value={(100 * c.countedLines) / c.lineCount} />
                      <span className="text-xs tabular-nums text-slate-500">{c.countedLines}/{c.lineCount}</span>
                    </div>
                  ) : "—"}
                </Td>
                <Td right>{c.diffLines > 0 ? <b className="text-amber-700">{c.diffLines}</b> : c.diffLines}</Td>
                <Td>{format.dateTime(new Date(c.createdAt), "dateTime")}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} />}
      {creating && <CreateCount onClose={() => setCreating(false)} />}
    </div>
  );
}

function CreateCount({ onClose }: { onClose: () => void }) {
  const t = useTranslations("inventory");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const [countType, setCountType] = useState("CYCLE");
  const [blind, setBlind] = useState(true);
  const [zoneId, setZoneId] = useState("");
  const [locationCode, setLocationCode] = useState("");
  const [product, setProduct] = useState<Product | undefined>();
  const { ownerId: selectedOwner } = useOwnerMode();
  const [countOwner, setCountOwner] = useState<number | null>(selectedOwner);
  const [abcClass, setAbcClass] = useState("");
  const [maxLocations, setMaxLocations] = useState("");
  const [scheduledDate, setScheduledDate] = useState("");
  const [note, setNote] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: zones } = useQuery({
    queryKey: ["zones", warehouseId],
    enabled: warehouseId != null,
    queryFn: () => api<Zone[]>(`/warehouses/${warehouseId}/zones`),
  });

  async function create() {
    setBusy(true);
    setError(null);
    try {
      let locationId: number | null = null;
      if (locationCode.trim()) {
        locationId = (await api<{ id: number }>(`/locations/lookup?${new URLSearchParams({ warehouseId: String(warehouseId), code: locationCode.trim() })}`)).id;
      }
      const c = await api<CountView>("/cycle-counts", {
        method: "POST",
        body: JSON.stringify({
          warehouseId, ownerId: countOwner, countType, blind, zoneId: zoneId ? Number(zoneId) : null, locationId, productId: product?.id ?? null,
          abcClass: abcClass || null, maxLocations: maxLocations ? Number(maxLocations) : null, scheduledDate: scheduledDate || null, note: note || null,
        }),
      });
      router.push(`/inventory/counts/${c.id}`);
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  return (
    <Modal wide title={t("newCount")} onClose={onClose}>
      <div className="grid grid-cols-2 gap-3">
        <Field label={t("countType")}>
          <select className={inputClass} value={countType} onChange={(e) => setCountType(e.target.value)}>
            {["CYCLE", "FULL", "SPOT"].map((x) => <option key={x} value={x}>{label(x)}</option>)}
          </select>
        </Field>
        <Field label={t("scheduled")}><input type="date" className={inputClass} value={scheduledDate} onChange={(e) => setScheduledDate(e.target.value)} /></Field>
        <Field label={t("zone")}>
          <select className={inputClass} value={zoneId} onChange={(e) => setZoneId(e.target.value)}>
            <option value="">{t("all")}</option>
            {zones?.filter((z) => !["RECEIVING", "STAGING", "SHIPPING"].includes(z.zoneType)).map((z) => <option key={z.id} value={z.id}>{z.code} ({z.zoneType})</option>)}
          </select>
        </Field>
        <OwnerField value={countOwner} onChange={setCountOwner} emptyLabel={t("all")} />
        <Field label={t("location")}><input className={`${inputClass} font-mono`} value={locationCode} onChange={(e) => setLocationCode(e.target.value.toUpperCase())} /></Field>
        <Field label={t("product")}>
          <div className="flex gap-1">
            <div className="flex-1"><ProductPicker ownerId={countOwner} value={product} placeholder={t("all")} onChange={setProduct} /></div>
            {product && <Button onClick={() => setProduct(undefined)}>✕</Button>}
          </div>
        </Field>
        <Field label={t("abcClass")}>
          <select className={inputClass} value={abcClass} onChange={(e) => setAbcClass(e.target.value)}>
            <option value="">{t("all")}</option><option>A</option><option>B</option><option>C</option>
          </select>
        </Field>
        <Field label={t("maxLocations")}>
          <input type="number" min={1} className={inputClass} value={maxLocations} onChange={(e) => setMaxLocations(e.target.value)} />
          <span className="text-xs text-slate-500">{t("maxLocationsHint")}</span>
        </Field>
        <label className="flex items-center gap-2 self-center text-sm">
          <input type="checkbox" checked={blind} onChange={(e) => setBlind(e.target.checked)} /> {t("blind")}
          <span className="text-xs text-slate-500">— {t("blindHint")}</span>
        </label>
        <Field label={t("note")} className="col-span-2"><textarea className={inputClass} rows={2} value={note} onChange={(e) => setNote(e.target.value)} /></Field>
      </div>
      <div className="mt-3"><ErrorText>{error}</ErrorText></div>
      <div className="mt-3 flex justify-end gap-2">
        <Button onClick={onClose}>{t("cancel")}</Button>
        <Button variant="primary" disabled={busy} onClick={create}>{t("create")}</Button>
      </div>
    </Modal>
  );
}
