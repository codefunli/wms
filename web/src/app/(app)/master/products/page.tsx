"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useState } from "react";
import { api, ApiError, type PageResponse } from "@/lib/api";

type Product = {
  id: number;
  sku: string;
  name: string;
  barcode?: string;
  trackLot: boolean;
  trackExpiry: boolean;
  trackSerial: boolean;
  minStock?: number;
  isActive: boolean;
};

/** Reference list page (pattern "list" in design doc 9.3): search, table, pagination. */
export default function ProductsPage() {
  const t = useTranslations("products");
  const tc = useTranslations("common");
  const format = useFormatter();
  const [q, setQ] = useState("");
  const [search, setSearch] = useState("");
  const [page, setPage] = useState(0);

  const { data, isLoading, error } = useQuery({
    queryKey: ["products", search, page],
    queryFn: () => api<PageResponse<Product>>(`/products?${new URLSearchParams({ q: search, page: String(page), size: "20" })}`),
  });

  const flags = (p: Product) =>
    [p.trackLot && t("lot"), p.trackExpiry && t("expiry"), p.trackSerial && t("serial")].filter(Boolean).join(" · ") || "—";

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("title")}</h1>
      <form
        className="mb-4 flex gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          setPage(0);
          setSearch(q);
        }}
      >
        <input
          value={q}
          onChange={(e) => setQ(e.target.value)}
          placeholder={t("searchPlaceholder")}
          className="w-80 rounded border border-slate-300 bg-white px-3 py-2 text-sm"
        />
        <button className="rounded bg-slate-900 px-4 text-sm text-white">{tc("search")}</button>
      </form>

      {error && <p role="alert" className="mb-3 text-sm text-red-600">{error instanceof ApiError ? error.problem.detail : tc("error")}</p>}

      <div className="overflow-x-auto rounded-lg border border-slate-200 bg-white">
        <table className="w-full text-sm">
          <thead className="whitespace-nowrap bg-slate-50 text-left text-slate-500">
            <tr>
              <th className="px-4 py-2">{t("sku")}</th>
              <th className="px-4 py-2">{t("name")}</th>
              <th className="px-4 py-2">{t("barcode")}</th>
              <th className="px-4 py-2">{t("tracking")}</th>
              <th className="px-4 py-2 text-right">{t("minStock")}</th>
              <th className="px-4 py-2">{t("status")}</th>
            </tr>
          </thead>
          <tbody>
            {isLoading && (
              <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{tc("loading")}</td></tr>
            )}
            {data?.content.length === 0 && (
              <tr><td colSpan={6} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>
            )}
            {data?.content.map((p) => (
              <tr key={p.id} className="border-t border-slate-100">
                <td className="whitespace-nowrap px-4 py-2 font-mono">{p.sku}</td>
                <td className="px-4 py-2">{p.name}</td>
                <td className="whitespace-nowrap px-4 py-2 font-mono text-slate-500">{p.barcode ?? "—"}</td>
                <td className="px-4 py-2">{flags(p)}</td>
                <td className="px-4 py-2 text-right tabular-nums">{p.minStock == null ? "—" : format.number(p.minStock, "qty")}</td>
                <td className="px-4 py-2">{p.isActive ? t("active") : t("inactive")}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>

      {data && data.totalElements > 0 && (
        <div className="mt-3 flex items-center justify-between text-sm text-slate-500">
          <span>
            {tc("showing", {
              from: format.number(data.page * data.size + 1),
              to: format.number(data.page * data.size + data.content.length),
              total: format.number(data.totalElements),
            })}
          </span>
          <div className="flex gap-2">
            <button disabled={page === 0} onClick={() => setPage(page - 1)} className="rounded border px-3 py-1 disabled:opacity-40">{tc("prev")}</button>
            <button disabled={page + 1 >= data.totalPages} onClick={() => setPage(page + 1)} className="rounded border px-3 py-1 disabled:opacity-40">{tc("next")}</button>
          </div>
        </div>
      )}
    </div>
  );
}
