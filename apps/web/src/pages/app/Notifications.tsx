import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { AlertOctagon, AlertTriangle, Bell, BellOff, BellRing, CheckCheck, CheckCircle2, Info, Smartphone, Trash2, Volume2 } from "lucide-react";
import { useEffect, useRef, useState, useSyncExternalStore } from "react";
import { Link, useNavigate } from "react-router-dom";
import { Pager, Tabs, useLifetime, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Empty, PageHeader, Spinner, Toggle } from "../../components/ui";
import * as alarm from "../../lib/alarm";
import { api, errorMessage, get, post } from "../../lib/api";
import { dateTime } from "../../lib/format";
import type { LiveAlert, Notification, Page } from "../../lib/types";
import { disablePush, enablePush, isIos, pushStatus, sendTestAlarm, thisDeviceHash, type PushStatus } from "../../pwa/push";
import { isAlarm, type PushMessage } from "../../pwa/pushMessage";

interface Inbox {
  unread: number;
  page: Page<Notification>;
}

const POLL_MS = 25_000;

export function severityIcon(severity: string, className = "size-4") {
  if (severity === "CRITICAL" || severity === "ERROR") return <AlertOctagon className={clsx(className, "text-danger")} aria-hidden />;
  if (severity === "WARNING") return <AlertTriangle className={clsx(className, "text-gold")} aria-hidden />;
  if (severity === "SUCCESS") return <CheckCircle2 className={clsx(className, "text-emerald")} aria-hidden />;
  return <Info className={clsx(className, "text-navy")} aria-hidden />;
}

function ago(v: string) {
  const s = (Date.now() - new Date(v).getTime()) / 1000;
  if (s < 60) return "just now";
  if (s < 3600) return `${Math.floor(s / 60)} min ago`;
  if (s < 86400) return `${Math.floor(s / 3600)} h ago`;
  return dateTime(v);
}

export function useInbox(size = 10, page = 0) {
  return useQuery({ queryKey: ["notifications", page, size], queryFn: () => get<Inbox>(`/api/notifications?page=${page}&size=${size}`), refetchInterval: POLL_MS });
}

const toAlarm = (n: Pick<Notification, "id" | "severity" | "title" | "body" | "link">): alarm.AlarmItem => ({ id: n.id, severity: n.severity, title: n.title, body: n.body, link: n.link });

export function useLiveAlerts() {
  return useQuery({ queryKey: ["alerts"], queryFn: () => get<LiveAlert[]>("/api/alerts"), refetchInterval: 60_000 });
}

