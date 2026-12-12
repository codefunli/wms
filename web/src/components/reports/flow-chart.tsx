"use client";

import { useFormatter, useTranslations } from "next-intl";
import { useState } from "react";
import { Td, Th } from "@/components/ui";

// Series colours: categorical slots 1 and 2 of the dataviz reference palette, validated for CVD separation.
// Orange is below 3:1 on white, so the chart always ships with its legend and a data table.
const IN = "#257de0";
const OUT = "#f47230";

type Day = { date: string; in: number; out: number };

/** Grouped columns, goods in vs out per day: one axis, thin bars, hover tooltip and an optional table view. */
export function FlowChart({ data }: { data: Day[] }) {
  const t = useTranslations("dashboard");
  const format = useFormatter();
  const [hover, setHover] = useState<number | null>(null);
  const [table, setTable] = useState(false);

  const W = 720;
  const H = 220;
  const left = 48;
  const bottom = 24;
  const top = 12;
  const plotH = H - top - bottom;
  const max = niceMax(Math.max(1, ...data.map((d) => Math.max(d.in, d.out))));
  const ticks = [0, 0.25, 0.5, 0.75, 1].map((f) => max * f);
  const band = (W - left) / Math.max(1, data.length);
  const bar = Math.min(16, (band - 10) / 2);
  const y = (v: number) => top + plotH - (v / max) * plotH;
  const day = (s: string) => format.dateTime(new Date(`${s}T00:00:00`), { day: "2-digit", month: "2-digit" });
  const qty = (v: number) => format.number(v, { maximumFractionDigits: 3 });

  return (
    <div>
      <div className="mb-2 flex flex-wrap items-center gap-4 text-xs text-slate-600">
        <Legend color={IN} label={t("in")} />
        <Legend color={OUT} label={t("out")} />
        <button type="button" className="ml-auto text-slate-500 underline-offset-2 hover:underline" onClick={() => setTable(!table)}>
          {table ? t("hideTable") : t("showTable")}
        </button>
      </div>
      <div className="relative">
        <svg viewBox={`0 0 ${W} ${H}`} className="w-full" role="img" aria-label={t("trendTitle")} onMouseLeave={() => setHover(null)}>
          {ticks.map((v) => (
            <g key={v}>
              <line x1={left} x2={W} y1={y(v)} y2={y(v)} stroke={v === 0 ? "#94a3b8" : "#e2e8f0"} strokeWidth={1} />
              <text x={left - 6} y={y(v) + 3} textAnchor="end" fontSize={10} fill="#64748b">{compact(v)}</text>
            </g>
          ))}
          {data.map((d, i) => {
            const cx = left + band * i + band / 2;
            return (
              <g key={d.date}>
                {hover === i && <rect x={cx - band / 2} y={top} width={band} height={plotH} fill="#f1f5f9" />}
                <Column x={cx - bar - 1} w={bar} y={y(d.in)} base={y(0)} color={IN} />
                <Column x={cx + 1} w={bar} y={y(d.out)} base={y(0)} color={OUT} />
                {((data.length - 1 - i) % 2 === 0 || data.length <= 8) && (
                  <text x={cx} y={H - 8} textAnchor="middle" fontSize={10} fill="#64748b">{day(d.date)}</text>
                )}
                {/* hit target: the whole day band, wider than the bars */}
                <rect x={cx - band / 2} y={top} width={band} height={plotH} fill="transparent" onMouseEnter={() => setHover(i)} />
              </g>
            );
          })}
        </svg>
        {hover != null && data[hover] && (
          <div className="pointer-events-none absolute top-0 rounded-md border border-slate-200 bg-white px-3 py-2 text-xs shadow-md"
               style={{ left: `${Math.min(80, ((left + band * hover + band) / W) * 100)}%` }}>
            <div className="mb-1 font-medium text-slate-800">{format.dateTime(new Date(`${data[hover].date}T00:00:00`), "date")}</div>
            <div className="flex items-center gap-2 text-slate-700"><Swatch color={IN} />{t("in")}: <b>{qty(data[hover].in)}</b></div>
            <div className="flex items-center gap-2 text-slate-700"><Swatch color={OUT} />{t("out")}: <b>{qty(data[hover].out)}</b></div>
          </div>
        )}
      </div>
      <p className="mt-1 text-xs text-slate-500">{t("trendNote")}</p>
      {table && (
        <table className="mt-3 w-full text-sm">
          <thead><tr><Th>{t("date")}</Th><Th right>{t("in")}</Th><Th right>{t("out")}</Th></tr></thead>
          <tbody>
            {data.map((d) => (
              <tr key={d.date} className="border-t border-slate-100">
                <Td>{format.dateTime(new Date(`${d.date}T00:00:00`), "date")}</Td><Td right>{qty(d.in)}</Td><Td right>{qty(d.out)}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </div>
  );
}

/** A column with a 4px rounded data end and a square foot on the baseline. */
function Column({ x, w, y, base, color }: { x: number; w: number; y: number; base: number; color: string }) {
  const h = base - y;
  if (h <= 0) return null;
  const r = Math.min(4, h, w / 2);
  return <path d={`M${x},${base} V${y + r} Q${x},${y} ${x + r},${y} H${x + w - r} Q${x + w},${y} ${x + w},${y + r} V${base} Z`} fill={color} />;
}

function Legend({ color, label }: { color: string; label: string }) {
  return <span className="flex items-center gap-1.5"><Swatch color={color} />{label}</span>;
}

function Swatch({ color }: { color: string }) {
  return <span className="inline-block h-2.5 w-2.5 rounded-sm" style={{ background: color }} />;
}

function niceMax(v: number): number {
  const p = 10 ** Math.floor(Math.log10(v));
  const n = v / p;
  return (n <= 1 ? 1 : n <= 2 ? 2 : n <= 4 ? 4 : n <= 5 ? 5 : 10) * p;
}

function compact(v: number): string {
  if (v >= 1_000_000) return `${+(v / 1_000_000).toFixed(1)}M`;
  if (v >= 1_000) return `${+(v / 1_000).toFixed(1)}k`;
  return String(+v.toFixed(1));
}
