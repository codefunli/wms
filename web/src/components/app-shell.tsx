"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import { useEffect, useState } from "react";
import { LanguageSwitcher } from "./language-switcher";
import { NotificationBell } from "@/components/notification-bell";
import { RealtimeProvider } from "@/components/realtime";
import { ensureSession, isLocked, logout, type Me } from "@/lib/session";
import { setWarehouseId, useWarehouseId } from "@/lib/warehouse";
import { setOwnerId, useOwnerMode } from "@/lib/owner";

type Item = { key: string; href: string; perm?: string; ready?: boolean };
type Group = { key: string; items: Item[] };

// Menu follows the route table in design doc 9.2; items without a page yet are shown as "soon"
const MENU: Group[] = [
  { key: "overview", items: [{ key: "dashboard", href: "/dashboard", ready: true }] },
  { key: "inbound", items: [
    { key: "inboundOrders", href: "/inbound/orders", perm: "INBOUND_VIEW", ready: true },
    { key: "receipts", href: "/inbound/receipts", perm: "INBOUND_VIEW", ready: true },
    { key: "returns", href: "/inbound/returns", perm: "RETURN_VIEW", ready: true },
  ] },
  { key: "outbound", items: [
    { key: "outboundOrders", href: "/outbound/orders", perm: "OUTBOUND_VIEW", ready: true },
    { key: "waves", href: "/outbound/waves", perm: "OUTBOUND_VIEW", ready: true },
    { key: "packing", href: "/outbound/packing", perm: "OUTBOUND_PACK", ready: true },
    { key: "shipments", href: "/outbound/shipments", perm: "SHIPMENT_VIEW", ready: true },
  ] },
  { key: "inventory", items: [
    { key: "stock", href: "/inventory/stock", perm: "INVENTORY_VIEW", ready: true },
    { key: "ledger", href: "/inventory/transactions", perm: "INVENTORY_VIEW", ready: true },
    { key: "serials", href: "/inventory/serials", perm: "INVENTORY_VIEW", ready: true },
    { key: "lpns", href: "/inventory/lpns", perm: "INVENTORY_VIEW", ready: true },
    { key: "counts", href: "/inventory/counts", perm: "COUNT_VIEW", ready: true },
    { key: "adjustments", href: "/inventory/adjustments", perm: "INVENTORY_VIEW", ready: true },
    { key: "transfers", href: "/inventory/transfers", perm: "INVENTORY_VIEW", ready: true },
  ] },
  { key: "tasks", items: [
    { key: "taskBoard", href: "/tasks", perm: "TASK_VIEW", ready: true },
    { key: "replenishment", href: "/tasks/replenishment", perm: "TASK_VIEW", ready: true },
  ] },
  { key: "master", items: [
    { key: "products", href: "/master/products", perm: "MASTER_VIEW", ready: true },
    { key: "catalogs", href: "/master/catalogs", perm: "MASTER_VIEW", ready: true },
    { key: "lots", href: "/master/lots", perm: "MASTER_VIEW", ready: true },
    { key: "owners", href: "/master/owners", perm: "MASTER_VIEW", ready: true },
    { key: "partners", href: "/master/partners", perm: "MASTER_VIEW", ready: true },
    { key: "warehouses", href: "/master/warehouses", perm: "WAREHOUSE_MANAGE", ready: true },
    { key: "locations", href: "/master/locations", perm: "MASTER_VIEW", ready: true },
    { key: "abc", href: "/master/abc", perm: "MASTER_VIEW", ready: true },
    { key: "strategies", href: "/master/strategies", perm: "MASTER_VIEW", ready: true },
  ] },
  { key: "reportsGroup", items: [{ key: "reports", href: "/reports", perm: "REPORT_VIEW", ready: true }] },
  { key: "system", items: [
    { key: "users", href: "/system/users", perm: "USER_MANAGE", ready: true },
    { key: "roles", href: "/system/roles", perm: "ROLE_MANAGE", ready: true },
    { key: "settings", href: "/system/settings", perm: "SETTINGS_MANAGE", ready: true },
    { key: "audit", href: "/system/audit", perm: "AUDIT_VIEW", ready: true },
    { key: "integrations", href: "/system/integrations", perm: "INTEGRATION_MANAGE", ready: true },
  ] },
];

