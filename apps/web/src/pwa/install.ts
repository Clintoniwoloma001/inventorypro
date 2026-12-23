import { useSyncExternalStore } from "react";

/** The browser's deferred install prompt (Chromium browsers). Not part of the standard DOM typings. */
export interface BeforeInstallPromptEvent extends Event {
  prompt: () => Promise<void>;
  userChoice: Promise<{ outcome: "accepted" | "dismissed" }>;
}

export type InstallMode = "installed" | "prompt" | "ios" | "unsupported";

let deferred: BeforeInstallPromptEvent | null = null;
let installed = false;
const subs = new Set<() => void>();
const notify = () => subs.forEach((s) => s());

export function isStandalone(): boolean {
  if (typeof window === "undefined") return false;
  const nav = navigator as Navigator & { standalone?: boolean };
  return window.matchMedia?.("(display-mode: standalone)").matches || nav.standalone === true;
}

export function isIos(): boolean {
  const ua = navigator.userAgent;
  const iPadOs = navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1;
  return /iPad|iPhone|iPod/.test(ua) || iPadOs;
}

/** Registered once at start-up, before React renders, so the early beforeinstallprompt event is not missed. */
export function listenForInstall() {
  window.addEventListener("beforeinstallprompt", (e) => {
    e.preventDefault();
    deferred = e as BeforeInstallPromptEvent;
    notify();
  });
  window.addEventListener("appinstalled", () => {
    installed = true;
    deferred = null;
    notify();
  });
  window.matchMedia?.("(display-mode: standalone)").addEventListener?.("change", notify);
}

export function installMode(): InstallMode {
  if (installed || isStandalone()) return "installed";
  if (deferred) return "prompt";
  if (isIos()) return "ios";
  return "unsupported";
}

/** The page now belongs to the other app: an offer kept from before would install the wrong one. The browser makes a new one. */
export function forgetInstallOffer() {
  deferred = null;
  installed = false;
  notify();
}

/** Shows the browser's own install dialog. Returns true when the person accepted. */
export async function promptInstall(): Promise<boolean> {
  if (!deferred) return false;
  const e = deferred;
  deferred = null;
  notify();
  await e.prompt();
  const choice = await e.userChoice;
  if (choice.outcome === "accepted") installed = true;
  notify();
  return choice.outcome === "accepted";
}

export function useInstallMode(): InstallMode {
  return useSyncExternalStore(
    (cb) => {
      subs.add(cb);
      return () => subs.delete(cb);
    },
    installMode,
    () => "unsupported",
  );
}

/** Test helper: resets module state. */
export function __resetInstallState(event: BeforeInstallPromptEvent | null = null, isInstalled = false) {
  deferred = event;
  installed = isInstalled;
  notify();
}
