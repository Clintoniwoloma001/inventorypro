import { Workbox } from "workbox-window";
import { announceUpdate } from "./UpdatePrompt";

/** Registers the service worker in production builds and offers updates instead of applying them silently. */
export function registerServiceWorker() {
  if (!("serviceWorker" in navigator) || import.meta.env.DEV) return;
  const wb = new Workbox("/sw.js", { scope: "/" });
  wb.addEventListener("waiting", () => {
    announceUpdate(() => {
      wb.addEventListener("controlling", () => window.location.reload());
      wb.messageSkipWaiting();
    });
  });
  wb.register().catch(() => {
    // The app works without a service worker; it only loses offline start-up and install support.
  });
  // Look for a new version every hour while the app stays open.
  setInterval(() => wb.update().catch(() => {}), 60 * 60 * 1000);
}
