"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useEffect, useMemo, useState } from "react";
import { Button, Card, ErrorText, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser, type Me } from "@/lib/session";
import { useOwnerMode } from "@/lib/owner";
import type { SettingValue, SettingView } from "@/lib/types";

/** Draft value per key; null means "remove the value at this scope". */
// Filter fields keep their own width instead of the form-field full width
const inlineInput = inputClass.replace("w-full ", "");

type Draft = Record<string, SettingValue | null>;

/**
 * Settings (SYS-04): global values, or one warehouse's overrides on top of them. A warehouse key without an override
 * shows the inherited value; editing it creates the override, "use global value" removes it.
 */
export default function SettingsPage() {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const [me, setMe] = useState<Me | null>(null);
  useEffect(() => setMe(getUser()), []);
  const [scope, setScope] = useState<string>("");
  const [draft, setDraft] = useState<Draft>({});
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  // Scope: "" global, "w:<id>" one warehouse, "o:<id>" one client (owner > warehouse > global)
  const warehouseId = scope.startsWith("w:") ? Number(scope.slice(2)) : null;
  const ownerId = scope.startsWith("o:") ? Number(scope.slice(2)) : null;
  const { multi, owners } = useOwnerMode();

  const { data } = useQuery({
    queryKey: ["settings", warehouseId, ownerId],
    queryFn: () => api<SettingView[]>(`/settings?${new URLSearchParams({
      ...(warehouseId ? { warehouseId: String(warehouseId) } : {}), ...(ownerId ? { ownerId: String(ownerId) } : {}),
    })}`),
  });
  useEffect(() => setDraft({}), [scope]);

  const groups = useMemo(() => {
    const m = new Map<string, SettingView[]>();
    data?.forEach((s) => m.set(s.group, [...(m.get(s.group) ?? []), s]));
    return [...m.entries()];
  }, [data]);
  const changes = Object.keys(draft).length;

  const save = async () => {
    setBusy(true);
    setError(null);
    setMessage(null);
    try {
      const res = await api<SettingView[]>("/settings", { method: "PUT", body: JSON.stringify({ warehouseId, ownerId, values: draft }) });
      qc.setQueryData(["settings", warehouseId, ownerId], res);
      setDraft({});
      setMessage(t("saved"));
    } catch (e) {
      setError(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <div>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t("settingsTitle")}</h1>
        <label className="flex items-center gap-2 text-sm">
          <span className="text-slate-600">{t("scope")}</span>
          <select className={`${inlineInput} w-64`} value={scope} onChange={(e) => setScope(e.target.value)} disabled={changes > 0}>
            <option value="">{t("global")}</option>
            {me?.warehouses.map((w) => <option key={w.id} value={`w:${w.id}`}>{t("forWarehouse", { name: `${w.code} · ${w.name}` })}</option>)}
            {multi && owners.map((o) => <option key={o.id} value={`o:${o.id}`}>{t("forOwner", { name: `${o.code} · ${o.name}` })}</option>)}
          </select>
        </label>
      </div>

      <div className="space-y-4 pb-20">
        {groups.map(([group, list]) => (
          <Card key={group} className="p-4">
            <h2 className="mb-2 text-sm font-semibold text-slate-700">{t(`groups.${group}`)}</h2>
            <div className="divide-y divide-slate-100">
              {list.map((s) => <Row key={s.key} s={s} level={ownerId != null ? "owner" : warehouseId != null ? "warehouse" : "global"} draft={draft} setDraft={setDraft} />)}
            </div>
          </Card>
        ))}
      </div>

      <div className="sticky bottom-0 -mx-6 flex items-center justify-end gap-3 border-t border-slate-200 bg-white/95 px-6 py-3">
        {message && changes === 0 && <span className="text-sm text-emerald-700">✓ {message}</span>}
        <ErrorText>{error}</ErrorText>
        {changes > 0 && <span className="text-sm text-slate-600">{t("unsaved", { count: changes })}</span>}
        <Button disabled={changes === 0 || busy} onClick={() => { setDraft({}); setError(null); }}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={changes === 0 || busy} onClick={save}>{busy ? tc("saving") : tc("save")}</Button>
      </div>
    </div>
  );
}

function Row({ s, level, draft, setDraft }: {
  s: SettingView; level: "global" | "warehouse" | "owner"; draft: Draft; setDraft: (d: Draft) => void;
}) {
  const t = useTranslations("system");
  const enumLabel = useEnumLabel();
  const show = (v?: SettingValue) => (v == null ? "—" : typeof v === "boolean" ? (v ? t("on") : t("off")) : s.type === "CHOICE" ? enumLabel(String(v)) : String(v));
  const warehouse = level !== "global";
  // value stored at this scope; an owner's value falls back to the global one (warehouses differ, so none is shown)
  const own = level === "owner" ? s.ownerValue : level === "warehouse" ? s.warehouseValue : s.globalValue;
  const inherited = warehouse ? (s.globalValue ?? s.defaultValue) : s.defaultValue;
  const pending = s.key in draft;
  const stored = pending ? draft[s.key] : own;
  const value = stored ?? inherited;
  const readOnly = level === "owner" ? !s.perOwner : warehouse && !s.perWarehouse;

  const set = (v: SettingValue | null) => {
    const next = { ...draft };
    const same = v === null ? own == null : v === own;
    if (same) delete next[s.key];
    else next[s.key] = v;
    setDraft(next);
  };

  return (
    <div className={`grid gap-2 py-3 sm:grid-cols-[1fr_16rem] ${pending ? "bg-amber-50/50" : ""}`}>
      <div>
        <div className="text-sm font-medium text-slate-800">{s.label}</div>
        <div className="text-xs text-slate-500">{s.help}</div>
        <div className="mt-1 text-xs text-slate-400">
          {t("defaultValue", { value: show(s.defaultValue) })}
          {warehouse && s.perWarehouse && <> · {t("globalValue", { value: show(s.globalValue ?? s.defaultValue) })}</>}
          {readOnly && <> · {level === "owner" ? t("notPerOwner") : t("globalOnly")}</>}
        </div>
      </div>
      <div className="flex flex-col items-start gap-1 sm:items-end">
        {s.type === "BOOLEAN" ? (
          <label className="flex items-center gap-2 text-sm">
            <input type="checkbox" disabled={readOnly} checked={Boolean(value)} onChange={(e) => set(e.target.checked)} />
            {value ? t("on") : t("off")}
          </label>
        ) : s.type === "CHOICE" ? (
          <select disabled={readOnly} className={inputClass} value={String(value)} onChange={(e) => set(e.target.value)}>
            {s.options?.map((o) => <option key={o} value={o}>{enumLabel(o)}</option>)}
          </select>
        ) : (
          <input disabled={readOnly} type={s.type === "NUMBER" ? "number" : "text"} min={s.min} max={s.max} step="any"
                 className={`${inputClass} ${s.type === "NUMBER" ? "text-right" : ""}`} value={String(value)}
                 onChange={(e) => set(s.type === "NUMBER" ? (e.target.value === "" ? null : Number(e.target.value)) : e.target.value)} />
        )}
        {!readOnly && (
          <div className="text-xs">
            {stored != null ? (
              <>
                {warehouse && <span className="mr-2 text-blue-700">{t("overridden")}</span>}
                <button type="button" className="text-slate-500 underline-offset-2 hover:underline" onClick={() => set(null)}>
                  {warehouse ? t("useGlobal") : t("resetDefault")}
                </button>
              </>
            ) : warehouse ? <span className="text-slate-400">{t("inherited")}</span> : null}
          </div>
        )}
      </div>
    </div>
  );
}
