"use client";

import { useSyncExternalStore } from "react";
import { getUser } from "./session";

// The warehouse the user is working in, chosen in the top bar; stored per browser.
const KEY = "wms.warehouse";
const listeners = new Set<() => void>();

export function getWarehouseId(): number | null {
  if (typeof window === "undefined") return null;
  const user = getUser();
  const saved = Number(localStorage.getItem(KEY));
  if (user?.warehouses.some((w) => w.id === saved)) return saved;
  return user?.warehouses[0]?.id ?? null;
}

export function setWarehouseId(id: number) {
  localStorage.setItem(KEY, String(id));
  listeners.forEach((l) => l());
}

export function useWarehouseId(): number | null {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    getWarehouseId,
    () => null,
  );
}
