"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { RealtimeProvider } from "@/components/realtime";
import { ensureSession, logout, type Me } from "@/lib/session";
import { useWarehouseId } from "@/lib/warehouse";

/** Mobile shell for handheld scanners (design doc 9.6): one column, big targets, 360 px wide first. */
export default function PdaLayout({ children }: { children: React.ReactNode }) {
  const t = useTranslations("pda");
  const tn = useTranslations("nav");
  const router = useRouter();
  const [user, setUser] = useState<Me | null>(null);
  const warehouseId = useWarehouseId();
  useEffect(() => {
    ensureSession().then((u) => (u ? setUser(u) : router.replace("/login")));
  }, [router]);
  if (!user) return null;
  const wh = user.warehouses.find((w) => w.id === warehouseId);
  return (
    <RealtimeProvider user={user} warehouseId={warehouseId ?? null}>
    <div className="mx-auto flex min-h-screen max-w-md flex-col bg-slate-100 text-base">
      <header className="sticky top-0 z-10 flex h-12 items-center justify-between bg-slate-900 px-4 text-white">
        <Link href="/pda" className="font-semibold">WMS · {t("title")}</Link>
        <span className="text-sm text-slate-300">{wh?.code ?? "—"} · {user.fullName}</span>
      </header>
      <main className="flex-1 p-3">{children}</main>
      <footer className="flex justify-center gap-6 p-3 text-xs text-slate-400">
        <Link href="/dashboard" className="underline">{t("desktop")}</Link>
        {/* Shared handhelds: the next person on the shift must not continue this session */}
        <button className="underline" onClick={async () => { await logout(); router.replace("/login"); }}>{tn("logout")}</button>
      </footer>
    </div>
    </RealtimeProvider>
  );
}
