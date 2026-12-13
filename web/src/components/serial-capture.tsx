"use client";

import { useTranslations } from "next-intl";
import { feedback, ScanInput } from "@/components/scan-input";

/**
 * Serial capture for serial-tracked products (design doc 8.25): one scan per unit, shown as chips that can be
 * removed. The server checks the count against the quantity, uniqueness and where each serial is.
 */
export function SerialCapture({ serials, needed, onChange, disabled }: {
  serials: string[]; needed: number; onChange: (serials: string[]) => void; disabled?: boolean;
}) {
  const t = useTranslations("serials");
  const done = needed > 0 && serials.length === needed;
  return (
    <div className="space-y-2 rounded-lg border border-amber-300 bg-amber-50 p-2">
      <div className="flex items-center justify-between text-xs font-semibold uppercase text-amber-800">
        <span>{t("capture")}</span>
        <span className={done ? "text-emerald-700" : ""}>{serials.length} / {needed || "?"}</span>
      </div>
      {!done && (
        <ScanInput
          placeholder={`▮▮▮  ${t("scan")}`}
          disabled={disabled}
          onScan={(code) => {
            const s = code.trim().toUpperCase();
            if (!s) return;
            if (serials.includes(s)) { feedback(false); return; }
            feedback(true);
            onChange([...serials, s]);
          }}
        />
      )}
      {serials.length > 0 && (
        <ul className="flex flex-wrap gap-1">
          {serials.map((s) => (
            <li key={s} className="flex items-center gap-1 rounded bg-white px-2 py-0.5 font-mono text-xs shadow-sm">
              {s}
              <button type="button" aria-label={t("remove")} className="text-slate-400" onClick={() => onChange(serials.filter((x) => x !== s))}>✕</button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
