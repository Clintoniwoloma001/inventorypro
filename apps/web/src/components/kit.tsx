import { useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { AlertTriangle, Camera, CheckCircle2, ChevronLeft, ChevronRight, Info, Loader2, Search, X, XCircle } from "lucide-react";
import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { get } from "../lib/api";
import { bars } from "../lib/barcode";
import { date, money } from "../lib/format";
import { useUserSession } from "../lib/session";
import type { Page, Product } from "../lib/types";
import { Button, Dialog } from "./ui";

// ------------------------------------------------------------------ toasts

type ToastTone = "success" | "error" | "info" | "warning";
interface ToastItem {
  id: number;
  tone: ToastTone;
  title: string;
  body?: string;
  action?: { label: string; onClick: () => void };
}

const ToastCtx = createContext<(t: Omit<ToastItem, "id">) => void>(() => {});
let toastSeq = 0;

export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const dismiss = useCallback((id: number) => setItems((all) => all.filter((t) => t.id !== id)), []);
  const push = useCallback(
    (t: Omit<ToastItem, "id">) => {
      const id = ++toastSeq;
      setItems((all) => [...all.slice(-3), { ...t, id }]);
      setTimeout(() => dismiss(id), t.tone === "error" ? 8000 : 5000);
    },
    [dismiss],
  );
  return (
    <ToastCtx.Provider value={push}>
      {children}
      <div className="pointer-events-none fixed inset-x-0 bottom-4 z-[60] flex flex-col items-center gap-2 px-4 sm:inset-x-auto sm:right-4 sm:items-end" aria-live="polite">
        {items.map((t) => {
          const Icon = t.tone === "success" ? CheckCircle2 : t.tone === "error" ? XCircle : t.tone === "warning" ? AlertTriangle : Info;
          return (
            <div key={t.id} role={t.tone === "error" ? "alert" : "status"}
              className="pointer-events-auto flex w-full max-w-sm items-start gap-3 rounded-2xl border border-line bg-white p-3.5 shadow-xl">
              <Icon className={clsx("mt-0.5 size-5 shrink-0", t.tone === "success" && "text-emerald", t.tone === "error" && "text-danger", t.tone === "warning" && "text-gold", t.tone === "info" && "text-navy")} aria-hidden />
              <div className="min-w-0 flex-1">
                <p className="font-semibold text-navy">{t.title}</p>
                {t.body && <p className="mt-0.5 text-sm text-slate">{t.body}</p>}
                {t.action && (
                  <button className="mt-1 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => { t.action!.onClick(); dismiss(t.id); }}>
                    {t.action.label}
                  </button>
                )}
              </div>
              <button onClick={() => dismiss(t.id)} className="rounded p-1 text-slate hover:bg-cloud" aria-label="Dismiss"><X className="size-4" /></button>
            </div>
          );
        })}
      </div>
    </ToastCtx.Provider>
  );
}

export const useToast = () => useContext(ToastCtx);

// ------------------------------------------------------------------ permissions and warehouse

export function useCan() {
  const { me } = useUserSession();
  return useCallback((...perms: string[]) => !!me && perms.some((p) => me.permissions.includes(p)), [me]);
}

/** Lifetime businesses have nothing to pay or renew, so subscription screens and links are hidden from them. */
export function useLifetime() {
  const { me } = useUserSession();
  return me?.subscription?.billingCycle === "LIFETIME";
}

export function useFeature(feature: string) {
  const { me } = useUserSession();
  return !!me?.entitlements.features[feature];
}

export interface WarehouseRow {
  id: number;
  branchId: number;
  code: string;
  name: string;
  defaultWarehouse: boolean;
}

/** The store a user works from, remembered on this device. */
export function useWarehouse(): [WarehouseRow | undefined, (id: number) => void, WarehouseRow[]] {
  const { me } = useUserSession();
  const list = useMemo<WarehouseRow[]>(() => me?.warehouses ?? [], [me]);
  // Remembered per person, and only ever one of the stores this person may use.
  const storeKey = `inventrypro.warehouse.${me?.user.id ?? 0}`;
  const [id, setId] = useState<number | null>(() => {
    const v = Number(localStorage.getItem(storeKey));
    return Number.isFinite(v) && v > 0 ? v : null;
  });
  const current = list.find((w) => w.id === id) ?? list.find((w) => w.defaultWarehouse) ?? list[0];
  const choose = useCallback((v: number) => {
    localStorage.setItem(storeKey, String(v));
    setId(v);
  }, [storeKey]);
  return [current, choose, list];
}

