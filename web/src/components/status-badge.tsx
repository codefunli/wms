"use client";

import { useEnumLabel } from "@/lib/enums";

// Colour groups of design doc 9.4: the same status has the same colour on every document
const GROUPS: Record<string, string> = {
  DRAFT: "gray", PENDING: "gray", PLANNED: "gray",
  CONFIRMED: "blue", ALLOCATED: "blue", INSPECTED: "blue", ASSIGNED: "blue", RELEASED: "blue", PENDING_APPROVAL: "blue",
  RECEIVING: "amber", IN_TRANSIT: "amber", PICKING: "amber", IN_PROGRESS: "amber", PACKING: "amber", REVIEW: "amber", QUARANTINE: "amber", HOLD: "amber", RECOUNT: "amber",
  RECEIVED: "green", PICKED: "green", PACKED: "green", SHIPPED: "green", DELIVERED: "green", COMPLETED: "green", DONE: "green",
  ACTIVE: "green", APPROVED: "green", COUNTED: "green", CLOSED: "green", GOOD: "green", AVAILABLE: "green", PASSED: "green",
  CANCELLED: "red", LOCKED: "red", REJECTED: "red", DAMAGED: "red", EXPIRED: "red", BLOCKED: "red", FAILED: "red",
};
const STYLES: Record<string, string> = {
  gray: "bg-slate-100 text-slate-700 ring-slate-300",
  blue: "bg-blue-50 text-blue-700 ring-blue-200",
  amber: "bg-amber-50 text-amber-800 ring-amber-200",
  green: "bg-emerald-50 text-emerald-700 ring-emerald-200",
  red: "bg-red-50 text-red-700 ring-red-200",
};

export function StatusBadge({ value, large = false }: { value?: string | null; large?: boolean }) {
  const label = useEnumLabel();
  if (!value) return <span className="text-slate-400">—</span>;
  return (
    <span className={`inline-flex items-center whitespace-nowrap rounded-full ring-1 ring-inset ${STYLES[GROUPS[value] ?? "gray"]} ${large ? "px-3 py-1 text-sm" : "px-2 py-0.5 text-xs"} font-medium`}>
      {label(value)}
    </span>
  );
}
