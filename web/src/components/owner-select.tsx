"use client";

import { useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { Field, Modal, Td, Th, inputClass } from "@/components/ui";
import { type Owner, useOwnerMode } from "@/lib/owner";

/**
 * Owner of a new record or document. Shown only when the warehouse serves several owners; with one owner the server
 * fills it in. Starts from the owner chosen in the top bar.
 */
export function OwnerField({ value, onChange, disabled, className, emptyLabel }: {
  value: number | null; onChange: (id: number | null) => void; disabled?: boolean; className?: string;
  /** Shown in the name box when no owner is chosen and leaving it out is allowed (such as a filter). */
  emptyLabel?: string;
}) {
  const t = useTranslations("common");
  const { multi } = useOwnerMode();
  if (!multi) return null;
  return (
    <Field label={t("owner")} className={className ?? "md:col-span-2"}>
      <OwnerLookup value={value} onChange={onChange} disabled={disabled} emptyLabel={emptyLabel} />
    </Field>
  );
}

/**
 * Client lookup: the code is typed (or scanned) in the first box, the magnifier opens a search list, and the name of
 * the chosen client shows in the read-only box beside it. An unknown code opens the search with that text.
 */
export function OwnerLookup({ value, onChange, disabled, emptyLabel, dark = false, id }: {
  value: number | null; onChange: (id: number | null) => void; disabled?: boolean; emptyLabel?: string;
  /** Colours for the dark top bar. */
  dark?: boolean; id?: string;
}) {
  const t = useTranslations("common");
  const { owners } = useOwnerMode();
  const current = owners.find((o) => o.id === value) ?? null;
  const [text, setText] = useState(current?.code ?? "");
  const [searching, setSearching] = useState<string | null>(null);
  useEffect(() => setText(current?.code ?? ""), [current?.code]);

  const commit = () => {
    const code = text.trim().toUpperCase();
    if (code === (current?.code ?? "")) { setText(code); return; }
    if (!code) { onChange(null); return; }
    const hit = owners.find((o) => o.code.toUpperCase() === code && (o.isActive || o.id === value));
    if (hit) onChange(hit.id);
    else setSearching(code);
  };
  const box = dark
    ? "rounded-l border border-slate-600 bg-slate-800 px-2 py-1 text-sm text-white outline-none focus:border-slate-400"
    : "rounded-l-md border border-slate-300 bg-white px-2.5 py-1.5 text-sm outline-none focus:border-slate-500 focus:ring-1 focus:ring-slate-400";
  const button = dark
    ? "border-y border-r border-slate-600 bg-slate-800 px-2 text-slate-300 hover:text-white"
    : "rounded-r-md border-y border-r border-slate-300 bg-white px-2 text-sky-600 hover:bg-slate-50";
  const name = dark
    ? "ml-1 truncate rounded border border-slate-700 bg-slate-700 px-2 py-1 text-sm text-slate-200"
    : "ml-1.5 truncate rounded-md border border-slate-200 bg-slate-100 px-2.5 py-1.5 text-sm text-slate-700";
  return (
    <div className="flex w-full min-w-0 items-stretch">
      <input
        id={id}
        aria-label={t("ownerCode")}
        className={`${box} w-24 shrink-0 font-mono uppercase disabled:opacity-60`}
        value={text}
        disabled={disabled}
        onChange={(e) => setText(e.target.value.toUpperCase())}
        onBlur={commit}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); commit(); } }}
      />
      <button type="button" aria-label={t("searchOwner")} title={t("searchOwner")} disabled={disabled}
              className={`${button} ${dark ? "rounded-r" : ""} disabled:opacity-60`} onClick={() => setSearching(text.trim())}>
        <svg viewBox="0 0 20 20" className="h-4 w-4" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden>
          <circle cx="8.5" cy="8.5" r="5.5" /><path d="m13 13 4 4" strokeLinecap="round" />
        </svg>
      </button>
      <div className={`${name} min-w-[8rem] flex-1`} title={current?.name}>
        {current?.name ?? <span className={dark ? "text-slate-400" : "text-slate-400"}>{emptyLabel ?? ""}</span>}
      </div>
      {searching !== null && (
        <OwnerSearch initial={searching} current={value}
                     onPick={(o) => { setSearching(null); onChange(o.id); setText(o.code); }}
                     onClose={() => { setSearching(null); setText(current?.code ?? ""); }} />
      )}
    </div>
  );
}

/** Search list of the client lookup: filter by code or name, pick with a click or Enter (first match). */
function OwnerSearch({ initial, current, onPick, onClose }: {
  initial: string; current: number | null; onPick: (o: Owner) => void; onClose: () => void;
}) {
  const t = useTranslations("common");
  const tm = useTranslations("master");
  const { owners } = useOwnerMode();
  const [q, setQ] = useState(initial);
  const term = q.trim().toLowerCase();
  const rows = owners.filter((o) => (o.isActive || o.id === current)
    && (!term || o.code.toLowerCase().includes(term) || o.name.toLowerCase().includes(term)));
  return (
    <Modal title={t("searchOwner")} onClose={onClose} wide>
      <input autoFocus className={`${inputClass} mb-3`} placeholder={t("ownerSearchHint")} value={q}
             onChange={(e) => setQ(e.target.value)}
             onKeyDown={(e) => { if (e.key === "Enter" && rows[0]) { e.preventDefault(); onPick(rows[0]); } }} />
      <div className="max-h-80 overflow-y-auto rounded-md border border-slate-200">
        <table className="w-full text-sm">
          <thead className="sticky top-0 bg-slate-50"><tr><Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th>{tm("taxCode")}</Th></tr></thead>
          <tbody>
            {rows.length === 0 && <tr><td colSpan={3} className="px-3 py-6 text-center text-slate-500">{t("empty")}</td></tr>}
            {rows.map((o) => (
              <tr key={o.id} onClick={() => onPick(o)}
                  className={`cursor-pointer border-t border-slate-100 hover:bg-sky-50 ${o.id === current ? "bg-sky-50" : ""}`}>
                <Td mono>{o.code}</Td><Td>{o.name}</Td><Td mono>{o.taxCode ?? "—"}</Td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </Modal>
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
