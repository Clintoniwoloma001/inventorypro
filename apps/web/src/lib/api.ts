import { API_URL } from "./config";

/** Business users and platform administrators have separate sessions, cookies and tokens. */
export type Realm = "user" | "admin";

export class ApiError extends Error {
  constructor(
    public status: number,
    public code: string,
    message: string,
    public fields: Record<string, string> = {},
    public details: Record<string, unknown> = {},
  ) {
    super(message);
  }
}

// Access tokens live in memory only. The refresh token is an HttpOnly cookie the page cannot read.
const tokens: Record<Realm, string | null> = { user: null, admin: null };
const refreshing: Partial<Record<Realm, Promise<boolean>>> = {};
const listeners = new Set<(realm: Realm) => void>();

export function setToken(realm: Realm, token: string | null) {
  tokens[realm] = token;
}

export function hasToken(realm: Realm) {
  return tokens[realm] !== null;
}

/** Called when a session ends unexpectedly, so the app can return to the sign-in page. */
export function onSessionEnded(fn: (realm: Realm) => void) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

const authBase = (realm: Realm) => (realm === "admin" ? "/api/platform/auth" : "/api/auth");

/** "Too many requests" means wait, never "signed out": a busy minute must not send anybody to the sign-in page. */
async function whenFree(ask: () => Promise<Response>): Promise<Response> {
  let res = await ask();
  for (let i = 0; res.status === 429 && i < 12; i++) {
    await new Promise((r) => setTimeout(r, 4000 + Math.random() * 2000));
    res = await ask();
  }
  return res;
}

export function refresh(realm: Realm): Promise<boolean> {
  refreshing[realm] ??= whenFree(() => fetch(`${API_URL}${authBase(realm)}/refresh`, {
    method: "POST",
    credentials: "include",
    headers: { "X-Requested-With": "XMLHttpRequest" },
  }))
    .then(async (r) => {
      // 204: nobody is signed in on this browser.
      if (!r.ok || r.status === 204) {
        tokens[realm] = null;
        return false;
      }
      tokens[realm] = (await r.json()).accessToken;
      return true;
    })
    .catch(() => false)
    .finally(() => {
      delete refreshing[realm];
    });
  return refreshing[realm]!;
}

export interface RequestOptions {
  realm?: Realm;
  body?: unknown;
  idempotencyKey?: string;
  signal?: AbortSignal;
}

async function send(method: string, path: string, opts: RequestOptions): Promise<Response> {
  return method === "GET" ? whenFree(() => sendOnce(method, path, opts)) : sendOnce(method, path, opts);
}

async function sendOnce(method: string, path: string, opts: RequestOptions): Promise<Response> {
  const realm = opts.realm ?? "user";
  const headers: Record<string, string> = { "X-Requested-With": "XMLHttpRequest", Accept: "application/json, application/pdf, image/*" };
  if (opts.body !== undefined && !(opts.body instanceof FormData)) headers["Content-Type"] = "application/json";
  if (tokens[realm]) headers.Authorization = `Bearer ${tokens[realm]}`;
  if (opts.idempotencyKey) headers["Idempotency-Key"] = opts.idempotencyKey;
  return fetch(`${API_URL}${path}`, {
    method,
    headers,
    credentials: "include",
    body: opts.body === undefined ? undefined : opts.body instanceof FormData ? opts.body : JSON.stringify(opts.body),
    signal: opts.signal,
  });
}

export async function api<T = unknown>(method: string, path: string, opts: RequestOptions = {}): Promise<T> {
  const realm = opts.realm ?? "user";
  let res: Response;
  try {
    res = await send(method, path, opts);
    if (res.status === 401 && !path.startsWith(authBase(realm)) && (await refresh(realm))) {
      res = await send(method, path, opts);
    }
  } catch (e) {
    if ((e as Error).name === "AbortError") throw e;
    throw new ApiError(0, "NETWORK", "Cannot reach InventryPro. Check your internet connection; nothing was saved.");
  }
  if (res.status === 401 && !path.startsWith(authBase(realm))) {
    tokens[realm] = null;
    listeners.forEach((l) => l(realm));
  }
  const text = await res.text();
  const data = text ? JSON.parse(text) : undefined;
  if (!res.ok) {
    throw new ApiError(res.status, data?.code ?? "ERROR", data?.message ?? "Something went wrong. Try again.", data?.fields ?? {}, data?.details ?? {});
  }
  return data as T;
}

/** A file from the API (a PDF, an image), with the same sign-in and refresh as JSON calls. */
export async function apiFile(method: string, path: string, opts: RequestOptions = {}): Promise<{ blob: Blob; filename: string | null }> {
  const realm = opts.realm ?? "user";
  let res: Response;
  try {
    res = await send(method, path, opts);
    if (res.status === 401 && (await refresh(realm))) res = await send(method, path, opts);
  } catch (e) {
    if ((e as Error).name === "AbortError") throw e;
    throw new ApiError(0, "NETWORK", "Cannot reach InventryPro. Check your internet connection.");
  }
  if (!res.ok) {
    const text = await res.text();
    const data = text && text.startsWith("{") ? JSON.parse(text) : undefined;
    throw new ApiError(res.status, data?.code ?? "ERROR", data?.message ?? "The document could not be produced. Try again.", data?.fields ?? {}, data?.details ?? {});
  }
  const cd = res.headers.get("Content-Disposition") ?? "";
  const name = /filename\*?=(?:UTF-8'')?"?([^";]+)"?/i.exec(cd)?.[1] ?? null;
  return { blob: await res.blob(), filename: name ? decodeURIComponent(name) : null };
}

/** Sends a file as multipart form data (uploads). */
export async function upload<T>(path: string, file: File, field = "file", realm: Realm = "user", more: Record<string, string> = {}): Promise<T> {
  const doSend = () => {
    const form = new FormData();
    form.append(field, file);
    for (const [k, v] of Object.entries(more)) form.append(k, v);
    const headers: Record<string, string> = { "X-Requested-With": "XMLHttpRequest", Accept: "application/json" };
    if (tokens[realm]) headers.Authorization = `Bearer ${tokens[realm]}`;
    return fetch(`${API_URL}${path}`, { method: "POST", headers, credentials: "include", body: form });
  };
  let res: Response;
  try {
    res = await doSend();
    if (res.status === 401 && (await refresh(realm))) res = await doSend();
  } catch {
    throw new ApiError(0, "NETWORK", "Cannot reach InventryPro. Check your internet connection; nothing was saved.");
  }
  const text = await res.text();
  const data = text ? JSON.parse(text) : undefined;
  if (!res.ok) throw new ApiError(res.status, data?.code ?? "ERROR", data?.message ?? "The upload failed. Try again.", data?.fields ?? {}, data?.details ?? {});
  return data as T;
}

export const get = <T,>(path: string, realm: Realm = "user") => api<T>("GET", path, { realm });
export const post = <T,>(path: string, body?: unknown, realm: Realm = "user") => api<T>("POST", path, { realm, body });
export const put = <T,>(path: string, body?: unknown, realm: Realm = "user") => api<T>("PUT", path, { realm, body });

export function errorMessage(e: unknown) {
  return e instanceof ApiError ? e.message : "Something went wrong. Try again.";
}
