import clsx from "clsx";
import { ArrowDownRight, ArrowUpRight, Minus, X } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { addDays, Pager, useDebounced } from "../../../components/kit";
import { Alert, Button, Card, Dialog, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, dateTime, money } from "../../../lib/format";
import { useUserSession } from "../../../lib/session";
import type { Page } from "../../../lib/types";
import { Combobox, DateRange, label as word, List, Pick, query, useH, useHospitalTime } from "../kit";
import { monthEnd } from "../period";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { Bars, Columns } from "../clinical/charts";

type Unit = "COUNT" | "MONEY" | "MINUTES" | "HOURS" | "DAYS";
interface Point { at: string; value: number }
interface Measure { key: string; group: string; label: string; about: string; unit: Unit; good: "UP" | "DOWN" | null; value: number | null; before: number | null; change: number | null; imported?: number | null; unpaid?: number | null; ignores: string[]; series: Point[] }
interface Now { waiting: number; onWard: number; beds: number; bedsTaken: number; owed: number; owedImported: number; owedByHmos: number; claimsOverdue: number; toRestock: number; expired: number; approvals: number; tasksLate: number; serviceDue: number; testsWaiting: number }
interface Overview { from: string; to: string; beforeFrom: string; beforeTo: string; step: "day" | "week" | "month"; cards: Measure[]; now: Now }
interface Line { at: string; ref: number; number: string | null; patient: string | null; patientNo: string | null; patientId?: number | null; importedFrom?: string | null; doctor: string | null; department: string | null; detail: string | null; amount?: number | null }
interface Detail extends Measure { from: string; to: string; beforeFrom: string; beforeTo: string; step: Overview["step"]; seriesBefore: Point[]; splits: { name: string; rows: { name: string | null; value: number; records: number }[] }[]; total: number; rows: Line[] }
interface Options { branches: { id: number; name: string }[]; departments: { id: number; name: string }[]; doctors: { id: number; name?: string; fullName?: string }[]; cases: string[] }

const GROUPS: [string, string][] = [["PATIENTS", "Patients"], ["MONEY", "Money"], ["CARE", "Care"], ["STOCK", "Stock"], ["STAFF", "Staff"]];
const SPANS = [["today", "Today"], ["week", "Week"], ["last30", "30 days"], ["month", "This month"], ["lastMonth", "Last month"], ["quarter", "This quarter"], ["year", "This year"], ["lastYear", "Last year"], ["custom", "Dates"]] as const;
type Span = (typeof SPANS)[number][0];

const AVERAGES = ["wait", "stay", "turnaround"];
const num = (v: number) => new Intl.NumberFormat("en-NG", { maximumFractionDigits: 1 }).format(v);
const show = (u: Unit, v: number | null) => (v === null ? "—" : u === "MONEY" ? money(v) : u === "MINUTES" ? (v >= 90 ? `${Math.floor(v / 60)} h ${Math.round(v % 60)} min` : `${num(v)} min`) : u === "HOURS" ? `${num(v)} h` : u === "DAYS" ? `${num(v)} day${v === 1 ? "" : "s"}` : num(v));
const neat = (v: string | null) => (!v ? "Not recorded" : /^[A-Z][A-Z0-9_]+$/.test(v) && v.length > 3 ? word(v) : v);

/** The start of each span up to today. A period still running is compared with the same number of days before it. */
function period(span: Exclude<Span, "custom">, today: string): [string, string] {
  const m = Number(today.slice(5, 7));
  if (span === "today") return [today, today];
  if (span === "week") return [addDays(today, -((new Date(`${today}T12:00:00`).getDay() + 6) % 7)), today];
  if (span === "last30") return [addDays(today, -29), today];
  if (span === "lastMonth") return last("month", today);
  if (span === "lastYear") return last("year", today);
  if (span === "month") return [`${today.slice(0, 7)}-01`, today];
  if (span === "quarter") return [`${today.slice(0, 4)}-${String(Math.floor((m - 1) / 3) * 3 + 1).padStart(2, "0")}-01`, today];
  return [`${today.slice(0, 4)}-01-01`, today];
}
const last = (span: "month" | "quarter" | "year", today: string): [string, string] => {
  const [a] = period(span, today), end = addDays(a, -1), months = span === "month" ? 1 : span === "quarter" ? 3 : 12;
  const s = new Date(Date.UTC(Number(a.slice(0, 4)), Number(a.slice(5, 7)) - 1 - months, 1)).toISOString().slice(0, 10);
  return [s, monthEnd(end)];
};

