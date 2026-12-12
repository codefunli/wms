"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { Button, Card, ErrorText, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser } from "@/lib/session";
import { useWarehouseId } from "@/lib/warehouse";

type FaceStatus = {
  pickFaceId: number; productId: number; sku: string; locationId: number; locationCode: string;
  minQty: number; maxQty: number; available: number; inbound: number; belowMin: boolean;
};
type Result = {
  checked: number;
  created: { taskId: number; taskNo: string; sku: string; fromCode: string; toCode: string; qty: number; priority: number }[];
  shortfalls: { sku: string; toCode: string; needed: number }[];
};

/** Pick face levels and on-demand replenishment (TSK-04, design doc 8.11). */
export default function ReplenishmentPage() {
  const t = useTranslations("replenish");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const canRun = getUser()?.permissions.includes("TASK_ASSIGN") ?? false;
  const [onlyLow, setOnlyLow] = useState(false);
  const [result, setResult] = useState<Result | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const { data } = useQuery({
    queryKey: ["replenishment", warehouseId], enabled: !!warehouseId, refetchInterval: 30_000,
    queryFn: () => api<FaceStatus[]>(`/tasks/replenishment?warehouseId=${warehouseId}`),
  });
  const rows = (data ?? []).filter((f) => !onlyLow || f.belowMin);
  const low = (data ?? []).filter((f) => f.belowMin).length;
  const qty = (v: number) => format.number(v, "qty");

  const run = async () => {
    setBusy(true);
    setError(null);
    try {
      setResult(await api<Result>(`/tasks/replenishment/generate?warehouseId=${warehouseId}`, { method: "POST" }));
      await qc.invalidateQueries({ queryKey: ["replenishment"] });
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div>
      <div className="mb-2 flex flex-wrap items-center justify-between gap-2">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {canRun && <Button variant="primary" disabled={busy || !warehouseId} onClick={run}>{t("generate")}</Button>}
      </div>
      <p className="mb-4 max-w-3xl text-sm text-slate-600">{t("intro")}</p>
      <ErrorText>{error}</ErrorText>

      {result && (
        <Card className="mb-4 p-3 text-sm">
          <p className="font-medium">{t("resultSummary", { checked: result.checked, created: result.created.length })}</p>
          {result.created.length > 0 && (
            <ul className="mt-2 space-y-0.5">
              {result.created.map((c) => (
                <li key={c.taskId}>
                  <span className="font-mono">{c.taskNo}</span> · {c.sku} · <span className="font-mono">{c.fromCode}</span> → <span className="font-mono">{c.toCode}</span> · {qty(c.qty)}
                  {c.priority <= 2 && <span className="ml-2 rounded bg-red-100 px-1.5 text-xs text-red-700">{t("urgent")}</span>}
                </li>
              ))}
            </ul>
          )}
          {result.shortfalls.length > 0 && (
            <div className="mt-2 rounded-md bg-amber-50 px-3 py-2 text-amber-900">
              ⚠ {t("shortfalls")}
              <ul className="mt-1">{result.shortfalls.map((s, i) => <li key={i}>{s.sku} → <span className="font-mono">{s.toCode}</span>: {t("missing", { qty: qty(s.needed) })}</li>)}</ul>
            </div>
          )}
        </Card>
      )}

      <div className="mb-2 flex items-center justify-between text-sm">
        <label className="flex items-center gap-2"><input type="checkbox" checked={onlyLow} onChange={(e) => setOnlyLow(e.target.checked)} />{t("onlyLow", { count: low })}</label>
        <Link href="/master/strategies" className="text-sky-700 underline">{t("manageFaces")}</Link>
      </div>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("face")}</Th><Th>SKU</Th><Th>{t("level")}</Th><Th right>{t("available")}</Th><Th right>{t("inbound")}</Th><Th right>{t("min")}</Th><Th right>{t("max")}</Th></tr>
          </thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={7} className="px-3 py-6 text-center text-slate-500">{data && data.length === 0 ? t("noFaces") : tc("empty")}</td></tr>}
            {rows.map((f) => {
              const pct = (v: number) => `${Math.max(0, Math.min(100, (v / Math.max(f.maxQty, 1)) * 100))}%`;
              return (
                <tr key={f.pickFaceId} className="border-t border-slate-100">
                  <Td mono className="whitespace-nowrap">{f.locationCode}</Td>
                  <Td mono className="whitespace-nowrap">{f.sku}</Td>
                  <Td>
                    {/* Available stock, stock on its way, and the minimum as a tick */}
                    <div className="relative h-2.5 w-40 overflow-hidden rounded-full bg-slate-200" title={`${qty(f.available)} + ${qty(f.inbound)} / ${qty(f.maxQty)}`}>
                      <div className={`absolute inset-y-0 left-0 ${f.belowMin ? "bg-red-500" : "bg-emerald-500"}`} style={{ width: pct(f.available) }} />
                      <div className="absolute inset-y-0 bg-sky-300" style={{ left: pct(f.available), width: pct(f.inbound) }} />
                      <div className="absolute inset-y-0 w-0.5 bg-slate-700" style={{ left: pct(f.minQty) }} />
                    </div>
                    {f.belowMin && <div className="mt-0.5 text-xs text-red-700">{t("belowMin")}</div>}
                  </Td>
                  <Td right>{qty(f.available)}</Td>
                  <Td right>{f.inbound > 0 ? qty(f.inbound) : "—"}</Td>
                  <Td right>{qty(f.minQty)}</Td>
                  <Td right>{qty(f.maxQty)}</Td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </Card>
      <p className="mt-2 text-xs text-slate-500">{t("legend")}</p>
    </div>
  );
}
