"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { use, useEffect, useState } from "react";
import { feedback, ScanInput } from "@/components/scan-input";
import { SerialCapture } from "@/components/serial-capture";
import { StatusBadge } from "@/components/status-badge";
import { api, errorText } from "@/lib/api";
import type { CountLine, CountLpn, Lpn, Resolved, Task } from "@/lib/types";

/** One product / lot counted on an opened pallet, kept on the device until the pallet is saved. */
type PalletItem = { productId: number; sku: string; lotNo: string; qty: number; serials: string[] };

/**
 * Counting one bin on the PDA (design doc 8.10): 1 scan the bin, 2 scan each item (a case scan counts the case
 * quantity), confirm the counted quantity, 3 "Bin done" records unscanned items as 0 and closes the COUNT task.
 * In a blind count the screen never shows the book quantity. A pallet label (LPN) scanned in step 2 is confirmed
 * whole as labelled, or opened: its items are then scanned into the pallet and saved together. Serial-tracked goods
 * are counted by scanning each unit's serial.
 */
export default function PdaCount({ params }: { params: Promise<{ id: string }> }) {
  const { id } = use(params);
  const t = useTranslations("pda");
  const tc = useTranslations("common");
  const format = useFormatter();
  const router = useRouter();
  const qc = useQueryClient();
  const [location, setLocation] = useState<string | null>(null);
  const [item, setItem] = useState<Resolved | null>(null);
  const [lotNo, setLotNo] = useState("");
  const [qty, setQty] = useState("");
  const [mode, setMode] = useState<"ADD" | "SET">("ADD");
  const [serials, setSerials] = useState<string[]>([]);
  const [pallet, setPallet] = useState<Lpn | null>(null);
  const [opened, setOpened] = useState(false);
  const [palletItems, setPalletItems] = useState<PalletItem[]>([]);
  const [notice, setNotice] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const { data: task } = useQuery({ queryKey: ["task", Number(id)], queryFn: () => api<Task>(`/tasks/${id}`) });
  const { data: lines } = useQuery({
    queryKey: ["count-lines", task?.refId, task?.fromLocationId],
    enabled: !!task?.refId && !!task?.fromLocationId,
    queryFn: () => api<CountLine[]>(`/cycle-counts/${task!.refId}/locations/${task!.fromLocationId}/lines`),
  });

  // Take the task so the queue shows who is counting the bin
  useEffect(() => {
    if (task?.status === "PENDING") {
      api(`/tasks/${id}/claim`, { method: "POST", body: JSON.stringify({ version: task.version }) })
        .then(() => qc.invalidateQueries({ queryKey: ["task", Number(id)] }))
        .catch(() => undefined);
    }
  }, [task, id, qc]);

  function bad(text: string) {
    feedback(false);
    setError(text);
  }

  function scanLocation(code: string) {
    setError(null);
    if (task?.fromLocationCode && code.trim().toUpperCase() !== task.fromLocationCode.toUpperCase()) {
      return bad(t("wrongBin", { expected: task.fromLocationCode }));
    }
    feedback(true);
    setLocation(code.trim().toUpperCase());
  }

  function clearItem() {
    setItem(null);
    setQty("");
    setLotNo("");
    setSerials([]);
  }

  function dropPallet() {
    setPallet(null);
    setOpened(false);
    setPalletItems([]);
    clearItem();
  }

  async function scanItem(code: string) {
    setError(null);
    setNotice(null);
    let r: Resolved;
    try {
      r = await api<Resolved>(`/barcodes/resolve?${new URLSearchParams({ code })}`);
    } catch (e) {
      // Not a product: maybe a pallet label (only outside an opened pallet)
      if (!task || opened) return bad(errorText(e, tc("error")));
      try {
        const l = await api<Lpn>(`/lpns/by-code?${new URLSearchParams({ warehouseId: String(task.warehouseId), code: code.trim() })}`);
        feedback(true);
        clearItem();
        setPallet(l);
        setOpened(l.status !== "ACTIVE" || l.contents.length === 0);
        setPalletItems([]);
      } catch {
        bad(errorText(e, tc("error")));
      }
      return;
    }
    try {
      if (task?.productId && r.productId !== task.productId) return bad(t("wrongGoods", { expected: task.sku ?? "" }));
      feedback(true);
      const add = (r.count ?? 1) * (r.factor || 1);
      if (r.trackSerial) {
        // Serial goods: the quantity is the number of serials scanned
        if (!(item && item.productId === r.productId)) {
          setItem(r);
          setLotNo(r.lotNo ?? "");
          setSerials(r.serial ? [r.serial.toUpperCase()] : []);
        } else if (r.serial && !serials.includes(r.serial.toUpperCase())) {
          setSerials((xs) => [...xs, r.serial!.toUpperCase()]);
        }
        return;
      }
      if (item && item.productId === r.productId && (!r.lotNo || r.lotNo === lotNo)) {
        // Same item again: keep adding, like counting cases one by one
        setQty((q) => String((Number(q) || 0) + add));
      } else {
        setItem(r);
        setLotNo(r.lotNo ?? "");
        setQty(String(add));
      }
    } catch (e) {
      bad(errorText(e, tc("error")));
    }
  }

  function addToPallet() {
    if (!item) return;
    const n = item.trackSerial ? serials.length : Number(qty);
    setPalletItems((xs) => {
      const i = xs.findIndex((x) => x.productId === item.productId && x.lotNo === lotNo);
      if (i < 0) return [...xs, { productId: item.productId, sku: item.sku, lotNo, qty: n, serials }];
      const next = [...xs];
      next[i] = { ...next[i], qty: next[i].qty + n, serials: [...next[i].serials, ...serials.filter((x) => !next[i].serials.includes(x))] };
      return next;
    });
    feedback(true);
    clearItem();
  }

  async function savePallet(intact: boolean) {
    if (!task || !pallet) return;
    setBusy(true);
    setError(null);
    try {
      const v = await api<CountLpn>(`/cycle-counts/${task.refId}/lpns`, {
        method: "POST",
        body: JSON.stringify({
          locationId: task.fromLocationId, lpnCode: pallet.lpnNo, intact,
          items: intact ? null : palletItems.map((x) => ({ productId: x.productId, lotNo: x.lotNo || null, qty: x.qty, serials: x.serials.length ? x.serials : null })),
        }),
      });
      feedback(true);
      setNotice(v.moved ? t("palletMoved", { lpn: v.lpnNo, from: v.bookLocationCode ?? "—" }) : t("palletSaved", { lpn: v.lpnNo }));
      dropPallet();
      await qc.invalidateQueries({ queryKey: ["count-lines"] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function save() {
    if (!task || !item) return;
    if (opened) return addToPallet();
    setBusy(true);
    setError(null);
    try {
      const serial = item.trackSerial;
      await api(`/cycle-counts/${task.refId}/count`, {
        method: "POST",
        body: JSON.stringify({
          locationId: task.fromLocationId, productId: item.productId, lotNo: lotNo || null,
          qty: serial ? serials.length : Number(qty), mode, serials: serial ? serials : null,
        }),
      });
      feedback(true);
      clearItem();
      await qc.invalidateQueries({ queryKey: ["count-lines"] });
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  async function closeBin() {
    if (!task || !window.confirm(t("confirmClose"))) return;
    setBusy(true);
    setError(null);
    try {
      await api(`/cycle-counts/${task.refId}/locations/${task.fromLocationId}/close`, { method: "POST" });
      feedback(true);
      await qc.invalidateQueries({ queryKey: ["tasks"] });
      const n = await api<Task | undefined>(`/tasks/next?warehouseId=${task.warehouseId}&taskType=COUNT`, { method: "POST" });
      router.push(n ? `/pda/count/${n.id}` : "/pda/count");
    } catch (e) {
      bad(errorText(e, tc("error")));
    } finally {
      setBusy(false);
    }
  }

  if (!task) return <p className="p-4 text-slate-400">{tc("loading")}</p>;
  const done = task.status === "DONE" || task.status === "CANCELLED";
  const step = done ? 3 : !location ? 1 : 2;
  const stepClass = (n: number) => `rounded-xl bg-white p-3 shadow-sm ${step === n ? "ring-2 ring-slate-900" : ""} ${step < n ? "opacity-50" : ""}`;
  const blind = lines?.every((l) => l.systemQty == null) ?? true;
  const needsLot = item?.trackLot && !lotNo;
  const itemQty = item?.trackSerial ? serials.length : Number(qty);
  const canConfirm = !!item && !needsLot && (item.trackSerial ? serials.length > 0 || (!opened && mode === "SET") : qty !== "" && Number(qty) >= 0);

  return (
    <div className="space-y-3">
      <div className="flex items-center gap-2">
        <Link href="/pda/count" className="text-2xl leading-none text-slate-500">‹</Link>
        <div>
          <div className="font-semibold">{t("tile.count")}</div>
          <div className="text-sm text-slate-500">{task.taskNo}</div>
        </div>
        <div className="ml-auto"><StatusBadge value={task.status} /></div>
      </div>
      {error && <p role="alert" className="rounded-lg bg-red-100 p-3 text-red-800">{error}</p>}
      {notice && <p role="status" className="rounded-lg bg-emerald-50 p-3 text-emerald-800">{notice}</p>}

      <div className={stepClass(1)}>
        <div className="text-xs uppercase text-slate-500">1 · {t("countScanLocation")}</div>
        <div className="font-mono text-2xl font-bold">{task.fromLocationCode}</div>
        {step === 1 && <div className="mt-2"><ScanInput onScan={scanLocation} placeholder={`▮▮▮  ${t("scanLocation")}`} state={error ? "error" : "idle"} /></div>}
      </div>

      {!done && (
        <div className={stepClass(2)}>
          <div className="text-xs uppercase text-slate-500">2 · {t("countScanItem")}</div>
          {blind && <p className="mt-1 text-xs text-slate-500">{t("blindNote")}</p>}
          {step === 2 && (
            <div className="mt-2 space-y-2">
              {pallet && (
                <div className="space-y-2 rounded-lg border border-sky-300 bg-sky-50 p-2">
                  <div className="flex items-center justify-between">
                    <span className="font-mono font-semibold">{t("palletTitle", { lpn: pallet.lpnNo })}</span>
                    <button onClick={dropPallet} className="text-sm text-slate-500 underline">{t("palletDrop")}</button>
                  </div>
                  {pallet.locationCode && pallet.locationCode !== task.fromLocationCode && (
                    <p className="text-xs text-sky-800">{t("palletBookAt", { location: pallet.locationCode })}</p>
                  )}
                  {!opened && (
                    <>
                      <ul className="text-sm">
                        {pallet.contents.map((x) => (
                          <li key={`${x.productId}-${x.lotId ?? ""}`} className="flex justify-between">
                            <span>{x.sku}{x.lotNo && <span className="text-slate-500"> · {x.lotNo}</span>}</span>
                            {!blind && <span className="tabular-nums">{format.number(x.qty, "qty")}</span>}
                          </li>
                        ))}
                      </ul>
                      <button onClick={() => savePallet(true)} disabled={busy}
                        className="h-12 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t("palletIntact")}</button>
                      <button onClick={() => setOpened(true)} className="h-11 w-full rounded-xl border border-slate-300 bg-white font-medium">{t("palletOpen")}</button>
                    </>
                  )}
                  {opened && (
                    <>
                      {(pallet.status !== "ACTIVE" || pallet.contents.length === 0) && <p className="text-xs text-slate-600">{t("palletNoBook")}</p>}
                      <div className="text-xs uppercase text-slate-500">{t("palletItems")}</div>
                      {palletItems.length === 0 && <p className="text-sm text-slate-400">—</p>}
                      <ul className="text-sm">
                        {palletItems.map((x, i) => (
                          <li key={`${x.productId}-${x.lotNo}`} className="flex items-center justify-between">
                            <span>{x.sku}{x.lotNo && <span className="text-slate-500"> · {x.lotNo}</span>}</span>
                            <span className="flex items-center gap-2 tabular-nums">
                              <b>{format.number(x.qty, "qty")}</b>
                              <button aria-label={tc("delete")} className="text-slate-400" onClick={() => setPalletItems((xs) => xs.filter((_, j) => j !== i))}>✕</button>
                            </span>
                          </li>
                        ))}
                      </ul>
                      <button onClick={() => savePallet(false)} disabled={busy || !!item}
                        className="h-12 w-full rounded-xl bg-slate-900 text-lg font-semibold text-white disabled:opacity-50">{t("palletSave", { n: palletItems.length })}</button>
                    </>
                  )}
                </div>
              )}
              {(!pallet || opened) && (
                <ScanInput onScan={scanItem} placeholder={`▮▮▮  ${t(pallet ? "scanGoods" : "scanGoodsOrLpn")}`} state={error ? "error" : "idle"} autoRefocus={!item} />
              )}
              {item && (
                <div className="space-y-2 rounded-lg bg-slate-50 p-2">
                  <div className="font-medium">{item.sku} · {item.name}</div>
                  {item.trackLot && (
                    <input className="h-11 w-full rounded-lg border border-slate-300 px-3 font-mono" placeholder={t("lotNo")}
                      value={lotNo} onChange={(e) => setLotNo(e.target.value.toUpperCase())} />
                  )}
                  {item.trackSerial && (
                    <>
                      <p className="text-xs text-slate-500">{t("serialCountHint")}</p>
                      <SerialCapture serials={serials} needed={0} onChange={setSerials} disabled={busy} />
                    </>
                  )}
                  <div className="flex items-center gap-2">
                    <input type="number" inputMode="decimal" min={0} readOnly={item.trackSerial}
                      className="h-12 w-28 shrink-0 rounded-lg border border-slate-300 px-3 text-xl font-semibold tabular-nums read-only:bg-slate-100"
                      aria-label={t("countQty")} value={item.trackSerial ? String(itemQty) : qty} onChange={(e) => setQty(e.target.value)} />
                    <span className="text-slate-500">{item.baseUomCode}</span>
                    {!opened && <div className="ml-auto flex overflow-hidden rounded-lg border border-slate-300 text-sm">
                      {(["ADD", "SET"] as const).map((m) => (
                        <button key={m} onClick={() => setMode(m)} className={`px-3 py-2 ${mode === m ? "bg-slate-900 text-white" : "bg-white"}`}>
                          {t(m === "ADD" ? "countAdd" : "countSet")}
                        </button>
                      ))}
                    </div>}
                  </div>
                  <button onClick={save} disabled={busy || !canConfirm}
                    className="h-12 w-full rounded-xl bg-emerald-600 text-lg font-semibold text-white disabled:opacity-50">{t(opened ? "palletAddItem" : "confirm")}</button>
                </div>
              )}
            </div>
          )}
        </div>
      )}

      <div className="rounded-xl bg-white p-3 shadow-sm">
        <div className="mb-1 text-xs uppercase text-slate-500">{t("countedHere")}</div>
        {lines?.filter((l) => l.countedQty != null).length === 0 && <p className="text-sm text-slate-400">—</p>}
        <ul className="divide-y divide-slate-100">
          {lines?.filter((l) => l.countedQty != null || !blind).map((l) => (
            <li key={l.id} className="flex items-center justify-between py-1.5 text-sm">
              <span>
                <span className="font-medium">{l.sku}</span>
                {l.lotNo && <span className="text-slate-500"> · {l.lotNo}</span>}
              </span>
              <span className="tabular-nums">
                {l.countedQty != null ? <b>{format.number(l.countedQty, "qty")}</b> : "—"}
                {!blind && l.systemQty != null && <span className="text-slate-400"> / {format.number(l.systemQty, "qty")}</span>}
              </span>
            </li>
          ))}
        </ul>
      </div>

      {done ? (
        <p className="rounded-xl bg-emerald-50 p-3 text-emerald-800">{t("countDone")}</p>
      ) : (
        step === 2 && !pallet && (
          <button onClick={closeBin} disabled={busy} className="h-14 w-full rounded-xl bg-slate-900 text-lg font-semibold text-white disabled:opacity-50">
            {t("closeLocation")}
          </button>
        )
      )}
    </div>
  );
}