export function WarehouseSelect({ className }: { className?: string }) {
  const [current, choose, list] = useWarehouse();
  if (list.length <= 1) return current ? <span className={clsx("rounded-xl bg-white px-3 py-2 text-sm font-medium text-slate ring-1 ring-line", className)}>{current.name}</span> : null;
  return (
    <select aria-label="Store" className={clsx("input w-auto py-2 text-sm", className)} value={current?.id} onChange={(e) => choose(Number(e.target.value))}>
      {list.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}
    </select>
  );
}

// ------------------------------------------------------------------ barcode scanning

/**
 * Hand-held barcode scanners type the code very fast and press Enter. This listens on the whole page and reports a
 * scan when it is not typed into a text field (scans into a field are handled by that field).
 */
export function useScanner(onScan: (code: string) => void, enabled = true) {
  const cb = useRef(onScan);
  useEffect(() => {
    cb.current = onScan;
  }, [onScan]);
  useEffect(() => {
    if (!enabled) return;
    let buffer = "";
    let last = 0;
    const onKey = (e: KeyboardEvent) => {
      const t = e.target as HTMLElement | null;
      if (t && (t.tagName === "INPUT" || t.tagName === "TEXTAREA" || t.tagName === "SELECT" || t.isContentEditable)) return;
      if (e.ctrlKey || e.metaKey || e.altKey) return;
      const now = performance.now();
      if (now - last > 60) buffer = "";
      last = now;
      if (e.key === "Enter") {
        if (buffer.length >= 3) {
          e.preventDefault();
          cb.current(buffer);
        }
        buffer = "";
      } else if (e.key.length === 1) {
        buffer += e.key;
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, [enabled]);
}

interface DetectedBarcode {
  rawValue: string;
}
interface BarcodeDetectorLike {
  detect(source: CanvasImageSource): Promise<DetectedBarcode[]>;
}
type BarcodeDetectorCtor = new (opts?: { formats?: string[] }) => BarcodeDetectorLike;

export function cameraScanSupported() {
  return typeof window !== "undefined" && "BarcodeDetector" in window && !!navigator.mediaDevices?.getUserMedia;
}

/** Scans with the device camera where the browser supports barcode detection (Chrome, Edge and Android). */
export function CameraScanner({ open, onClose, onScan }: { open: boolean; onClose: () => void; onScan: (code: string) => void }) {
  const video = useRef<HTMLVideoElement>(null);
  const [error, setError] = useState<string | null>(null);
  const cb = useRef(onScan);
  useEffect(() => {
    cb.current = onScan;
  }, [onScan]);

  useEffect(() => {
    if (!open) return;
    let stream: MediaStream | null = null;
    let stopped = false;
    let timer = 0;
    let lastCode = "";
    let lastAt = 0;
    (async () => {
      try {
        const Ctor = (window as unknown as { BarcodeDetector: BarcodeDetectorCtor }).BarcodeDetector;
        const detector = new Ctor({ formats: ["code_128", "ean_13", "ean_8", "upc_a", "upc_e", "code_39", "qr_code"] });
        stream = await navigator.mediaDevices.getUserMedia({ video: { facingMode: "environment" }, audio: false });
        if (stopped || !video.current) return;
        video.current.srcObject = stream;
        await video.current.play();
        const tick = async () => {
          if (stopped || !video.current) return;
          try {
            const found = await detector.detect(video.current);
            const code = found[0]?.rawValue;
            const now = performance.now();
            if (code && (code !== lastCode || now - lastAt > 2000)) {
              lastCode = code;
              lastAt = now;
              navigator.vibrate?.(60);
              cb.current(code);
            }
          } catch {
            /* frame not ready */
          }
          timer = window.setTimeout(tick, 180);
        };
        tick();
      } catch (e) {
        setError((e as Error).name === "NotAllowedError" ? "Camera access was refused. Allow the camera for this site in your browser settings." : "The camera could not be started on this device.");
      }
    })();
    return () => {
      stopped = true;
      clearTimeout(timer);
      stream?.getTracks().forEach((t) => t.stop());
    };
  }, [open]);

  return (
    <Dialog open={open} onClose={() => { setError(null); onClose(); }} title="Scan with camera">
      {error ? (
        <p className="text-sm text-danger">{error}</p>
      ) : (
        <div className="relative overflow-hidden rounded-xl bg-black">
          <video ref={video} className="aspect-[4/3] w-full object-cover" muted playsInline />
          <div className="pointer-events-none absolute inset-x-8 top-1/2 h-0.5 -translate-y-1/2 bg-danger/80 shadow-[0_0_12px_rgba(214,69,69,.9)]" />
        </div>
      )}
      <p className="mt-3 text-sm text-slate">Hold the barcode steady inside the frame. Each item scanned is added to the list; keep scanning or close when done.</p>
    </Dialog>
  );
}

export function ScanButton({ onScan, label = "Camera" }: { onScan: (code: string) => void; label?: string }) {
  const [open, setOpen] = useState(false);
  if (!cameraScanSupported()) return null;
  return (
    <>
      <Button type="button" variant="secondary" onClick={() => setOpen(true)}><Camera className="size-4" aria-hidden />{label}</Button>
      <CameraScanner open={open} onClose={() => setOpen(false)} onScan={onScan} />
    </>
  );
}

// ------------------------------------------------------------------ barcode preview

export function BarcodeView({ code, height = 56, className }: { code: string; height?: number; className?: string }) {
  const drawn = useMemo(() => {
    try {
      return bars(code);
    } catch {
      return null;
    }
  }, [code]);
  if (!drawn) return <span className="text-sm text-danger">Code cannot be drawn</span>;
  return (
    <svg viewBox={`0 0 ${drawn.width} ${height}`} preserveAspectRatio="none" className={clsx("block h-14 w-full", className)} role="img" aria-label={`Barcode ${code}`}>
      <rect width={drawn.width} height={height} fill="#fff" />
      {drawn.bars.map((b, i) => <rect key={i} x={b.x} y={0} width={b.w} height={height} fill="#000" />)}
    </svg>
  );
}

// ------------------------------------------------------------------ product search

export function ProductPicker({ onPick, warehouseId, placeholder = "Search products by name, SKU or barcode", autoFocus, exclude }: {
  onPick: (p: Product) => void;
  warehouseId?: number;
  placeholder?: string;
  autoFocus?: boolean;
  exclude?: number[];
}) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const term = useDebounced(q, 200);
  const res = useQuery({
    queryKey: ["products", "picker", term, warehouseId],
    queryFn: () => get<Page<Product>>(`/api/catalog/products?status=ACTIVE&size=12&q=${encodeURIComponent(term)}${warehouseId ? `&warehouseId=${warehouseId}` : ""}`),
    enabled: open,
  });
  const items = (res.data?.items ?? []).filter((p) => !exclude?.includes(p.id));
  const pick = (p: Product) => {
    onPick(p);
    setQ("");
    setActive(0);
    setOpen(false);
  };
  return (
    <div className="relative">
      <Search className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-slate" aria-hidden />
      <input className="input pl-10" value={q} placeholder={placeholder} autoFocus={autoFocus} aria-label="Find a product"
        onChange={(e) => { setQ(e.target.value); setOpen(true); setActive(0); }}
        onFocus={() => setOpen(true)} onBlur={() => setTimeout(() => setOpen(false), 150)}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown") { e.preventDefault(); setActive((a) => Math.min(a + 1, items.length - 1)); }
          if (e.key === "ArrowUp") { e.preventDefault(); setActive((a) => Math.max(a - 1, 0)); }
          if (e.key === "Enter" && items[active]) { e.preventDefault(); pick(items[active]); }
          // Escape closes the suggestions only; it must not also close a dialog the picker sits in.
          if (e.key === "Escape" && (open || q)) { e.preventDefault(); e.stopPropagation(); setOpen(false); setQ(""); }
        }} />
      {open && (
        <div className="absolute z-30 mt-1 max-h-80 w-full overflow-y-auto rounded-xl border border-line bg-white py-1 shadow-xl">
          {res.isLoading ? <p className="flex items-center gap-2 px-4 py-3 text-sm text-slate"><Loader2 className="size-4 animate-spin" />Searching…</p>
            : items.length === 0 ? <p className="px-4 py-3 text-sm text-slate">No products found.</p>
            : items.map((p, i) => (
              <button key={p.id} type="button" onMouseDown={(e) => e.preventDefault()} onClick={() => pick(p)}
                className={clsx("flex w-full items-center justify-between gap-3 px-4 py-2 text-left", i === active ? "bg-emerald-50" : "hover:bg-cloud")}>
                <span className="min-w-0"><span className="block truncate font-medium text-navy">{p.name}</span>
                  <span className="block text-xs text-slate">{p.sku}{p.barcode ? ` · ${p.barcode}` : ""}</span></span>
                <span className="shrink-0 text-right text-sm"><span className="num block font-semibold">{Number(p.sellingPrice) > 0 ? money(p.sellingPrice) : "No price set"}</span>
                  <span className={clsx("num block text-xs", Number(warehouseId ? p.available : p.onHand) <= 0 ? "text-danger" : "text-slate")}>
                    {Number(warehouseId ? p.available : p.onHand)} {p.unitCode}</span></span>
              </button>
            ))}
        </div>
      )}
    </div>
  );
}

