"use client";

import { keepPreviousData, useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import type { PartnerRef, ProductRef } from "@/components/portal/portal-shell";
import { StatusBadge } from "@/components/status-badge";
import { Button, Card, ErrorText, Field, LinkButton, Pager, Progress, Td, Th, inputClass } from "@/components/ui";
import { api, errorText, type PageResponse } from "@/lib/api";
import { useEnumLabel } from "@/lib/enums";
import type { InboundOrder, OrderSummary, OutboundOrder, OutboundSummary } from "@/lib/types";
import { useWarehouseId } from "@/lib/warehouse";

/** outbound: orders the warehouse ships to the client's customers; inbound: notices of goods the client sends in. */
export type Kind = "outbound" | "inbound";
const BASE: Record<Kind, { api: string; page: string }> = {
  outbound: { api: "/portal/outbound-orders", page: "/portal/orders" },
  inbound: { api: "/portal/inbound-orders", page: "/portal/inbound" },
};
const STATUSES: Record<Kind, string[]> = {
  outbound: ["CONFIRMED", "ALLOCATED", "PICKING", "PICKED", "PACKED", "SHIPPED", "CANCELLED"],
  inbound: ["CONFIRMED", "RECEIVING", "RECEIVED", "CLOSED", "CANCELLED"],
};

const date = (f: ReturnType<typeof useFormatter>, v?: string) => (v ? f.dateTime(new Date(`${v.slice(0, 10)}T00:00:00`), "date") : "—");

export function OrderList({ kind }: { kind: Kind }) {
  const t = useTranslations("portal");
  const tc = useTranslations("common");
  const f = useFormatter();
  const label = useEnumLabel();
  const warehouseId = useWarehouseId();
  const [status, setStatus] = useState("");
  const [q, setQ] = useState("");
  const [applied, setApplied] = useState("");
  const [page, setPage] = useState(0);
  const { data } = useQuery({
    queryKey: ["portal", kind, warehouseId, status, applied, page],
    enabled: warehouseId != null,
    placeholderData: keepPreviousData,
    queryFn: () => api<PageResponse<OutboundSummary & OrderSummary>>(`${BASE[kind].api}?${new URLSearchParams({
      warehouseId: String(warehouseId), page: String(page), size: "20", ...(status ? { status } : {}), ...(applied ? { q: applied } : {}) })}`),
  });
  return (
    <div>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h1 className="text-2xl font-semibold">{t(kind === "outbound" ? "orders" : "inbound")}</h1>
        <LinkButton href={`${BASE[kind].page}/new`} variant="primary">{t(kind === "outbound" ? "newOrder" : "newInbound")}</LinkButton>
      </div>
      <form className="mb-4 flex flex-wrap items-center gap-3" onSubmit={(e) => { e.preventDefault(); setApplied(q.trim()); setPage(0); }}>
        <select className={`${inputClass} w-48`} value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }} aria-label={t("status")}>
          <option value="">{tc("all")}</option>
          {STATUSES[kind].map((s) => <option key={s} value={s}>{label(s)}</option>)}
        </select>
        <input className={`${inputClass} max-w-sm`} placeholder={t("searchOrders")} value={q} onChange={(e) => setQ(e.target.value)} />
        <Button type="submit">{tc("search")}</Button>
      </form>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>
              <Th>{t("orderNo")}</Th><Th>{t("reference")}</Th>
              <Th>{kind === "outbound" ? t("customer") : t("supplier")}</Th>
              <Th>{kind === "outbound" ? t("requiredDate") : t("expectedDate")}</Th>
              <Th>{t("status")}</Th><Th right>{t("lines")}</Th><Th>{t("progress")}</Th><Th>{t("created")}</Th>
            </tr>
          </thead>
          <tbody>
            {data?.content.map((o) => (
              <tr key={o.id} className="border-t border-slate-100 hover:bg-slate-50">
                <Td mono><Link href={`${BASE[kind].page}/${o.id}`} className="text-sky-700 hover:underline">{o.orderNo}</Link></Td>
                <Td>{o.externalRef ?? "—"}</Td>
                <Td>{(kind === "outbound" ? o.customerName : o.supplierName) ?? "—"}</Td>
                <Td>{date(f, kind === "outbound" ? o.requiredDate : o.expectedDate)}</Td>
                <Td><StatusBadge value={o.status} /></Td>
                <Td right>{o.lineCount}</Td>
                <Td><Progress value={kind === "outbound" ? o.pickedPercent : o.progressPercent} /></Td>
                <Td>{f.dateTime(new Date(o.createdAt), { dateStyle: "short", timeStyle: "short" })}</Td>
              </tr>
            ))}
            {data?.content.length === 0 && <tr><td colSpan={8} className="px-3 py-6 text-center text-slate-500">{tc("empty")}</td></tr>}
          </tbody>
        </table>
      </Card>
      {data && data.totalPages > 1 && (
        <div className="mt-3"><Pager page={page} totalPages={data.totalPages} onPage={setPage} prev={tc("prev")} next={tc("next")} /></div>
      )}
    </div>
  );
}

