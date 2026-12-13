"use client";

import { useTranslations } from "next-intl";
import { useCallback, useEffect, useState } from "react";
import { feedback } from "@/components/scan-input";
import { logout, unlockSession } from "@/lib/session";

/**
 * Lock screen of the PDA (design doc 8.27): the session stays open on the server but refuses to refresh until the
 * PIN is given. A big keypad for gloved hands; digits from a hardware keyboard work too. Too many wrong PINs end
 * the session and send the user to the login page.
 */
export function PdaLock({ name, onUnlocked, onSignedOut }: { name?: string; onUnlocked: () => void; onSignedOut: () => void }) {
  const t = useTranslations("pin");
  const [pin, setPin] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = useCallback(async (value: string) => {
    if (value.length < 4 || busy) return;
    setBusy(true);
    setError(null);
    try {
      await unlockSession(value);
      feedback(true);
      onUnlocked();
    } catch (e) {
      feedback(false);
      setPin("");
      const p = e as { status?: number; code?: string; detail?: string };
      if (p.status === 401) {
        onSignedOut();
        return;
      }
      setError(p.detail ?? t("error"));
    } finally {
      setBusy(false);
    }
  }, [busy, onUnlocked, onSignedOut, t]);

  const press = useCallback((k: string) => {
    setError(null);
    if (k === "back") setPin((p) => p.slice(0, -1));
    else if (k === "ok") void submit(pin);
    else setPin((p) => (p.length < 6 ? p + k : p));
  }, [pin, submit]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (/^\d$/.test(e.key)) press(e.key);
      else if (e.key === "Backspace") press("back");
      else if (e.key === "Enter") press("ok");
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [press]);

  const keys = ["1", "2", "3", "4", "5", "6", "7", "8", "9", "back", "0", "ok"];
  return (
    <div className="mx-auto flex min-h-screen max-w-md flex-col items-center justify-center gap-5 bg-slate-900 p-6 text-white">
      <div className="text-4xl">🔒</div>
      <div className="text-center">
        <div className="text-lg font-semibold">{t("locked")}</div>
        {name && <div className="text-slate-300">{name}</div>}
      </div>
      <div className="flex h-6 gap-3" aria-label={t("enter")}>
        {Array.from({ length: Math.max(4, pin.length) }, (_, i) => (
          <span key={i} className={`h-4 w-4 rounded-full border-2 border-white ${i < pin.length ? "bg-white" : ""}`} />
        ))}
      </div>
      {error ? <p role="alert" className="rounded-lg bg-red-600 px-3 py-2 text-center text-sm">{error}</p> : <p className="text-sm text-slate-400">{t("enter")}</p>}
      <div className="grid w-full max-w-xs grid-cols-3 gap-3">
        {keys.map((k) => (
          <button
            key={k}
            disabled={busy || (k === "ok" && pin.length < 4)}
            onClick={() => press(k)}
            aria-label={k === "back" ? t("delete") : k === "ok" ? t("unlock") : k}
            className={`h-16 rounded-xl text-2xl font-semibold active:bg-slate-600 disabled:opacity-40 ${k === "ok" ? "bg-emerald-600" : "bg-slate-700"}`}
          >
            {k === "back" ? "⌫" : k === "ok" ? "✓" : k}
          </button>
        ))}
      </div>
      <button className="mt-2 text-sm text-slate-300 underline" onClick={async () => { await logout(); onSignedOut(); }}>{t("otherUser")}</button>
    </div>
  );
}
