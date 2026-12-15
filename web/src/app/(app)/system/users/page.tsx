"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useEffect, useState } from "react";
import { OwnerLookup, useOwnerCode } from "@/components/owner-select";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, Modal, Pager, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import { getUser, type Me } from "@/lib/session";
import type { RoleView, TemporaryPassword, UserView } from "@/lib/types";

// Filter fields keep their own width instead of the form-field full width
const inlineInput = inputClass.replace("w-full ", "");

type Form = { username: string; fullName: string; email: string; phone: string; locale: "vi" | "en"; roleIds: number[]; warehouseIds: number[]; ownerId: number | null };
type Confirm = { kind: "lock" | "reset"; user: UserView };

/** User administration (SYS-01, SYS-02): list, create, edit roles and warehouses, lock, unlock, reset password. */
export default function UsersPage() {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const format = useFormatter();
  const ownerCode = useOwnerCode();
  const qc = useQueryClient();
  const enumLabel = useEnumLabel();
  const [q, setQ] = useState("");
  const [filter, setFilter] = useState({ q: "", status: "", roleId: "" });
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<UserView | "new" | null>(null);
  const [confirm, setConfirm] = useState<Confirm | null>(null);
  const [temp, setTemp] = useState<TemporaryPassword | null>(null);
  const [error, setError] = useState<string | null>(null);

  const { data } = useQuery({
    queryKey: ["users", filter, page],
    queryFn: () => api<PageResponse<UserView>>(`/users?${new URLSearchParams({ ...filter, page: String(page), size: "50" })}`),
  });
  const { data: roles } = useQuery({ queryKey: ["roles"], queryFn: () => api<RoleView[]>("/roles") });
  const refresh = () => qc.invalidateQueries({ queryKey: ["users"] });

  const act = async (u: UserView, action: "lock" | "unlock" | "reset-password") => {
    setError(null);
    try {
      const res = await api<UserView | TemporaryPassword>(`/users/${u.id}/${action}`, { method: "POST", body: JSON.stringify({ version: u.version }) });
      if ("temporaryPassword" in res) setTemp(res);
      setConfirm(null);
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
      setConfirm(null);
    }
  };

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{t("users")}</h1>
        <Button variant="primary" onClick={() => setEditing("new")}>{t("newUser")}</Button>
      </div>
      <form className="mb-4 flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); setPage(0); setFilter({ ...filter, q }); }}>
        <input value={q} onChange={(e) => setQ(e.target.value)} placeholder={t("searchUsers")} className={`${inlineInput} w-72`} />
        <select className={`${inlineInput} w-44`} value={filter.status} onChange={(e) => { setPage(0); setFilter({ ...filter, status: e.target.value }); }}>
          <option value="">{t("anyStatus")}</option>
          <option value="ACTIVE">{enumLabel("ACTIVE")}</option>
          <option value="LOCKED">{enumLabel("LOCKED")}</option>
        </select>
        <select className={`${inlineInput} w-52`} value={filter.roleId} onChange={(e) => { setPage(0); setFilter({ ...filter, roleId: e.target.value }); }}>
          <option value="">{t("anyRole")}</option>
          {roles?.map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
        </select>
        <Button type="submit">{tc("search")}</Button>
      </form>
      <ErrorText>{error}</ErrorText>

      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("username")}</Th><Th>{t("fullName")}</Th><Th>{t("roles")}</Th><Th>{t("warehouses")}</Th><Th>{t("lastLogin")}</Th><Th>{t("status")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.map((u) => (
              <tr key={u.id} className="border-t border-slate-100 align-top">
                <Td mono>{u.username}</Td>
                <Td>
                  <div>{u.fullName}</div>
                  {u.email && <div className="text-xs text-slate-500">{u.email}</div>}
                </Td>
                <Td>
                  {u.roles.map((r) => r.name).join(", ") || "—"}
                  {u.ownerId != null && <span className="ml-2 rounded bg-sky-50 px-1.5 py-0.5 font-mono text-xs text-sky-700">{ownerCode(u.ownerId)}</span>}
                </Td>
                <Td>{u.allWarehouses ? <span className="text-slate-500">{t("allWarehouses")}</span> : u.warehouses.map((w) => w.code).join(", ") || "—"}</Td>
                <Td className="whitespace-nowrap">{u.lastLoginAt ? format.dateTime(new Date(u.lastLoginAt), { dateStyle: "short", timeStyle: "short" }) : <span className="text-slate-400">{t("never")}</span>}</Td>
                <Td>
                  <StatusBadge value={u.status} />
                  {u.mustChangePassword && <div className="mt-1 text-xs text-slate-500">{t("mustChange")}</div>}
                  {u.failedLoginCount > 0 && <div className="mt-1 text-xs text-amber-700">⚠ {t("failedLogins", { count: u.failedLoginCount })}</div>}
                </Td>
                <Td className="whitespace-nowrap text-right">
                  <div className="flex justify-end gap-1">
                    <Button variant="ghost" onClick={() => setEditing(u)}>{tc("edit")}</Button>
                    {u.status === "ACTIVE"
                      ? <Button variant="ghost" onClick={() => setConfirm({ kind: "lock", user: u })}>{t("lock")}</Button>
                      : <Button variant="ghost" onClick={() => act(u, "unlock")}>{t("unlock")}</Button>}
                    <Button variant="ghost" onClick={() => setConfirm({ kind: "reset", user: u })}>{t("resetPassword")}</Button>
                  </div>
                </Td>
              </tr>
            ))}
            {data?.content.length === 0 && <tr><td colSpan={7} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
          </tbody>
        </table>
      </Card>
      {data && data.totalPages > 1 && <div className="mt-3"><Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} /></div>}

      {editing && (
        <UserDialog user={editing === "new" ? null : editing} roles={roles ?? []} onClose={() => setEditing(null)}
                    onSaved={(res) => { setEditing(null); refresh(); if (res) setTemp(res); }} />
      )}
      {confirm && (
        <Modal title={confirm.kind === "lock" ? t("lock") : t("resetPassword")} onClose={() => setConfirm(null)}>
          <p className="mb-4 text-sm text-slate-700">
            {t(confirm.kind === "lock" ? "confirmLock" : "confirmReset", { name: confirm.user.fullName })}
          </p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setConfirm(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={() => act(confirm.user, confirm.kind === "lock" ? "lock" : "reset-password")}>
              {confirm.kind === "lock" ? t("lock") : t("resetPassword")}
            </Button>
          </div>
        </Modal>
      )}
      {temp && <TempPasswordDialog value={temp} onClose={() => setTemp(null)} />}
    </div>
  );
}