/** The bell in the header: things needing attention now, and the latest notifications. New ones pop up as toasts. */
export function NotificationBell() {
  const [open, setOpen] = useState(false);
  const qc = useQueryClient();
  const toast = useToast();
  const navigate = useNavigate();
  const inbox = useInbox(8);
  const alerts = useLiveAlerts();
  const seen = useRef<number | null>(null);
  const box = useRef<HTMLDivElement>(null);

  // Announce notifications that arrived since the last poll, and sound the alarm for them.
  useEffect(() => {
    const items = inbox.data?.page.items;
    if (!items) return;
    const newest = items[0]?.id ?? 0;
    if (seen.current === null) {
      // On opening the app, alarms from the last day that nobody has acknowledged start ringing again.
      const dayAgo = Date.now() - 86_400_000;
      alarm.raise(items.filter((n) => !n.readAt && isAlarm(n.severity) && Date.parse(n.createdAt) > dayAgo).map(toAlarm));
    } else {
      const fresh = items.filter((n) => n.id > seen.current! && !n.readAt);
      alarm.raise(fresh.map(toAlarm));
      fresh
        .slice(0, 3)
        .reverse()
        .forEach((n) =>
          toast({
            tone: n.severity === "CRITICAL" ? "error" : n.severity === "WARNING" ? "warning" : n.severity === "SUCCESS" ? "success" : "info",
            title: n.title,
            body: n.body,
            action: n.link ? { label: "View", onClick: () => navigate(n.link!) } : undefined,
          }),
        );
    }
    // Acknowledged elsewhere (another device, the inbox page, the system notification): stop ringing here too.
    alarm.acknowledge(items.filter((n) => n.readAt).map((n) => n.id));
    seen.current = Math.max(seen.current ?? 0, newest);
  }, [inbox.data, toast, navigate]);

  // Messages from the service worker: a push arrived, an alarm was acknowledged from the system notification, or
  // the person tapped a notification and the open window should show it.
  useEffect(() => {
    if (!("serviceWorker" in navigator)) return;
    const on = (e: MessageEvent) => {
      const d = e.data as { type?: string; message?: PushMessage; id?: number; link?: string } | null;
      if (d?.type === "inventrypro:push" && d.message) {
        const m = d.message;
        qc.invalidateQueries({ queryKey: ["notifications"] });
        qc.invalidateQueries({ queryKey: ["alerts"] });
        alarm.raise([{ id: m.id, severity: m.severity, title: m.title, body: m.body, link: m.link }], m.ring > 1 || m.id === 0);
      } else if (d?.type === "inventrypro:ack") {
        alarm.acknowledge([d.id ?? 0]);
        qc.invalidateQueries({ queryKey: ["notifications"] });
      } else if (d?.type === "inventrypro:navigate" && typeof d.link === "string" && d.link.startsWith("/") && !d.link.startsWith("//")) {
        navigate(d.link);
      }
    };
    navigator.serviceWorker.addEventListener("message", on);
    return () => navigator.serviceWorker.removeEventListener("message", on);
  }, [qc, navigate]);

  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => box.current && !box.current.contains(e.target as Node) && setOpen(false);
    const esc = (e: KeyboardEvent) => e.key === "Escape" && setOpen(false);
    document.addEventListener("mousedown", close);
    document.addEventListener("keydown", esc);
    return () => {
      document.removeEventListener("mousedown", close);
      document.removeEventListener("keydown", esc);
    };
  }, [open]);

  const read = useMutation({ mutationFn: (id: number) => post(`/api/notifications/${id}/read`), onSuccess: (_, id) => { alarm.acknowledge([id]); qc.invalidateQueries({ queryKey: ["notifications"] }); } });
  const readAll = useMutation({ mutationFn: () => post("/api/notifications/read-all"), onSuccess: () => { alarm.acknowledge(); qc.invalidateQueries({ queryKey: ["notifications"] }); } });

  const unread = inbox.data?.unread ?? 0;

  // The number on the installed app's icon.
  useEffect(() => {
    const nav = navigator as Navigator & { setAppBadge?: (n?: number) => Promise<void>; clearAppBadge?: () => Promise<void> };
    if (!inbox.data) return;
    (unread > 0 ? nav.setAppBadge?.(unread) : nav.clearAppBadge?.())?.catch(() => {});
  }, [unread, inbox.data]);
  const live = alerts.data ?? [];
  const critical = live.filter((a) => a.severity === "CRITICAL").length;
  const badge = unread + critical;

  const go = (link: string | null, id?: number) => {
    if (id) read.mutate(id);
    setOpen(false);
    if (link) navigate(link);
  };

  return (
    <div className="relative" ref={box}>
      <button onClick={() => setOpen((o) => !o)} className="relative rounded-xl p-2.5 text-navy hover:bg-cloud" aria-label={`Notifications${badge ? `, ${badge} new` : ""}`} aria-expanded={open}>
        {badge > 0 ? <BellRing className="size-5" /> : <Bell className="size-5" />}
        {badge > 0 && (
          <span className="num absolute -right-0.5 -top-0.5 flex h-5 min-w-5 items-center justify-center rounded-full bg-danger px-1 text-[11px] font-bold text-white ring-2 ring-white">
            {badge > 99 ? "99+" : badge}
          </span>
        )}
      </button>
      {open && (
        <div className="absolute right-0 z-40 mt-2 w-[min(92vw,400px)] overflow-hidden rounded-2xl border border-line bg-white shadow-2xl">
          {live.length > 0 && (
            <div className="border-b border-line bg-cloud/60 p-3">
              <p className="mb-2 px-1 text-[11px] font-bold uppercase tracking-wider text-slate">Needs attention</p>
              <div className="space-y-1.5">
                {live.map((a) => (
                  <button key={a.key} onClick={() => go(a.link)} className="flex w-full items-start gap-2.5 rounded-xl bg-white p-2.5 text-left ring-1 ring-line hover:ring-emerald/40">
                    <span className="mt-0.5">{severityIcon(a.severity)}</span>
                    <span className="min-w-0"><span className="block text-sm font-semibold text-navy">{a.title}</span><span className="block truncate text-xs text-slate">{a.body}</span></span>
                  </button>
                ))}
              </div>
            </div>
          )}
          <div className="flex items-center justify-between px-4 py-3">
            <p className="font-bold text-navy">Notifications {unread > 0 && <Badge tone="red">{unread} new</Badge>}</p>
            {unread > 0 && <button onClick={() => readAll.mutate()} className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline"><CheckCheck className="size-4" />Mark all read</button>}
          </div>
          <div className="max-h-96 overflow-y-auto border-t border-line">
            {inbox.isLoading ? <Spinner /> : (inbox.data?.page.items.length ?? 0) === 0 ? (
              <p className="px-4 py-8 text-center text-sm text-slate">You are all caught up.</p>
            ) : inbox.data!.page.items.map((n) => (
              <button key={n.id} onClick={() => go(n.link, n.readAt ? undefined : n.id)}
                className={clsx("flex w-full items-start gap-3 border-b border-line/70 px-4 py-3 text-left last:border-0 hover:bg-cloud", !n.readAt && "bg-emerald-50/40")}>
                <span className="mt-0.5">{severityIcon(n.severity)}</span>
                <span className="min-w-0 flex-1">
                  <span className={clsx("block text-sm text-navy", !n.readAt && "font-semibold")}>{n.title}</span>
                  <span className="line-clamp-2 block text-xs text-slate">{n.body}</span>
                  <span className="mt-0.5 block text-[11px] text-slate/80">{ago(n.createdAt)}</span>
                </span>
                {!n.readAt && <span className="mt-1.5 size-2 shrink-0 rounded-full bg-emerald" aria-label="Unread" />}
              </button>
            ))}
          </div>
          <Link to="/app/notifications" onClick={() => setOpen(false)} className="block border-t border-line px-4 py-2.5 text-center text-sm font-semibold text-emerald-600 hover:bg-cloud">
            See all and choose what you are told about
          </Link>
        </div>
      )}
    </div>
  );
}

