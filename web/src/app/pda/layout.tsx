"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useCallback, useEffect, useState } from "react";
import { PdaLock } from "@/components/pda-lock";
import { RealtimeProvider } from "@/components/realtime";
import { ensureSession, getUser, isLocked, lockSession, logout, onLockChange, type Me } from "@/lib/session";
import { useWarehouseId } from "@/lib/warehouse";

// Last touch, key or scan on this device; shared by the tabs so a reload after a long pause still locks
const LAST_ACTIVITY = "wms.pda.lastActivity";

/** Mobile shell for handheld scanners (design doc 9.6): one column, big targets, 360 px wide first. */
export default function PdaLayout({ children }: { children: React.ReactNode }) {
  const t = useTranslations("pda");
  const tn = useTranslations("nav");
  const tp = useTranslations("pin");
  const tno = useTranslations("notify");
  const router = useRouter();
  const [user, setUser] = useState<Me | null>(null);
  const [locked, setLocked] = useState(false);
  const warehouseId = useWarehouseId();

  const signedOut = useCallback(() => router.replace("/login"), [router]);

  // Idle: lock when the user has a PIN, otherwise sign out (shared devices must not stay open)
  const idle = useCallback(async () => {
    if (await lockSession()) return;
    await logout();
    signedOut();
  }, [signedOut]);

  useEffect(() => {
    const u = getUser();
    const minutes = u?.pdaLockMinutes ?? 10;
    const last = Number(localStorage.getItem(LAST_ACTIVITY) ?? 0);
    const stale = u != null && minutes > 0 && last > 0 && Date.now() - last > minutes * 60_000;
    (stale ? ensureSession().then(async (s) => { if (s) await idle(); return s; }) : ensureSession()).then((s) => {
      if (s) setUser(s);
      else if (isLocked()) setLocked(true);
      else signedOut();
    });
    return onLockChange(setLocked);
  }, [idle, signedOut]);

  const minutes = user?.pdaLockMinutes ?? 10;
  useEffect(() => {
    if (!user || locked || minutes <= 0) return;
    let last = Date.now();
    localStorage.setItem(LAST_ACTIVITY, String(last));
    const touch = () => {
      const now = Date.now();
      // Write at most every few seconds: scanners fire many key events
      if (now - last > 5_000) localStorage.setItem(LAST_ACTIVITY, String(now));
      last = now;
    };
    const events = ["pointerdown", "keydown", "touchstart"] as const;
    events.forEach((e) => window.addEventListener(e, touch, { passive: true }));
    const timer = window.setInterval(() => {
      const shared = Number(localStorage.getItem(LAST_ACTIVITY) ?? 0);
      if (Date.now() - Math.max(last, shared) > minutes * 60_000) void idle();
    }, 15_000);
    return () => {
      events.forEach((e) => window.removeEventListener(e, touch));
      window.clearInterval(timer);
    };
  }, [user, locked, minutes, idle]);

  if (locked) {
    return (
      <PdaLock
        name={getUser()?.fullName}
        onUnlocked={() => {
          localStorage.setItem(LAST_ACTIVITY, String(Date.now()));
          setUser(getUser());
          setLocked(false);
        }}
        onSignedOut={signedOut}
      />
    );
  }
  if (!user) return null;
  const wh = user.warehouses.find((w) => w.id === warehouseId);
  return (
    <RealtimeProvider user={user} warehouseId={warehouseId ?? null}>
    <div className="mx-auto flex min-h-screen max-w-md flex-col bg-slate-100 text-base">
      <header className="sticky top-0 z-10 flex h-12 items-center justify-between gap-2 bg-slate-900 px-4 text-white">
        <Link href="/pda" className="font-semibold">WMS · {t("title")}</Link>
        <span className="ml-auto truncate text-sm text-slate-300">{wh?.code ?? "—"} · {user.fullName}</span>
        {user.hasPin && (
          <button aria-label={tp("lockNow")} title={tp("lockNow")} className="-mr-2 px-2 text-lg" onClick={() => void lockSession()}>🔒</button>
        )}
      </header>
      <main className="flex-1 p-3">{children}</main>
      <footer className="flex justify-center gap-6 p-3 text-xs text-slate-400">
        <Link href="/dashboard" className="underline">{t("desktop")}</Link>
        <Link href="/pda/pin" className="underline">{tp("title")}</Link>
        <Link href="/pda/notifications" className="underline">{tno("pushSettings")}</Link>
        {/* Shared handhelds: the next person on the shift must not continue this session */}
        <button className="underline" onClick={async () => { await logout(); router.replace("/login"); }}>{tn("logout")}</button>
      </footer>
    </div>
    </RealtimeProvider>
  );
}
