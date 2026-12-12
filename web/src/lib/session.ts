// Access token storage. sessionStorage for now; moves to memory + httpOnly refresh cookie
// when /auth/refresh is implemented (design doc 9.8).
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

const TOKEN = "wms.token";
const USER = "wms.user";

export function saveSession(token: string, user: Me) {
  sessionStorage.setItem(TOKEN, token);
  sessionStorage.setItem(USER, JSON.stringify(user));
}

export function getAccessToken(): string | null {
  return typeof window === "undefined" ? null : sessionStorage.getItem(TOKEN);
}

export function getUser(): Me | null {
  if (typeof window === "undefined") return null;
  const raw = sessionStorage.getItem(USER);
  return raw ? (JSON.parse(raw) as Me) : null;
}

export function clearSession() {
  sessionStorage.removeItem(TOKEN);
  sessionStorage.removeItem(USER);
}
