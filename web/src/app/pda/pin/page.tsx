"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { useState } from "react";
import { api, errorText } from "@/lib/api";
import { getAccessToken, getUser, saveSession, type Me } from "@/lib/session";

/** Set, change or remove the own PDA unlock PIN (design doc 8.27); the password is asked again. */
export default function PdaPin() {
  const t = useTranslations("pin");
  const tc = useTranslations("common");
  const [user, setUser] = useState<Me | null>(() => getUser());
  const [password, setPassword] = useState("");
  const [pin, setPin] = useState("");
  const [again, setAgain] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  function saved(me: Me, message: string) {
    const token = getAccessToken();
    if (token) saveSession(token, me);
    setUser(me);
    setPassword("");
    setPin("");
    setAgain("");
    setDone(message);
  }

  async function save(e: React.FormEvent) {
    e.preventDefault();
    setError(null);
    setDone(null);
    if (pin !== again) {
      setError(t("mismatch"));
      return;
    }
    setBusy(true);
    try {
      saved(await api<Me>("/auth/me/pin", { method: "PUT", body: JSON.stringify({ currentPassword: password, pin }) }), t("saved"));
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function remove() {
    setError(null);
    setDone(null);
    try {
      saved(await api<Me>("/auth/me/pin", { method: "DELETE" }), t("removed"));
    } catch (err) {
      setError(errorText(err, tc("error")));
    }
  }

  const digits = (v: string) => v.replace(/\D/g, "").slice(0, 6);
  const field = "h-12 w-full rounded-lg border border-slate-300 px-3 text-lg";
  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda" className="text-2xl leading-none text-slate-500">‹</Link>
        <h1 className="text-lg font-semibold">{t("title")}</h1>
      </div>
      <p className="text-sm text-slate-600">{t("intro", { minutes: user?.pdaLockMinutes ?? 10 })}</p>
      <p className={`rounded-lg p-3 text-sm ${user?.hasPin ? "bg-emerald-50 text-emerald-900" : "bg-amber-50 text-amber-900"}`}>
        {user?.hasPin ? t("statusSet") : t("statusNone")}
      </p>
      {error && <p role="alert" className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {done && <p className="rounded-lg bg-emerald-100 p-3 font-medium text-emerald-900">✓ {done}</p>}
      <form onSubmit={save} className="space-y-3 rounded-xl bg-white p-3 shadow-sm">
        <label className="block">
          <span className="text-sm text-slate-500">{t("password")}</span>
          <input type="password" autoComplete="current-password" className={field} value={password} onChange={(e) => setPassword(e.target.value)} required />
        </label>
        <label className="block">
          <span className="text-sm text-slate-500">{user?.hasPin ? t("newPin") : t("pin")}</span>
          <input type="password" inputMode="numeric" autoComplete="off" className={`${field} tracking-[0.5em]`} value={pin} onChange={(e) => setPin(digits(e.target.value))} required minLength={4} />
        </label>
        <label className="block">
          <span className="text-sm text-slate-500">{t("again")}</span>
          <input type="password" inputMode="numeric" autoComplete="off" className={`${field} tracking-[0.5em]`} value={again} onChange={(e) => setAgain(digits(e.target.value))} required minLength={4} />
        </label>
        <p className="text-xs text-slate-500">{t("rules")}</p>
        <button disabled={busy} className="h-12 w-full rounded-lg bg-slate-900 font-medium text-white disabled:opacity-50">{t("save")}</button>
      </form>
      {user?.hasPin && (
        <button onClick={remove} className="h-12 w-full rounded-lg border border-red-300 bg-white font-medium text-red-700">{t("remove")}</button>
      )}
    </div>
  );
}
