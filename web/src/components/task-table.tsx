"use client";

import { useFormatter, useTranslations } from "next-intl";
import type { ReactNode } from "react";
import { StatusBadge } from "@/components/status-badge";
import { Card, Td, Th } from "@/components/ui";
import type { Task } from "@/lib/types";

/** Read-only task list; actions (optional) renders buttons per row. */
export function TaskTable({ tasks, actions }: { tasks: Task[]; actions?: (t: Task) => ReactNode }) {
  const t = useTranslations("tasks");
  const tc = useTranslations("common");
  const format = useFormatter();
  return (
    <Card className="mt-3 overflow-x-auto">
      <table className="w-full whitespace-nowrap text-sm">
        <thead className="bg-slate-50 text-slate-500">
          <tr><Th>{t("taskNo")}</Th><Th>{t("product")}</Th><Th>{t("lot")}</Th><Th>{t("stockStatus")}</Th><Th>{t("from")}</Th><Th>{t("to")}</Th><Th right>{t("qty")}</Th><Th>{t("assignee")}</Th><Th>{t("status")}</Th>{actions && <Th />}</tr>
        </thead>
        <tbody>
          {tasks.length === 0 && <tr><td colSpan={actions ? 10 : 9} className="px-4 py-6 text-center text-slate-400">{tc("empty")}</td></tr>}
          {tasks.map((k) => (
            <tr key={k.id} className="border-t border-slate-100">
              <Td mono>
                {k.taskNo}
                {k.batchOrders ? <div className="font-sans text-xs text-violet-700">{t("batchOf", { n: k.batchOrders })}</div> : null}
                {k.lpnNo ? <div className="font-mono text-xs text-sky-700">LPN {k.lpnNo}</div> : null}
              </Td>
              <Td className="max-w-64 truncate"><span className="font-mono">{k.sku}</span> · {k.productName}</Td>
              <Td>{k.lotNo ?? "—"}</Td>
              <Td><StatusBadge value={k.stockStatus} /></Td>
              <Td mono>{k.fromLocationCode ?? "—"}</Td>
              <Td mono className="font-semibold">{k.toLocationCode ?? "—"}</Td>
              <Td right>{format.number(k.doneQty, "qty")} / {format.number(k.qty, "qty")} {k.uomCode}</Td>
              <Td>{k.assignedToName ?? "—"}</Td>
              <Td><StatusBadge value={k.status} /></Td>
              {actions && <Td className="text-right">{actions(k)}</Td>}
            </tr>
          ))}
        </tbody>
      </table>
    </Card>
  );
}

