import { api } from "@/lib/api";
import type { Lpn } from "@/lib/types";

/** Result of moving goods between pallets in one bin (design doc 8.26). */
export type LpnTransfer = { from: Lpn; to: Lpn };

/**
 * Moves goods from one pallet onto another: quantities keyed by "productId/lotId"; none entered = everything
 * (merge).
 */
export function transferLpn(from: Lpn, toLpn: string, qty: Record<string, string>) {
  const items = from.contents
    .map((c) => ({ productId: c.productId, lotId: c.lotId ?? null, qty: Number(qty[`${c.productId}/${c.lotId ?? ""}`] || 0) }))
    .filter((i) => i.qty > 0);
  return api<LpnTransfer>(`/lpns/${from.id}/transfer`, {
    method: "POST",
    body: JSON.stringify({ toLpn: toLpn.trim(), items: items.length ? items : null }),
  });
}

export const contentKey = (c: { productId: number; lotId?: number | null }) => `${c.productId}/${c.lotId ?? ""}`;