export function useDebounced<T>(value: T, ms: number) {
  const [v, setV] = useState(value);
  useEffect(() => {
    const t = setTimeout(() => setV(value), ms);
    return () => clearTimeout(t);
  }, [value, ms]);
  return v;
}

// ------------------------------------------------------------------ layout helpers

export function Tabs<T extends string>({ value, onChange, tabs }: { value: T; onChange: (v: T) => void; tabs: { value: T; label: ReactNode; hidden?: boolean }[] }) {
  return (
    <div className="mb-5 flex gap-1 overflow-x-auto rounded-xl bg-white p-1 ring-1 ring-line" role="tablist">
      {tabs.filter((t) => !t.hidden).map((t) => (
        <button key={t.value} role="tab" aria-selected={value === t.value} onClick={() => onChange(t.value)}
          className={clsx("whitespace-nowrap rounded-lg px-3.5 py-2 text-sm font-semibold transition", value === t.value ? "bg-navy text-white" : "text-slate hover:bg-cloud hover:text-navy")}>
          {t.label}
        </button>
      ))}
    </div>
  );
}

export function Pager({ page, size, total, onChange }: { page: number; size: number; total: number; onChange: (p: number) => void }) {
  if (total <= size) return null;
  const pages = Math.ceil(total / size);
  return (
    <div className="mt-4 flex items-center justify-between text-sm text-slate">
      <span>{page * size + 1}–{Math.min(total, (page + 1) * size)} of {total}</span>
      <div className="flex gap-1">
        <Button size="sm" variant="secondary" disabled={page === 0} onClick={() => onChange(page - 1)} aria-label="Previous page"><ChevronLeft className="size-4" /></Button>
        <Button size="sm" variant="secondary" disabled={page >= pages - 1} onClick={() => onChange(page + 1)} aria-label="Next page"><ChevronRight className="size-4" /></Button>
      </div>
    </div>
  );
}