/** A gap in the records is drawn as nothing, not skipped, so the spacing of the chart is always true. */
function fill(series: Point[], from: string, to: string, step: Overview["step"]) {
  const known = new Map(series.map((p) => [p.at, Number(p.value)]));
  const out: { at: string; label: string; value: number }[] = [];
  let at = step === "month" ? `${from.slice(0, 7)}-01` : step === "week" ? addDays(from, -((new Date(`${from}T12:00:00`).getDay() + 6) % 7)) : from;
  while (at <= to) {
    out.push({ at, value: known.get(at) ?? 0, label: new Intl.DateTimeFormat("en-NG", step === "month" ? { month: "short", year: "2-digit" } : { day: "numeric", month: "short" }).format(new Date(`${at}T12:00:00`)) });
    at = step === "month" ? addDays(monthEnd(at), 1) : addDays(at, step === "week" ? 7 : 1);
  }
  return out;
}

function Change({ m }: { m: Measure }) {
  if (m.change === null) return <span className="text-slate">{m.before === null || Number(m.before) === 0 ? "None in the period before" : "No comparison"}</span>;
  const c = Number(m.change), flat = Math.abs(c) < 0.05, good = m.good === null || flat ? null : c > 0 === (m.good === "UP");
  const Icon = flat ? Minus : c > 0 ? ArrowUpRight : ArrowDownRight;
  return <span className={clsx("inline-flex items-center gap-1 font-semibold", good === null ? "text-slate" : good ? "text-emerald-600" : "text-danger")}><Icon className="size-3.5" aria-hidden />{flat ? "No change" : Math.abs(c) >= 1000 ? `Over ${num(Math.floor(Math.abs(c) / 100))} times ${c > 0 ? "more" : "less"}` : `${num(Math.abs(c))}% ${c > 0 ? "more" : "less"}`}</span>;
}

/** For an average, a day with no records has no value, so the line passes over it and is not drawn at nought. */
function Spark({ rows, known }: { rows: { at: string; value: number }[]; known?: Set<string> }) {
  const at = rows.map((r, i) => [i, r] as const).filter(([, r]) => !known || known.has(r.at));
  if (rows.length < 2 || at.length < 2) return <span className="block h-8" />;
  const v = rows.map((r) => r.value), lo = Math.min(0, ...v), hi = Math.max(...v, lo + 1);
  return <svg viewBox="0 0 120 32" className="block h-8 w-full" preserveAspectRatio="none" aria-hidden><polyline fill="none" stroke="var(--color-emerald)" strokeWidth={2} vectorEffect="non-scaling-stroke" strokeLinejoin="round" points={at.map(([i, r]) => `${(i * 120) / (v.length - 1)},${30 - ((r.value - lo) * 28) / (hi - lo)}`).join(" ")} /></svg>;
}

