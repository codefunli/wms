"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter, useSearchParams } from "next/navigation";
import { Suspense, useState } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, Pager as BasePager, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { Balance, StockAlert, StockSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

type Tab = "product" | "location" | "alerts";
const STATUSES = ["", "AVAILABLE", "QUARANTINE", "HOLD", "DAMAGED"];
const ALERTS = ["LOW_STOCK", "EXPIRING", "SLOW_MOVING"] as const;

function Pager(props: { page: number; totalPages: number; onPage: (p: number) => void }) {
  const tc = useTranslations("common");
  return <BasePager {...props} prev={tc("prev")} next={tc("next")} />;
}

/** Stock inquiry (INV-01, INV-08): totals per product, rows per bin / lot / status, and stock alerts. */
function StockPage() {
  const t = useTranslations("inventory");
  const params = useSearchParams();
  const router = useRouter();
  const tab = (params.get("tab") as Tab) ?? "product";
  return (
    <div>
      <h1 className="mb-3 text-2xl font-semibold">{t("stockTitle")}</h1>
      <Tabs<Tab> value={tab} onChange={(v) => router.replace(`/inventory/stock?tab=${v}`)} tabs={[
        { key: "product", label: t("byProduct") },
        { key: "location", label: t("byLocation") },
        { key: "alerts", label: t("alerts") },
      ]} />
      <div className="mt-4">
        {tab === "product" && <ByProduct />}
        {tab === "location" && <ByLocation productId={params.get("productId")} />}
        {tab === "alerts" && <Alerts />}
      </div>
    </div>
  );
}

function ByProduct() {
  const t = useTranslations("inventory");
  const format = useFormatter();
  const warehouseId = useWarehouseId();
  const [q, setQ] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);
  const { data } = useQuery({
    queryKey: ["stock-summary", warehouseId, search, page],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<StockSummary>>(`/inventory/summary?${new URLSearchParams({ warehouseId: String(warehouseId), q: search, page: String(page), size: "50" })}`),
  });
  return (
    <>
      <form className="mb-3 flex gap-2" onSubmit={(e) => { e.preventDefault(); setSearch(q); setPage(0); }}>
        <input className={`${inputClass} max-w-xs`} placeholder={t("search")} value={q} onChange={(e) => setQ(e.target.value)} />
      </form>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("product")}</Th><Th right>{t("onHand")}</Th><Th right>{t("reserved")}</Th><Th right>{t("available")}</Th><Th right>{t("locations")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((s) => (
              <tr key={s.productId} className="border-t border-slate-100">
                <Td><span className="font-mono">{s.sku}</span> · {s.productName}</Td>
                <Td right>{format.number(s.qtyOnHand, "qty")}</Td>
                <Td right>{format.number(s.qtyReserved, "qty")}</Td>
                <Td right><b>{format.number(s.qtyAvailable, "qty")}</b></Td>
                <Td right>{s.locationCount}</Td>
                <Td>
                  <div className="flex justify-end gap-3 text-xs">
                    <Link className="text-sky-700 hover:underline" href={`/inventory/stock?tab=location&productId=${s.productId}`}>{t("byLocation")}</Link>
                    <Link className="text-sky-700 hover:underline" href={`/inventory/transactions?productId=${s.productId}`}>{t("viewLedger")}</Link>
                  </div>
                </Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} />}
    </>
  );
}

