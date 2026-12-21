/// <reference lib="webworker" />
import { cleanupOutdatedCaches, precacheAndRoute, matchPrecache } from "workbox-precaching";
import { registerRoute, NavigationRoute } from "workbox-routing";
import { NetworkOnly } from "workbox-strategies";
import { apiUrlFromConfig, toNotification, type PushMessage } from "./pwa/pushMessage";

declare const self: ServiceWorkerGlobalScope & { __WB_MANIFEST: Array<string | { url: string; revision: string | null }> };

// Static, versioned build files only: scripts, styles, fonts, icons and the offline page.
precacheAndRoute(self.__WB_MANIFEST);
cleanupOutdatedCaches();

// Pages always come from the network so that what a person sees reflects the live system. When there is no network,
// the offline page explains that nothing can be recorded.
registerRoute(
  new NavigationRoute(async (options) => {
    try {
      return await new NetworkOnly().handle(options);
    } catch {
      return (await matchPrecache("/offline.html")) ?? Response.error();
    }
  }, { denylist: [/^\/api\//] }),
);

// API calls are deliberately not routed: the service worker never stores business data, so nothing from one
// business can be served to another person using the same device.

self.addEventListener("message", (event) => {
  if (event.data?.type === "SKIP_WAITING") self.skipWaiting();
});

// ------------------------------------------------------------------ alarm notifications (Web Push)
// Pushes arrive even when no InventryPro window is open, including the installed app. Each one is shown as a system
// notification (sound, vibration, lock screen). Critical and warning alerts stay on screen and the server rings them
// again until someone taps Acknowledge or opens them.

let apiBase: string | null = null;
async function api(path: string) {
  if (apiBase === null) {
    try {
      apiBase = apiUrlFromConfig(await (await fetch("/config.js", { cache: "no-store" })).text());
    } catch {
      apiBase = "";
    }
  }
  return apiBase + path;
}

async function windows() {
  return (await self.clients.matchAll({ type: "window", includeUncontrolled: true })) as WindowClient[];
}

self.addEventListener("push", (event) => {
  let msg: PushMessage;
  try {
    msg = event.data?.json() as PushMessage;
  } catch {
    msg = { id: 0, title: "InventryPro", body: event.data?.text() ?? "You have a new notification.", link: "/app/notifications", severity: "INFO", event: "UNKNOWN", ring: 1, rings: 1, sentAt: new Date().toISOString() };
  }
  const { title, options } = toNotification(msg);
  event.waitUntil(
    (async () => {
      await self.registration.showNotification(title, options);
      const nav = self.navigator as WorkerNavigator & { setAppBadge?: (n?: number) => Promise<void>; clearAppBadge?: () => Promise<void> };
      if (typeof msg.unread === "number") await (msg.unread > 0 ? nav.setAppBadge?.(msg.unread) : nav.clearAppBadge?.())?.catch(() => {});
      // An open window also sounds its own alarm and refreshes the bell at once.
      for (const c of await windows()) c.postMessage({ type: "inventrypro:push", message: msg });
    })(),
  );
});

self.addEventListener("notificationclick", (event) => {
  const data = (event.notification.data ?? {}) as { id?: number; link?: string; ack?: string | null };
  event.notification.close();
  event.waitUntil(
    (async () => {
      // Tapping the alert or Acknowledge counts as acknowledging it: the server stops ringing it on every device.
      if (data.ack) {
        await fetch(await api("/api/public/push/ack"), { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify({ token: data.ack }) }).catch(() => {});
      }
      const open = await windows();
      for (const c of open) c.postMessage({ type: "inventrypro:ack", id: data.id ?? 0 });
      if (event.action === "ack") return;
      const link = data.link || "/app/notifications";
      const client = open.find((c) => new URL(c.url).origin === self.location.origin);
      if (client) {
        await client.focus().catch(() => {});
        client.postMessage({ type: "inventrypro:navigate", link });
      } else {
        await self.clients.openWindow(new URL(link, self.location.origin).href);
      }
    })(),
  );
});

// Browsers occasionally replace a subscription. Tell the server, using the old address as proof it is the same device.
self.addEventListener("pushsubscriptionchange", (event) => {
  const e = event as Event & { oldSubscription?: PushSubscription | null; newSubscription?: PushSubscription | null; waitUntil(p: Promise<unknown>): void };
  e.waitUntil(
    (async () => {
      const old = e.oldSubscription;
      const key = old?.options.applicationServerKey;
      if (!old || !key) return;
      const next = e.newSubscription ?? (await self.registration.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: key }));
      const j = next.toJSON();
      await fetch(await api("/api/public/push/renew"), {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ oldEndpoint: old.endpoint, endpoint: j.endpoint, keys: j.keys }),
      }).catch(() => {});
    })(),
  );
});
