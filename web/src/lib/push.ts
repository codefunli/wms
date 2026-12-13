// Web Push on this device (design doc 8.28): register the service worker, subscribe with the server's VAPID key,
// and tell the server which notifications this device wants. The server pushes only while no WMS page of the user
// is open, so an open page is not notified twice.
import { api } from "./api";

export const PUSH_CODES = ["TASK_ASSIGNED", "ADJUSTMENT_PENDING", "ADJUSTMENT_APPROVED", "ADJUSTMENT_REJECTED", "TRANSFER_IN_TRANSIT", "STOCK_ALERTS"] as const;

export type PushDevice = {
  id: number; endpoint: string; userAgent?: string | null; codes: string[]; createdAt: string; lastSuccessAt?: string | null; failureCount: number;
};

export type PushState = "unsupported" | "insecure" | "denied" | "off" | "on";

export function pushSupported(): boolean {
  return typeof window !== "undefined" && "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;
}

async function registration(): Promise<ServiceWorkerRegistration> {
  const existing = await navigator.serviceWorker.getRegistration("/");
  return existing ?? navigator.serviceWorker.register("/sw.js", { scope: "/" });
}

/** The browser's subscription on this device, if any. */
export async function currentSubscription(): Promise<PushSubscription | null> {
  if (!pushSupported()) return null;
  const reg = await navigator.serviceWorker.getRegistration("/");
  return reg ? reg.pushManager.getSubscription() : null;
}

export async function pushState(devices: PushDevice[] | undefined): Promise<PushState> {
  if (!pushSupported()) return "unsupported";
  if (!window.isSecureContext) return "insecure";
  if (Notification.permission === "denied") return "denied";
  const sub = await currentSubscription();
  return sub && devices?.some((d) => d.endpoint === sub.endpoint) ? "on" : "off";
}

function urlBase64ToBytes(base64: string): Uint8Array {
  const padded = (base64 + "=".repeat((4 - (base64.length % 4)) % 4)).replace(/-/g, "+").replace(/_/g, "/");
  const raw = atob(padded);
  return Uint8Array.from(raw, (c) => c.charCodeAt(0));
}

function bytesToUrlBase64(buf: ArrayBuffer | null): string {
  if (!buf) return "";
  let s = "";
  new Uint8Array(buf).forEach((b) => (s += String.fromCharCode(b)));
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
}

/** Asks for permission (on a click), subscribes and registers this device with the chosen notifications. */
export async function enablePush(codes: string[]): Promise<PushDevice | null> {
  if ((await Notification.requestPermission()) !== "granted") return null;
  const reg = await registration();
  await navigator.serviceWorker.ready;
  const { publicKey } = await api<{ publicKey: string }>("/push/public-key");
  let sub = await reg.pushManager.getSubscription();
  const key = urlBase64ToBytes(publicKey);
  // A subscription made with another server key cannot be used: renew it
  const current = sub?.options.applicationServerKey ? new Uint8Array(sub.options.applicationServerKey) : null;
  if (sub && current && current.join() !== key.join()) {
    await sub.unsubscribe();
    sub = null;
  }
  sub ??= await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key as BufferSource });
  return saveCodes(sub, codes);
}

/** Registers (or updates) this device's subscription on the server. */
export async function saveCodes(sub: PushSubscription, codes: string[]): Promise<PushDevice> {
  return api<PushDevice>("/push/subscriptions", {
    method: "POST",
    body: JSON.stringify({ endpoint: sub.endpoint, p256dh: bytesToUrlBase64(sub.getKey("p256dh")), auth: bytesToUrlBase64(sub.getKey("auth")), codes }),
  });
}

/** Turns push off on this device: the browser forgets the subscription and the server the device. */
export async function disablePush(): Promise<void> {
  const sub = await currentSubscription();
  if (!sub) return;
  await api(`/push/subscriptions?endpoint=${encodeURIComponent(sub.endpoint)}`, { method: "DELETE" }).catch(() => undefined);
  await sub.unsubscribe();
}

/**
 * On sign-out the device stops getting this user's notifications (shared PDAs): the server forgets it. The
 * browser keeps its subscription, so the next user turns push on without being asked for permission again.
 */
export async function forgetDeviceOnServer(): Promise<void> {
  try {
    const sub = await currentSubscription();
    if (sub) await api(`/push/subscriptions?endpoint=${encodeURIComponent(sub.endpoint)}`, { method: "DELETE" });
  } catch {
    // Signing out must not fail because of push
  }
}
