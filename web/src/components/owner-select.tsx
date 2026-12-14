"use client";

import { useTranslations } from "next-intl";
import { Field, Td, Th, inputClass } from "@/components/ui";
import { useOwnerMode } from "@/lib/owner";

/**
 * Owner of a new record or document. Shown only when the warehouse serves several owners; with one owner the server
 * fills it in. Starts from the owner chosen in the top bar.
 */
export function OwnerField({ value, onChange, disabled, className, emptyLabel }: {
  value: number | null; onChange: (id: number | null) => void; disabled?: boolean; className?: string;
  /** Text of the empty choice, when leaving the owner out is allowed (such as a filter). */
  emptyLabel?: string;
}) {
  const t = useTranslations("common");
  const { multi, owners } = useOwnerMode();
  if (!multi) return null;
  return (
    <Field label={t("owner")} className={className}>
      <select className={inputClass} value={value ?? ""} disabled={disabled} onChange={(e) => onChange(Number(e.target.value) || null)}>
        <option value="">{emptyLabel ?? t("chooseOwner")}</option>
        {owners.filter((o) => o.isActive || o.id === value).map((o) => <option key={o.id} value={o.id}>{o.code} · {o.name}</option>)}
      </select>
    </Field>
  );
}

/** Owner code for list columns, from an id. */
export function useOwnerCode(): (id?: number | null) => string {
  const { owners } = useOwnerMode();
  return (id) => owners.find((o) => o.id === id)?.code ?? "—";
}

/** "Client" column header of document lists; only with several owners. */
export function OwnerTh() {
  const t = useTranslations("common");
  const { multi } = useOwnerMode();
  return multi ? <Th>{t("owner")}</Th> : null;
}

/** The owner code cell matching {@link OwnerTh}. */
export function OwnerTd({ id }: { id?: number | null }) {
  const { multi } = useOwnerMode();
  const code = useOwnerCode();
  return multi ? <Td mono>{code(id)}</Td> : null;
}
