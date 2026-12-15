"use client";

import { use } from "react";
import { ReportView } from "@/components/reports/report-view";
import { useWarehouseId } from "@/lib/warehouse";

export default function PortalReport({ params }: { params: Promise<{ code: string }> }) {
  const { code } = use(params);
  return <ReportView code={code} api="/portal/reports" back="/portal/reports" warehouseId={useWarehouseId()} />;
}
