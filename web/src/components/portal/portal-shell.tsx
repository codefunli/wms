"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { LanguageSwitcher } from "@/components/language-switcher";
import { ensureSession, logout, type Me } from "@/lib/session";
import { setWarehouseId, useWarehouseId } from "@/lib/warehouse";

const TABS = [
  { key: "overview", href: "/portal" },
  { key: "stock", href: "/portal/stock" },
  { key: "orders", href: "/portal/orders" },
  { key: "inbound", href: "/portal/inbound" },
  { key: "reports", href: "/portal/reports" },
] as const;

/**
 * Frame of the client portal (design doc 8.33): the client's name, its warehouses, and a short menu. Warehouse staff
 * who open it are sent to their own screens.
 */
export function PortalShell({ children }: { children: React.ReactNode }) {
  const t = useTranslations("portal");
  const tn = useTranslations("nav");
  const pathname = usePathname();
  const router = useRouter();
  const [user, setUser] = useState<Me | null>(null);
  const warehouseId = useWarehouseId();
  const active = TABS.filter((x) => pathname === x.href || pathname.startsWith(x.href + "/"))
    .sort((a, b) => b.href.length - a.href.length)[0]?.href;

  useEffect(() => {
    ensureSession().then((u) => {
      if (!u) router.replace("/login");
      else if (!u.owner) router.replace("/dashboard");
      else setUser(u);
    });
  }, [router]);

  // A temporary password must be replaced before anything else
  useEffect(() => {
    if (user?.mustChangePassword && pathname !== "/portal/password") router.replace("/portal/password");
  }, [user, pathname, router]);

  if (!user?.owner) return null;
  return (
    <div className="min-h-screen bg-slate-50">
      <header className="bg-slate-900 text-white">
        <div className="mx-auto flex h-14 max-w-6xl items-center justify-between px-5">
          <div className="flex min-w-0 items-center gap-3">
            <span className="whitespace-nowrap font-semibold">{t("title")}</span>
            <span className="truncate rounded bg-slate-800 px-2 py-1 text-sm text-slate-200" title={user.owner.name}>
              <span className="font-mono">{user.owner.code}</span> · {user.owner.name}
            </span>
            {user.warehouses.length > 1 && (
              <select aria-label={t("warehouse")} value={warehouseId ?? ""} onChange={(e) => setWarehouseId(Number(e.target.value))}
                      className="rounded bg-slate-800 px-2 py-1 text-sm text-white">
                {user.warehouses.map((w) => <option key={w.id} value={w.id}>{w.name} ({w.code})</option>)}
              </select>
            )}
            {user.warehouses.length === 1 && <span className="text-sm text-slate-300">{user.warehouses[0].name}</span>}
          </div>
          <div className="flex items-center gap-4">
            <LanguageSwitcher dark />
            <Link href="/portal/password" title={t("account")} className="text-sm hover:underline">{user.fullName}</Link>
            <button className="text-sm text-slate-300 hover:text-white" onClick={async () => { await logout(); router.replace("/login"); }}>
              {tn("logout")}
            </button>
          </div>
        </div>
        <nav className="mx-auto flex max-w-6xl gap-1 px-5">
          {TABS.map((x) => (
            <Link key={x.key} href={x.href}
                  className={`rounded-t-md px-3 py-2 text-sm ${x.href === active ? "bg-slate-50 font-medium text-slate-900" : "text-slate-300 hover:text-white"}`}>
              {t(x.key)}
            </Link>
          ))}
        </nav>
      </header>
      <main className="mx-auto max-w-6xl px-5 py-6">
        {user.warehouses.length === 0
          ? <p className="rounded border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">{t("noWarehouse")}</p>
          : children}
      </main>
    </div>
  );
}

/** Answers of the portal API. */
export type StockRow = { productId: number; sku: string; name: string; baseUomCode: string; onHand: number; reserved: number; available: number; held: number };
export type LotRow = { lotNo?: string | null; expiryDate?: string | null; status: string; onHand: number; reserved: number };
export type UnitRef = { uomId: number; code: string; factor: number };
export type ProductRef = { id: number; sku: string; name: string; baseUomCode: string; units: UnitRef[] };
export type PartnerRef = { id: number; code: string; name: string };
export type Summary = { skusInStock: number; expiringLots: number; outbound: Record<string, number>; inbound: Record<string, number> };