export function SearchBox({ value, onChange, placeholder }: { value: string; onChange: (v: string) => void; placeholder: string }) {
  return (
    <div className="relative min-w-56 flex-1">
      <Search className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-slate" aria-hidden />
      <input className="input pl-10" value={value} onChange={(e) => onChange(e.target.value)} placeholder={placeholder} aria-label={placeholder} />
    </div>
  );
}

/** A plain table wrapper with horizontal scrolling on phones. */
export function Table({ head, children, empty }: { head: ReactNode; children: ReactNode; empty?: ReactNode }) {
  return (
    <div className="-mx-5 overflow-x-auto sm:-mx-6">
      <table className="w-full min-w-[640px] text-sm">
        <thead><tr className="border-b border-line [&>th]:px-3 [&>th]:py-2.5 [&>th:first-child]:pl-5 sm:[&>th:first-child]:pl-6 [&>th:last-child]:pr-5 sm:[&>th:last-child]:pr-6">{head}</tr></thead>
        <tbody className="[&>tr]:border-b [&>tr]:border-line/70 [&>tr:last-child]:border-0 [&_td]:px-3 [&_td]:py-3 [&_td:first-child]:pl-5 sm:[&_td:first-child]:pl-6 [&_td:last-child]:pr-5 sm:[&_td:last-child]:pr-6">{children}</tbody>
      </table>
      {empty}
    </div>
  );
}

