"use client";

import { use } from "react";
import { OrderDetail } from "@/components/portal/orders";

export default function Page({ params }: { params: Promise<{ id: string }> }) {
  return <OrderDetail kind="outbound" id={use(params).id} />;
}
