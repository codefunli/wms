"use client";

import { use } from "react";
import { ReportView } from "@/components/reports/report-view";
import { useOwnerMode } from "@/lib/owner";
import { useWarehouseId } from "@/lib/warehouse";

// Reports about goods and orders follow the client chosen in the top bar; counts and staff work are warehouse-wide
const OWNER_REPORTS = ["stock-movement", "abc", "expiring", "slow-moving", "on-time-shipping"];

export default function ReportPage({ params }: { params: Promise<{ code: string }> }) {
  const { code } = use(params);
  const warehouseId = useWarehouseId();
  const { ownerId } = useOwnerMode();
  return <ReportView code={code} api="/reports" back="/reports" warehouseId={warehouseId} ownerId={OWNER_REPORTS.includes(code) ? ownerId : null} />;
}
