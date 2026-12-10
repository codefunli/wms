"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useLocale, useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useTransition } from "react";
import { setLocaleCookie } from "@/i18n/actions";
import { locales } from "@/i18n/config";
import { api } from "@/lib/api";
import { getAccessToken, getUser, saveSession, type Me } from "@/lib/session";

/** Switches the UI language: saves it on the account (if signed in) and in the cookie, then re-renders. */
export function LanguageSwitcher({ dark = false }: { dark?: boolean }) {
  const t = useTranslations("language");
  const locale = useLocale();
  const router = useRouter();
  const queryClient = useQueryClient();
  const [pending, startTransition] = useTransition();

  function change(next: string) {
    startTransition(async () => {
      await setLocaleCookie(next);
      const token = getAccessToken();
      if (token && getUser()) {
        document.documentElement.lang = next;
        const me = await api<Me>("/auth/me/preferences", { method: "PUT", body: JSON.stringify({ locale: next }) });
        saveSession(token, me);
      }
      router.refresh();
      // Labels from the server (enums, error texts) depend on the language
      await queryClient.invalidateQueries();
    });
  }

  return (
    <label className="flex items-center gap-1 text-sm">
      <span className="sr-only">{t("label")}</span>
      <select
        value={locale}
        disabled={pending}
        onChange={(e) => change(e.target.value)}
        className={`rounded border px-2 py-1 text-sm ${dark ? "border-slate-600 bg-slate-800 text-white" : "border-slate-300 bg-white"}`}
      >
        {locales.map((l) => (
          <option key={l} value={l}>
            {l.toUpperCase()} · {t(l)}
          </option>
        ))}
      </select>
    </label>
  );
}
