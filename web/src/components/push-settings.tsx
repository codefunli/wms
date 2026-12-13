"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useCallback, useEffect, useState } from "react";
import { api, errorText } from "@/lib/api";
import { PUSH_CODES, currentSubscription, disablePush, enablePush, pushState, saveCodes, type PushDevice, type PushState } from "@/lib/push";

/**
 * Push notifications of the signed-in user (design doc 8.28): turn them on or off on this device, choose which
 * notifications this device gets, send a test, and remove devices no longer used. Shared by the web and the PDA.
 */
export function PushSettings({ compact = false }: { compact?: boolean }) {
  const t = useTranslations("push");
  const tn = useTranslations("notify");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const [state, setState] = useState<PushState | null>(null);
  const [endpoint, setEndpoint] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: devices } = useQuery({ queryKey: ["push-devices"], queryFn: () => api<PushDevice[]>("/push/subscriptions") });

  const refresh = useCallback(async () => {
    setState(await pushState(devices));
    setEndpoint((await currentSubscription())?.endpoint ?? null);
  }, [devices]);
  useEffect(() => { void refresh(); }, [refresh]);

  const here = devices?.find((d) => d.endpoint === endpoint);
  const others = devices?.filter((d) => d.endpoint !== endpoint) ?? [];

  async function run(action: () => Promise<unknown>, done?: string) {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await action();
      if (done) setInfo(done);
      await qc.invalidateQueries({ queryKey: ["push-devices"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  const turnOn = () => run(async () => {
    const d = await enablePush([...PUSH_CODES]);
    if (!d) setState("denied");
  });
  const turnOff = () => run(disablePush);
  const toggle = (code: string) => run(async () => {
    const sub = await currentSubscription();
    if (!sub || !here) return;
    const codes = here.codes.includes(code) ? here.codes.filter((c) => c !== code) : [...here.codes, code];
    if (codes.length === 0) return;
    await saveCodes(sub, codes);
  });
  const test = () => run(async () => {
    const r = await api<{ devices: number }>("/push/test", { method: "POST" });
    setInfo(t("testSent", { n: r.devices }));
  });

  const box = compact ? "space-y-3 rounded-xl bg-white p-3 shadow-sm" : "space-y-4";
  return (
    <div className={box}>
      <p className="text-sm text-slate-600">{t("intro")}</p>
      {error && <p role="alert" className="rounded bg-red-100 p-2 text-sm text-red-800">{error}</p>}
      {info && <p className="rounded bg-emerald-50 p-2 text-sm text-emerald-900">{info}</p>}

      <div className="flex flex-wrap items-center gap-3">
        <span className="font-medium">{t("thisDevice")}:</span>
        {state === "on" && <span className="rounded bg-emerald-100 px-2 py-0.5 text-sm text-emerald-800">{t("on")}</span>}
        {state === "off" && <span className="rounded bg-slate-100 px-2 py-0.5 text-sm text-slate-700">{t("off")}</span>}
        {state === "on" && <button disabled={busy} onClick={turnOff} className="rounded border border-slate-300 px-3 py-1.5 text-sm">{t("turnOff")}</button>}
        {state === "off" && <button disabled={busy} onClick={turnOn} className="rounded bg-slate-900 px-3 py-1.5 text-sm font-medium text-white">{t("turnOn")}</button>}
        {(devices?.length ?? 0) > 0 && <button disabled={busy} onClick={test} className="rounded border border-slate-300 px-3 py-1.5 text-sm">{t("test")}</button>}
      </div>
      {state === "unsupported" && <p className="rounded bg-amber-50 p-2 text-sm text-amber-900">{t("unsupported")}</p>}
      {state === "insecure" && <p className="rounded bg-amber-50 p-2 text-sm text-amber-900">{t("insecure")}</p>}
      {state === "denied" && <p className="rounded bg-amber-50 p-2 text-sm text-amber-900">{t("denied")}</p>}

      {state === "on" && here && (
        <fieldset className="space-y-1.5">
          <legend className="mb-1 text-sm text-slate-500">{t("which")}</legend>
          {PUSH_CODES.map((c) => (
            <label key={c} className="flex items-center gap-2 text-sm">
              <input type="checkbox" className="h-4 w-4" checked={here.codes.includes(c)} disabled={busy || (here.codes.length === 1 && here.codes.includes(c))} onChange={() => toggle(c)} />
              {t(`code.${c}`)}
            </label>
          ))}
        </fieldset>
      )}

      {others.length > 0 && (
        <div>
          <div className="mb-1 text-sm text-slate-500">{t("otherDevices")}</div>
          <ul className="divide-y divide-slate-100 rounded border border-slate-200 text-sm">
            {others.map((d) => (
              <li key={d.id} className="flex items-center gap-2 px-3 py-2">
                <span className="min-w-0 flex-1">
                  <span className="block truncate">{device(d.userAgent)}</span>
                  <span className="text-xs text-slate-500">
                    {d.lastSuccessAt ? t("lastSent", { at: format.dateTime(new Date(d.lastSuccessAt), "dateTime") }) : t("since", { at: format.dateTime(new Date(d.createdAt), "dateTime") })}
                  </span>
                </span>
                <button disabled={busy} onClick={() => run(() => api(`/push/subscriptions/${d.id}`, { method: "DELETE" }))} className="text-red-700 hover:underline">{tn("remove")}</button>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}

/** A short, readable name for a device from its user agent. */
function device(ua?: string | null): string {
  if (!ua) return "—";
  const browser = /Edg\//.test(ua) ? "Edge" : /Chrome\//.test(ua) ? "Chrome" : /Firefox\//.test(ua) ? "Firefox" : /Safari\//.test(ua) ? "Safari" : "Browser";
  const os = /Android/.test(ua) ? "Android" : /iPhone|iPad/.test(ua) ? "iOS" : /Windows/.test(ua) ? "Windows" : /Mac OS/.test(ua) ? "macOS" : /Linux/.test(ua) ? "Linux" : "";
  return os ? `${browser} · ${os}` : browser;
}
