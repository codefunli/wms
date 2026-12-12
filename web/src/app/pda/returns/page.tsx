"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { StatusBadge } from "@/components/status-badge";
import { api, type PageResponse } from "@/lib/api";
import type { ReturnSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Returns waiting at the return dock: the ones being received first, then new requests. Scanning the number opens one. */
export default function PdaReturnList() {
  const t = useTranslations("pda");
  const router = useRouter();
  const warehouseId = useWarehouseId();
  const [error, setError] = useState<string | null>(null);
  const list = (status: string) => api<PageResponse<ReturnSummary>>(`/return-orders?warehouseId=${warehouseId}&status=${status}&size=50&sort=id,asc`);
  const { data } = useQuery({
    queryKey: ["returns", "pda", warehouseId],
    enabled: warehouseId != null,
    refetchInterval: 20_000,
    queryFn: async () => [...(await list("RECEIVING")).content, ...(await list("REQUESTED")).content],
  });

  function scan(code: string) {
    const c = code.trim().toUpperCase();
    const hit = data?.find((r) => r.returnNo.toUpperCase() === c || r.externalRef?.toUpperCase() === c);
    if (!hit) {
      feedback(false);
      setError(t("returnNone"));
      return;
    }
    feedback(true);
    router.push(`/pda/returns/${hit.id}`);
  }

  return (
    <div className="space-y-2">
      <h1 className="text-lg font-semibold">{t("returnQueue")}</h1>
      <ScanInput onScan={scan} placeholder={`▮▮▮  ${t("returnScanNo")}`} state={error ? "error" : "idle"} />
      {error && <p className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {data?.length === 0 && <p className="rounded-xl bg-white p-4 text-slate-500">{t("returnNone")}</p>}
      {data?.map((r) => (
        <Link key={r.id} href={`/pda/returns/${r.id}`} className="block rounded-xl bg-white p-3 shadow-sm active:bg-slate-50">
          <div className="flex items-center justify-between">
            <span className="font-mono text-lg font-bold">{r.returnNo}</span>
            <StatusBadge value={r.status} />
          </div>
          <div className="text-sm text-slate-600">{[r.orderNo, r.customerName, r.externalRef].filter(Boolean).join(" · ") || "—"}</div>
          <div className="text-sm tabular-nums text-slate-500">{r.receivedQty} / {r.requestedQty}</div>
        </Link>
      ))}
    </div>
  );
}