export function Performance() {
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const span = (SPANS.find(([k]) => k === params.get("span"))?.[0] ?? "last30") as Span;
  const [a, b] = period(span === "custom" ? "last30" : span, today);
  const iso = (v: string | null) => (v && /^\d{4}-\d{2}-\d{2}$/.test(v) ? v : null);
  const f = { from: (span === "custom" && iso(params.get("from"))) || a, to: (span === "custom" && iso(params.get("to"))) || b, branchId: params.get("branch") ?? "", departmentId: params.get("department") ?? "", doctorId: params.get("doctor") ?? "", patientId: params.get("patient") ?? "", caseType: params.get("case") ?? "" };
  const set = (c: Record<string, string>) => { const p = new URLSearchParams(params); for (const [k, v] of Object.entries(c)) if (v) p.set(k, v); else p.delete(k); setParams(p, { replace: true }); };
  const options = useH<Options>("/management/options");
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const found = useH<Page<{ id: number; fullName: string; patientNo: string }>>(me!.permissions.includes("hospital.patients.view") ? `/patients${query({ q: term, size: 20 })}` : null, { keep: true });
  const patient = useH<{ fullName: string }>(f.patientId ? `/patients/${f.patientId}` : null);
  const o = useH<Overview>(`/management/overview${query(f)}`, { keep: true, every: 120_000 });
  const d = o.data, used = [f.branchId, f.departmentId, f.doctorId, f.patientId, f.caseType].filter(Boolean).length;
  const key = params.get("measure");
  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center gap-2">
        <div className="flex max-w-full overflow-x-auto rounded-xl bg-cloud p-1 ring-1 ring-line" role="group" aria-label="Period">{SPANS.map(([k, l]) => <button key={k} aria-pressed={span === k} className={clsx("rounded-lg px-3 py-1.5 text-sm", span === k ? "bg-white font-semibold text-navy shadow-sm" : "font-medium text-slate hover:text-navy")} onClick={() => set({ span: k, from: k === "custom" ? f.from : "", to: k === "custom" ? f.to : "" })}>{l}</button>)}</div>
        {span === "custom" && <><DateRange from={f.from} to={f.to} max={today} onChange={(from, to) => set({ from, to })} /><span className="flex gap-1 text-sm">{(["month", "quarter", "year"] as const).map((k) => <button key={k} className="rounded-lg px-2 py-1 font-semibold text-emerald-600 hover:underline" onClick={() => { const [from, to] = last(k, today); set({ from, to }); }}>Last {k}</button>)}</span></>}
        {(options.data?.branches.length ?? 0) > 1 && <Combobox label="Branch" all="All branches" value={f.branchId} onChange={(branch) => set({ branch })} options={options.data!.branches.map((x) => ({ id: x.id, label: x.name }))} />}
        <Combobox label="Department" all="All departments" value={f.departmentId} onChange={(department) => set({ department })} options={(options.data?.departments ?? []).map((x) => ({ id: x.id, label: x.name }))} />
        <Combobox label="Doctor" all="All doctors" value={f.doctorId} onChange={(doctor) => set({ doctor })} options={(options.data?.doctors ?? []).map((x) => ({ id: x.id, label: x.fullName ?? x.name ?? "" }))} />
        <Pick label="Case" all="All cases" value={f.caseType} onChange={(c) => set({ case: c })} options={(options.data?.cases ?? []).map((x) => [x, word(x)])} />
        {found.data && <Combobox label="Patient" all="All patients" value={f.patientId} chosen={patient.data?.fullName} onSearch={setQ} loading={found.isFetching} onChange={(p) => set({ patient: p })} options={found.data.items.map((p) => ({ id: p.id, label: p.fullName, note: p.patientNo }))} />}
        {used > 0 && <Button size="sm" variant="ghost" onClick={() => set({ branch: "", department: "", doctor: "", patient: "", case: "" })}><X className="size-4" aria-hidden />Clear filters</Button>}
      </div>
      {o.error && <Alert tone="error">{errorMessage(o.error)}</Alert>}
      {!d ? o.isLoading && <Spinner /> : (
        <div className={clsx("flex flex-col gap-6 transition-opacity", o.isPlaceholderData && "opacity-60")}>
          <section><h2 className="mb-3 text-base font-bold">Right now</h2><NowStrip n={d.now} /></section>
          <p className="-mb-2 text-sm text-slate">{date(d.from)}{d.to !== d.from && ` to ${date(d.to)}`}, compared with {date(d.beforeFrom)}{d.beforeTo !== d.beforeFrom && ` to ${date(d.beforeTo)}`}. Open any figure to see what is behind it.</p>
          {GROUPS.map(([g, title]) => {
            const cards = d.cards.filter((c) => c.group === g);
            return cards.length > 0 && (
              <section key={g}>
                <h2 className="mb-3 text-base font-bold">{title}</h2>
                <div className="grid grid-cols-2 gap-3 md:grid-cols-3 xl:grid-cols-4">
                  {cards.map((c) => (
                    <button key={c.key} className="card p-4 text-left transition hover:ring-2 hover:ring-emerald/40 focus-visible:ring-2 focus-visible:ring-emerald" onClick={() => set({ measure: c.key })}>
                      <span className="block text-sm font-medium text-slate">{c.label}</span>
                      <span className={clsx("num mt-1 block font-display font-extrabold text-navy [overflow-wrap:anywhere]", c.unit === "MONEY" ? "text-lg sm:text-xl" : "text-2xl")}>{show(c.unit, c.value === null ? null : Number(c.value))}</span>
                      <span className="mt-0.5 block text-xs"><Change m={c} /></span>
                      <span className="mt-2 block"><Spark rows={fill(c.series, d.from, d.to, d.step)} known={AVERAGES.includes(c.key) ? new Set(c.series.map((p) => p.at)) : undefined} /></span>
                      {notes(c, d.cards).map((x) => <span key={x} className="mt-1 block text-xs text-slate">{x}</span>)}
                      {c.ignores.length > 0 && <span className="mt-1 block text-xs text-slate">Not filtered by {c.ignores.join(", ")}</span>}
                    </button>
                  ))}
                </div>
              </section>
            );
          })}
        </div>
      )}
      {key && <Behind key={key} measure={key} filter={f} onClose={() => set({ measure: "" })} />}
    </div>
  );
}