type Line = { key: number; product: ProductRef | null; uomId: number | null; qty: string; lotNo: string; expiryDate: string };
const emptyLine = (key: number): Line => ({ key, product: null, uomId: null, qty: "", lotNo: "", expiryDate: "" });

/** New order or inbound notice; it reaches the warehouse confirmed. */
export function OrderForm({ kind }: { kind: Kind }) {
  const t = useTranslations("portal");
  const tc = useTranslations("common");
  const router = useRouter();
  const qc = useQueryClient();
  const warehouseId = useWarehouseId();
  const [head, setHead] = useState<Record<string, string>>({});
  const [lines, setLines] = useState<Line[]>([emptyLine(1)]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const partners = (type: string) => ({
    queryKey: ["portal", "partners", type],
    queryFn: () => api<PartnerRef[]>(`/portal/partners?type=${type}`),
  });
  const { data: customers } = useQuery({ ...partners("CUSTOMER"), enabled: kind === "outbound" });
  const { data: carriers } = useQuery({ ...partners("CARRIER"), enabled: kind === "outbound" });
  const { data: suppliers } = useQuery({ ...partners("SUPPLIER"), enabled: kind === "inbound" });
  const set = (k: string) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement | HTMLTextAreaElement>) => setHead({ ...head, [k]: e.target.value });
  const setLine = (key: number, patch: Partial<Line>) => setLines((ls) => ls.map((l) => (l.key === key ? { ...l, ...patch } : l)));

  const submit = async (e: React.FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      const id = (v?: string) => (v ? Number(v) : null);
      const body = {
        warehouseId,
        externalRef: head.externalRef,
        note: head.note,
        ...(kind === "outbound"
          ? { customerId: id(head.customerId), carrierId: id(head.carrierId), requiredDate: head.date || null,
              shipToName: head.shipToName, shipToPhone: head.shipToPhone, shipToAddress: head.shipToAddress }
          : { supplierId: id(head.supplierId), expectedDate: head.date || null }),
        lines: lines.filter((l) => l.product).map((l) => ({
          productId: l.product!.id, uomId: l.uomId, qty: Number(l.qty),
          ...(kind === "inbound" ? { lotNo: l.lotNo || null, expiryDate: l.expiryDate || null } : {}),
        })),
      };
      const res = await api<{ id: number }>(BASE[kind].api, { method: "POST", body: JSON.stringify(body) });
      await qc.invalidateQueries({ queryKey: ["portal"] });
      router.replace(`${BASE[kind].page}/${res.id}`);
    } catch (err) {
      setError(errorText(err, tc("error")));
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit}>
      <div className="mb-1 text-sm"><Link href={BASE[kind].page} className="text-slate-500 hover:text-slate-800">{t("back")}</Link></div>
      <h1 className="mb-4 text-2xl font-semibold">{t(kind === "outbound" ? "newOrder" : "newInbound")}</h1>
      <Card className="mb-4 grid gap-4 p-5 md:grid-cols-3">
        {kind === "outbound" ? (
          <>
            <Field label={t("customer")}>
              <select className={inputClass} value={head.customerId ?? ""} onChange={set("customerId")}>
                <option value="">—</option>
                {customers?.map((p) => <option key={p.id} value={p.id}>{p.code} · {p.name}</option>)}
              </select>
            </Field>
            <Field label={t("carrier")}>
              <select className={inputClass} value={head.carrierId ?? ""} onChange={set("carrierId")}>
                <option value="">—</option>
                {carriers?.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}
              </select>
            </Field>
            <Field label={t("requiredDate")}><input type="date" className={inputClass} value={head.date ?? ""} onChange={set("date")} /></Field>
            <Field label={t("shipToName")}><input required className={inputClass} maxLength={150} value={head.shipToName ?? ""} onChange={set("shipToName")} /></Field>
            <Field label={t("shipToPhone")}><input className={inputClass} maxLength={20} value={head.shipToPhone ?? ""} onChange={set("shipToPhone")} /></Field>
            <Field label={t("reference")}><input className={inputClass} maxLength={64} value={head.externalRef ?? ""} onChange={set("externalRef")} /></Field>
            <Field label={t("shipToAddress")} className="md:col-span-3"><input required className={inputClass} value={head.shipToAddress ?? ""} onChange={set("shipToAddress")} /></Field>
          </>
        ) : (
          <>
            <Field label={t("supplier")}>
              <select className={inputClass} value={head.supplierId ?? ""} onChange={set("supplierId")}>
                <option value="">—</option>
                {suppliers?.map((p) => <option key={p.id} value={p.id}>{p.code} · {p.name}</option>)}
              </select>
            </Field>
            <Field label={t("expectedDate")}><input type="date" className={inputClass} value={head.date ?? ""} onChange={set("date")} /></Field>
            <Field label={t("reference")}><input className={inputClass} maxLength={64} value={head.externalRef ?? ""} onChange={set("externalRef")} /></Field>
          </>
        )}
        <Field label={t("note")} className="md:col-span-3"><input className={inputClass} value={head.note ?? ""} onChange={set("note")} /></Field>
      </Card>

      <Card className="mb-4 overflow-visible">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            <tr>
              <Th>{t("lineNo")}</Th><Th>{t("product")}</Th><Th>{t("unit")}</Th><Th right>{t("qty")}</Th>
              {kind === "inbound" && <><Th>{t("lotOptional")}</Th><Th>{t("expiryOptional")}</Th></>}
              <Th />
            </tr>
          </thead>
          <tbody>
            {lines.map((l, i) => (
              <tr key={l.key} className="border-t border-slate-100 align-top">
                <Td>{i + 1}</Td>
                <Td className="w-[40%]"><ProductPick value={l.product} onChange={(p) => setLine(l.key, { product: p, uomId: p?.units[0]?.uomId ?? null })} /></Td>
                <Td>
                  <select className={`${inputClass} w-28`} value={l.uomId ?? ""} disabled={!l.product} aria-label={t("unit")}
                          onChange={(e) => setLine(l.key, { uomId: Number(e.target.value) })}>
                    {l.product?.units.map((u) => <option key={u.uomId} value={u.uomId}>{u.code}{u.factor !== 1 ? ` (×${u.factor})` : ""}</option>)}
                  </select>
                </Td>
                <Td right>
                  <input type="number" min="0" step="any" required={!!l.product} className={`${inputClass} w-28 text-right`} aria-label={t("qty")}
                         value={l.qty} onChange={(e) => setLine(l.key, { qty: e.target.value })} />
                </Td>
                {kind === "inbound" && (
                  <>
                    <Td><input className={`${inputClass} w-32`} maxLength={64} value={l.lotNo} onChange={(e) => setLine(l.key, { lotNo: e.target.value })} aria-label={t("lotNo")} /></Td>
                    <Td><input type="date" className={`${inputClass} w-40`} value={l.expiryDate} onChange={(e) => setLine(l.key, { expiryDate: e.target.value })} aria-label={t("expiry")} /></Td>
                  </>
                )}
                <Td right>
                  {lines.length > 1 && (
                    <button type="button" className="text-slate-400 hover:text-red-600" aria-label={tc("remove")}
                            onClick={() => setLines(lines.filter((x) => x.key !== l.key))}>✕</button>
                  )}
                </Td>
              </tr>
            ))}
          </tbody>
        </table>
        <div className="border-t border-slate-100 px-3 py-2">
          <button type="button" className="text-sm font-medium text-slate-700 hover:text-slate-900"
                  onClick={() => setLines([...lines, emptyLine(Math.max(...lines.map((x) => x.key)) + 1)])}>{t("addLine")}</button>
        </div>
      </Card>

      <ErrorText>{error}</ErrorText>
      <p className="mb-3 text-sm text-slate-500">{t("sendHint")}</p>
      <Button variant="primary" type="submit" disabled={busy || !lines.some((l) => l.product)}>{busy ? t("sending") : t("send")}</Button>
    </form>
  );
}

