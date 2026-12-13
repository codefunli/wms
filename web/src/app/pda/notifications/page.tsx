"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { PushSettings } from "@/components/push-settings";

/** Push notifications on the PDA (design doc 8.28): a task assigned while the screen is off still shows up. */
export default function PdaNotifications() {
  const t = useTranslations("push");
  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda" className="text-2xl leading-none text-slate-500">‹</Link>
        <h1 className="text-lg font-semibold">{t("title")}</h1>
      </div>
      <PushSettings compact />
    </div>
  );
}
