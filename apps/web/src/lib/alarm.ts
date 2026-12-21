/**
 * In-app alarm: synthesised sounds (no audio files) that repeat at intervals until someone acknowledges the alert.
 * Critical alerts sound a siren every 10 seconds, warnings a double beep every 30 seconds; other notifications chime
 * once. Settings are per device and kept in localStorage.
 */

export interface AlarmSettings {
  sound: boolean;
  volume: number; // 0..1
  repeat: boolean; // keep ringing until acknowledged
  level: "all" | "warning" | "critical"; // the least severe notification that makes a sound
}

export interface AlarmItem {
  id: number;
  severity: string;
  title: string;
  body?: string;
  link?: string | null;
}

const KEY = "inventrypro.alarm";
const DEFAULTS: AlarmSettings = { sound: true, volume: 0.8, repeat: true, level: "all" };
const REPEAT_MS: Record<string, number> = { CRITICAL: 10_000, WARNING: 30_000 };

export const rank = (s: string) => (s === "CRITICAL" || s === "ERROR" ? 3 : s === "WARNING" ? 2 : 1);
const norm = (s: string) => (s === "ERROR" ? "CRITICAL" : s);

export function loadAlarmSettings(): AlarmSettings {
  try {
    return { ...DEFAULTS, ...(JSON.parse(localStorage.getItem(KEY) ?? "{}") as Partial<AlarmSettings>) };
  } catch {
    return DEFAULTS;
  }
}

export function saveAlarmSettings(s: AlarmSettings) {
  localStorage.setItem(KEY, JSON.stringify(s));
  emit();
}

function audible(severity: string, s: AlarmSettings) {
  const min = s.level === "critical" ? 3 : s.level === "warning" ? 2 : 1;
  return s.sound && rank(severity) >= min;
}

// ------------------------------------------------------------------ sound

type Ctx = AudioContext;
let ctx: Ctx | null = null;

function audio(): Ctx | null {
  const w = window as unknown as { AudioContext?: typeof AudioContext; webkitAudioContext?: typeof AudioContext };
  const AC = w.AudioContext ?? w.webkitAudioContext;
  if (!AC) return null;
  if (!ctx) ctx = new AC();
  return ctx;
}

/** Browsers only allow sound after the person has interacted with the page; call on the first tap or key press. */
export function unlockAudio() {
  const c = audio();
  if (c && c.state === "suspended") c.resume().catch(() => {});
}

export function installAudioUnlock() {
  const unlock = () => {
    unlockAudio();
    if (ctx?.state === "running") {
      window.removeEventListener("pointerdown", unlock);
      window.removeEventListener("keydown", unlock);
    }
  };
  window.addEventListener("pointerdown", unlock);
  window.addEventListener("keydown", unlock);
}

function tone(c: Ctx, freq: number, at: number, dur: number, volume: number, type: OscillatorType) {
  const o = c.createOscillator();
  const g = c.createGain();
  o.type = type;
  o.frequency.setValueAtTime(freq, at);
  g.gain.setValueAtTime(0.0001, at);
  g.gain.exponentialRampToValueAtTime(Math.max(0.0002, volume), at + 0.012);
  g.gain.setValueAtTime(Math.max(0.0002, volume), at + dur - 0.03);
  g.gain.exponentialRampToValueAtTime(0.0001, at + dur);
  o.connect(g).connect(c.destination);
  o.start(at);
  o.stop(at + dur + 0.02);
}

/** Plays the pattern for a severity once. Returns false when sound is not available yet. */
export function playPattern(severity: string, volume = loadAlarmSettings().volume) {
  const c = audio();
  if (!c) return false;
  if (c.state === "suspended") c.resume().catch(() => {});
  const t = c.currentTime + 0.03;
  const v = Math.min(1, Math.max(0, volume)) * 0.35;
  const s = norm(severity);
  if (s === "CRITICAL") {
    // Two bursts of a two-tone siren.
    for (let burst = 0; burst < 2; burst++) {
      for (let i = 0; i < 4; i++) {
        const at = t + burst * 1.5 + i * 0.3;
        tone(c, 988, at, 0.15, v, "square");
        tone(c, 1319, at + 0.15, 0.15, v, "square");
      }
    }
  } else if (s === "WARNING") {
    for (let i = 0; i < 2; i++) {
      tone(c, 880, t + i * 0.55, 0.18, v, "triangle");
      tone(c, 880, t + i * 0.55 + 0.26, 0.18, v, "triangle");
    }
  } else {
    tone(c, 660, t, 0.16, v * 0.8, "sine");
    tone(c, 990, t + 0.17, 0.22, v * 0.8, "sine");
  }
  return c.state === "running";
}