function UserDialog({ user, roles, onClose, onSaved }: {
  user: UserView | null; roles: RoleView[]; onClose: () => void; onSaved: (created: TemporaryPassword | null) => void;
}) {
  const t = useTranslations("system");
  const tc = useTranslations("common");
  const [me, setMe] = useState<Me | null>(null);
  useEffect(() => setMe(getUser()), []);
  const [f, setF] = useState<Form>(() => ({
    username: user?.username ?? "", fullName: user?.fullName ?? "", email: user?.email ?? "", phone: user?.phone ?? "",
    locale: user?.locale ?? "vi", roleIds: user?.roles.map((r) => r.id) ?? [], warehouseIds: user?.warehouses.map((w) => w.id) ?? [],
    ownerId: user?.ownerId ?? null,
  }));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const toggle = (list: number[], id: number) => (list.includes(id) ? list.filter((x) => x !== id) : [...list, id]);
  const isAdmin = roles.some((r) => r.system && f.roleIds.includes(r.id));

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = JSON.stringify({ ...f, email: f.email || null, phone: f.phone || null, version: user?.version });
      if (user) {
        await api<UserView>(`/users/${user.id}`, { method: "PUT", body });
        onSaved(null);
      } else {
        onSaved(await api<TemporaryPassword>("/users", { method: "POST", body }));
      }
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={user ? t("editUser") : t("newUser")} onClose={onClose} wide>
      <form onSubmit={save} className="space-y-3">
        <div className="grid gap-3 sm:grid-cols-2">
          <Field label={t("username")}>
            <input required disabled={!!user} pattern="[A-Za-z0-9._\-]+" maxLength={50} className={inputClass} value={f.username} onChange={(e) => setF({ ...f, username: e.target.value })} />
          </Field>
          <Field label={t("fullName")}><input required maxLength={150} className={inputClass} value={f.fullName} onChange={(e) => setF({ ...f, fullName: e.target.value })} /></Field>
          <Field label={t("email")}><input type="email" maxLength={150} className={inputClass} value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} /></Field>
          <Field label={t("phone")}><input maxLength={20} className={inputClass} value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></Field>
          <Field label={t("language")}>
            <select className={inputClass} value={f.locale} onChange={(e) => setF({ ...f, locale: e.target.value as "vi" | "en" })}>
              <option value="vi">Tiếng Việt</option>
              <option value="en">English</option>
            </select>
          </Field>
          <Field label={t("clientOwner")}>
            <OwnerLookup value={f.ownerId} onChange={(ownerId) => setF({ ...f, ownerId })} emptyLabel={t("staff")} />
          </Field>
        </div>
        <p className="text-xs text-slate-500">{t("clientOwnerHint")}</p>
        <fieldset>
          <legend className="mb-1 text-sm font-medium text-slate-700">{t("roles")}</legend>
          <div className="grid gap-1 sm:grid-cols-2">
            {roles.map((r) => (
              <label key={r.id} className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={f.roleIds.includes(r.id)} onChange={() => setF({ ...f, roleIds: toggle(f.roleIds, r.id) })} />
                {r.name} <span className="font-mono text-xs text-slate-400">{r.code}</span>
              </label>
            ))}
          </div>
        </fieldset>
        <fieldset>
          <legend className="mb-1 text-sm font-medium text-slate-700">{t("warehouses")}</legend>
          {isAdmin ? <p className="text-sm text-slate-500">{t("allWarehouses")}</p> : (
            <div className="grid gap-1 sm:grid-cols-2">
              {me?.warehouses.map((w) => (
                <label key={w.id} className="flex items-center gap-2 text-sm">
                  <input type="checkbox" checked={f.warehouseIds.includes(w.id)} onChange={() => setF({ ...f, warehouseIds: toggle(f.warehouseIds, w.id) })} />
                  {w.name} <span className="font-mono text-xs text-slate-400">{w.code}</span>
                </label>
              ))}
            </div>
          )}
        </fieldset>
        {user && <p className="text-xs text-slate-500">{t("rolesHint")}</p>}
        <ErrorText>{error}</ErrorText>
        <div className="flex justify-end gap-2">
          <Button type="button" onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" type="submit" disabled={busy}>{busy ? tc("saving") : tc("save")}</Button>
        </div>
      </form>
    </Modal>
  );
}

/** Shows a one-time password once, with a copy button; it is not kept anywhere in the browser. */
function TempPasswordDialog({ value, onClose }: { value: TemporaryPassword; onClose: () => void }) {
  const t = useTranslations("system");
  const [copied, setCopied] = useState(false);
  return (
    <Modal title={t("tempTitle")} onClose={onClose}>
      <p className="mb-3 text-sm text-slate-700">{t("tempText", { name: value.user.fullName })}</p>
      <div className="mb-4 flex items-center gap-2">
        <code className="flex-1 rounded bg-slate-100 px-3 py-2 font-mono text-lg tracking-wider">{value.temporaryPassword}</code>
        <Button onClick={async () => { await navigator.clipboard.writeText(value.temporaryPassword); setCopied(true); }}>
          {copied ? t("copied") : t("copy")}
        </Button>
      </div>
      <div className="flex justify-end"><Button variant="primary" onClick={onClose}>{t("done")}</Button></div>
    </Modal>
  );
}
