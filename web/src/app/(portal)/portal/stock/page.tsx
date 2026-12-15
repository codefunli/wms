"use client";

import { keepPreviousData, useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { Fragment, useState } from "react";
import type { LotRow, StockRow } from "@/components/portal/portal-shell";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, type PageResponse } from "@/lib/api";
import { useWarehouseId } from "@/lib/warehouse";

/** The client's stock: one row per product, opened by lot and expiry. */
export default function PortalStock() {
  const t = useTranslations("portal");
  const tc = useTranslations("common");
  const f = useFormatter();
  const warehouseId = useWarehouseId();
  const [q, setQ] = useState("");
  const [applied, setApplied] = useState("");
  const [inStock, setInStock] = useState(true);
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<number | null>(null);
  const { data } = useQuery({
    queryKey: ["portal", "stock", warehouseId, applied, inStock, page],
    enabled: warehouseId != null,
    placeholderData: keepPreviousData,
    queryFn: () => api<PageResponse<StockRow>>(`/portal/stock?${new URLSearchParams({
      warehouseId: String(warehouseId), q: applied, inStockOnly: String(inStock), page: String(page), size: "50" })}`),
  });
  const num = (v: number) => f.number(v, { maximumFractionDigits: 3 });

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("stock")}</h1>
      <form className="mb-4 flex flex-wrap items-center gap-3" onSubmit={(e) => { e.preventDefault(); setApplied(q.trim()); setPage(0); }}>
        <input className={`${inputClass} max-w-sm`} placeholder={t("search")} value={q} onChange={(e) => setQ(e.target.value)} />
        <Button type="submit">{tc("search")}</Button>
        <label className="flex items-center gap-2 text-sm text-slate-600">
          <input type="checkbox" checked={inStock} onChange={(e) => { setInStock(e.target.checked); setPage(0); }} />{t("inStockOnly")}
        </label>
      </form>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>
              <Th>{t("sku")}</Th><Th>{t("name")}</Th><Th>{t("unit")}</Th>
              <Th right>{t("onHand")}</Th><Th right>{t("reserved")}</Th><Th right>{t("available")}</Th><Th right>{t("held")}</Th><Th />
            </tr>
          </thead>
          <tbody>
            {data?.content.map((r) => (
              <Fragment key={r.productId}>
                <tr className="border-t border-slate-100 hover:bg-slate-50">
                  <Td mono>{r.sku}</Td><Td>{r.name}</Td><Td>{r.baseUomCode}</Td>
                  <Td right>{num(r.onHand)}</Td><Td right>{num(r.reserved)}</Td>
                  <Td right className="font-semibold">{num(r.available)}</Td>
                  <Td right className={r.held > 0 ? "text-amber-700" : ""}>{num(r.held)}</Td>
                  <Td right>
                    {r.onHand > 0 && (
                      <button className="text-sky-700 hover:underline" onClick={() => setOpen(open === r.productId ? null : r.productId)}>
                        {t("lots")} {open === r.productId ? "▴" : "▾"}
                      </button>
                    )}
                  </Td>
                </tr>
                {open === r.productId && <Lots productId={r.productId} />}
              </Fragment>
            ))}
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
          </tbody>
        </table>
      </Card>
      {data && data.totalPages > 1 && (
        <div className="mt-3"><Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} /></div>
      )}
    </div>
  );
}

function Lots({ productId }: { productId: number }) {
  const t = useTranslations("portal");
  const f = useFormatter();
  const warehouseId = useWarehouseId();
  const { data } = useQuery({
    queryKey: ["portal", "lots", warehouseId, productId],
    queryFn: () => api<LotRow[]>(`/portal/stock/${productId}/lots?warehouseId=${warehouseId}`),
  });
  return (
    <tr className="bg-slate-50/60">
      <td colSpan={8} className="px-6 py-2">
        <table className="w-full max-w-2xl text-xs">
          <thead><tr className="text-slate-500">
            <th className="py-1 text-left font-medium">{t("lotNo")}</th><th className="text-left font-medium">{t("expiry")}</th>
            <th className="text-left font-medium">{t("status")}</th><th className="text-right font-medium">{t("onHand")}</th>
            <th className="text-right font-medium">{t("reserved")}</th>
          </tr></thead>
          <tbody>
            {data?.map((l, i) => (
              <tr key={i} className="border-t border-slate-200">
                <td className="py-1 font-mono">{l.lotNo ?? t("noLot")}</td>
                <td>{l.expiryDate ? f.dateTime(new Date(`${l.expiryDate}T00:00:00`), "date") : "—"}</td>
                <td><StatusBadge value={l.status} /></td>
                <td className="text-right tabular-nums">{f.number(l.onHand, { maximumFractionDigits: 3 })}</td>
                <td className="text-right tabular-nums">{f.number(l.reserved, { maximumFractionDigits: 3 })}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </td>
    </tr>
  );
}
