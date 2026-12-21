/** What the server sends in each Web Push message (see PushService on the API). */
export interface PushMessage {
  id: number;
  title: string;
  body: string;
  link: string | null;
  severity: string;
  event: string;
  ring: number;
  rings: number;
  unread?: number;
  ack?: string;
  sentAt: string;
}

/** Fields browsers support that TypeScript's DOM types leave out. */
export type RichNotificationOptions = NotificationOptions & {
  vibrate?: number[];
  renotify?: boolean;
  timestamp?: number;
  actions?: { action: string; title: string }[];
};

export const isAlarm = (severity: string) => severity === "CRITICAL" || severity === "ERROR" || severity === "WARNING";

/** Vibration patterns (ms on, off, on…): a long insistent buzz for critical, a double pulse for warnings. */
export const VIBRATION: Record<string, number[]> = {
  CRITICAL: [700, 200, 700, 200, 700, 200, 1400],
  WARNING: [350, 150, 350],
  DEFAULT: [180],
};

/** Turns a push message into the system notification shown on the phone or desktop. */
export function toNotification(m: PushMessage): { title: string; options: RichNotificationOptions } {
  const critical = m.severity === "CRITICAL" || m.severity === "ERROR";
  const warning = m.severity === "WARNING";
  const alarm = critical || warning;
  const reminder = m.ring > 1 ? ` · reminder ${m.ring - 1} of ${m.rings - 1}` : "";
  return {
    title: `${critical ? "🚨 " : warning ? "⚠️ " : ""}${m.title}${reminder}`,
    options: {
      body: alarm ? `${m.body}\nKeeps ringing until acknowledged.` : m.body,
      // One notification per alert: a reminder replaces the previous one and, with renotify, rings again.
      tag: m.id ? `n-${m.id}` : `test-${m.sentAt}`,
      renotify: true,
      requireInteraction: alarm,
      silent: false,
      vibrate: critical ? VIBRATION.CRITICAL : warning ? VIBRATION.WARNING : VIBRATION.DEFAULT,
      icon: "/icons/icon-192.png",
      badge: "/icons/favicon-32.png",
      timestamp: Date.parse(m.sentAt) || undefined,
      data: { id: m.id, link: m.link || "/app/notifications", ack: m.ack ?? null, severity: m.severity },
      actions: alarm ? [{ action: "ack", title: "Acknowledge" }, { action: "open", title: "Open" }] : [{ action: "open", title: "Open" }],
    },
  };
}

/** Reads the API origin from the same runtime configuration file the app uses. Empty means same origin. */
export function apiUrlFromConfig(configJs: string) {
  const m = configJs.match(/apiUrl:\s*"([^"]*)"/);
  return (m?.[1] ?? "").replace(/\/+$/, "");
}