/** Product search of the client's own active products (SKU, name or barcode). */
function ProductPick({ value, onChange }: { value: ProductRef | null; onChange: (p: ProductRef | null) => void }) {
  const t = useTranslations("portal");
  const [text, setText] = useState(value ? `${value.sku} · ${value.name}` : "");
  const [open, setOpen] = useState(false);
  const [term, setTerm] = useState("");
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    const id = setTimeout(() => setTerm(text.trim()), 250);
    return () => clearTimeout(id);
  }, [text]);
  useEffect(() => {
    const close = (e: MouseEvent) => { if (box.current && !box.current.contains(e.target as Node)) setOpen(false); };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);
  const { data } = useQuery({
    queryKey: ["portal", "products", term],
    enabled: open,
    queryFn: () => api<ProductRef[]>(`/portal/products?q=${encodeURIComponent(term)}`),
  });
  const pick = (p: ProductRef) => { onChange(p); setText(`${p.sku} · ${p.name}`); setOpen(false); };
  return (
    <div ref={box} className="relative">
      <input className={inputClass} placeholder={t("pickProduct")} value={text} aria-label={t("product")}
             onFocus={() => setOpen(true)}
             onChange={(e) => { setText(e.target.value); setOpen(true); if (value) onChange(null); }}
             onKeyDown={(e) => { if (e.key === "Enter" && open && data?.[0]) { e.preventDefault(); pick(data[0]); } }} />
      {open && data && data.length > 0 && (
        <ul className="absolute z-20 mt-1 max-h-64 w-full overflow-y-auto rounded-md border border-slate-200 bg-white shadow-lg">
          {data.map((p) => (
            <li key={p.id}>
              <button type="button" className="block w-full px-3 py-1.5 text-left text-sm hover:bg-sky-50" onClick={() => pick(p)}>
                <span className="font-mono">{p.sku}</span> · {p.name} <span className="text-slate-400">({p.baseUomCode})</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}

/** One order or inbound notice with its lines and progress; cancel while the warehouse has not started. */
export function OrderDetail({ kind, id }: { kind: Kind; id: string }) {
  const t = useTranslations("portal");
  const tc = useTranslations("common");
  const f = useFormatter();
  const qc = useQueryClient();
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const { data: o, error: loadError } = useQuery({
    queryKey: ["portal", kind, "one", id],
    queryFn: () => api<OutboundOrder & InboundOrder>(`${BASE[kind].api}/${id}`),
  });
  if (loadError) return <ErrorText>{errorText(loadError, tc("error"))}</ErrorText>;
  if (!o) return null;
  const num = (v: number) => f.number(v, { maximumFractionDigits: 3 });
  const cancellable = o.status === "DRAFT" || o.status === "CONFIRMED";
  const cancel = async () => {
    if (!window.confirm(t("cancelConfirm", { no: o.orderNo }))) return;
    setBusy(true);
    setError(null);
    try {
      await api(`${BASE[kind].api}/${o.id}/cancel`, { method: "POST", body: JSON.stringify({ version: o.version }) });
      await qc.invalidateQueries({ queryKey: ["portal"] });
    } catch (err) {
      setError(errorText(err, tc("error")));
    } finally {
      setBusy(false);
    }
  };
  return (
    <div>
      <div className="mb-1 text-sm"><Link href={BASE[kind].page} className="text-slate-500 hover:text-slate-800">{t("back")}</Link></div>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <h1 className="flex items-center gap-3 text-2xl font-semibold"><span className="font-mono">{o.orderNo}</span><StatusBadge value={o.status} large /></h1>
        {cancellable && <Button variant="danger" disabled={busy} onClick={cancel}>{t("cancel")}</Button>}
      </div>
      <ErrorText>{error}</ErrorText>
      <Card className="mb-4 grid gap-x-6 gap-y-3 p-5 text-sm md:grid-cols-3">
        <Info label={t("reference")} value={o.externalRef} />
        {kind === "outbound" ? (
          <>
            <Info label={t("customer")} value={o.customerName} />
            <Info label={t("carrier")} value={o.carrierName} />
            <Info label={t("requiredDate")} value={date(f, o.requiredDate)} />
            <Info label={t("shipTo")} value={[o.shipToName, o.shipToPhone, o.shipToAddress].filter(Boolean).join(" · ")} />
          </>
        ) : (
          <>
            <Info label={t("supplier")} value={o.supplierName} />
            <Info label={t("expectedDate")} value={date(f, o.expectedDate)} />
          </>
        )}
        <Info label={t("created")} value={f.dateTime(new Date(o.createdAt), { dateStyle: "short", timeStyle: "short" })} />
        <Info label={t("note")} value={o.note} />
      </Card>
      <Card className="overflow-x-auto">
        <table className="w-full text-sm">
          <thead className="bg-slate-50">
            {kind === "outbound" ? (
              <tr><Th>{t("lineNo")}</Th><Th>{t("sku")}</Th><Th>{t("name")}</Th><Th>{t("unit")}</Th>
                <Th right>{t("ordered")}</Th><Th right>{t("picked")}</Th><Th right>{t("shipped")}</Th></tr>
            ) : (
              <tr><Th>{t("lineNo")}</Th><Th>{t("sku")}</Th><Th>{t("name")}</Th><Th>{t("unit")}</Th><Th>{t("lotNo")}</Th>
                <Th>{t("expiry")}</Th><Th right>{t("expected")}</Th><Th right>{t("received")}</Th></tr>
            )}
          </thead>
          <tbody>
            {kind === "outbound"
              ? o.lines.map((l) => (
                  <tr key={l.id} className="border-t border-slate-100">
                    <Td>{l.lineNo}</Td><Td mono>{l.sku}</Td><Td>{l.productName}</Td><Td>{l.uomCode}</Td>
                    <Td right>{num(l.orderedQty)}</Td>
                    <Td right>{num(l.pickedQty / l.conversionFactor)}</Td>
                    <Td right>{num(l.shippedQty / l.conversionFactor)}</Td>
                  </tr>
                ))
              : (o as InboundOrder).lines.map((l) => (
                  <tr key={l.id} className="border-t border-slate-100">
                    <Td>{l.lineNo}</Td><Td mono>{l.sku}</Td><Td>{l.productName}</Td><Td>{l.uomCode}</Td>
                    <Td mono>{l.lotNo ?? "—"}</Td><Td>{date(f, l.expiryDate)}</Td>
                    <Td right>{num(l.expectedQty)}</Td><Td right>{num(l.receivedQty / l.conversionFactor)}</Td>
                  </tr>
                ))}
          </tbody>
        </table>
      </Card>
    </div>
  );
}

function Info({ label, value }: { label: string; value?: string | null }) {
  return (
    <div>
      <div className="text-xs text-slate-500">{label}</div>
      <div className="text-slate-900">{value || "—"}</div>
    </div>
  );
}
