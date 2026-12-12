"use client";

import { useQueryClient } from "@tanstack/react-query";
import { useTranslations } from "next-intl";
import { useRouter } from "next/navigation";
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { useEnumLabel } from "@/lib/enums";
import { getAccessToken, refreshSession, type Me } from "@/lib/session";
import { StompClient } from "@/lib/stomp";

export type Notification = {
  id: number; code: string; params: Record<string, string | number>; link?: string | null;
  warehouseId?: number | null; createdAt: string; readAt?: string | null;
};

// Screens whose data changes when tasks move; they reload instead of being patched (design doc 9.8)
const TASK_KEYS = new Set(["tasks", "task", "inbound-order-tasks", "wave", "waves", "replenishment", "count", "counts", "count-lines", "outbound-order"]);
const ALERT_KEYS = new Set(["alerts", "dashboard", "replenishment", "stock-summary"]);

const Ctx = createContext<{ connected: boolean }>({ connected: false });
export const useRealtime = () => useContext(Ctx);

/** Text of a notification in the current language, built from its code and parameters. */
export function useNotificationText() {
  const t = useTranslations("notify");
  const label = useEnumLabel();
  return (n: Notification) => {
    const p = { ...n.params } as Record<string, string | number>;
    if (typeof p.taskType === "string") p.taskType = label(p.taskType);
    return t.has(n.code) ? t(n.code, { LOW_STOCK: 0, EXPIRING: 0, ...p }) : n.code;
  };
}

/**
 * One STOMP connection per tab: task and alert topics of the selected warehouse, and the user's own queue.
 * Messages only invalidate cached queries; a toast shows personal notifications.
 */
export function RealtimeProvider({ user, warehouseId, children }: { user: Me; warehouseId: number | null; children: ReactNode }) {
  const qc = useQueryClient();
  const router = useRouter();
  const text = useNotificationText();
  const [connected, setConnected] = useState(false);
  const [toasts, setToasts] = useState<Notification[]>([]);
  const client = useRef<StompClient | null>(null);
  const textRef = useRef(text);
  textRef.current = text;

  useEffect(() => {
    const c = new StompClient({
      url: process.env.NEXT_PUBLIC_WS_URL ?? `${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/ws`,
      token: async () => getAccessToken() ?? ((await refreshSession()) ? getAccessToken() : null),
      onState: setConnected,
    });
    client.current = c;
    c.start();
    const off = c.subscribe("/user/queue/notifications", (body) => {
      const n = body as Notification;
      qc.invalidateQueries({ queryKey: ["notifications"] });
      if (n.code === "TASK_ASSIGNED") qc.invalidateQueries({ predicate: (q) => TASK_KEYS.has(String(q.queryKey[0])) });
      setToasts((ts) => [...ts.slice(-2), n]);
      setTimeout(() => setToasts((ts) => ts.filter((x) => x.id !== n.id)), 8000);
    });
    return () => {
      off();
      c.stop();
    };
  }, [qc]);

  useEffect(() => {
    const c = client.current;
    if (!c || !warehouseId) return;
    const offs: (() => void)[] = [];
    if (user.permissions.includes("TASK_VIEW") || user.permissions.includes("TASK_EXECUTE")) {
      offs.push(c.subscribe(`/topic/warehouses/${warehouseId}/tasks`, () =>
        qc.invalidateQueries({ predicate: (q) => TASK_KEYS.has(String(q.queryKey[0])) })));
    }
    if (user.permissions.includes("INVENTORY_VIEW")) {
      offs.push(c.subscribe(`/topic/warehouses/${warehouseId}/alerts`, () =>
        qc.invalidateQueries({ predicate: (q) => ALERT_KEYS.has(String(q.queryKey[0])) })));
    }
    return () => offs.forEach((f) => f());
  }, [qc, warehouseId, user.permissions]);

  return (
    <Ctx.Provider value={{ connected }}>
      {children}
      <div className="pointer-events-none fixed bottom-4 right-4 z-50 flex w-80 flex-col gap-2" aria-live="polite">
        {toasts.map((n) => (
          <button key={n.id} onClick={() => { setToasts((ts) => ts.filter((x) => x.id !== n.id)); if (n.link) router.push(n.link); }}
            className="pointer-events-auto rounded-md bg-slate-900 px-4 py-3 text-left text-sm text-white shadow-lg ring-1 ring-slate-700 hover:bg-slate-800">
            {textRef.current(n)}
          </button>
        ))}
      </div>
    </Ctx.Provider>
  );
}

/**
 * Polling interval for screens that realtime keeps fresh: while the socket is up, pushes invalidate the data and
 * polling drops to a slow safety net; when it is down, the screen polls at its usual pace.
 */
export function usePollInterval() {
  const { connected } = useRealtime();
  return (ms: number) => (connected ? 5 * 60_000 : ms);
}
