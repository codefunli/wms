"use client";

import { useQuery } from "@tanstack/react-query";
import { useFormatter, useNow, useTranslations } from "next-intl";
import Link from "next/link";
import { useEffect, useState, type ReactNode } from "react";
import { FlowChart } from "@/components/reports/flow-chart";
import { Card, Progress } from "@/components/ui";
import { api } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser, type Me } from "@/lib/session";
import type { DashboardSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Overview of the working warehouse (RPT-01): stock, space, what is waiting, today's flow and a 14-day trend. */
export default function DashboardPage() {
  const t = useTranslations("dashboard");
  const format = useFormatter();
  const now = useNow();
  const enumLabel = useEnumLabel();
  const warehouseId = useWarehouseId();
  const [user, setUser] = useState<Me | null>(null);
  useEffect(() => setUser(getUser()), []);
  const allowed = user?.permissions.includes("REPORT_VIEW") ?? false;
  const { data: d } = useQuery({
    queryKey: ["dashboard", warehouseId],
    enabled: warehouseId != null && allowed,
    refetchInterval: 60_000,
    queryFn: () => api<DashboardSummary>(`/dashboard/summary?warehouseId=${warehouseId}`),
  });
  const n = (v: number) => format.number(v, { maximumFractionDigits: 3 });
  const openOutbound = d ? Object.values(d.outbound.byStatus).reduce((a, b) => a + b, 0) : 0;

  return (
    <div>
      <h1 className="mb-1 text-2xl font-semibold">{t("title")}</h1>
      <p className="mb-5 text-sm text-slate-500">
        {user && <>{t("welcome", { name: user.fullName })} · </>}{t("today", { date: format.dateTime(now, "date") })}
      </p>
      {user && !allowed && <Card className="p-5 text-sm text-slate-600">{t("noPermission")}</Card>}
      {allowed && warehouseId == null && <Card className="p-5 text-sm text-slate-600">{t("chooseWarehouse")}</Card>}
      {d && (
        <div className="space-y-4">
          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <Tile title={t("stock")} value={n(d.stock.onHand)} href="/inventory/stock"
                  detail={<>{t("skus", { count: d.stock.skus })} · {t("available", { qty: n(d.stock.available) })}</>} />
            <Tile title={t("occupancy")} value={d.occupancy.percent == null ? "—" : `${format.number(d.occupancy.percent)}%`}
                  detail={t("occupancyDetail", { used: d.occupancy.used, total: d.occupancy.total })}>
              <div className="mt-2"><Progress value={d.occupancy.percent ?? 0} /></div>
            </Tile>
            <Tile title={t("receivedToday")} value={n(d.inbound.receivedToday)} href="/inbound/receipts"
                  detail={<>{t("openReceipts")}: {d.inbound.openReceipts} · {t("qcPending")}: {d.inbound.qcPending}</>} />
            <Tile title={t("shippedToday")} value={String(d.outbound.shippedToday)} href="/outbound/shipments"
                  detail={<>{t("dueToday")}: {d.outbound.dueToday} · <span className={d.outbound.overdue > 0 ? "font-medium text-red-700" : ""}>{t("overdue")}: {d.outbound.overdue}</span></>} />
          </div>

          <div className="grid gap-4 lg:grid-cols-3">
            <Card className="p-4">
              <Head title={t("inbound")} href="/inbound/orders" />
              <Rows rows={[[t("openInbound"), d.inbound.openOrders], [t("expectedToday", { count: d.inbound.expectedToday }), null],
                [t("openReceipts"), d.inbound.openReceipts], [t("qcPending"), d.inbound.qcPending]]} />
            </Card>
            <Card className="p-4">
              <Head title={`${t("openOutbound")} (${openOutbound})`} href="/outbound/orders" />
              <Rows rows={Object.entries(d.outbound.byStatus).map(([s, c]) => [enumLabel(s), c] as [string, number])} />
            </Card>
            <Card className="p-4">
              <Head title={t("tasks")} href="/tasks" />
              <Rows rows={Object.entries(d.openTasks).map(([s, c]) => [enumLabel(s), c] as [string, number])} />
            </Card>
          </div>

          <div className="grid gap-4 lg:grid-cols-3">
            <Card className="p-4 lg:col-span-2">
              <h2 className="mb-2 text-sm font-semibold text-slate-700">{t("trendTitle")}</h2>
              <FlowChart data={d.trend} />
            </Card>
            <div className="space-y-4">
              <Card className="p-4">
                <Head title={t("alerts")} href="/inventory/stock?tab=alerts" />
                <Rows rows={[[t("lowStock"), d.alerts.lowStock], [t("expiring", { days: d.alerts.expiringDays }), d.alerts.expiring], [t("expired"), d.alerts.expired]]} warn />
              </Card>
              <Card className="p-4">
                <Head title={t("control")} />
                <Rows rows={[[t("countsOpen"), d.control.countsOpen], [t("adjustmentsPending"), d.control.adjustmentsPending],
                  [t("returnsOpen"), d.control.returnsOpen]]} />
              </Card>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function Tile({ title, value, detail, href, children }: { title: string; value: string; detail?: ReactNode; href?: string; children?: ReactNode }) {
  const body = (
    <Card className="h-full p-4 transition-colors hover:border-slate-300">
      <div className="text-xs font-medium uppercase tracking-wide text-slate-500">{title}</div>
      <div className="mt-1 text-3xl font-semibold tabular-nums text-slate-900">{value}</div>
      {detail && <div className="mt-1 text-xs text-slate-500">{detail}</div>}
      {children}
    </Card>
  );
  return href ? <Link href={href} className="block">{body}</Link> : body;
}

function Head({ title, href }: { title: string; href?: string }) {
  return (
    <div className="mb-2 flex items-center justify-between">
      <h2 className="text-sm font-semibold text-slate-700">{title}</h2>
      {href && <Link href={href} className="text-xs text-slate-500 hover:text-slate-800">→</Link>}
    </div>
  );
}

/** Label / count rows; with warn, a non-zero count is shown with a warning mark next to it (not colour alone). */
function Rows({ rows, warn = false }: { rows: [string, number | null][]; warn?: boolean }) {
  return (
    <ul className="divide-y divide-slate-100 text-sm">
      {rows.map(([label, v]) => (
        <li key={label} className="flex items-center justify-between py-1.5">
          <span className="text-slate-600">{label}</span>
          {v != null && (
            <span className={`tabular-nums font-medium ${warn && v > 0 ? "text-amber-700" : "text-slate-900"}`}>
              {warn && v > 0 && <span aria-hidden className="mr-1">⚠</span>}{v}
            </span>
          )}
        </li>
      ))}
    </ul>
  );
}