export function Th({ children, right, className }: { children?: ReactNode; right?: boolean; className?: string }) {
  return <th className={clsx("table-head whitespace-nowrap", right && "text-right", className)}>{children}</th>;
}

export function NumInput({ value, onChange, className, min = 0, step = "any", label, disabled, placeholder, autoFocus }: {
  value: string | number; onChange: (v: string) => void; className?: string; min?: number; step?: string; label: string; disabled?: boolean; placeholder?: string; autoFocus?: boolean;
}) {
  return (
    <input type="number" placeholder={placeholder} autoFocus={autoFocus} inputMode="decimal" min={min} step={step} aria-label={label} disabled={disabled} value={value}
      onChange={(e) => onChange(e.target.value)} onFocus={(e) => e.target.select()}
      className={clsx("input num px-2.5 py-1.5 text-right", className)} />
  );
}

export function today() {
  const d = new Date();
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

export function addDays(iso: string, days: number) {
  const d = new Date(iso + "T00:00:00");
  d.setDate(d.getDate() + days);
  const p = (n: number) => String(n).padStart(2, "0");
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())}`;
}

export function UpgradeNotice({ feature }: { feature: string }) {
  const lifetime = useLifetime();
  return (
    <div className="card flex flex-col items-center gap-3 p-10 text-center">
      <span className="flex size-12 items-center justify-center rounded-2xl bg-gold-50"><AlertTriangle className="size-6 text-gold" aria-hidden /></span>
      <h2 className="text-lg font-bold">{feature} is part of the Professional and Business plans</h2>
      <p className="max-w-md text-slate">Your records are being kept correctly in the background. Upgrade to see journals, the chart of accounts and financial statements.</p>
      {lifetime ? <p className="text-sm text-slate">Contact InventryPro to add it to your lifetime plan.</p>
        : <a href="/app/billing" className="font-semibold text-emerald-600 hover:underline">See plans →</a>}
    </div>
  );
}

export interface Shelf { nextExpiry?: string | null; daysLeft?: number | null; expiredOn?: string | null; expiredQuantity?: number; undated?: boolean }
const daysWord = (n: number) => (n < 0 ? "Expired" : n === 0 ? "expires today" : `${n} ${n === 1 ? "day" : "days"} left`);

/** One expiry date with the days it has left, or a clear mark once it has passed. */
export function ExpiryDate({ on, days, prefix = "Expires" }: { on: string | null | undefined; days?: number | null; prefix?: string }) {
  if (!on) return <span className="text-slate">No expiry date</span>;
  const left = days ?? Math.round((Date.parse(on) - Date.parse(today())) / 86_400_000);
  if (left < 0) return <span className="font-semibold text-danger">Expired {date(on)}</span>;
  return <span className={clsx(left <= 30 ? "font-semibold text-danger" : left <= 90 ? "font-semibold text-[#8a5f00]" : "text-slate")}>{prefix && `${prefix} `}{date(on)}, {daysWord(left)}</span>;
}

/** What a store holds of an item, by expiry: the first batch still in date, and anything expired that must not be given out. */
export function ShelfExpiry({ item, unit, blank = null }: { item: Shelf; unit: string; blank?: ReactNode }) {
  const gone = Number(item.expiredQuantity ?? 0);
  if (!item.nextExpiry && !gone && !item.undated) return <>{blank}</>;
  return (
    <span className="num block text-xs font-normal">
      {item.nextExpiry ? <ExpiryDate on={item.nextExpiry} days={item.daysLeft} /> : item.undated && <span className="text-slate">No expiry date recorded</span>}
      {gone > 0 && <span className="block font-semibold text-danger">{gone} {unit} expired{item.expiredOn && ` ${date(item.expiredOn)}`}, not to be given out</span>}
    </span>
  );
}
