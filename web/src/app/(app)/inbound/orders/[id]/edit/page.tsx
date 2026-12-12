"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { use } from "react";
import { OrderForm } from "@/components/inbound/order-form";
import { api } from "@/lib/api";
import type { InboundOrder } from "@/lib/types";

export default function EditInboundOrderPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("inbound");
  const { data } = useQuery({ queryKey: ["inbound-order", Number(id)], queryFn: () => api<InboundOrder>(`/inbound-orders/${id}`) });
  return (
    <div>
      <h1 className="mb-4 text-2xl font-semibold">{t("editOrder")} <span className="font-mono">{data?.orderNo}</span></h1>
      {data && <OrderForm order={data} />}
    </div>
  );
}
