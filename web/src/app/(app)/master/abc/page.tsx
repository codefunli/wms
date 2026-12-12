"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useState } from "react";
import { Button, Card, ErrorText, Td, Th } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { AbcRow } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

const COLORS: Record<string, string> = { A: "bg-emerald-600", B: "bg-amber-500", C: "bg-slate-400" };

/** ABC classification by pick velocity (slotting input for putaway), with manager overrides. */
export default function AbcPage() {
  const t = useTranslations("abc");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const canEdit = getUser()?.permissions.includes("MASTER_EDIT");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const { data } = useQuery({
    queryKey: ["abc", warehouseId],
    enabled: warehouseId != null,
    queryFn: () => api<AbcRow[]>(`/abc-classifications?warehouseId=${warehouseId}`),
  });
  const counts = { A: 0, B: 0, C: 0 } as Record<string, number>;
  data?.forEach((r) => counts[r.effectiveClass]++);

  async function recalc() {
    setBusy(true);
    setError(null);
    try {
      await api(`/abc-classifications/recalculate?warehouseId=${warehouseId}`, { method: "POST" });
      await qc.invalidateQueries({ queryKey: ["abc"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function override(productId: number, value: string) {
    setError(null);
    try {
      await api(`/abc-classifications/${warehouseId}/${productId}`, { method: "PUT", body: JSON.stringify({ overrideClass: value || null }) });
      await qc.invalidateQueries({ queryKey: ["abc"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <div>
      <div className="mb-2 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("title")}</h1>
        {canEdit && <Button variant="primary" disabled={busy || !warehouseId} onClick={recalc}>{busy ? tc("loading") : t("recalculate")}</Button>}
      </div>
      <p className="mb-4 max-w-3xl text-sm text-slate-500">{t("explain")}</p>
      <div className="mb-4 flex gap-3">
        {["A", "B", "C"].map((c) => (
          <Card key={c} className="flex items-center gap-3 px-4 py-3">
            <span className={`flex h-8 w-8 items-center justify-center rounded-full font-bold text-white ${COLORS[c]}`}>{c}</span>
            <div><div className="text-xl font-semibold tabular-nums">{counts[c]}</div><div className="text-xs text-slate-500">{t(`slot${c}`)}</div></div>
          </Card>
        ))}
      </div>
      <ErrorText>{error}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50 text-slate-500">
            <tr><Th>{t("product")}</Th><Th right>{t("pickLines")}</Th><Th right>{t("pickQty")}</Th><Th right>{t("cumulative")}</Th><Th>{t("calculated")}</Th><Th>{t("override")}</Th><Th>{t("effective")}</Th></tr>
          </thead>
          <tbody>
            {data?.length === 0 && <tr><td colSpan={7} className="px-4 py-6 text-center text-slate-400">{t("empty")}</td></tr>}
            {data?.map((r) => (
              <tr key={r.productId} className="border-t border-slate-100">
                <Td><span className="font-mono">{r.sku}</span> · {r.name}</Td>
                <Td right>{format.number(r.pickLines)}</Td>
                <Td right>{format.number(r.pickQty, "qty")}</Td>
                <Td right>{format.number(r.cumulativePercent, { maximumFractionDigits: 1 })}%</Td>
                <Td>{r.abcClass}</Td>
                <Td>
                  <select disabled={!canEdit} value={r.overrideClass ?? ""} onChange={(e) => override(r.productId, e.target.value)} className="rounded border border-slate-300 bg-white px-2 py-1 text-sm">
                    <option value="">—</option><option>A</option><option>B</option><option>C</option>
                  </select>
                </Td>
                <Td><span className={`inline-flex h-6 w-6 items-center justify-center rounded-full text-xs font-bold text-white ${COLORS[r.effectiveClass]}`}>{r.effectiveClass}</span></Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {data && data[0] && <p className="mt-2 text-xs text-slate-400">{t("lastRun", { at: format.dateTime(new Date(data[0].calculatedAt), "dateTime") })}</p>}
    </div>
  );
}
