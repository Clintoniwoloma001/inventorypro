import { get, post } from "../lib/api";

/**
 * Alarm notifications on this device through Web Push: they ring like any phone notification, including when
 * InventryPro is closed or installed as an app. iPhone and iPad only allow this for the installed app.
 */

export type PushStatus =
  | "unsupported" // this browser cannot receive push
  | "needs-install" // iPhone/iPad: add to Home Screen first
  | "denied" // notifications blocked in browser settings
  | "off" // allowed or not yet asked, but this device is not registered
  | "on"
  | "unavailable"; // switched off on the server, or the service worker is not running

interface PushConfig {
  enabled: boolean;
  publicKey: string;
}

export function isIos() {
  return /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
}

export function isInstalled() {
  return window.matchMedia?.("(display-mode: standalone)").matches || (navigator as Navigator & { standalone?: boolean }).standalone === true;
}

export function pushSupported() {
  return "serviceWorker" in navigator && "PushManager" in window && "Notification" in window;
}

async function registration(timeoutMs: number): Promise<ServiceWorkerRegistration | null> {
  if (!("serviceWorker" in navigator)) return null;
  return Promise.race([navigator.serviceWorker.ready, new Promise<null>((r) => setTimeout(() => r(null), timeoutMs))]);
}

function keyBytes(b64: string) {
  const s = b64.replace(/-/g, "+").replace(/_/g, "/");
  const raw = atob(s + "=".repeat((4 - (s.length % 4)) % 4));
  return Uint8Array.from(raw, (c) => c.charCodeAt(0));
}

function sameKey(sub: PushSubscription, b64: string) {
  const k = sub.options.applicationServerKey;
  if (!k) return false;
  const a = new Uint8Array(k);
  const b = keyBytes(b64);
  return a.length === b.length && a.every((v, i) => v === b[i]);
}

export function deviceLabel() {
  const ua = navigator.userAgent;
  const browser = /Edg\//.test(ua) ? "Edge" : /OPR\//.test(ua) ? "Opera" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "Browser";
  const os = /Android/.test(ua) ? "Android" : isIos() ? (/iPad/.test(ua) ? "iPad" : "iPhone") : /Windows/.test(ua) ? "Windows" : /Mac OS X/.test(ua) ? "Mac" : /Linux/.test(ua) ? "Linux" : "device";
  return `${isInstalled() ? "Installed app" : browser} on ${os}`.slice(0, 120);
}

export async function pushStatus(): Promise<PushStatus> {
  if (!pushSupported()) return isIos() && !isInstalled() ? "needs-install" : "unsupported";
  if (Notification.permission === "denied") return "denied";
  const reg = await registration(1500);
  if (!reg) return "unavailable";
  const sub = await reg.pushManager.getSubscription();
  return sub && Notification.permission === "granted" ? "on" : "off";
}

async function subscribeAndRegister(timeoutMs: number): Promise<PushStatus> {
  const cfg = await get<PushConfig>("/api/notifications/push/key");
  if (!cfg.enabled || !cfg.publicKey) return "unavailable";
  const reg = await registration(timeoutMs);
  if (!reg) return "unavailable";
  let sub = await reg.pushManager.getSubscription();
  if (sub && !sameKey(sub, cfg.publicKey)) {
    await sub.unsubscribe();
    sub = null;
  }
  sub ??= await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: keyBytes(cfg.publicKey) });
  const j = sub.toJSON();
  await post("/api/notifications/push/subscriptions", { endpoint: j.endpoint, keys: j.keys, deviceLabel: deviceLabel() });
  return "on";
}

/** Asks for permission (must run from a tap or click) and registers this device. */
export async function enablePush(): Promise<PushStatus> {
  if (!pushSupported()) return isIos() && !isInstalled() ? "needs-install" : "unsupported";
  const permission = await Notification.requestPermission();
  if (permission === "denied") return "denied";
  if (permission !== "granted") return "off";
  return subscribeAndRegister(10_000);
}

/** After signing in: if this device already allows notifications, make sure it rings for the person now signed in. */
export async function syncPush(userId?: number) {
  if (userId != null) await adoptDevice(userId);
  if (!pushSupported() || Notification.permission !== "granted") return;
  await subscribeAndRegister(5_000).catch(() => {});
}

const DEVICE_USER = "inventrypro.device.user";

/** When someone else signs in on this device, the previous person's alerts are taken off the screen and the icon badge. */
async function adoptDevice(userId: number) {
  const last = localStorage.getItem(DEVICE_USER);
  localStorage.setItem(DEVICE_USER, String(userId));
  if (last !== null && last !== String(userId)) await clearDeviceAlerts();
}

/** Closes every InventryPro notification still showing on this device and clears the app icon's count. */
export async function clearDeviceAlerts() {
  if ("clearAppBadge" in navigator) await navigator.clearAppBadge().catch(() => {});
  const reg = await registration(1500);
  const shown = await reg?.getNotifications().catch(() => []);
  shown?.forEach((n) => n.close());
}

/** Stops this device ringing. Used by the switch, and on sign-out so a shared device does not ring for the last person. */
export async function disablePush() {
  if (!pushSupported()) return;
  const reg = await registration(1500);
  const sub = await reg?.pushManager.getSubscription();
  if (!sub) return;
  await post("/api/notifications/push/unsubscribe", { endpoint: sub.endpoint }).catch(() => {});
  await sub.unsubscribe().catch(() => {});
}

/** Signing out: the device stops ringing and nothing of this person's is left on its screen. */
export async function signOutDevice() {
  await disablePush().catch(() => {});
  await clearDeviceAlerts().catch(() => {});
  localStorage.removeItem(DEVICE_USER);
}

export async function thisDeviceHash() {
  const reg = await registration(1500);
  const sub = await reg?.pushManager.getSubscription();
  if (!sub || !crypto.subtle) return null;
  const d = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(sub.endpoint));
  return [...new Uint8Array(d)].map((b) => b.toString(16).padStart(2, "0")).join("");
}

export function sendTestAlarm() {
  return post<{ devices: number; delivered: number }>("/api/notifications/push/test");
}
