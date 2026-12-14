"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { Fragment, useEffect, useState } from "react";
import { Button, Card, ErrorText, Field, Modal, Pager, Tabs, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { getUser, type Me } from "@/lib/session";
import { OwnerField, OwnerTd, OwnerTh } from "@/components/owner-select";
import type { ApiClientView, ApiClientWithKey, DeliveryView, WebhookView, WebhookWithSecret } from "@/lib/types";

const SCOPES = ["inbound:write", "outbound:write", "inventory:read"];
const EVENTS = ["inbound.received", "outbound.shipped", "outbound.cancelled", "inventory.changed"];
const TONE: Record<string, string> = {
  on: "bg-emerald-50 text-emerald-700 ring-emerald-200", off: "bg-slate-100 text-slate-600 ring-slate-300",
  SUCCEEDED: "bg-emerald-50 text-emerald-700 ring-emerald-200", PENDING: "bg-slate-100 text-slate-700 ring-slate-300",
  FAILED: "bg-amber-50 text-amber-800 ring-amber-200", DEAD: "bg-red-50 text-red-700 ring-red-200",
};

function Badge({ tone, children }: { tone: string; children: React.ReactNode }) {
  return <span className={`inline-flex whitespace-nowrap rounded-full px-2 py-0.5 text-xs font-medium ring-1 ring-inset ${TONE[tone]}`}>{children}</span>;
}

type Secret = { title: string; text: string; value: string };

/** Integration (SYS-06): API clients with their keys, webhooks and the delivery log. */
export default function IntegrationsPage() {
  const t = useTranslations("integration");
  const [tab, setTab] = useState<"clients" | "webhooks">("clients");
  const [secret, setSecret] = useState<Secret | null>(null);
  return (
    <div>
      <h1 className="mb-1 text-2xl font-semibold">{t("title")}</h1>
      <p className="mb-4 text-sm text-slate-500">{t("intro")}</p>
      <Tabs tabs={[{ key: "clients", label: t("clients") }, { key: "webhooks", label: t("webhooks") }]} value={tab} onChange={setTab} />
      <div className="mt-4">
        {tab === "clients" ? <Clients onSecret={setSecret} /> : <Webhooks onSecret={setSecret} />}
      </div>
      {secret && <SecretDialog {...secret} onClose={() => setSecret(null)} />}
    </div>
  );
}

function Clients({ onSecret }: { onSecret: (s: Secret) => void }) {
  const t = useTranslations("integration");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<ApiClientView | "new" | null>(null);
  const [confirm, setConfirm] = useState<ApiClientView | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [me, setMe] = useState<Me | null>(null);
  useEffect(() => setMe(getUser()), []);
  const { data } = useQuery({ queryKey: ["api-clients"], queryFn: () => api<ApiClientView[]>("/api-clients") });
  const { data: defaults } = useQuery({ queryKey: ["api-clients", "defaults"], queryFn: () => api<{ rateLimitPerMinute: number }>("/api-clients/defaults") });
  const whCode = (id: number) => me?.warehouses.find((w) => w.id === id)?.code ?? `#${id}`;
  const refresh = () => qc.invalidateQueries({ queryKey: ["api-clients"] });

  const act = async (c: ApiClientView, action: "rotate-key" | "activate" | "deactivate") => {
    setError(null);
    try {
      const res = await api<ApiClientWithKey | ApiClientView>(`/api-clients/${c.id}/${action}`, { method: "POST", body: JSON.stringify({ version: c.version }) });
      if ("apiKey" in res) onSecret({ title: t("newKey"), text: t("keyOnce", { code: c.code }), value: res.apiKey });
      setConfirm(null);
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
      setConfirm(null);
    }
  };

  return (
    <div>
      <div className="mb-3 flex justify-end"><Button variant="primary" onClick={() => setEditing("new")}>{t("newClient")}</Button></div>
      <ErrorText>{error}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("code")}</Th><Th>{t("name")}</Th><OwnerTh /><Th>{t("key")}</Th><Th>{t("scopes")}</Th><Th>{t("warehouses")}</Th><Th>{t("rateLimit")}</Th><Th>{t("lastUsed")}</Th><Th>{t("status")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.map((c) => (
              <tr key={c.id} className="border-t border-slate-100 align-top">
                <Td mono>{c.code}</Td>
                <Td>
                  <div>{c.name}</div>
                  {c.expiresAt && <div className="text-xs text-slate-500">{t("expires", { date: format.dateTime(new Date(c.expiresAt), "dateTime") })}</div>}
                </Td>
                <OwnerTd id={c.ownerId} />
                <Td mono className="whitespace-nowrap text-slate-500">{c.keyPrefix}…</Td>
                <Td><div className="flex flex-wrap gap-1">{c.scopes.map((s) => <code key={s} className="rounded bg-slate-100 px-1.5 text-xs">{s}</code>)}</div></Td>
                <Td>{c.warehouseIds.map(whCode).join(", ")}</Td>
                <Td className="whitespace-nowrap">
                  {c.rateLimitPerMinute
                    ? t("perMinute", { n: c.rateLimitPerMinute })
                    : <span className="text-slate-500">{defaults ? t("perMinuteDefault", { n: defaults.rateLimitPerMinute }) : t("defaultLimit")}</span>}
                </Td>
                <Td className="whitespace-nowrap">{c.lastUsedAt ? format.dateTime(new Date(c.lastUsedAt), "dateTime") : <span className="text-slate-400">{t("never")}</span>}</Td>
                <Td><Badge tone={c.active ? "on" : "off"}>{c.active ? t("active") : t("inactive")}</Badge></Td>
                <Td className="whitespace-nowrap text-right">
                  <div className="flex justify-end gap-1">
                    <Button variant="ghost" onClick={() => setEditing(c)}>{tc("edit")}</Button>
                    <Button variant="ghost" onClick={() => setConfirm(c)}>{t("rotateKey")}</Button>
                    <Button variant="ghost" onClick={() => act(c, c.active ? "deactivate" : "activate")}>{c.active ? t("deactivate") : t("activate")}</Button>
                  </div>
                </Td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={8} className="px-3 py-6 text-center text-slate-500">{t("noClients")}</td></tr>}
          </tbody>
        </table>
      </Card>
      {editing && (
        <ClientDialog client={editing === "new" ? null : editing} warehouses={me?.warehouses ?? []} onClose={() => setEditing(null)}
          onSaved={(res) => {
            setEditing(null);
            refresh();
            if (res) onSecret({ title: t("newKey"), text: t("keyOnce", { code: res.client.code }), value: res.apiKey });
          }} />
      )}
      {confirm && (
        <Modal title={t("rotateKey")} onClose={() => setConfirm(null)}>
          <p className="mb-4 text-sm text-slate-700">{t("confirmRotate", { code: confirm.code })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setConfirm(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={() => act(confirm, "rotate-key")}>{t("rotateKey")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function ClientDialog({ client, warehouses, onClose, onSaved }: {
  client: ApiClientView | null; warehouses: Me["warehouses"]; onClose: () => void; onSaved: (created: ApiClientWithKey | null) => void;
}) {
  const t = useTranslations("integration");
  const tc = useTranslations("common");
  const [f, setF] = useState({
    code: client?.code ?? "", name: client?.name ?? "", scopes: client?.scopes ?? [...SCOPES],
    warehouseIds: client?.warehouseIds ?? warehouses.map((w) => w.id), expiresAt: client?.expiresAt?.slice(0, 10) ?? "",
    rateLimitPerMinute: client?.rateLimitPerMinute ? String(client.rateLimitPerMinute) : "",
    ownerId: client?.ownerId ?? null as number | null,
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const toggle = <T,>(list: T[], v: T) => (list.includes(v) ? list.filter((x) => x !== v) : [...list, v]);

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = JSON.stringify({
        ...f,
        expiresAt: f.expiresAt ? new Date(`${f.expiresAt}T23:59:59`).toISOString() : null,
        rateLimitPerMinute: f.rateLimitPerMinute ? Number(f.rateLimitPerMinute) : null,
        version: client?.version,
      });
      if (client) {
        await api(`/api-clients/${client.id}`, { method: "PUT", body });
        onSaved(null);
      } else {
        onSaved(await api<ApiClientWithKey>("/api-clients", { method: "POST", body }));
      }
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={client ? t("editClient") : t("newClient")} onClose={onClose} wide>
      <form onSubmit={save} className="space-y-3">
        <div className="grid gap-3 sm:grid-cols-3">
          <Field label={t("code")}>
            <input required disabled={!!client} pattern="[A-Za-z0-9_\-]+" maxLength={30} className={inputClass} value={f.code} onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} />
          </Field>
          <Field label={t("name")} className="sm:col-span-2"><input required maxLength={150} className={inputClass} value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></Field>
          <OwnerField value={f.ownerId} onChange={(id) => setF({ ...f, ownerId: id })} emptyLabel={t("allOwners")} className="sm:col-span-2" />
          <Field label={t("expiresAt")}><input type="date" className={inputClass} value={f.expiresAt} onChange={(e) => setF({ ...f, expiresAt: e.target.value })} /></Field>
          <Field label={t("rateLimitField")} className="sm:col-span-2">
            <input type="number" min={1} max={100000} step={1} inputMode="numeric" className={inputClass} placeholder={t("rateLimitPlaceholder")}
              value={f.rateLimitPerMinute} onChange={(e) => setF({ ...f, rateLimitPerMinute: e.target.value })} />
            <p className="mt-1 text-xs text-slate-500">{t("rateLimitHint")}</p>
          </Field>
        </div>
        <fieldset>
          <legend className="mb-1 text-sm font-medium text-slate-700">{t("scopes")}</legend>
          <div className="space-y-1">
            {SCOPES.map((s) => (
              <label key={s} className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={f.scopes.includes(s)} onChange={() => setF({ ...f, scopes: toggle(f.scopes, s) })} />
                <code className="rounded bg-slate-100 px-1.5 text-xs">{s}</code> {t(`scope.${s.replace(":", "_")}`)}
              </label>
            ))}
          </div>
        </fieldset>
        <fieldset>
          <legend className="mb-1 text-sm font-medium text-slate-700">{t("warehouses")}</legend>
          <div className="grid gap-1 sm:grid-cols-2">
            {warehouses.map((w) => (
              <label key={w.id} className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={f.warehouseIds.includes(w.id)} onChange={() => setF({ ...f, warehouseIds: toggle(f.warehouseIds, w.id) })} />
                {w.name} <span className="font-mono text-xs text-slate-400">{w.code}</span>
              </label>
            ))}
          </div>
        </fieldset>
        {!client && <p className="text-xs text-slate-500">{t("serviceAccountHint", { code: (f.code || "CODE").toLowerCase() })}</p>}
        <ErrorText>{error}</ErrorText>
        <div className="flex justify-end gap-2">
          <Button type="button" onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" type="submit" disabled={busy || !f.scopes.length || !f.warehouseIds.length}>{busy ? tc("saving") : tc("save")}</Button>
        </div>
      </form>
    </Modal>
  );
}

function Webhooks({ onSecret }: { onSecret: (s: Secret) => void }) {
  const t = useTranslations("integration");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const [editing, setEditing] = useState<WebhookView | "new" | null>(null);
  const [log, setLog] = useState<WebhookView | null>(null);
  const [removing, setRemoving] = useState<WebhookView | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({ queryKey: ["webhooks"], queryFn: () => api<WebhookView[]>("/webhooks"), refetchInterval: 15_000 });
  const { data: clients } = useQuery({ queryKey: ["api-clients"], queryFn: () => api<ApiClientView[]>("/api-clients") });
  const refresh = () => qc.invalidateQueries({ queryKey: ["webhooks"] });

  const run = async (fn: () => Promise<unknown>) => {
    setError(null);
    setNotice(null);
    try {
      await fn();
      refresh();
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };

  return (
    <div>
      <div className="mb-3 flex justify-end">
        <Button variant="primary" disabled={!clients?.length} onClick={() => setEditing("new")}>{t("newWebhook")}</Button>
      </div>
      {notice && <p className="mb-3 rounded-md bg-emerald-50 px-3 py-2 text-sm text-emerald-800">{notice}</p>}
      <ErrorText>{error}</ErrorText>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>{t("client")}</Th><Th>{t("url")}</Th><Th>{t("events")}</Th><Th>{t("health")}</Th><Th>{t("status")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.map((w) => (
              <tr key={w.id} className="border-t border-slate-100 align-top">
                <Td mono>{w.clientCode}</Td>
                <Td>
                  <div className="max-w-xs break-all font-mono text-xs">{w.url}</div>
                  {w.description && <div className="text-xs text-slate-500">{w.description}</div>}
                </Td>
                <Td><div className="flex flex-wrap gap-1">{w.events.map((e) => <code key={e} className="rounded bg-slate-100 px-1.5 text-xs">{e}</code>)}</div></Td>
                <Td className="whitespace-nowrap text-xs">
                  <div>{w.lastSuccessAt ? t("lastSuccess", { date: format.dateTime(new Date(w.lastSuccessAt), "dateTime") }) : <span className="text-slate-400">{t("noSuccess")}</span>}</div>
                  {w.pending > 0 && <div className="text-amber-700">{t("pendingCount", { count: w.pending })}</div>}
                  {w.dead > 0 && <div className="text-red-700">⚠ {t("deadCount", { count: w.dead })}</div>}
                </Td>
                <Td><Badge tone={w.active ? "on" : "off"}>{w.active ? t("active") : t("inactive")}</Badge></Td>
                <Td className="whitespace-nowrap text-right">
                  <div className="flex justify-end gap-1">
                    <Button variant="ghost" onClick={() => setEditing(w)}>{tc("edit")}</Button>
                    <Button variant="ghost" onClick={() => run(async () => { await api(`/webhooks/${w.id}/test`, { method: "POST" }); setNotice(t("testQueued")); })}>{t("sendTest")}</Button>
                    <Button variant="ghost" onClick={() => setLog(w)}>{t("deliveries")}</Button>
                    <Button variant="ghost" onClick={() => run(async () => {
                      const r = await api<WebhookWithSecret>(`/webhooks/${w.id}/rotate-secret`, { method: "POST", body: JSON.stringify({ version: w.version }) });
                      onSecret({ title: t("newSecret"), text: t("secretOnce"), value: r.secret });
                    })}>{t("rotateSecret")}</Button>
                    <Button variant="ghost" onClick={() => setRemoving(w)}>{tc("delete")}</Button>
                  </div>
                </Td>
              </tr>
            ))}
            {data?.length === 0 && <tr><td colSpan={6} className="px-3 py-6 text-center text-slate-500">{t("noWebhooks")}</td></tr>}
          </tbody>
        </table>
      </Card>
      <SignatureHelp />
      {editing && (
        <WebhookDialog hook={editing === "new" ? null : editing} clients={clients ?? []} onClose={() => setEditing(null)}
          onSaved={(res) => { setEditing(null); refresh(); if (res) onSecret({ title: t("newSecret"), text: t("secretOnce"), value: res.secret }); }} />
      )}
      {log && <DeliveryLog hook={log} onClose={() => { setLog(null); refresh(); }} />}
      {removing && (
        <Modal title={tc("delete")} onClose={() => setRemoving(null)}>
          <p className="mb-4 break-all text-sm text-slate-700">{t("confirmDelete", { url: removing.url })}</p>
          <div className="flex justify-end gap-2">
            <Button onClick={() => setRemoving(null)}>{tc("cancel")}</Button>
            <Button variant="danger" onClick={() => { const w = removing; setRemoving(null); void run(() => api(`/webhooks/${w.id}?version=${w.version}`, { method: "DELETE" })); }}>{tc("delete")}</Button>
          </div>
        </Modal>
      )}
    </div>
  );
}

function WebhookDialog({ hook, clients, onClose, onSaved }: {
  hook: WebhookView | null; clients: ApiClientView[]; onClose: () => void; onSaved: (created: WebhookWithSecret | null) => void;
}) {
  const t = useTranslations("integration");
  const tc = useTranslations("common");
  const [f, setF] = useState({
    clientId: hook?.clientId ?? clients[0]?.id ?? 0, url: hook?.url ?? "https://", events: hook?.events ?? ["outbound.shipped"],
    description: hook?.description ?? "", active: hook?.active ?? true,
  });
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const save = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const body = JSON.stringify({ ...f, description: f.description || null, version: hook?.version });
      if (hook) {
        await api(`/webhooks/${hook.id}`, { method: "PUT", body });
        onSaved(null);
      } else {
        onSaved(await api<WebhookWithSecret>("/webhooks", { method: "POST", body }));
      }
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal title={hook ? t("editWebhook") : t("newWebhook")} onClose={onClose} wide>
      <form onSubmit={save} className="space-y-3">
        <div className="grid gap-3 sm:grid-cols-3">
          <Field label={t("client")}>
            <select className={inputClass} disabled={!!hook} value={f.clientId} onChange={(e) => setF({ ...f, clientId: Number(e.target.value) })}>
              {clients.map((c) => <option key={c.id} value={c.id}>{c.code} · {c.name}</option>)}
            </select>
          </Field>
          <Field label={t("url")} className="sm:col-span-2"><input required type="url" maxLength={500} className={inputClass} value={f.url} onChange={(e) => setF({ ...f, url: e.target.value })} /></Field>
          <Field label={t("description")} className="sm:col-span-3"><input maxLength={255} className={inputClass} value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} /></Field>
        </div>
        <fieldset>
          <legend className="mb-1 text-sm font-medium text-slate-700">{t("events")}</legend>
          <div className="space-y-1">
            {EVENTS.map((ev) => (
              <label key={ev} className="flex items-center gap-2 text-sm">
                <input type="checkbox" checked={f.events.includes(ev)} onChange={() => setF({ ...f, events: f.events.includes(ev) ? f.events.filter((x) => x !== ev) : [...f.events, ev] })} />
                <code className="rounded bg-slate-100 px-1.5 text-xs">{ev}</code> {t(`event.${ev.replace(".", "_")}`)}
              </label>
            ))}
          </div>
        </fieldset>
        <label className="flex items-center gap-2 text-sm">
          <input type="checkbox" checked={f.active} onChange={(e) => setF({ ...f, active: e.target.checked })} /> {t("active")}
        </label>
        <p className="text-xs text-slate-500">{t("urlHint")}</p>
        <ErrorText>{error}</ErrorText>
        <div className="flex justify-end gap-2">
          <Button type="button" onClick={onClose}>{tc("cancel")}</Button>
          <Button variant="primary" type="submit" disabled={busy || !f.events.length}>{busy ? tc("saving") : tc("save")}</Button>
        </div>
      </form>
    </Modal>
  );
}

function DeliveryLog({ hook, onClose }: { hook: WebhookView; onClose: () => void }) {
  const t = useTranslations("integration");
  const tc = useTranslations("common");
  const format = useFormatter();
  const qc = useQueryClient();
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);
  const { data } = useQuery({
    queryKey: ["webhook-deliveries", hook.id, status, page],
    queryFn: () => api<PageResponse<DeliveryView>>(`/webhooks/${hook.id}/deliveries?${new URLSearchParams({ status, page: String(page), size: "20" })}`),
    refetchInterval: 5_000,
  });
  const when = (s?: string | null) => (s ? format.dateTime(new Date(s), "dateTime") : "—");
  const retry = async (d: DeliveryView) => {
    setError(null);
    try {
      await api(`/webhook-deliveries/${d.id}/retry`, { method: "POST" });
      qc.invalidateQueries({ queryKey: ["webhook-deliveries", hook.id] });
    } catch (e) {
      setError(errorText(e, tc("error")));
    }
  };

  return (
    <Modal title={`${t("deliveries")} · ${hook.clientCode}`} onClose={onClose} wide>
      <p className="mb-2 break-all font-mono text-xs text-slate-500">{hook.url}</p>
      <div className="mb-3">
        <select className={`${inputClass.replace("w-full ", "")} w-48`} value={status} onChange={(e) => { setPage(0); setStatus(e.target.value); }}>
          <option value="">{t("anyStatus")}</option>
          {["PENDING", "SUCCEEDED", "FAILED", "DEAD"].map((s) => <option key={s} value={s}>{t(`delivery.${s}`)}</option>)}
        </select>
      </div>
      <ErrorText>{error}</ErrorText>
      <div className="max-h-[60vh] overflow-y-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr><Th>#</Th><Th>{t("eventCol")}</Th><Th>{t("status")}</Th><Th right>{t("attempts")}</Th><Th>{t("lastAttempt")}</Th><Th>{t("result")}</Th><Th /></tr>
          </thead>
          <tbody>
            {data?.content.map((d) => (
              <Fragment key={d.id}>
                <tr className="cursor-pointer border-t border-slate-100 align-top hover:bg-slate-50" onClick={() => setOpen(open === d.id ? null : d.id)}>
                  <Td mono>{d.id}</Td>
                  <Td><code className="text-xs">{d.event}</code><div className="text-xs text-slate-400">{when(d.createdAt)}</div></Td>
                  <Td><Badge tone={d.status}>{t(`delivery.${d.status}`)}</Badge></Td>
                  <Td right>{d.attempts}</Td>
                  <Td className="whitespace-nowrap text-xs">
                    {when(d.lastAttemptAt)}
                    {d.status === "FAILED" && <div className="text-slate-500">{t("nextAttempt", { date: when(d.nextAttemptAt) })}</div>}
                  </Td>
                  <Td className="text-xs">
                    {d.responseCode != null && <span className="font-mono">HTTP {d.responseCode}</span>}
                    {d.lastError && <div className="max-w-xs break-all text-red-700">{d.lastError}</div>}
                  </Td>
                  <Td className="text-right">
                    {(d.status === "FAILED" || d.status === "DEAD") && <Button variant="ghost" onClick={(e) => { e.stopPropagation(); void retry(d); }}>{t("resend")}</Button>}
                  </Td>
                </tr>
                {open === d.id && (
                  <tr className="bg-slate-50">
                    <td colSpan={7} className="px-3 py-2">
                      <div className="mb-1 text-xs text-slate-500">X-WMS-Event-Id: <span className="font-mono">{d.eventId}</span></div>
                      <pre className="max-h-64 overflow-auto rounded bg-slate-900 p-3 text-xs text-slate-100">{JSON.stringify(d.payload, null, 2)}</pre>
                    </td>
                  </tr>
                )}
              </Fragment>
            ))}
            {data?.content.length === 0 && <tr><td colSpan={7} className="px-3 py-6 text-center text-slate-500">{t("noDeliveries")}</td></tr>}
          </tbody>
        </table>
      </div>
      {data && data.totalPages > 1 && <div className="mt-3"><Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} /></div>}
    </Modal>
  );
}

/** How receivers verify a delivery: the same few lines in any language. */
function SignatureHelp() {
  const t = useTranslations("integration");
  return (
    <details className="mt-4 rounded-md border border-slate-200 bg-white p-3 text-sm">
      <summary className="cursor-pointer font-medium">{t("verifyTitle")}</summary>
      <p className="mt-2 text-slate-600">{t("verifyText")}</p>
      <pre className="mt-2 overflow-x-auto rounded bg-slate-900 p-3 text-xs text-slate-100">{`X-WMS-Signature: t=1797088000,v1=5f2c…
expected = hex(HMAC_SHA256(secret, t + "." + rawBody))
accept if expected == v1 and |now - t| < 300 s; drop repeats by X-WMS-Event-Id`}</pre>
    </details>
  );
}

/** Shows a key or secret once with a copy button; it is not kept anywhere in the browser. */
function SecretDialog({ title, text, value, onClose }: Secret & { onClose: () => void }) {
  const t = useTranslations("integration");
  const [copied, setCopied] = useState(false);
  return (
    <Modal title={title} onClose={onClose}>
      <p className="mb-3 text-sm text-slate-700">{text}</p>
      <div className="mb-4 flex items-center gap-2">
        <code className="flex-1 break-all rounded bg-slate-100 px-3 py-2 font-mono text-sm">{value}</code>
        <Button onClick={async () => { await navigator.clipboard.writeText(value); setCopied(true); }}>{copied ? t("copied") : t("copy")}</Button>
      </div>
      <div className="flex justify-end"><Button variant="primary" onClick={onClose}>{t("done")}</Button></div>
    </Modal>
  );
}