interface Preference {
  eventType: string;
  label: string;
  inApp: boolean;
  email: boolean;
  push: boolean;
}

export function Notifications() {
  const [tab, setTab] = useState<"inbox" | "alerts" | "settings">("inbox");
  const [page, setPage] = useState(0);
  const lifetime = useLifetime();
  const qc = useQueryClient();
  const navigate = useNavigate();
  const inbox = useInbox(20, page);
  const alerts = useLiveAlerts();
  const prefs = useQuery({ queryKey: ["notification-prefs"], queryFn: () => get<Preference[]>("/api/notifications/preferences"), enabled: tab === "settings" });
  const read = useMutation({ mutationFn: (id: number) => post(`/api/notifications/${id}/read`), onSuccess: (_, id) => { alarm.acknowledge([id]); qc.invalidateQueries({ queryKey: ["notifications"] }); } });
  const readAll = useMutation({ mutationFn: () => post("/api/notifications/read-all"), onSuccess: () => { alarm.acknowledge(); qc.invalidateQueries({ queryKey: ["notifications"] }); } });
  const save = useMutation({
    mutationFn: (p: Preference) => api("PUT", "/api/notifications/preferences", { body: { eventType: p.eventType, inApp: p.inApp, email: p.email, push: p.push } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["notification-prefs"] }),
  });

  return (
    <>
      <PageHeader title="Notifications" description="Alerts about stock, money owed, deliveries and your subscription, and a record of what your team has done."
        actions={tab === "inbox" && (inbox.data?.unread ?? 0) > 0 && <Button variant="secondary" onClick={() => readAll.mutate()} loading={readAll.isPending}><CheckCheck className="size-4" />Mark all read</Button>} />
      <Tabs value={tab} onChange={setTab} tabs={[
        { value: "inbox", label: `Inbox${inbox.data?.unread ? ` (${inbox.data.unread})` : ""}` },
        { value: "alerts", label: `Needs attention${alerts.data?.length ? ` (${alerts.data.length})` : ""}` },
        { value: "settings", label: "Alarms and preferences" },
      ]} />
      {tab === "inbox" && (
        <Card>
          {inbox.isLoading ? <Spinner /> : (inbox.data?.page.items.length ?? 0) === 0 ? <Empty title="No notifications yet">Low stock, overdue invoices, deliveries and payments will appear here.</Empty> : (
            <>
              <ul className="-my-2 divide-y divide-line">
                {inbox.data!.page.items.map((n) => (
                  <li key={n.id} className="flex items-start gap-3 py-3">
                    <span className="mt-0.5">{severityIcon(n.severity, "size-5")}</span>
                    <div className="min-w-0 flex-1">
                      <p className={clsx("text-navy", !n.readAt && "font-semibold")}>{n.title}</p>
                      <p className="text-sm text-slate">{n.body}</p>
                      <p className="mt-0.5 text-xs text-slate/80">{dateTime(n.createdAt)}</p>
                    </div>
                    <div className="flex shrink-0 gap-1">
                      {n.link && <Button size="sm" variant="secondary" onClick={() => { if (!n.readAt) read.mutate(n.id); navigate(n.link!); }}>Open</Button>}
                      {!n.readAt && <Button size="sm" variant="ghost" onClick={() => read.mutate(n.id)}>Mark read</Button>}
                    </div>
                  </li>
                ))}
              </ul>
              <Pager page={page} size={20} total={inbox.data!.page.total} onChange={setPage} />
            </>
          )}
        </Card>
      )}
      {tab === "alerts" && (
        <Card description="Worked out live from your records each time you look. These clear themselves once the situation is dealt with.">
          {alerts.isLoading ? <Spinner /> : (alerts.data?.length ?? 0) === 0 ? <Empty title="Nothing needs attention">Stock levels, invoices, bills and deliveries are all in order.</Empty> : (
            <ul className="space-y-2">
              {alerts.data!.map((a) => (
                <li key={a.key} className="flex items-start gap-3 rounded-xl border border-line p-3.5">
                  <span className="mt-0.5">{severityIcon(a.severity, "size-5")}</span>
                  <div className="min-w-0 flex-1"><p className="font-semibold text-navy">{a.title}</p><p className="text-sm text-slate">{a.body}</p></div>
                  <Button size="sm" variant="secondary" onClick={() => navigate(a.link)}>Review</Button>
                </li>
              ))}
            </ul>
          )}
        </Card>
      )}
      {tab === "settings" && (
        <div className="space-y-6">
          <DeviceAlarms />
          <Card title="What I am told about" description="In app: under the bell. Ring: an alarm on your devices, even when InventryPro is closed. Email: to your sign-in address. Only events your role can act on are listed.">
            {prefs.isLoading ? <Spinner /> : (
              <div className="divide-y divide-line">
                <div className="flex justify-end gap-6 pb-2 text-xs font-semibold uppercase tracking-wide text-slate"><span className="w-11 text-center">In app</span><span className="w-11 text-center">Ring</span><span className="w-11 text-center">Email</span></div>
                {prefs.data?.filter((p) => !(lifetime && /^(SUBSCRIPTION_|PAYMENT_CONFIRMED)/.test(p.eventType))).map((p) => (
                  <div key={p.eventType} className="flex items-center justify-between gap-4 py-3">
                    <span className="font-medium text-navy">{p.label}</span>
                    <div className="flex items-center gap-6">
                      <Switch checked={p.inApp} label={`${p.label} in app`} onChange={(v) => save.mutate({ ...p, inApp: v, push: v ? p.push : false })} />
                      <Switch checked={p.inApp && p.push} label={`${p.label} rings on my devices`} disabled={!p.inApp} onChange={(v) => save.mutate({ ...p, push: v })} />
                      <Switch checked={p.email} label={`${p.label} by email`} onChange={(v) => save.mutate({ ...p, email: v })} />
                    </div>
                  </div>
                ))}
              </div>
            )}
          </Card>
        </div>
      )}
    </>
  );
}

