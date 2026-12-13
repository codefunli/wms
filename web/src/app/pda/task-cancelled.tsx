"use client";

import Link from "next/link";
import { useTranslations } from "next-intl";

/** Shown in place of a task's scan steps once the task was cancelled (its order cancelled, a supervisor's cancel). */
export function TaskCancelled({ taskNo, back }: { taskNo: string; back: string }) {
  const t = useTranslations("pda");
  return (
    <div className="space-y-3">
      <div className="rounded-xl border border-amber-300 bg-amber-50 p-4 text-amber-900">
        <div className="font-mono text-sm">{taskNo}</div>
        <div className="mt-1 text-lg font-semibold">{t("taskCancelled")}</div>
        <div className="mt-1 text-sm">{t("taskCancelledHint")}</div>
      </div>
      <Link href={back} className="flex h-12 w-full items-center justify-center rounded-xl bg-slate-900 font-medium text-white">{t("nextTaskBack")}</Link>
    </div>
  );
}