function ByLocation({ productId }: { productId: string | null }) {
  const t = useTranslations("inventory");
  const format = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const [status, setStatus] = useState("");
  const [expiryBefore, setExpiryBefore] = useState("");
  const [availableOnly, setAvailableOnly] = useState(false);
  const [page, setPage] = useState(0);
  const query = new URLSearchParams({ warehouseId: String(warehouseId), page: String(page), size: "50", availableOnly: String(availableOnly) });
  if (productId) query.set("productId", productId);
  if (status) query.set("status", status);
  if (expiryBefore) query.set("expiryBefore", expiryBefore);
  const { data } = useQuery({
    queryKey: ["balances", query.toString()],
    enabled: warehouseId != null,
    queryFn: () => api<PageResponse<Balance>>(`/inventory/balances?${query}`),
  });
  const today = new Date().toISOString().slice(0, 10);
  return (
    <>
      <div className="mb-3 flex flex-wrap items-end gap-3 text-sm">
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("status")}</span>
          <select className={inputClass} value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }}>
            {STATUSES.map((s) => <option key={s} value={s}>{s ? label(s) : t("all")}</option>)}
          </select>
        </label>
        <label className="flex flex-col gap-1">
          <span className="text-xs text-slate-500">{t("expiringBefore")}</span>
          <input type="date" className={inputClass} value={expiryBefore} onChange={(e) => { setExpiryBefore(e.target.value); setPage(0); }} />
        </label>
        <label className="flex items-center gap-2 pb-2"><input type="checkbox" checked={availableOnly} onChange={(e) => setAvailableOnly(e.target.checked)} /> {t("availableOnly")}</label>
        {productId && <Link href="/inventory/stock?tab=location" className="pb-2 text-sky-700 hover:underline">✕ {data?.content[0]?.sku ?? productId}</Link>}
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("location")}</Th><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th>{t("expiry")}</Th><Th>{t("status")}</Th><Th right>{t("onHand")}</Th><Th right>{t("reserved")}</Th><Th right>{t("available")}</Th></tr>
          </thead>
          <tbody>
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.content.map((b) => (
              <tr key={b.id} className="border-t border-slate-100">
                <Td mono>{b.locationCode}</Td>
                <Td><span className="font-mono">{b.sku}</span> · {b.productName}</Td>
                <Td mono>{b.lotNo ?? "—"}</Td>
                <Td className={b.expiryDate && b.expiryDate < today ? "text-red-600" : ""}>{b.expiryDate ? format.dateTime(new Date(b.expiryDate), "date") : "—"}</Td>
                <Td><StatusBadge value={b.status} /></Td>
                <Td right>{format.number(b.qtyOnHand, "qty")}</Td>
                <Td right>{format.number(b.qtyReserved, "qty")}</Td>
                <Td right><b>{format.number(b.qtyAvailable, "qty")}</b></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && <Pager page={page} totalPages={data.totalPages} onPage={setPage} />}
    </>
  );
}

function Alerts() {
  const t = useTranslations("inventory");
  const format = useFormatter();
  const warehouseId = useWarehouseId();
  const [type, setType] = useState<(typeof ALERTS)[number]>("LOW_STOCK");
  const [days, setDays] = useState("");
  const { data } = useQuery({
    queryKey: ["alerts", warehouseId, type, days],
    enabled: warehouseId != null,
    queryFn: () => api<StockAlert[]>(`/inventory/alerts?${new URLSearchParams({ warehouseId: String(warehouseId), type, ...(days ? { days } : {}) })}`),
  });
  const names = { LOW_STOCK: t("lowStock"), EXPIRING: t("expiring"), SLOW_MOVING: t("slowMoving") };
  return (
    <>
      <div className="mb-3 flex flex-wrap items-end gap-2">
        {ALERTS.map((a) => (
          <Button key={a} variant={type === a ? "primary" : "secondary"} onClick={() => { setType(a); setDays(""); }}>{names[a]}</Button>
        ))}
        {type !== "LOW_STOCK" && (
          <label className="ml-2 flex items-center gap-2 text-sm">
            {t("days")}
            <input type="number" min={1} className={`${inputClass} w-24`} placeholder={type === "EXPIRING" ? "30" : "90"} value={days} onChange={(e) => setDays(e.target.value)} />
          </label>
        )}
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr>
              <Th>{t("product")}</Th>
              {type === "EXPIRING" && <><Th>{t("lot")}</Th><Th>{t("expiry")}</Th><Th right>{t("daysLeft")}</Th></>}
              <Th right>{type === "LOW_STOCK" ? t("available") : t("onHand")}</Th>
              {type === "LOW_STOCK" && <Th right>{t("minStock")}</Th>}
              {type === "SLOW_MOVING" && <Th>{t("lastPick")}</Th>}
            </tr>
          </thead>
          <tbody>
            {data?.length === 0 && <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.map((a) => (
              <tr key={`${a.productId}-${a.lotId ?? ""}`} className="border-t border-slate-100">
                <Td><span className="font-mono">{a.sku}</span> · {a.productName}</Td>
                {type === "EXPIRING" && (
                  <>
                    <Td mono>{a.lotNo}</Td>
                    <Td>{a.expiryDate ? format.dateTime(new Date(a.expiryDate), "date") : "—"}</Td>
                    <Td right><span className={(a.daysLeft ?? 0) < 0 ? "font-semibold text-red-600" : (a.daysLeft ?? 0) <= 7 ? "text-amber-700" : ""}>{a.daysLeft}</span></Td>
                  </>
                )}
                <Td right><b>{format.number(a.qty, "qty")}</b></Td>
                {type === "LOW_STOCK" && <Td right>{a.threshold != null ? format.number(a.threshold, "qty") : "—"}</Td>}
                {type === "SLOW_MOVING" && <Td>{a.lastPickAt ? format.dateTime(new Date(a.lastPickAt), "date") : t("never")}</Td>}
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
    </>
  );
}

export default function Page() {
  return <Suspense><StockPage /></Suspense>;
}
