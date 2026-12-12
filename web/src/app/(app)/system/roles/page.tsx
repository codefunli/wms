"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useEffect, useMemo, useState } from "react";
import { Button, Card, ErrorText, Field, Modal, Td, Th, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import type { PermissionView, RoleView } from "@/lib/types";

/** Roles and their permissions (SYS-02): the permission matrix is grouped by module. */
export default function RolesPage() {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const { data: roles } = useQuery({ queryKey: ["roles"], queryFn: () => api<RoleView[]>("/roles") });
  const { data: perms } = useQuery({ queryKey: ["permissions"], queryFn: () => api<PermissionView[]>("/permissions") });
  const [editing, setEditing] = useState<RoleView | "new" | null>(null);
  const [deleting, setDeleting] = useState<RoleView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const refresh = () => qc.invalidateQueries({ queryKey: ["roles"] });

  const remove = async (r: RoleView) => {
    setError(null);
    try {
      await api(`/roles/${r.id}?version=${r.version}`, { method: "DELETE" });
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
    setDeleting(null);
  };

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("rolesTitle")}</h1>
        <Button variant="primary" onClick={() => setEditing("new")}>{t("newRole")}</Button>
      </div>
      <ErrorText>{error}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("code")}</Th><Th>{t("name")}</Th><Th>{t("description")}</Th><Th right>{t("permissions")}</Th><Th right>{t("userCount")}</Th><Th /></tr>
          </thead>
          <tbody>
            {roles?.map((r) => (
              <tr key={r.id} className="border-t border-slate-100">
                <Td mono>{r.code}</Td>
                <Td>{r.name}</Td>
                <Td className="text-slate-600">{r.system ? t("systemRole") : r.description}</Td>
                <Td right>{r.system ? perms?.length : r.permissions.length}</Td>
                <Td right>{r.userCount}</Td>
                <Td className="whitespace-nowrap text-right">
                  <Button variant="ghost" onClick={() => setEditing(r)}>{tc("edit")}</Button>
                  {!r.system && <Button variant="ghost" onClick={() => setDeleting(r)}>{tc("delete")}</Button>}
                </Td>
              </tr>
            ))}
          </tbody>
        </table>
      </Card>
      {editing && perms && (
        <RoleDialog role={editing === "new" ? null : editing} perms={perms} onClose={() => setEditing(null)}
                    onSaved={() => { setEditing(null); refresh(); }} />
      )}
      {deleting && (
        <Modal title={tc("delete")} onClose={() => setDeleting(null)}>
          <p className="mb-4 text-sm">{t("confirmDeleteRole", { name: deleting.name })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setDeleting(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={() => remove(deleting)}>{tc("delete")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function RoleDialog({ role, perms, onClose, onSaved }: { role: RoleView | null; perms: PermissionView[]; onClose: () => void; onSaved: () => void }) {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const [f, setF] = useState({ code: role?.code ?? "", name: role?.name ?? "", description: role?.description ?? "" });
  const [selected, setSelected] = useState<Set<string>>(new Set());
  useEffect(() => setSelected(new Set(role?.system ? perms.map((p) => p.code) : role?.permissions ?? [])), [role, perms]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const modules = useMemo(() => {
    const m = new Map<string, PermissionView[]>();
    perms.forEach((p) => m.set(p.module, [...(m.get(p.module) ?? []), p]));
    return [...m.entries()];
  }, [perms]);
  const locked = role?.system ?? false;

  const toggle = (codes: string[], on: boolean) => {
    const next = new Set(selected);
    codes.forEach((c) => (on ? next.add(c) : next.delete(c)));
    setSelected(next);
  };

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = JSON.stringify({ ...f, code: f.code.trim().toUpperCase(), description: f.description || null, permissions: [...selected], version: role?.version });
      await api(role ? `/roles/${role.id}` : "/roles", { method: role ? "PUT" : "POST", body });
      onSaved();
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={role ? t("editRole") : t("newRole")} onClose={onClose} wide>
      <form onSubmit={save} className="space-y-3">
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label={t("code")}>
            <input required disabled={!!role} pattern="[A-Za-z0-9_]+" maxLength={50} className={`${inputClass} font-mono uppercase`} value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} />
          </Field>
          <Field label={t("name")}><input required maxLength={100} className={inputClass} value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
        </div>
        <Field label={t("description")}><input maxLength={255} className={inputClass} value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></Field>
        {locked && <p className="text-sm text-slate-500">{t("systemRole")}</p>}
        <div className="grid gap-3 sm:grid-cols-2">
          {modules.map(([module, list]) => {
            const all = list.every((p) => selected.has(p.code));
            return (
              <fieldset key={module} className="rounded border border-slate-200 p-3">
                <legend className="px-1 text-sm font-medium text-slate-700">{t(`modules.${module}`)}</legend>
                <label className="mb-1 flex items-center gap-2 text-xs text-slate-500">
                  <input type="checkbox" disabled={locked} checked={all} onChange={() => toggle(list.map((p) => p.code), !all)} />
                  {t("selectAll")}
                </label>
                {list.map((p) => (
                  <label key={p.code} className="flex items-center gap-2 py-0.5 text-sm">
                    <input type="checkbox" disabled={locked} checked={selected.has(p.code)} onChange={(e) => toggle([p.code], e.target.checked)} />
                    {p.label}
                  </label>
                ))}
              </fieldset>
            );
          })}
        </div>
        {role && !locked && <p className="text-xs text-slate-500">{t("roleHint")}</p>}
        <ErrorText>{error}</ErrorText>
        <div className="flex justify-end gap-2">
          <Button type="button" onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" type="submit" disabled={busy}>{busy ? tc("saving") : tc("save")}</Button>
        </div>
      </form>
    </Modal>
  );
}
