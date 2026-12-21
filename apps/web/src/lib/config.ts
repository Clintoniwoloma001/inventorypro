declare global {
  interface Window {
    __INVENTRYPRO_CONFIG__?: { apiUrl?: string };
  }
}

/** The API origin. Empty means same origin: the web server forwards /api to the backend. */
export const API_URL = (window.__INVENTRYPRO_CONFIG__?.apiUrl ?? "").replace(/\/+$/, "");
