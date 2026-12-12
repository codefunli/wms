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
};

const USER = "wms.user";
let accessToken: string | null = null;
let refreshing: Promise<boolean> | null = null;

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
      if (!res.ok) {
        clearSession();
        return false;
      }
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

/** Ends the session on the server (revokes the refresh token) and here. */
export async function logout() {
  try {
    await fetch("/api/v1/auth/logout", { method: "POST" });
  } finally {
    clearSession();
  }
}
