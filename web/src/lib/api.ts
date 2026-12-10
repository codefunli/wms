// Thin fetch wrapper for /api/v1. Every call sends the UI language so the backend localizes
// error messages and enum labels. To be replaced by openapi-fetch once types are generated
// from /v3/api-docs (npm run api:types).
import { getAccessToken, clearSession } from "./session";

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

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  headers.set("Accept-Language", document.documentElement.lang || "vi");
  if (init.body && !headers.has("Content-Type")) headers.set("Content-Type", "application/json");
  const token = getAccessToken();
  if (token) headers.set("Authorization", `Bearer ${token}`);

  const res = await fetch(`/api/v1${path}`, { ...init, headers });
  if (res.status === 401 && token) {
    clearSession();
    window.location.href = "/login";
  }
  if (!res.ok) {
    const body = await res.json().catch(() => ({ code: "INTERNAL_ERROR" }));
    throw new ApiError({ status: res.status, ...body });
  }
  return (res.status === 204 ? undefined : await res.json()) as T;
}

export type PageResponse<T> = { content: T[]; page: number; size: number; totalElements: number; totalPages: number };
