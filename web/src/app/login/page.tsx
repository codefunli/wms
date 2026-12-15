"use client";

import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { LanguageSwitcher } from "@/components/language-switcher";
import { setLocaleCookie } from "@/i18n/actions";
import { api, ApiError } from "@/lib/api";
import { homeOf, saveSession, type Me } from "@/lib/session";

function isHandheld() {
  return window.matchMedia("(max-width: 767px)").matches || new URLSearchParams(window.location.search).has("pda");
}

export default function LoginPage() {
  const t = useTranslations("login");
  const router = useRouter();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  async function onSubmit(e: React.FormEvent<HTMLFormElement>) {
    e.preventDefault();
    const form = new FormData(e.currentTarget);
    setBusy(true);
    setError(null);
    try {
      const res = await api<{ accessToken: string; user: Me }>("/auth/login", {
        method: "POST",
        // Handhelds get a session for one shift (auth.pdaRefreshTtlHours); desktops a longer one
        body: JSON.stringify({ username: form.get("username"), password: form.get("password"), client: isHandheld() ? "PDA" : "WEB" }),
      });
      saveSession(res.accessToken, res.user);
      // The language saved on the account wins over the browser's
      await setLocaleCookie(res.user.locale);
      router.replace(res.user.mustChangePassword ? (res.user.owner ? "/portal/password" : "/account/password") : homeOf(res.user));
      router.refresh();
    } catch (err) {
      setError(err instanceof ApiError ? (err.problem.detail ?? err.problem.code) : String(err));
    } finally {
      setBusy(false);
    }
  }

  return (
    <div className="flex min-h-screen items-center justify-center">
      <form onSubmit={onSubmit} className="w-80 rounded-lg border border-slate-200 bg-white p-6 shadow-sm">
        <div className="mb-5 flex items-center justify-between">
          <h1 className="text-xl font-semibold">{t("title")}</h1>
          <LanguageSwitcher />
        </div>
        <label className="mb-3 block text-sm">
          {t("username")}
          <input name="username" required autoComplete="username" className="mt-1 w-full rounded border border-slate-300 px-3 py-2" />
        </label>
        <label className="mb-4 block text-sm">
          {t("password")}
          <input name="password" type="password" required autoComplete="current-password" className="mt-1 w-full rounded border border-slate-300 px-3 py-2" />
        </label>
        {error && <p role="alert" className="mb-3 text-sm text-red-600">{error}</p>}
        <button disabled={busy} className="w-full rounded bg-slate-900 py-2 text-white disabled:opacity-60">
          {busy ? t("submitting") : t("submit")}
        </button>
      </form>
    </div>
  );
}