function NowStrip({ n }: { n: Now }) {
  const share = Number(n.beds) ? Math.round((Number(n.bedsTaken) / Number(n.beds)) * 100) : 0;
  return (
    <>
      <Tiles>
        <Tile label="Waiting to be seen" value={n.waiting} to="/hospital/clinical/queue" />{Number(n.beds) ? <Tile label="Beds taken" value={`${n.bedsTaken} of ${n.beds}`} note={`${share}% full, ${n.onWard} on the wards`} to="/hospital/clinical/ward" /> : <Tile label="Beds" value="Not set up" note="Add your wards and beds" to="/hospital/settings?tab=wards" />}<Tile label="Tests not finished" value={n.testsWaiting} to="/hospital/lab" />
        <Tile label="Patients owe" value={money(n.owed)} note={Number(n.owedImported) > 0 ? `${money(n.owedImported)} imported from the old system` : undefined} to="/hospital/bills?status=OWING" /><Tile label="HMOs and companies owe" value={money(n.owedByHmos)} note={Number(n.claimsOverdue) > 0 ? `${n.claimsOverdue} ${Number(n.claimsOverdue) === 1 ? "claim" : "claims"} late` : undefined} warn={Number(n.claimsOverdue) > 0} to={Number(n.claimsOverdue) > 0 ? "/hospital/hmo?tab=claims" : "/hospital/bills?status=OWING"} />
      </Tiles>
      <Tiles>
        <Tile label="Items to restock" value={n.toRestock} note="Out, running low or expired" warn={Number(n.toRestock) > 0} to="/hospital/inventory?tab=restock" /><Tile label="Expired batches in stock" value={n.expired} warn={Number(n.expired) > 0} to="/hospital/inventory?tab=expiry" /><Tile label="Waiting for approval" value={n.approvals} to="/hospital/approvals" /><Tile label="Tasks past their date" value={n.tasksLate} warn={Number(n.tasksLate) > 0} to="/hospital/tasks?view=ALL" /><Tile label="Equipment due for service" value={n.serviceDue} warn={Number(n.serviceDue) > 0} to="/hospital/assets?due=1" />
      </Tiles>
    </>
  );
}

/** What a figure would otherwise be mistaken for. */
function notes(m: Measure, cards: Measure[]) {
  const of = (k: string) => Number(cards.find((c) => c.key === k)?.value ?? 0);
  const out: string[] = [];
  if (Number(m.imported ?? 0) > 0) out.push(Number(m.imported) === Number(m.value) ? "All from the old system" : `${show(m.unit, Number(m.imported))} from the old system`);
  if (Number(m.unpaid ?? 0) > 0) out.push(Number(m.unpaid) === Number(m.value) ? "None of it paid yet" : `${money(Number(m.unpaid))} not paid yet`);
  if (m.key === "surplus" && Number(m.value) !== 0 && of("costs") === 0) out.push("No costs entered for this period, so this is the same as income, not profit");
  return out;
}

const LINKS: Record<string, (r: Line) => string> = { visits: (r) => `/hospital/clinical/visit/${r.ref}`, wait: (r) => `/hospital/clinical/visit/${r.ref}`, newPatients: (r) => `/hospital/patients/${r.ref}`, billed: (r) => `/hospital/bills?view=${r.ref}`, received: (r) => `/hospital/bills?view=${r.ref}`, discounts: (r) => `/hospital/bills?view=${r.ref}`, dispensed: (r) => `/hospital/dispensing?view=${r.ref}` };

