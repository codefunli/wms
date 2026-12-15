"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { Card } from "@/components/ui";
import { api } from "@/lib/api";
import type { ReportInfo } from "@/lib/types";

/** Reports a client may run, always about its own goods and orders. */
export default function PortalReports() {
  const t = useTranslations("portal");
  const tr = useTranslations("reports");
  const { data } = useQuery({ queryKey: ["portal", "reports"], queryFn: () => api<ReportInfo[]>("/portal/reports") });
  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("reports")}</h1>
      <div className="grid gap-4 md:grid-cols-2">
        {data?.map((r) => (
          <Link key={r.code} href={`/portal/reports/${r.code}`} className="block">
            <Card className="h-full p-4 transition-colors hover:border-slate-300">
              <div className="font-medium text-slate-900">{r.title}</div>
              <p className="mt-1 text-sm text-slate-600">{r.description}</p>
              <div className="mt-3 text-xs text-slate-500">{tr("open")} →</div>
            </Card>
          </Link>
        ))}
      </div>
    </div>
  );
}
