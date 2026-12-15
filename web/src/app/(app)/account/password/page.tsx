"use client";

import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { Button, Card, ErrorText, Field, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser, homeOf, saveSession, type Me } from "@/lib/session";

/** Own password (SYS-01); also the forced step after logging in with a temporary password. */
export default function ChangePasswordPage() {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const [me, setMe] = useState<Me | null>(null);
  useEffect(() => setMe(getUser()), []);
  const [f, setF] = useState({ current: "", next: "", repeat: "" });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [done, setDone] = useState(false);

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    if (f.next !== f.repeat) {
      setError(t("mismatch"));
      return;
    }
    setBusy(true);
    setError(null);
    try {
      const res = await api<{ accessToken: string; user: Me }>("/auth/me/password", {
        method: "PUT", body: JSON.stringify({ currentPassword: f.current, newPassword: f.next }),
      });
      // Older tokens are revoked: continue with the new one
      saveSession(res.accessToken, res.user);
      setF({ current: "", next: "", repeat: "" });
      setDone(true);
      // Full reload: the app shell still holds the user with the temporary-password flag
      if (me?.mustChangePassword) window.location.href = homeOf(res.user);
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="max-w-md">
      <h1 className="mb-4 text-2xl font-semibold">{t("passwordTitle")}</h1>
      {me?.mustChangePassword && <p className="mb-4 rounded border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">{t("mustChangeText")}</p>}
      <Card className="p-5">
        <form onSubmit={save} className="space-y-3">
          <input type="text" name="username" autoComplete="username" value={me?.username ?? ""} readOnly hidden />
          <Field label={t("currentPassword")}>
            <input type="password" required autoComplete="current-password" className={inputClass} value={f.current} onChange={(e) => setF({ ...f, current: e.target.value })} />
          </Field>
          <Field label={t("newPassword")}>
            <input type="password" required autoComplete="new-password" className={inputClass} value={f.next} onChange={(e) => setF({ ...f, next: e.target.value })} />
          </Field>
          <Field label={t("confirmPassword")}>
            <input type="password" required autoComplete="new-password" className={inputClass} value={f.repeat} onChange={(e) => setF({ ...f, repeat: e.target.value })} />
          </Field>
          <p className="text-xs text-slate-500">{t("passwordRule")}</p>
          <ErrorText>{error}</ErrorText>
          {done && <p className="text-sm text-emerald-700">✓ {t("changed")}</p>}
          <Button variant="primary" type="submit" disabled={busy}>{busy ? tc("saving") : tc("save")}</Button>
        </form>
      </Card>
    </div>
  );
}