/** One figure opened up: its course, who or what makes it up, and every record behind it. */
function Behind({ measure, filter, onClose }: { measure: string; filter: Record<string, string>; onClose: () => void }) {
  const [narrow, setNarrow] = useState<{ by: string; only: string } | null>(null), [page, setPage] = useState(0), [split, setSplit] = useState("");
  const q = useH<Detail>(`/management/measures/${measure}${query({ ...filter, ...narrow, page, size: 25 })}`, { keep: true });
  const m = q.data;
  if (!m) return <Dialog open onClose={onClose} size="xl" title="Figures">{q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner />}</Dialog>;
  const s = m.splits.find((x) => x.name === split) ?? m.splits[0], chart = fill(m.series, m.from ?? filter.from, m.to ?? filter.to, m.step ?? "day"), top = s?.rows.slice(0, 12) ?? [];
  const link = LINKS[measure];
  return (
    <Dialog open onClose={onClose} size="xl" title={m.label}>
      <div className={clsx("flex flex-col gap-6", q.isPlaceholderData && "opacity-60")}>
        <div><p className="num font-display text-3xl font-extrabold text-navy">{show(m.unit, m.value === null ? null : Number(m.value))}</p><p className="mt-1 text-sm"><Change m={m} />{m.before !== null && <span className="text-slate"> than {show(m.unit, Number(m.before))} in the period before</span>}</p><p className="mt-1 text-sm text-slate">{m.about}.{m.ignores.length > 0 && ` Not filtered by ${m.ignores.join(", ")}, because it is not recorded for this.`}</p></div>
        {chart.length > 1 && <Columns name={m.step === "month" ? "By month" : m.step === "week" ? "By week" : "By day"} rows={chart} show={(v) => show(m.unit, v)} />}
        {s && <Card title="What makes it up" actions={m.splits.length > 1 && <div className="flex flex-wrap gap-1" role="group" aria-label="Split by">{m.splits.map((x) => <button key={x.name} aria-pressed={x === s} className={clsx("rounded-lg px-2.5 py-1 text-sm", x === s ? "bg-navy font-semibold text-white" : "font-medium text-slate hover:bg-cloud")} onClick={() => { setSplit(x.name); setNarrow(null); setPage(0); }}>{x.name}</button>)}</div>}>
          <Bars rows={top.map((r) => ({ name: neat(r.name), value: Number(r.value) }))} show={(v) => show(m.unit, v)} />
          {(s?.rows.length ?? 0) > top.length && <p className="mt-2 text-xs text-slate">The largest {top.length} are shown.</p>}
          {top.length > 1 && <div className="mt-4 flex flex-wrap gap-1.5">{top.map((r) => <button key={String(r.name)} aria-pressed={narrow?.only === r.name} className={clsx("rounded-full px-3 py-1 text-xs font-semibold ring-1 ring-inset", narrow?.only === r.name ? "bg-emerald text-white ring-emerald" : "text-navy ring-line hover:bg-cloud")} onClick={() => { setPage(0); setNarrow(narrow?.only === r.name || r.name === null ? null : { by: s.name, only: r.name }); }}>{neat(r.name)} ({num(Number(r.records))})</button>)}</div>}
        </Card>}
        <div>
          <h3 className="mb-2 text-sm font-bold">{narrow ? `${neat(narrow.only)}: ` : ""}{num(m.total)} record{m.total === 1 ? "" : "s"}</h3>
          <List rows={m.rows} keyOf={(r, i) => `${r.ref}-${i}`} empty="Nothing in this period" cols={[
            { head: "Record", main: true, cell: (r) => <>{link || r.importedFrom ? <Link className="text-emerald-600 hover:underline" to={r.importedFrom ? `/hospital/clinical/patients/${r.patientId}` : link(r)}>{r.patient ?? r.number}</Link> : r.patient ?? r.doctor ?? r.number}<span className="num block text-xs font-normal text-slate">{[r.number, r.patient && r.patientNo].filter((x, i, all) => x && all.indexOf(x) === i).join(" · ")}</span></> },
            { head: "When", cell: (r) => (r.at?.length > 10 ? dateTime(r.at) : date(r.at)) }, { head: "Details", cell: (r) => neat(r.detail) }, { head: "Doctor or person", cell: (r) => r.doctor ?? "—", hidden: m.rows.every((r) => !r.doctor) }, { head: "Department", cell: (r) => r.department ?? "—", hidden: m.rows.every((r) => !r.department) }, { head: "Amount", right: true, cell: (r) => (r.amount == null ? "—" : money(r.amount)), hidden: m.rows.every((r) => r.amount == null) },
          ]} />
          <Pager page={page} size={25} total={m.total} onChange={setPage} />
        </div>
      </div>
    </Dialog>
  );
}
