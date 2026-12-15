// Session state (design doc 9.8). The access token lives only in memory, so page scripts reading storage cannot steal
// it; the refresh token is an HttpOnly cookie the browser sends to /api/v1/auth. A reload or a new tab gets a fresh
// access token from /auth/refresh. The user profile (names, permissions, warehouses) is kept in sessionStorage so
// screens can read it synchronously; it is not a credential.
export type Me = {
  id: number;
  username: string;
  fullName: string;
  locale: "vi" | "en";
  roles: string[];
  permissions: string[];
  warehouses: { id: number; code: string; name: string }[];
  mustChangePassword?: boolean;
  /** PDA unlock PIN set (design doc 8.27). */
  hasPin?: boolean;
  /** Minutes of inactivity before the PDA locks; 0: never. */
  pdaLockMinutes?: number;
  /** Set for a client user, who works in the client portal (design doc 8.33). */
  owner?: { id: number; code: string; name: string } | null;
};

/** First page after signing in: the client portal for a client user, the dashboard for warehouse staff. */
export function homeOf(user: Pick<Me, "owner">): string {
  return user.owner ? "/portal" : "/dashboard";
}

const USER = "wms.user";
let accessToken: string | null = null;
let refreshing: Promise<boolean> | null = null;
// Session locked on the server (PDA idle or lock button): refresh answers 423 until the PIN is given
let locked = false;
const lockListeners = new Set<(locked: boolean) => void>();

function setLocked(value: boolean) {
  if (locked === value) return;
  locked = value;
  lockListeners.forEach((l) => l(value));
}

export function isLocked(): boolean {
  return locked;
}

/** Called when the session gets locked or unlocked, in this tab or (seen on the next refresh) in another one. */
export function onLockChange(listener: (locked: boolean) => void): () => void {
  lockListeners.add(listener);
  return () => lockListeners.delete(listener);
}

export function saveSession(token: string, user: Me) {
  accessToken = token;
  sessionStorage.setItem(USER, JSON.stringify(user));
}

export function getAccessToken(): string | null {
  return accessToken;
}

export function getUser(): Me | null {
  if (typeof window === "undefined") return null;
  const raw = sessionStorage.getItem(USER);
  return raw ? (JSON.parse(raw) as Me) : null;
}

export function clearSession() {
  accessToken = null;
  locked = false;
  sessionStorage.removeItem(USER);
}

/**
 * Swaps the refresh cookie for a new access token. Concurrent callers share one request, so a page firing ten
 * queries after the token expired refreshes once. Resolves false when the session is over.
 */
export function refreshSession(): Promise<boolean> {
  refreshing ??= (async () => {
    try {
      const res = await fetch("/api/v1/auth/refresh", {
        method: "POST",
        headers: { "Accept-Language": document.documentElement.lang || "vi" },
      });
      if (res.status === 423) {
        // Keep the profile: the lock screen shows whose session it is
        accessToken = null;
        setLocked(true);
        return false;
      }
      if (!res.ok) {
        clearSession();
        return false;
      }
      setLocked(false);
      const body = (await res.json()) as { accessToken: string; user: Me };
      saveSession(body.accessToken, body.user);
      return true;
    } catch {
      return false;
    } finally {
      refreshing = null;
    }
  })();
  return refreshing;
}

/** The signed-in user, restoring the session from the refresh cookie after a reload or in a new tab. */
export async function ensureSession(): Promise<Me | null> {
  if (accessToken && getUser()) return getUser();
  return (await refreshSession()) ? getUser() : null;
}

/**
 * Locks the session on the server and forgets the access token here. Resolves false when the user has no PIN:
 * there would be nothing to unlock with, so the caller signs out instead.
 */
export async function lockSession(): Promise<boolean> {
  const res = await fetch("/api/v1/auth/lock", { method: "POST" }).catch(() => null);
  if (!res || res.status !== 204) return false;
  accessToken = null;
  setLocked(true);
  return true;
}

/** Reopens a locked session with the PIN. Throws the problem body (code, detail) when refused. */
export async function unlockSession(pin: string): Promise<void> {
  const res = await fetch("/api/v1/auth/unlock", {
    method: "POST",
    headers: { "Content-Type": "application/json", "Accept-Language": document.documentElement.lang || "vi" },
    body: JSON.stringify({ pin }),
  });
  const body = await res.json().catch(() => ({ code: "INTERNAL_ERROR" }));
  if (!res.ok) throw { status: res.status, ...body };
  saveSession(body.accessToken, body.user);
  setLocked(false);
}

/** Ends the session on the server (revokes the refresh token) and here. */
export async function logout() {
  try {
    // While the access token is still valid: this device stops getting the user's push notifications
    if (accessToken) await (await import("./push")).forgetDeviceOnServer();
    await fetch("/api/v1/auth/logout", { method: "POST" });
  } finally {
    clearSession();
  }
}
