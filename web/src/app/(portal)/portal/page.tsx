"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import type { Summary } from "@/components/portal/portal-shell";
import { StatusBadge } from "@/components/status-badge";
import { Card, LinkButton } from "@/components/ui";
import { api } from "@/lib/api";
import { getUser } from "@/lib/session";
import { useWarehouseId } from "@/lib/warehouse";

const OUT_OPEN = ["DRAFT", "CONFIRMED", "ALLOCATED", "PICKING", "PICKED", "PACKED"];
const IN_OPEN = ["DRAFT", "CONFIRMED", "RECEIVING"];

/** Client portal start page: stock and order counts, shortcuts to send orders. */
export default function PortalHome() {
  const t = useTranslations("portal");
  const warehouseId = useWarehouseId();
  const { data } = useQuery({
    queryKey: ["portal", "summary", warehouseId],
    enabled: warehouseId != null,
    queryFn: () => api<Summary>(`/portal/summary?warehouseId=${warehouseId}`),
  });
  const sum = (m: Record<string, number> | undefined, keys: string[]) => keys.reduce((s, k) => s + (m?.[k] ?? 0), 0);

  return (
    <div>
      <div className="mb-5 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t("welcome", { name: getUser()?.fullName ?? "" })}</h1>
        <div className="flex gap-2">
          <LinkButton href="/portal/inbound/new">{t("newInbound")}</LinkButton>
          <LinkButton href="/portal/orders/new" variant="primary">{t("newOrder")}</LinkButton>
        </div>
      </div>
      <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Tile label={t("skusInStock")} value={data?.skusInStock} href="/portal/stock" />
        <Tile label={t("expiringLots")} value={data?.expiringLots} href="/portal/reports/expiring" warn={(data?.expiringLots ?? 0) > 0} />
        <Tile label={t("openOrders")} value={data ? sum(data.outbound, OUT_OPEN) : undefined} href="/portal/orders" />
        <Tile label={t("openInbound")} value={data ? sum(data.inbound, IN_OPEN) : undefined} href="/portal/inbound" />
      </div>
      <div className="grid gap-4 md:grid-cols-2">
        <StatusCard title={t("orders")} counts={data?.outbound} href="/portal/orders" />
        <StatusCard title={t("inbound")} counts={data?.inbound} href="/portal/inbound" />
      </div>
    </div>
  );
}

function Tile({ label, value, href, warn = false }: { label: string; value?: number; href: string; warn?: boolean }) {
  return (
    <Link href={href}>
      <Card className="p-4 transition-colors hover:border-slate-300">
        <div className="text-sm text-slate-500">{label}</div>
        <div className={`mt-1 text-3xl font-semibold tabular-nums ${warn ? "text-amber-700" : "text-slate-900"}`}>{value ?? "…"}</div>
      </Card>
    </Link>
  );
}

function StatusCard({ title, counts, href }: { title: string; counts?: Record<string, number>; href: string }) {
  const t = useTranslations("portal");
  const entries = Object.entries(counts ?? {});
  return (
    <Card className="p-4">
      <div className="mb-3 flex items-center justify-between">
        <h2 className="font-medium">{title} · {t("byStatus")}</h2>
        <Link href={href} className="text-sm text-sky-700 hover:underline">{t("view")} →</Link>
      </div>
      {entries.length === 0 && <p className="text-sm text-slate-500">{t("none")}</p>}
      <ul className="space-y-1.5">
        {entries.map(([s, n]) => (
          <li key={s} className="flex items-center justify-between text-sm">
            <StatusBadge value={s} /><span className="tabular-nums">{n}</span>
          </li>
        ))}
      </ul>
    </Card>
  );
}
