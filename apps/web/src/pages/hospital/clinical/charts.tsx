import clsx from "clsx";
import { useState, type ReactNode } from "react";

export interface Point { x: string; label: string; y: number; flag?: boolean }

/** One measure over time. Move over it, or use the arrow keys, to read any point; the table below holds every value. */
export function TrendLine({ points, unit, name, low, high, height = 150 }: { points: Point[]; unit?: string | null; name: string; low?: number | null; high?: number | null; height?: number }) {
  const [at, setAt] = useState<number | null>(null);
  if (points.length === 0) return <p className="text-sm text-slate">Nothing recorded.</p>;
  const W = 600, L = 8, R = 8, T = 12, B = 8;
  const ys = points.map((p) => p.y).concat(low ?? [], high ?? []);
  let min = Math.min(...ys), max = Math.max(...ys);
  if (min === max) { min -= 1; max += 1; }
  const pad = (max - min) * 0.12;
  min -= pad; max += pad;
  const px = (i: number) => (points.length === 1 ? W / 2 : L + (i * (W - L - R)) / (points.length - 1)), py = (v: number) => T + ((max - v) * (height - T - B)) / (max - min);
  const shown = at ?? points.length - 1, p = points[shown];
  return (
    <figure>
      <figcaption className="mb-1 flex items-baseline justify-between gap-2 text-sm"><b className="text-navy">{name}</b><span className="num text-slate"><b className={clsx(p.flag ? "text-danger" : "text-navy")}>{p.y}{unit && ` ${unit}`}</b> · {p.label}</span></figcaption>
      <svg viewBox={`0 0 ${W} ${height}`} className="block w-full touch-pan-y" role="img" tabIndex={0} aria-label={`${name}, ${points.length} values, latest ${points[points.length - 1].y} ${unit ?? ""}`} onMouseLeave={() => setAt(null)} onBlur={() => setAt(null)}
        onPointerMove={(e) => { const r = e.currentTarget.getBoundingClientRect(); setAt(Math.max(0, Math.min(points.length - 1, Math.round(((e.clientX - r.left) / r.width) * (points.length - 1))))); }} onKeyDown={(e) => { if (e.key === "ArrowLeft") setAt(Math.max(0, shown - 1)); if (e.key === "ArrowRight") setAt(Math.min(points.length - 1, shown + 1)); }}>
        {low != null && high != null && <rect x={0} y={py(high)} width={W} height={py(low) - py(high)} fill="var(--color-emerald)" opacity={0.08} />}
        {[0.5].map((f) => <line key={f} x1={0} x2={W} y1={height * f} y2={height * f} stroke="var(--color-line)" vectorEffect="non-scaling-stroke" />)}
        <line x1={0} x2={W} y1={height - 1} y2={height - 1} stroke="var(--color-line)" />
        <polyline points={points.map((q, i) => `${px(i)},${py(q.y)}`).join(" ")} fill="none" stroke="var(--color-emerald)" strokeWidth={2} strokeLinejoin="round" strokeLinecap="round" vectorEffect="non-scaling-stroke" />
        {at !== null && <line x1={px(at)} x2={px(at)} y1={0} y2={height} stroke="var(--color-slate)" strokeDasharray="3 3" vectorEffect="non-scaling-stroke" />}
        {points.map((q, i) => (i === shown || q.flag || points.length < 13) && <circle key={i} cx={px(i)} cy={py(q.y)} r={i === shown ? 6 : 4.5} fill={q.flag ? "var(--color-danger)" : "var(--color-emerald)"} stroke="#fff" strokeWidth={2} />)}
      </svg>
    </figure>
  );
}

/** Ranked amounts, longest first, each with its figure. */
export function Bars({ rows, show }: { rows: { name: string; value: number; note?: ReactNode }[]; show: (v: number) => string }) {
  const top = Math.max(1, ...rows.map((r) => r.value));
  if (!rows.length) return <p className="text-sm text-slate">Nothing in this period.</p>;
  return (
    <ul className="flex flex-col gap-2.5">
      {rows.map((r) => (
        <li key={r.name} className="text-sm" title={`${r.name}: ${show(r.value)}`}>
          <div className="flex items-baseline justify-between gap-3"><span className="min-w-0 truncate font-medium text-navy">{r.name}</span><span className="num shrink-0 font-semibold text-navy">{show(r.value)}</span></div>
          <div className="mt-1 h-2 rounded-r bg-cloud"><div className="h-2 rounded-r bg-emerald" style={{ width: `${Math.max(0, (r.value / top) * 100)}%` }} /></div>
          {r.note && <p className="mt-0.5 text-xs text-slate">{r.note}</p>}
        </li>
      ))}
    </ul>
  );
}

/** One column for each day, week or month. */
export function Columns({ rows, show, name }: { rows: { label: string; value: number }[]; show: (v: number) => string; name: string }) {
  const [at, setAt] = useState<number | null>(null);
  const top = Math.max(1, ...rows.map((r) => r.value)), i = at ?? rows.length - 1;
  if (!rows.length) return <p className="text-sm text-slate">Nothing in this period.</p>;
  const every = Math.ceil(rows.length / 8);
  return (
    <figure>
      <figcaption className="mb-2 flex items-baseline justify-between gap-2 text-sm"><b className="text-navy">{name}</b><span className="num text-slate"><b className="text-navy">{show(rows[i].value)}</b> · {rows[i].label}</span></figcaption>
      <div className="flex h-36 items-end gap-0.5 border-b border-line" onMouseLeave={() => setAt(null)}>
        {rows.map((r, n) => <button key={r.label} type="button" tabIndex={-1} aria-label={`${r.label}: ${show(r.value)}`} className="flex h-full flex-1 items-end justify-center" onMouseEnter={() => setAt(n)} onClick={() => setAt(n)}><span className={clsx("block w-full max-w-9 rounded-t", n === i ? "bg-navy" : "bg-emerald")} style={{ height: `${(r.value / top) * 100}%`, minHeight: r.value > 0 ? 2 : 0 }} /></button>)}
      </div>
      <div className="mt-1 flex gap-0.5 text-[11px] text-slate" aria-hidden>{rows.map((r, n) => <span key={r.label} className="flex-1 overflow-visible whitespace-nowrap text-center">{n % every === 0 ? r.label : ""}</span>)}</div>
    </figure>
  );
}
