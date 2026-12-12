"use client";

import { useTranslations } from "next-intl";
import { useState } from "react";
import { Button } from "@/components/ui";
import { api, errorText } from "@/lib/api";

/** QC decision for one receipt line: pass, fail, or keep on hold. */
export function QcButtons({ receiptId, lineId, current, onDone }: { receiptId: number; lineId: number; current: string; onDone: () => void }) {
  const t = useTranslations("qc");
  const tc = useTranslations("common");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  async function record(result: "PASSED" | "FAILED" | "QUARANTINE") {
    if (result === "FAILED" && !window.confirm(t("askFail"))) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/receipts/${receiptId}/lines/${lineId}/qc`, { method: "PUT", body: JSON.stringify({ result }) });
      onDone();
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }
  return (
    <div>
      <div className="flex flex-wrap gap-2">
        <Button disabled={busy} className="border-emerald-300 text-emerald-700" onClick={() => record("PASSED")}>✓ {t("pass")}</Button>
        <Button disabled={busy} variant="danger" onClick={() => record("FAILED")}>✕ {t("fail")}</Button>
        {current !== "QUARANTINE" && <Button disabled={busy} onClick={() => record("QUARANTINE")}>{t("hold")}</Button>}
      </div>
      {error && <p className="mt-1 text-xs text-red-600">{error}</p>}
    </div>
  );
}