function Switch({ checked, onChange, label, disabled }: { checked: boolean; onChange: (v: boolean) => void; label: string; disabled?: boolean }) {
  return (
    <button type="button" role="switch" aria-checked={checked} aria-label={label} disabled={disabled} onClick={() => onChange(!checked)}
      className={clsx("relative h-6 w-11 shrink-0 rounded-full transition disabled:opacity-40", checked ? "bg-emerald" : "bg-slate/30")}>
      <span className={clsx("absolute top-0.5 size-5 rounded-full bg-white shadow transition-all", checked ? "left-[22px]" : "left-0.5")} />
    </button>
  );
}

// ------------------------------------------------------------------ alarms

/** Full-width alarm across the top of every screen while an alert is ringing. It stays until acknowledged. */
export function AlarmBanner() {
  const snap = useSyncExternalStore(alarm.subscribeAlarms, alarm.alarmSnapshot);
  const qc = useQueryClient();
  const navigate = useNavigate();
  const items = snap.items;
  if (items.length === 0) return null;
  const top = items[0];
  const critical = alarm.rank(top.severity) === 3;
  const snoozed = snap.snoozedUntil > Date.now();
  const ack = (ids: number[]) => {
    alarm.acknowledge(ids);
    Promise.all(ids.filter((id) => id > 0).map((id) => post(`/api/notifications/${id}/read`).catch(() => {}))).then(() => qc.invalidateQueries({ queryKey: ["notifications"] }));
  };
  return (
    <div role="alertdialog" aria-live="assertive" aria-label={critical ? "Alarm" : "Warning"}
      className={clsx("fixed inset-x-3 top-3 z-[60] mx-auto max-w-2xl rounded-2xl p-4 text-white shadow-2xl", critical ? "alarm-pulse bg-danger" : "bg-[#8a5d00]")}>
      <div className="flex items-start gap-3">
        <BellRing className={clsx("mt-0.5 size-6 shrink-0", !snoozed && "animate-bounce")} aria-hidden />
        <div className="min-w-0 flex-1">
          <p className="text-[11px] font-bold uppercase tracking-wider text-white/80">
            {critical ? "Alarm" : "Warning"}{items.length > 1 ? ` · ${items.length} alerts ringing` : ""}{snoozed ? " · silenced for now" : ""}
          </p>
          <p className="font-bold">{top.title}</p>
          {top.body && <p className="line-clamp-2 text-sm text-white/90">{top.body}</p>}
        </div>
      </div>
      <div className="mt-3 flex flex-wrap justify-end gap-2">
        {!snoozed && <button onClick={() => alarm.snooze(5)} className="rounded-lg px-3 py-1.5 text-sm font-semibold text-white/90 hover:bg-white/15">Silence 5 min</button>}
        {top.link && <button onClick={() => { ack([top.id]); navigate(top.link!); }} className="rounded-lg bg-white/15 px-3 py-1.5 text-sm font-semibold hover:bg-white/25">View</button>}
        <button onClick={() => ack(items.map((i) => i.id))} className="rounded-lg bg-white px-3.5 py-1.5 text-sm font-bold text-navy hover:bg-cloud">
          Acknowledge{items.length > 1 ? " all" : ""}
        </button>
      </div>
    </div>
  );
}