export function AppShell({ children }: { children: React.ReactNode }) {
  const t = useTranslations();
  const pathname = usePathname();
  const router = useRouter();
  const [user, setUser] = useState<Me | null>(null);
  const warehouseId = useWarehouseId();
  // The deepest menu entry that contains the current page is the active one (/tasks vs /tasks/replenishment)
  const activeHref = MENU.flatMap((g) => g.items.map((i) => i.href))
    .filter((h) => pathname === h || pathname.startsWith(h + "/"))
    .sort((x, y) => y.length - x.length)[0];

  useEffect(() => {
    ensureSession().then((u) => (u ? setUser(u) : router.replace(isLocked() ? "/pda" : "/login")));
  }, [router]);

  // A temporary password must be replaced before anything else
  useEffect(() => {
    if (user?.mustChangePassword && pathname !== "/account/password") router.replace("/account/password");
  }, [user, pathname, router]);

  if (!user) return null;
  const can = (perm?: string) => !perm || user.permissions.includes(perm);

  return (
    <RealtimeProvider user={user} warehouseId={warehouseId ?? null}>
    <div className="flex min-h-screen">
      <aside className="w-56 shrink-0 border-r border-slate-200 bg-white px-3 py-4">
        {MENU.map((g) => {
          const items = g.items.filter((i) => can(i.perm));
          if (!items.length) return null;
          return (
            <div key={g.key} className="mb-4">
              <div className="px-2 text-xs font-semibold uppercase tracking-wide text-slate-400">{t(`nav.${g.key}`)}</div>
              {items.map((i) =>
                i.ready ? (
                  <Link
                    key={i.key}
                    href={i.href}
                    className={`mt-1 block rounded px-2 py-1.5 text-sm ${i.href === activeHref ? "bg-slate-900 text-white" : "text-slate-700 hover:bg-slate-100"}`}
                  >
                    {t(`nav.${i.key}`)}
                  </Link>
                ) : (
                  <span key={i.key} className="mt-1 flex items-center justify-between px-2 py-1.5 text-sm text-slate-400">
                    {t(`nav.${i.key}`)}
                    <span className="text-[10px] uppercase">{t("common.soon")}</span>
                  </span>
                ),
              )}
            </div>
          );
        })}
      </aside>
      <div className="flex min-w-0 flex-1 flex-col">
        <header className="flex h-14 items-center justify-between bg-slate-900 px-5 text-white">
          <div className="flex items-center gap-3">
            <span className="font-semibold">{t("app.name")}</span>
            {user.warehouses.length > 0 && (
              <select
                aria-label={t("nav.warehouse")}
                value={warehouseId ?? ""}
                onChange={(e) => setWarehouseId(Number(e.target.value))}
                className="rounded bg-slate-800 px-2 py-1 text-sm text-white"
              >
                {user.warehouses.map((w) => (
                  <option key={w.id} value={w.id}>{w.name} ({w.code})</option>
                ))}
              </select>
            )}
            <OwnerPicker />
          </div>
          <div className="flex items-center gap-4">
            <Link href="/pda" className="rounded border border-slate-600 px-2 py-1 text-xs text-slate-200 hover:bg-slate-800">{t("nav.pda")}</Link>
            <NotificationBell />
            <LanguageSwitcher dark />
            <Link href="/account/password" title={t("nav.changePassword")} className="text-sm hover:underline">{user.fullName}</Link>
            <button
              className="text-sm text-slate-300 hover:text-white"
              onClick={async () => {
                await logout();
                router.replace("/login");
              }}
            >
              {t("nav.logout")}
            </button>
          </div>
        </header>
        <main className="flex-1 p-6">{children}</main>
      </div>
    </div>
    </RealtimeProvider>
  );
}

/** Top-bar client filter of a 3PL warehouse; hidden while the warehouse serves a single owner. */
function OwnerPicker() {
  const t = useTranslations();
  const { multi, owners, ownerId } = useOwnerMode();
  if (!multi) return null;
  return (
    <select
      aria-label={t("nav.owner")}
      value={ownerId ?? ""}
      onChange={(e) => setOwnerId(Number(e.target.value) || null)}
      className="rounded bg-slate-800 px-2 py-1 text-sm text-white"
    >
      <option value="">{t("nav.allOwners")}</option>
      {owners.filter((o) => o.isActive || o.id === ownerId).map((o) => (
        <option key={o.id} value={o.id}>{o.code} · {o.name}</option>
      ))}
    </select>
  );
}
