"use client";

import { useTranslations } from "next-intl";
import { OrderForm } from "@/components/inbound/order-form";

export default function NewInboundOrderPage() {
  const t = useTranslations("inbound");
  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("newOrder")}</h1>
      <OrderForm />
    </div>
  );
}
