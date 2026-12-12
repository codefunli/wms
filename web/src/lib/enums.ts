"use client";

import { useQuery } from "@tanstack/react-query";
import { useLocale } from "next-intl";
import { api } from "./api";

type Option = { value: string; label: string };

/** Enum labels from the server in the UI language (design doc 9.9); falls back to the raw value. */
export function useEnumLabel(): (value?: string | null) => string {
  const locale = useLocale();
  const { data } = useQuery({
    queryKey: ["enums", locale],
    queryFn: () => api<Record<string, Option[]>>("/lookups/enums"),
    staleTime: Infinity,
  });
  const map = new Map<string, string>();
  Object.values(data ?? {}).forEach((opts) => opts.forEach((o) => map.set(o.value, o.label)));
  return (value) => (value ? (map.get(value) ?? value) : "—");
}