const NUDGE_KEY = "inventrypro.alarm.nudge";

/** Asks once per device to turn alarms on, so alerts ring even when the app is closed. */
export function AlarmNudge() {
  const toast = useToast();
  const [status, setStatus] = useState<PushStatus | null>(null);
  const [hidden, setHidden] = useState(() => localStorage.getItem(NUDGE_KEY) === "dismissed");
  const [busy, setBusy] = useState(false);
  useEffect(() => {
    if (!hidden) pushStatus().then(setStatus).catch(() => setStatus("unavailable"));
  }, [hidden]);
  const dismiss = () => {
    localStorage.setItem(NUDGE_KEY, "dismissed");
    setHidden(true);
  };
  if (hidden || (status !== "off" && status !== "needs-install") || (status === "off" && Notification.permission === "granted")) return null;
  const turnOn = async () => {
    alarm.unlockAudio();
    setBusy(true);
    try {
      const s = await enablePush();
      setStatus(s);
      if (s === "on") {
        toast({ tone: "success", title: "Alarms are on for this device", body: "Alerts will ring here even when InventryPro is closed." });
        dismiss();
      } else toast({ tone: "warning", title: "Alarms are not on", body: statusText(s) });
    } catch (e) {
      toast({ tone: "error", title: "Could not turn on alarms", body: errorMessage(e) });
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="mb-6 flex flex-wrap items-center gap-4 rounded-2xl border border-emerald/30 bg-emerald-50/60 p-4">
      <BellRing className="size-6 shrink-0 text-emerald-600" aria-hidden />
      <div className="min-w-0 flex-1 text-sm">
        <p className="font-semibold text-navy">Get alarms on this device</p>
        <p className="text-slate">
          {status === "needs-install"
            ? "On iPhone and iPad, alarms work in the installed app: tap Share, then Add to Home Screen, open InventryPro from there and turn alarms on."
            : "Out-of-stock, overdue and other urgent alerts will ring like a phone notification, even when InventryPro is closed, and keep ringing until someone acknowledges them."}
        </p>
      </div>
      <div className="flex gap-2">
        <Button variant="ghost" size="sm" onClick={dismiss}>Not now</Button>
        {status === "off" && <Button size="sm" loading={busy} onClick={turnOn}><BellRing className="size-4" />Turn on alarms</Button>}
      </div>
    </div>
  );
}

function statusText(s: PushStatus) {
  switch (s) {
    case "on": return "This device rings for your alerts, even when InventryPro is closed.";
    case "off": return "This device does not ring yet. Turn alarms on and allow notifications when your browser asks.";
    case "denied": return "Notifications are blocked for InventryPro in this browser. Allow them in the browser's site settings (the icon left of the address), then turn alarms on again.";
    case "needs-install": return "On iPhone and iPad, add InventryPro to the Home Screen (Share, then Add to Home Screen), open it from there and turn alarms on.";
    case "unsupported": return "This browser cannot receive alarms when InventryPro is closed. Alerts still ring while it is open. Chrome, Edge, Firefox and Safari 16.4+ support them.";
    default: return "The background service is not running. Reload the page and try again. In development builds it is switched off.";
  }
}

interface Device { id: number; endpointHash: string; deviceLabel: string | null; service: string; createdAt: string; lastSuccessAt: string | null; failureCount: number; lastError: string | null }

function DeviceAlarms() {
  const toast = useToast();
  const [status, setStatus] = useState<PushStatus | null>(null);
  const [busy, setBusy] = useState(false);
  const [mine, setMine] = useState<string | null>(null);
  const [settings, setSettings] = useState(alarm.loadAlarmSettings);
  const devices = useQuery({ queryKey: ["push-devices"], queryFn: () => get<Device[]>("/api/notifications/push/devices") });
  const refresh = async () => {
    setStatus(await pushStatus().catch(() => "unavailable" as const));
    setMine(await thisDeviceHash().catch(() => null));
    devices.refetch();
  };
  useEffect(() => {
    pushStatus().then(setStatus).catch(() => setStatus("unavailable"));
    thisDeviceHash().then(setMine).catch(() => setMine(null));
  }, []);
  const update = (patch: Partial<alarm.AlarmSettings>) => {
    const next = { ...settings, ...patch };
    setSettings(next);
    alarm.saveAlarmSettings(next);
  };
  const run = async (fn: () => Promise<unknown>) => {
    alarm.unlockAudio();
    setBusy(true);
    try {
      await fn();
    } catch (e) {
      toast({ tone: "error", title: "That did not work", body: errorMessage(e) });
    } finally {
      setBusy(false);
      refresh();
    }
  };
  const on = status === "on";
  return (
    <Card title="Alarms on this device" description="Alerts ring like phone notifications on every device where you turn this on, including the installed app, even when InventryPro is closed. Critical alerts ring again every 5 minutes (up to 30 minutes) and warnings every 15 minutes, until someone acknowledges them.">
      <div className="flex flex-wrap items-center gap-3 rounded-xl bg-cloud/70 p-4">
        {on ? <BellRing className="size-6 text-emerald-600" aria-hidden /> : <BellOff className="size-6 text-slate" aria-hidden />}
        <div className="min-w-0 flex-1">
          <p className="font-semibold text-navy">{status === null ? "Checking…" : on ? "On for this device" : "Off for this device"}</p>
          {status && <p className="text-sm text-slate">{statusText(status)}</p>}
        </div>
        <div className="flex flex-wrap gap-2">
          {on ? (
            <>
              <Button variant="secondary" loading={busy} onClick={() => run(async () => { const r = await sendTestAlarm(); toast({ tone: "success", title: "Test alarm sent", body: `Delivered to ${r.delivered} of ${r.devices} device(s). It should ring within a few seconds.` }); })}>
                <Volume2 className="size-4" />Send a test alarm
              </Button>
              <Button variant="ghost" disabled={busy} onClick={() => run(disablePush)}>Turn off</Button>
            </>
          ) : (status === "off" || status === "denied") && (
            <Button loading={busy} onClick={() => run(async () => { const s = await enablePush(); if (s !== "on") toast({ tone: "warning", title: "Alarms are not on", body: statusText(s) }); })}>
              <BellRing className="size-4" />Turn on alarms
            </Button>
          )}
        </div>
      </div>
      {status === "needs-install" && isIos() && <div className="mt-3"><Alert tone="info" title="Install first">Apple only delivers alarms to the installed app.</Alert></div>}

      <div className="mt-5 grid gap-5 md:grid-cols-2">
        <div className="space-y-4">
          <p className="text-xs font-bold uppercase tracking-wider text-slate">Sound while InventryPro is open</p>
          <Toggle checked={settings.sound} onChange={(v) => update({ sound: v })} label="Alarm sound" description="A siren for critical alerts, a double beep for warnings, a chime for the rest." />
          <Toggle checked={settings.repeat} onChange={(v) => update({ repeat: v })} label="Keep ringing until acknowledged" description="Critical: every 10 seconds. Warnings: every 30 seconds." />
          <label className="block text-sm">
            <span className="font-medium text-navy">Ring for</span>
            <select className="input mt-1" value={settings.level} onChange={(e) => update({ level: e.target.value as alarm.AlarmSettings["level"] })}>
              <option value="all">Every notification</option>
              <option value="warning">Warnings and critical alerts</option>
              <option value="critical">Critical alerts only</option>
            </select>
          </label>
          <label className="block text-sm">
            <span className="font-medium text-navy">Volume</span>
            <input type="range" min={0.1} max={1} step={0.05} value={settings.volume} onChange={(e) => update({ volume: Number(e.target.value) })} className="mt-2 w-full accent-emerald" />
          </label>
          <div className="flex flex-wrap gap-2">
            <Button size="sm" variant="secondary" onClick={() => { alarm.unlockAudio(); alarm.playPattern("CRITICAL", settings.volume); }}>Play critical</Button>
            <Button size="sm" variant="secondary" onClick={() => { alarm.unlockAudio(); alarm.playPattern("WARNING", settings.volume); }}>Play warning</Button>
            <Button size="sm" variant="secondary" onClick={() => { alarm.unlockAudio(); alarm.playPattern("INFO", settings.volume); }}>Play chime</Button>
          </div>
        </div>
        <div>
          <p className="mb-3 text-xs font-bold uppercase tracking-wider text-slate">Your devices that ring</p>
          {devices.isLoading ? <Spinner /> : (devices.data?.length ?? 0) === 0 ? <p className="text-sm text-slate">None yet.</p> : (
            <ul className="divide-y divide-line rounded-xl border border-line">
              {devices.data!.map((d) => (
                <li key={d.id} className="flex items-center gap-3 px-3 py-2.5 text-sm">
                  <Smartphone className="size-4 shrink-0 text-slate" aria-hidden />
                  <span className="min-w-0 flex-1">
                    <span className="block font-medium text-navy">{d.deviceLabel ?? d.service}{d.endpointHash === mine && <Badge tone="green">This device</Badge>}</span>
                    <span className="block text-xs text-slate">
                      {d.service} · added {dateTime(d.createdAt)}{d.lastSuccessAt ? ` · last rang ${dateTime(d.lastSuccessAt)}` : ""}
                      {d.failureCount > 0 && <span className="text-danger"> · {d.failureCount} failed{d.lastError ? `: ${d.lastError}` : ""}</span>}
                    </span>
                  </span>
                  <button onClick={() => run(async () => { await api("DELETE", `/api/notifications/push/devices/${d.id}`); })} className="rounded p-1.5 text-slate hover:text-danger" aria-label={`Stop ${d.deviceLabel ?? "this device"} ringing`}>
                    <Trash2 className="size-4" />
                  </button>
                </li>
              ))}
            </ul>
          )}
        </div>
      </div>
    </Card>
  );
}
