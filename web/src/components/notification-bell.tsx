"use client";

import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useFormatter, useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { useEffect, useRef, useState } from "react";
import { useNotificationText, useRealtime, type Notification } from "@/components/realtime";
import { api } from "@/lib/api";

/** Bell in the top bar: unread count, the latest notifications, open one to go to its document. */
export function NotificationBell() {
  const t = useTranslations("notify");
  const format = useFormatter();
  const text = useNotificationText();
  const router = useRouter();
  const qc = useQueryClient();
  const { connected } = useRealtime();
  const [open, setOpen] = useState(false);
  const box = useRef<HTMLDivElement>(null);
  // Pushed notifications invalidate this query; polling is only the fallback when the socket is down
  const { data } = useQuery({
    queryKey: ["notifications"],
    queryFn: () => api<{ items: Notification[]; unread: number }>("/notifications?limit=15"),
    refetchInterval: connected ? false : 60_000,
  });

  useEffect(() => {
    const close = (e: MouseEvent) => { if (!box.current?.contains(e.target as Node)) setOpen(false); };
    document.addEventListener("mousedown", close);
    return () => document.removeEventListener("mousedown", close);
  }, []);

  async function openOne(n: Notification) {
    setOpen(false);
    if (!n.readAt) {
      await api(`/notifications/${n.id}/read`, { method: "POST" });
      qc.invalidateQueries({ queryKey: ["notifications"] });
    }
    if (n.link) router.push(n.link);
  }

  async function readAll() {
    await api("/notifications/read-all", { method: "POST" });
    qc.invalidateQueries({ queryKey: ["notifications"] });
  }

  const unread = data?.unread ?? 0;
  return (
    <div ref={box} className="relative">
      <button aria-label={t("title")} title={connected ? t("live") : t("offline")} onClick={() => setOpen((o) => !o)}
        className="relative rounded p-1.5 text-slate-200 hover:bg-slate-800">
        <svg viewBox="0 0 24 24" className="h-5 w-5" fill="none" stroke="currentColor" strokeWidth="2" aria-hidden>
          <path d="M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9M13.7 21a2 2 0 0 1-3.4 0" />
        </svg>
        {unread > 0 && (
          <span className="absolute -right-1 -top-1 min-w-4 rounded-full bg-red-600 px-1 text-center text-[10px] font-semibold leading-4 text-white">
            {unread > 99 ? "99+" : unread}
          </span>
        )}
        <span className={`absolute bottom-0.5 right-0.5 h-1.5 w-1.5 rounded-full ${connected ? "bg-emerald-400" : "bg-slate-500"}`} />
      </button>
      {open && (
        <div className="absolute right-0 top-9 z-40 w-96 overflow-hidden rounded-md bg-white text-slate-800 shadow-xl ring-1 ring-slate-200">
          <div className="flex items-center justify-between border-b border-slate-100 px-4 py-2">
            <span className="font-semibold">{t("title")}</span>
            {unread > 0 && <button onClick={readAll} className="text-xs text-sky-700 hover:underline">{t("readAll")}</button>}
          </div>
          <ul className="max-h-96 overflow-y-auto">
            {data?.items.length === 0 && <li className="px-4 py-6 text-center text-sm text-slate-400">{t("empty")}</li>}
            {data?.items.map((n) => (
              <li key={n.id}>
                <button onClick={() => openOne(n)} className={`block w-full border-b border-slate-50 px-4 py-2.5 text-left text-sm hover:bg-slate-50 ${n.readAt ? "text-slate-500" : ""}`}>
                  <div className="flex gap-2">
                    {!n.readAt && <span className="mt-1.5 h-2 w-2 shrink-0 rounded-full bg-sky-600" />}
                    <span>{text(n)}</span>
                  </div>
                  <div className="mt-0.5 text-xs text-slate-400">{format.dateTime(new Date(n.createdAt), "dateTime")}</div>
                </button>
              </li>
            ))}
          </ul>
          <button onClick={() => { setOpen(false); router.push("/account/notifications"); }} className="block w-full border-t border-slate-100 px-4 py-2 text-left text-xs text-sky-700 hover:bg-slate-50">
            {t("pushSettings")}
          </button>
        </div>
      )}
    </div>
  );
}
