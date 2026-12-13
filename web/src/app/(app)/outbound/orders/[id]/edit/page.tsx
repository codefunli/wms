"use client";

import { useQuery } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import Link from "next/link";
import { use } from "react";
import { OutboundOrderForm } from "@/components/outbound/order-form";
import { api } from "@/lib/api";
import type { OutboundOrder } from "@/lib/types";

export default function EditOutboundOrderPage({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("outbound");
  const tc = useTranslations("common");
  const { data } = useQuery({ queryKey: ["outbound-order", Number(id)], queryFn: () => api<OutboundOrder>(`/outbound-orders/${id}`) });
  if (!data) return <p className="text-slate-400">{tc("loading")}</p>;
  return (
    <div>
      <nav className="mb-2 text-sm text-slate-500">
        <Link href="/outbound/orders" className="hover:underline">{t("orders")}</Link> / <Link href={`/outbound/orders/${id}`} className="font-mono hover:underline">{data.orderNo}</Link>
      </nav>
      <h1 className="mb-4 text-2xl font-semibold">{t("editOrder")}</h1>
      <OutboundOrderForm order={data} />
    </div>
  );
}
