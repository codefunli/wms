"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui";
import { download, errorText, openPdf } from "@/lib/api";

/** Print receiving labels: PDF preview in a new tab, or ZPL for a Zebra thermal printer. */
export function LabelMenu({ receiptId, receiptNo, compact = false }: { receiptId: number; receiptNo: string; compact?: boolean }) {
  const t = useTranslations("labels");
  const tc = useTranslations("common");
  const [open, setOpen] = useState(false);
  const [copies, setCopies] = useState(1);
  const [error, setError] = useState<string | null>(null);
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const close = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false); };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);
  const run = async (fn: () => Promise<void>) => {
    setError(null);
    try { await fn(); setOpen(false); } catch (e) { setError(errorText(e, tc("error"))); }
  };
  return (
    <div ref={box} className="relative inline-block text-left">
      <Button onClick={() => setOpen(!open)}>🖨 {compact ? t("short") : t("print")}</Button>
      {open && (
        <div className="absolute right-0 z-30 mt-1 w-64 rounded-md border border-slate-200 bg-white p-3 text-sm shadow-lg">
          <div className="mb-2 font-medium">{receiptNo}</div>
          <label className="mb-3 flex items-center justify-between gap-2">
            <span className="text-slate-500">{t("copies")}</span>
            <input type="number" min={1} max={20} value={copies} onChange={(e) => setCopies(Math.max(1, Math.min(20, Number(e.target.value) || 1)))} className="w-16 rounded border border-slate-300 px-2 py-1 text-right" />
          </label>
          <div className="flex flex-col gap-2">
            <Button variant="primary" onClick={() => run(() => openPdf(`/receipts/${receiptId}/labels?format=pdf&copies=${copies}`))}>{t("pdf")}</Button>
            <Button onClick={() => run(() => download(`/receipts/${receiptId}/labels?format=zpl&copies=${copies}`, `${receiptNo}.zpl`))}>{t("zpl")}</Button>
          </div>
          <p className="mt-2 text-xs text-slate-400">{t("hint")}</p>
          {error && <p className="mt-1 text-xs text-red-600">{error}</p>}
        </div>
      )}
    </div>
  );
}
