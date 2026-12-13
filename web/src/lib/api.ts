// Thin fetch wrapper for /api/v1. Every call sends the UI language so the backend localizes
// error messages and enum labels. To be replaced by openapi-fetch once types are generated
// from /v3/api-docs (npm run api:types).
import { clearSession, getAccessToken, getUser, isLocked, refreshSession } from "./session";

export type Problem = {
  status: number;
  code: string;
  title?: string;
  detail?: string;
  errors?: { field: string; message: string }[];
};

export class ApiError extends Error {
  constructor(public problem: Problem) {
    super(problem.detail ?? problem.code);
  }
}

export type ApiInit = RequestInit & {
  /**
   * Sent as Idempotency-Key (design doc 8.15). With a key, network failures are retried with the same key,
   * so a scan that reached the server but lost its response is never recorded twice.
   */
  idempotencyKey?: string;
};

/** A fresh key for one user action; keep it until the action succeeds or fails with a 4xx. */
export function newIdempotencyKey(): string {
  return crypto.randomUUID();
}

const RETRY_DELAYS = [500, 1500, 3000];

function headersFor(init: ApiInit): Headers {
  const headers = new Headers(init.headers);
  headers.set("Accept-Language", document.documentElement.lang || "vi");
  if (init.body && !(init.body instanceof FormData) && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
  if (init.idempotencyKey) headers.set("Idempotency-Key", init.idempotencyKey);
  const token = getAccessToken();
  if (token) headers.set("Authorization", `Bearer ${token}`);
  return headers;
}

async function send(path: string, init: ApiInit): Promise<Response> {
  const { idempotencyKey, ...rest } = init;
  const headers = headersFor(init);
  for (let attempt = 0; ; attempt++) {
    try {
      const res = await fetch(`/api/v1${path}`, { ...rest, headers });
      // 409 REQUEST_IN_PROGRESS: the first attempt is still running on the server; wait and ask again
      if (idempotencyKey && res.status === 409 && attempt < RETRY_DELAYS.length) {
        const body = await res.clone().json().catch(() => null);
        if (body?.code === "REQUEST_IN_PROGRESS") {
          await new Promise((r) => setTimeout(r, RETRY_DELAYS[attempt]));
          continue;
        }
      }
      return res;
    } catch (e) {
      // Network error: only safe to retry when the server can recognise the repeat
      if (!idempotencyKey || attempt >= RETRY_DELAYS.length) throw e;
      await new Promise((r) => setTimeout(r, RETRY_DELAYS[attempt]));
    }
  }
}

const AUTH_CALLS = ["/auth/login", "/auth/refresh", "/auth/logout", "/auth/lock", "/auth/unlock"];

/**
 * Sends with the access token. After a reload the token is gone from memory: it is restored from the refresh cookie
 * first. A 401 means the access token expired (15 minutes): refresh once and send again; if the session itself is
 * over, go to the login page.
 */
async function authed(path: string, init: ApiInit): Promise<Response> {
  if (AUTH_CALLS.includes(path)) return send(path, init);
  if (!getAccessToken() && getUser()) await refreshSession();
  const res = await send(path, init);
  if (res.status !== 401) return res;
  if (await refreshSession()) return send(path, init);
  // Locked: the PDA shows its lock screen; desktop screens go there to unlock
  if (isLocked()) {
    if (!window.location.pathname.startsWith("/pda")) window.location.href = "/pda";
    return res;
  }
  clearSession();
  window.location.href = "/login";
  return res;
}

async function check(res: Response): Promise<Response> {
  if (!res.ok) {
    const body = await res.json().catch(() => ({ code: "INTERNAL_ERROR" }));
    throw new ApiError({ status: res.status, ...body });
  }
  return res;
}

export async function api<T>(path: string, init: ApiInit = {}): Promise<T> {
  const res = await check(await authed(path, init));
  return (res.status === 204 ? undefined : await res.json()) as T;
}

/** Opens a server-generated PDF in a new tab (labels, pick lists); auth needs a header, so no plain link. */
export async function openPdf(path: string) {
  const tab = window.open("", "_blank");
  const res = await check(await authed(path, {}));
  const url = URL.createObjectURL(await res.blob());
  if (tab) tab.location.href = url;
  else window.location.href = url;
}

/** Downloads a file (for example ZPL to send to a thermal printer). */
export async function download(path: string, fileName: string) {
  const res = await check(await authed(path, {}));
  const url = URL.createObjectURL(await res.blob());
  const a = document.createElement("a");
  a.href = url;
  a.download = fileName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

export function errorText(e: unknown, fallback: string): string {
  return e instanceof ApiError ? (e.problem.detail ?? e.problem.title ?? e.problem.code) : fallback;
}

export type PageResponse<T> = { content: T[]; page: number; size: number; totalElements: number; totalPages: number };
