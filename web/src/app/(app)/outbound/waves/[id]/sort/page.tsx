"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { use, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { Card, ErrorText, Progress } from "@/components/ui";
import { ApiError, api, errorText, newIdempotencyKey } from "@/lib/api";
import type { SortResult, SortView } from "@/lib/types";

type Slot = SortView["slots"][number];

/**
 * Sort wall station for a batch wave (design doc 8.24): scan an item from the batch tote, the screen shows in big
 * which slot (order) it goes to. Slots turn green when the order is completely picked and sorted, ready to pack.
 * "Take out" on a slot switches the scanner to taking goods back out of that slot (put in the wrong one): they
 * wait to be sorted again.
 */
export default function SortStationPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const poll = usePollInterval();
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const [qty, setQty] = useState("1");
  const [last, setLast] = useState<SortResult | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [takeOut, setTakeOut] = useState<Slot | null>(null);
  // A code several clients use, while goods of more than one of them wait: the sorter says whose item it is
  const [ambiguous, setAmbiguous] = useState<string | null>(null);

  const { data: wall, error: loadError } = useQuery({
    queryKey: ["wave", Number(id), "sort"], refetchInterval: poll(10_000),
    queryFn: () => api<SortView>(`/waves/${id}/sort`),
  });

  async function scan(code: string, ownerId?: number) {
    setBusy(true);
    setError(null);
    setAmbiguous(null);
    try {
      const r = await api<SortResult>(takeOut ? `/waves/${id}/sort/${takeOut.orderId}/remove` : `/waves/${id}/sort${ownerId ? `?ownerId=${ownerId}` : ""}`, {
        method: "POST",
        idempotencyKey: newIdempotencyKey(),
        body: JSON.stringify({ barcode: code, qty: Number(qty) > 0 ? Number(qty) : null }),
      });
      feedback(true);
      setLast(r);
      setQty("1");
      setTakeOut(null);
      await qc.invalidateQueries({ queryKey: ["wave", Number(id), "sort"] });
    } catch (e) {
      feedback(false);
      setLast(null);
      setError(errorText(e, tc("error")));
      if (!takeOut && e instanceof ApiError && e.problem.code === "BARCODE_AMBIGUOUS") setAmbiguous(code);
    } finally {
      setBusy(false);
    }
  }

  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!wall) return <p className="text-slate-400">{tc("loading")}</p>;
  const hit = new Set(last?.placements.map((p) => p.orderId));

  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/outbound/waves" className="hover:underline">{t("waves")}</Link> /{" "}
        <Link href={`/outbound/waves/${wall.waveId}`} className="font-mono hover:underline">{wall.waveNo}</Link> / {t("sortStation")}
      </nav>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t("sortStation")} · <span className="font-mono">{wall.waveNo}</span></h1>
        <div className="text-sm text-slate-600">{t("toSort")}: <b className="tabular-nums">{format.number(wall.toSort, "qty")}</b></div>
      </div>
      <p className="mb-4 text-sm text-slate-500">{t("sortHint")}</p>

      <div className="mb-4 grid gap-4 lg:grid-cols-3">
        <Card className={`space-y-3 p-4 ${takeOut ? "border-amber-400 bg-amber-50" : ""}`}>
          {takeOut && (
            <div className="flex items-start justify-between gap-2 text-sm text-amber-900">
              <span>{t("takeOutHint", { slot: String(takeOut.slot ?? "—"), order: takeOut.orderNo })}</span>
              <button className="shrink-0 underline" onClick={() => { setTakeOut(null); setError(null); }}>{tc("cancel")}</button>
            </div>
          )}
          <label className="block text-sm">
            <span className="mb-1 block text-slate-600">{t("sortQty")}</span>
            <input inputMode="decimal" value={qty} onChange={(e) => setQty(e.target.value)}
              className="w-full rounded-md border border-slate-300 px-3 py-2 text-lg tabular-nums" />
          </label>
          <ScanInput onScan={scan} disabled={busy} placeholder={`▮▮▮  ${takeOut ? t("scanTakeOut") : t("scanItem")}`} state={error ? "error" : last ? "ok" : "idle"} />
          <ErrorText>{error}</ErrorText>
          {ambiguous && (
            <div className="space-y-2">
              <p className="text-sm text-slate-600">{t("sortChooseOwner")}</p>
              <div className="flex flex-wrap gap-2">
                {[...new Map((wall?.slots ?? []).filter((s) => s.ownerId != null).map((s) => [s.ownerId, s.ownerCode])).entries()].map(([ownerId, code]) => (
                  <button key={ownerId} type="button" disabled={busy}
                          className="rounded-md border border-slate-300 px-3 py-2 font-mono text-sm hover:bg-slate-50"
                          onClick={() => scan(ambiguous, ownerId!)}>{code}</button>
                ))}
              </div>
            </div>
          )}
        </Card>
        <Card className="flex min-h-40 items-center justify-center p-4 lg:col-span-2">
          {last ? (
            <div className="flex flex-wrap items-center justify-center gap-6">
              {last.placements.map((p) => (
                <div key={p.lineId} className="text-center">
                  <div className="text-xs uppercase text-slate-500">{p.qty < 0 ? t("takenOutOf") : t("slot")}</div>
                  <div className={`text-7xl font-bold tabular-nums ${p.qty < 0 ? "text-amber-600" : p.orderSorted ? "text-emerald-600" : ""}`}>{p.slot}</div>
                  <div className="text-lg font-semibold tabular-nums">{p.qty < 0 ? "−" : "+"}{format.number(Math.abs(p.qty), "qty")} · <span className="font-mono">{last.sku}</span></div>
                  {p.qty < 0 && <div className="text-sm text-amber-800">{t("sortAgain")}</div>}
                  <div className="font-mono text-sm text-slate-500">{p.orderNo}</div>
                  {p.orderSorted && <div className="mt-1 text-sm font-medium text-emerald-700">✓ {t("slotComplete")}</div>}
                </div>
              ))}
            </div>
          ) : (
            <p className="text-slate-400">{t("sortWaiting")}</p>
          )}
        </Card>
      </div>

      <div className="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
        {wall.slots.map((s) => {
          const pct = s.picked > 0 ? Math.round((100 * s.sorted) / s.picked) : 0;
          return (
            <Card key={s.orderId} className={`p-3 ${s.complete ? "border-emerald-400 bg-emerald-50" : ""} ${hit.has(s.orderId) ? "ring-2 ring-blue-500" : ""}`}>
              <div className="flex items-baseline justify-between">
                <span className="text-3xl font-bold tabular-nums">{s.slot ?? "—"}</span>
                <StatusBadge value={s.status} />
              </div>
              <div className="truncate font-mono text-xs text-slate-500">{s.orderNo}</div>
              <div className="mt-2 text-sm tabular-nums">{format.number(s.sorted, "qty")} / {format.number(s.picked, "qty")}
                {s.picking && <span className="text-slate-400"> · {t("stillPicking")}</span>}</div>
              <div className="mt-1"><Progress value={pct} /></div>
              {s.sorted > 0 && ["PICKING", "PICKED", "PACKED"].includes(s.status) && (
                <button className="mt-2 mr-3 text-sm text-amber-700 hover:underline" onClick={() => { setTakeOut(s); setLast(null); setError(null); }}>
                  {t("takeOut")}
                </button>
              )}
              {s.complete && s.status === "PICKED" && (
                <Link href={`/outbound/packing?order=${encodeURIComponent(s.orderNo)}`} className="mt-2 inline-block text-sm text-blue-700 hover:underline">{t("goPack")} →</Link>
              )}
            </Card>
          );
        })}
      </div>
    </div>
  );
}
