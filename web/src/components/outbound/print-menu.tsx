"use client";

import { useTranslations } from "next-intl";
import { useEffect, useRef, useState } from "react";
import { Button } from "@/components/ui";
import { download, errorText, openPdf } from "@/lib/api";

/** Shipping label menu (PDF preview or ZPL) for an order or a single carton. */
export function ShippingLabelMenu({ path, name }: { path: string; name: string }) {
  const t = useTranslations("labels");
  const to = useTranslations("outbound");
  const tc = useTranslations("common");
  const [open, setOpen] = useState(false);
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
      <Button onClick={() => setOpen(!open)}>🖨 {to("shippingLabel")}</Button>
      {open && (
        <div className="absolute right-0 z-30 mt-1 w-60 rounded-md border border-slate-200 bg-white p-3 text-sm shadow-lg">
          <div className="mb-2 font-medium">{name}</div>
          <div className="flex flex-col gap-2">
            <Button variant="primary" onClick={() => run(() => openPdf(`${path}?format=pdf`))}>{t("pdf")}</Button>
            <Button onClick={() => run(() => download(`${path}?format=zpl`, `${name}.zpl`))}>{t("zpl")}</Button>
          </div>
          <p className="mt-2 text-xs text-slate-400">{to("shippingLabelHint")}</p>
          {error && <p className="mt-1 text-xs text-red-600">{error}</p>}
        </div>
      )}
    </div>
  );
}
