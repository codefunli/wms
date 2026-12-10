"use client";

import { useFormatter, useNow, useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { getUser, type Me } from "@/lib/session";

export default function DashboardPage() {
  const t = useTranslations("dashboard");
  const format = useFormatter();
  const now = useNow();
  const [user, setUser] = useState<Me | null>(null);
  useEffect(() => setUser(getUser()), []);

  return (
    <div>
      <h1 className="mb-1 text-2xl font-semibold">{t("title")}</h1>
      <p className="mb-6 text-sm text-slate-500">{t("today", { date: format.dateTime(now, "date") })}</p>
      {user && (
        <div className="rounded-lg border border-slate-200 bg-white p-5">
          <p className="font-medium">{t("welcome", { name: user.fullName })}</p>
          <p className="text-sm text-slate-600">{t("warehouses", { count: user.warehouses.length })}</p>
          <p className="mt-3 text-sm text-slate-500">{t("placeholder")}</p>
        </div>
      )}
    </div>
  );
}
