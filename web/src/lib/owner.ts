"use client";

import { useQuery } from "@tanstack/react-query";
import { useSyncExternalStore } from "react";
import { api } from "./api";

/** A client (stock owner) of the warehouse. */
export type Owner = {
  id: number; code: string; name: string; taxCode?: string; phone?: string; email?: string; address?: string; note?: string;
  isActive: boolean; version: number;
};

// The owner the user is working for, chosen in the top bar ("" = every owner); stored per browser.
const KEY = "wms.owner";
const listeners = new Set<() => void>();

export function getOwnerId(): number | null {
  if (typeof window === "undefined") return null;
  const v = Number(localStorage.getItem(KEY));
  return v > 0 ? v : null;
}

export function setOwnerId(id: number | null) {
  if (id) localStorage.setItem(KEY, String(id));
  else localStorage.removeItem(KEY);
  listeners.forEach((l) => l());
}

export function useOwnerId(): number | null {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    getOwnerId,
    () => null,
  );
}

/** Every owner, active first; cached for the session (changes on the owners page refresh it). */
export function useOwners() {
  return useQuery({ queryKey: ["owners"], queryFn: () => api<Owner[]>("/owners"), staleTime: 5 * 60_000 });
}

/**
 * Whether owner fields are shown at all: a warehouse with a single owner works as before, with no owner to pick.
 * The selected owner is dropped when it no longer exists.
 */
export function useOwnerMode(): { multi: boolean; owners: Owner[]; ownerId: number | null } {
  const { data } = useOwners();
  const ownerId = useOwnerId();
  const owners = data ?? [];
  const multi = owners.length > 1;
  // Until the list arrives the stored choice stands, so forms opened right away still start from it
  if (data === undefined) return { multi, owners, ownerId };
  return { multi, owners, ownerId: multi && owners.some((o) => o.id === ownerId) ? ownerId : null };
}

/** Adds ownerId to list query parameters when one owner is selected. */
export function withOwner<T extends Record<string, string>>(params: T, ownerId: number | null): T & { ownerId?: string } {
  return ownerId ? { ...params, ownerId: String(ownerId) } : params;
}