function vibrate(severity: string) {
  // Browsers refuse (and log) vibration before the person has tapped the page.
  if ((navigator as Navigator & { userActivation?: { hasBeenActive: boolean } }).userActivation?.hasBeenActive === false) return;
  const s = norm(severity);
  navigator.vibrate?.(s === "CRITICAL" ? [700, 200, 700, 200, 700] : s === "WARNING" ? [350, 150, 350] : [150]);
}

// ------------------------------------------------------------------ active alarms

const active = new Map<number, AlarmItem>();
const heard = new Set<number>();
let lastRing = 0;
let snoozedUntil = 0;
let timer: ReturnType<typeof setInterval> | null = null;
let snapshot: { items: AlarmItem[]; snoozedUntil: number } = { items: [], snoozedUntil: 0 };
const listeners = new Set<() => void>();

function emit() {
  snapshot = { items: [...active.values()].sort((a, b) => rank(b.severity) - rank(a.severity) || b.id - a.id), snoozedUntil };
  listeners.forEach((l) => l());
  flashTitle();
}

export function subscribeAlarms(l: () => void) {
  listeners.add(l);
  return () => listeners.delete(l);
}

export const alarmSnapshot = () => snapshot;

function loudest() {
  return snapshot.items[0]?.severity;
}

function tick() {
  const now = Date.now();
  const top = loudest();
  if (!top) return stop();
  const every = REPEAT_MS[norm(top)];
  if (!every || now < snoozedUntil || now - lastRing < every) return;
  ring(top);
}

function ring(severity: string) {
  const s = loadAlarmSettings();
  if (!audible(severity, s)) return;
  lastRing = Date.now();
  playPattern(severity, s.volume);
  vibrate(severity);
}

function stop() {
  if (timer) clearInterval(timer);
  timer = null;
}

/**
 * New notifications: sounds the most severe one now, and keeps critical and warning ones ringing until acknowledged.
 * {@code force} rings again for an alert already raised (a reminder from the server).
 */
export function raise(items: AlarmItem[], force = false) {
  const s = loadAlarmSettings();
  const fresh = items.filter((i) => force || !heard.has(i.id));
  if (fresh.length === 0) return;
  fresh.forEach((i) => heard.add(i.id));
  for (const i of fresh) {
    if (s.repeat && REPEAT_MS[norm(i.severity)] && audible(i.severity, s)) active.set(i.id, i);
  }
  const top = fresh.reduce((a, b) => (rank(b.severity) > rank(a.severity) ? b : a));
  if (Date.now() >= snoozedUntil || force) ring(top.severity);
  emit();
  if (active.size > 0 && !timer) timer = setInterval(tick, 1000);
}

/** Stops the alarm for these notifications (all when omitted). */
export function acknowledge(ids?: number[]) {
  const before = active.size;
  if (!ids) active.clear();
  else ids.forEach((id) => active.delete(id));
  if (active.size === before && before > 0) return;
  if (before === 0 && snapshot.items.length === 0) return;
  if (active.size === 0) {
    snoozedUntil = 0;
    stop();
  }
  emit();
}

/** Quiet for a while without acknowledging; the alert stays on screen and rings again afterwards. */
export function snooze(minutes: number) {
  snoozedUntil = Date.now() + minutes * 60_000;
  emit();
}

/** For tests. */
export function resetAlarms() {
  active.clear();
  heard.clear();
  lastRing = 0;
  snoozedUntil = 0;
  stop();
  emit();
}

// ------------------------------------------------------------------ tab title while ringing in the background

let baseTitle: string | null = null;
let flasher: ReturnType<typeof setInterval> | null = null;

function flashTitle() {
  if (typeof document === "undefined") return;
  const top = snapshot.items[0];
  if (top && !flasher) {
    baseTitle = document.title;
    let on = false;
    flasher = setInterval(() => {
      if (!document.hidden) {
        document.title = baseTitle!;
        return;
      }
      const cur = snapshot.items[0];
      on = !on;
      document.title = on && cur ? `${rank(cur.severity) === 3 ? "🚨" : "⚠️"} ${cur.title}` : baseTitle!;
    }, 1000);
  } else if (!top && flasher) {
    clearInterval(flasher);
    flasher = null;
    if (baseTitle) document.title = baseTitle;
  }
}
