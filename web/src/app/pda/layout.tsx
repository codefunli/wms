"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { getUser, type Me } from "@/lib/session";
import { useWarehouseId } from "@/lib/warehouse";

/** Mobile shell for handheld scanners (design doc 9.6): one column, big targets, 360 px wide first. */
export default function PdaLayout({ children }: { children: React.ReactNode }) {
  const t = useTranslations("pda");
  const router = useRouter();
  const [user, setUser] = useState<Me | null>(null);
  const warehouseId = useWarehouseId();
  useEffect(() => {
    const u = getUser();
    if (!u) router.replace("/login");
    else setUser(u);
  }, [router]);
  if (!user) return null;
  const wh = user.warehouses.find((w) => w.id === warehouseId);
  return (
    <div className="mx-auto flex min-h-screen max-w-md flex-col bg-slate-100 text-base">
      <header className="sticky top-0 z-10 flex h-12 items-center justify-between bg-slate-900 px-4 text-white">
        <Link href="/pda" className="font-semibold">WMS · {t("title")}</Link>
        <span className="text-sm text-slate-300">{wh?.code ?? "—"} · {user.fullName}</span>
      </header>
      <main className="flex-1 p-3">{children}</main>
      <footer className="p-3 text-center text-xs text-slate-400">
        <Link href="/dashboard" className="underline">{t("desktop")}</Link>
      </footer>
    </div>
  );
}
