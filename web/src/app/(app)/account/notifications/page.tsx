"use client";

import { useTranslations } from "next-intl";
import { PushSettings } from "@/components/push-settings";
import { Card } from "@/components/ui";

/** Push notifications of the signed-in user on the web (design doc 8.28). */
export default function AccountNotifications() {
  const t = useTranslations("push");
  return (
    <div className="max-w-2xl">
      <h1 className="mb-3 text-2xl font-semibold">{t("title")}</h1>
      <Card className="p-5"><PushSettings /></Card>
    </div>
  );
}
