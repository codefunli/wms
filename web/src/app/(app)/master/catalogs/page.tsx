"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useState, type ReactNode } from "react";
import { Button, Card, ErrorText, Field, Modal, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, errorText } from "@/lib/api";
import { getUser } from "@/lib/session";
import type { Category, CategoryNode, Uom } from "@/lib/types";

type Editing = { kind: "category"; item: Category | null; parentId?: number } | { kind: "uom"; item: Uom | null };
type Deleting = { kind: "category" | "uom"; id: number; label: string };

/** Product categories (MD-04, a tree) and units of measure (MD-02). */
export default function CatalogsPage() {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const qc = useQueryClient();
  const canEdit = getUser()?.permissions.includes("MASTER_EDIT") ?? false;
  const [tab, setTab] = useState<"categories" | "uoms">("categories");
  const [editing, setEditing] = useState<Editing | null>(null);
  const [deleting, setDeleting] = useState<Deleting | null>(null);
  const [error, setError] = useState<string | null>(null);

  const { data: tree } = useQuery({ queryKey: ["categories", "tree"], queryFn: () => api<CategoryNode[]>("/categories/tree") });
  const { data: categories } = useQuery({ queryKey: ["categories"], queryFn: () => api<Category[]>("/categories") });
  const { data: uoms } = useQuery({ queryKey: ["uoms"], queryFn: () => api<Uom[]>("/uoms") });
  const refresh = () => { qc.invalidateQueries({ queryKey: ["categories"] }); qc.invalidateQueries({ queryKey: ["uoms"] }); };

  const remove = async () => {
    if (!deleting) return;
    setError(null);
    try {
      await api(`/${deleting.kind === "category" ? "categories" : "uoms"}/${deleting.id}`, { method: "DELETE" });
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
    setDeleting(null);
  };

  const renderNode = (n: CategoryNode, depth: number): ReactNode => (
    <div key={n.id}>
      <div className="group flex items-center gap-2 border-t border-slate-100 py-1.5 pr-2" style={{ paddingLeft: 12 + depth * 22 }}>
        <span className="text-slate-300">{n.children.length ? "▾" : "•"}</span>
        <span className="font-mono text-xs text-slate-500">{n.code}</span>
        <span className="flex-1">{n.name}</span>
        {canEdit && (
          <span className="flex gap-1 opacity-60 group-hover:opacity-100">
            <Button variant="ghost" onClick={() => setEditing({ kind: "category", item: null, parentId: n.id })}>+ {tm("subCategory")}</Button>
            <Button variant="ghost" onClick={() => setEditing({ kind: "category", item: categories?.find((c) => c.id === n.id) ?? null })}>{tc("edit")}</Button>
            <Button variant="ghost" onClick={() => setDeleting({ kind: "category", id: n.id, label: n.name })}>{tc("delete")}</Button>
          </span>
        )}
      </div>
      {n.children.map((c) => renderNode(c, depth + 1))}
    </div>
  );

  return (
    <div>
      <div className="mb-4 flex items-center justify-between">
        <h1 className="text-2xl font-semibold">{tm("catalogs")}</h1>
        {canEdit && (
          <Button variant="primary" onClick={() => setEditing(tab === "categories" ? { kind: "category", item: null } : { kind: "uom", item: null })}>
            {tab === "categories" ? tm("newCategory") : tm("newUom")}
          </Button>
        )}
      </div>
      <Tabs tabs={[{ key: "categories", label: tm("categories") }, { key: "uoms", label: tm("uoms") }]} value={tab} onChange={setTab} />
      <div className="mt-4"><ErrorText>{error}</ErrorText></div>
      <Card className="mt-2 overflow-x-auto">
        {tab === "categories" ? (
          <div className="text-sm">
            {tree?.length === 0 && <p className="px-3 py-6 text-center text-slate-500">{tc("empty")}</p>}
            {tree?.map((n) => renderNode(n, 0))}
          </div>
        ) : (
          <table className="w-full text-sm">
            <thead className="bg-slate-50"><tr><Th>{tm("code")}</Th><Th>{tm("name")}</Th><Th /></tr></thead>
            <tbody>
              {uoms?.map((u) => (
                <tr key={u.id} className="border-t border-slate-100">
                  <Td mono>{u.code}</Td>
                  <Td>{u.name}</Td>
                  <Td className="text-right">
                    {canEdit && (
                      <span className="flex justify-end gap-1">
                        <Button variant="ghost" onClick={() => setEditing({ kind: "uom", item: u })}>{tc("edit")}</Button>
                        <Button variant="ghost" onClick={() => setDeleting({ kind: "uom", id: u.id, label: u.code })}>{tc("delete")}</Button>
                      </span>
                    )}
                  </Td>
                </tr>
              ))}
            </tbody>
          </table>
        )}
      </Card>

      {editing && <CatalogDialog editing={editing} categories={categories ?? []} onClose={() => setEditing(null)} onSaved={() => { setEditing(null); refresh(); }} />}
      {deleting && (
        <Modal title={tc("delete")} onClose={() => setDeleting(null)}>
          <p className="mb-4 text-sm">{tm("confirmDelete", { name: deleting.label })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setDeleting(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={remove}>{tc("delete")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function CatalogDialog({ editing, categories, onClose, onSaved }: { editing: Editing; categories: Category[]; onClose: () => void; onSaved: () => void }) {
  const tm = useTranslations("master");
  const tc = useTranslations("common");
  const item = editing.item;
  const [code, setCode] = useState(item?.code ?? "");
  const [name, setName] = useState(item?.name ?? "");
  const [parentId, setParentId] = useState(
    editing.kind === "category" ? String(editing.item?.parentId ?? editing.parentId ?? "") : "");
  const [error, setError] = useState<string | null>(null);

  const save = async () => {
    setError(null);
    const base = editing.kind === "category" ? "/categories" : "/uoms";
    const body = editing.kind === "category" ? { code, name, parentId: parentId ? Number(parentId) : null } : { code, name };
    try {
      await api(item ? `${base}/${item.id}` : base, { method: item ? "PUT" : "POST", body: JSON.stringify(body) });
      onSaved();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };

  const title = editing.kind === "category" ? (item ? tm("editCategory") : tm("newCategory")) : (item ? tm("editUom") : tm("newUom"));
  return (
    <Modal title={title} onClose={onClose}>
      <div className="space-y-3">
        <Field label={tm("code")}><input className={inputClass} value={code} onChange={(e) => setCode(e.target.value.toUpperCase())} /></Field>
        <Field label={tm("name")}><input className={inputClass} value={name} onChange={(e) => setName(e.target.value)} /></Field>
        {editing.kind === "category" && (
          <Field label={tm("parentCategory")}>
            <select className={inputClass} value={parentId} onChange={(e) => setParentId(e.target.value)}>
              <option value="">{tm("rootCategory")}</option>
              {categories.filter((c) => c.id !== item?.id).map((c) => <option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
            </select>
          </Field>
        )}
        <ErrorText>{error}</ErrorText>
      </div>
      <div className="mt-4 flex justify-end gap-2">
        <Button onClick={onClose}>{tc("cancel")}</Button>
        <Button variant="primary" disabled={!code.trim() || !name.trim()} onClick={save}>{tc("save")}</Button>
      </div>
    </Modal>
  );
}
