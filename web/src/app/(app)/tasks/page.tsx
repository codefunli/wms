"use client";

import { usePollInterval } from "@/components/realtime";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState } from "react";
import { TaskTable } from "@/components/task-table";
import { Button, ErrorText, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser } from "@/lib/session";
import type { Task } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** Task board: open work of the warehouse, refreshed every 15 s (WebSocket push comes later, design doc 9.8). */
export default function TaskBoardPage() {
  const t = useTranslations("tasks");
  const tc = useTranslations("common");
  const label = useEnumLabel();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const poll = usePollInterval();
  const perms = getUser()?.permissions ?? [];
  const [type, setType] = useState("");
  const [status, setStatus] = useState("");
  const [error, setError] = useState<string | null>(null);

  const { data } = useQuery({
    queryKey: ["tasks", warehouseId, type, status],
    enabled: warehouseId != null,
    refetchInterval: poll(15_000),
    queryFn: () => api<PageResponse<Task>>(`/tasks?${new URLSearchParams({ warehouseId: String(warehouseId), taskType: type, status, size: "100" })}`),
  });

  async function act(task: Task, action: "release" | "cancel") {
    if (action === "cancel" && !window.confirm(t("askCancel"))) return;
    setError(null);
    try {
      await api(`/tasks/${task.id}/${action}`, { method: "POST", body: JSON.stringify({ version: task.version }) });
      await qc.invalidateQueries({ queryKey: ["tasks"] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  }

  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("board")}</h1>
      <div className="mb-3 flex gap-2">
        <select className={`${inputClass} w-48`} value={type} onChange={(e) => setType(e.target.value)}>
          <option value="">{t("allTypes")}</option>
          {["PUTAWAY", "PICK", "MOVE", "REPLENISH", "COUNT"].map((v) => <option key={v} value={v}>{label(v)}</option>)}
        </select>
        <select className={`${inputClass} w-48`} value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="">{t("allStatuses")}</option>
          {["PENDING", "ASSIGNED", "IN_PROGRESS", "DONE", "CANCELLED"].map((v) => <option key={v} value={v}>{label(v)}</option>)}
        </select>
      </div>
      <ErrorText>{error}</ErrorText>
      <TaskTable
        tasks={data?.content ?? []}
        actions={(k) => (
          <div className="flex justify-end gap-2">
            {(k.status === "ASSIGNED" || k.status === "IN_PROGRESS") && <Button onClick={() => act(k, "release")}>{t("release")}</Button>}
            {perms.includes("TASK_ASSIGN") && (k.status === "PENDING" || k.status === "ASSIGNED") && k.doneQty === 0 && (
              <Button variant="danger" onClick={() => act(k, "cancel")}>{tc("cancel")}</Button>
            )}
          </div>
        )}
      />
    </div>
  );
}
