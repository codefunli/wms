"use client";

import { useTranslations } from "next-intl";
import Link from "next/link";
import { OutboundOrderForm } from "@/components/outbound/order-form";

export default function NewOutboundOrderPage() {
  const t = useTranslations("outbound");
  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500"><Link href="/outbound/orders" className="hover:underline">{t("orders")}</Link> / {t("newOrder")}</nav>
      <h1 className="mb-4 text-2xl font-semibold">{t("newOrder")}</h1>
      <OutboundOrderForm />
    </div>
  );
}
