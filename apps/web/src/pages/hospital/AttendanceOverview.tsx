import clsx from "clsx";
import { ArrowDown, ArrowUp, CalendarCheck2, CalendarX2, CheckCheck, Clock3, Lightbulb, LogOut, Timer, type LucideIcon } from "lucide-react";
import { useMemo, useState } from "react";
import { Pager } from "../../components/kit";
import { Alert, Card, Empty, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import { AttendanceFilters, Downloads, useAttendanceFilter } from "./AttendanceFilters";
import { List, Pick, query, useH, useHospitalTime } from "./kit";
import { axis, columnsFor, type DaySums } from "./period";

export interface Sums {
  expected: number; completed: number; half: number; absent: number; missing: number; ongoing: number; lateDays: number; lateMinutes: number; attended: number; onTime: number; leaveDays: number; extraDays: number; staff: number;
  attendanceRate: number | null; punctuality: number | null;
}
interface PersonSums extends Sums { employeeId: number; employeeNo: string; employeeName: string; departmentName: string; branchName: string }
interface Ranked { employeeId: number; employeeName: string; departmentName: string; branchName: string; expected: number; onTime: number; score: number }
interface GroupSums extends Sums { departmentId?: number | null; departmentName?: string; branchId?: number; branchName?: string }
interface Leaders { id: number | null; name: string; staff: Ranked[] }
export interface Summary { period: { from: string; to: string }; previousPeriod: { from: string; to: string }; totals: Sums; previous: Sums; days: DaySums[]; departments: GroupSums[]; branches: GroupSums[]; staff: PersonSums[]; punctual: Ranked[]; late: PersonSums[]; punctualByDepartment: Leaders[]; punctualByBranch: Leaders[]; fewestDays: number; insights: string[] }

const whole = (n: number) => new Intl.NumberFormat("en-NG").format(n);
const share = (part: number, all: number) => (all > 0 ? `${Math.round((100 * part) / all)}% of expected` : "None expected");
const duration = (m: number) => (m < 60 ? `${m} min` : `${whole(Math.floor(m / 60))} h ${m % 60} min`);

/** Validated together for colour-blind readers; every mark also has a legend, a tooltip and a table behind it. */
const MARKS = [["onTime", "On time", "#00909a"], ["lateDays", "Late", "#e0a526"], ["absent", "Absent", "#c2413b"]] as const;

function Score({ icon: Icon, label, value, note, now, before, good, onOpen }: { icon: LucideIcon; label: string; value: string; note: string; now: number; before: number; good?: "up" | "down"; onOpen?: () => void }) {
  const d = now - before;
  const Tag = onOpen ? "button" : "div";
  return (
    <Tag onClick={onOpen} className={clsx("flex flex-col bg-white p-4 text-left sm:p-5", onOpen && "transition hover:bg-cloud")}>
      <span className="flex items-center gap-2 text-sm font-medium text-slate"><Icon className="size-4 shrink-0" aria-hidden />{label}</span>
      <span className="num mt-2 font-display text-3xl font-extrabold text-navy">{value}</span>
      <span className="mt-1 text-xs text-slate">{note}</span>
      {before > 0 && <span className="num mt-2 flex items-center gap-1 text-xs font-semibold text-slate">
        {d !== 0 && (d > 0 ? <ArrowUp className={clsx("size-3.5", good && (good === "up" ? "text-emerald-600" : "text-danger"))} aria-hidden /> : <ArrowDown className={clsx("size-3.5", good && (good === "down" ? "text-emerald-600" : "text-danger"))} aria-hidden />)}
        {d === 0 ? "Same as the period before" : `${whole(Math.abs(d))} ${d > 0 ? "more" : "fewer"} than before`}</span>}
    </Tag>
  );
}

export function Scorecards({ s, onState }: { s: Summary; onState?: (state: string) => void }) {
  const { totals: t, previous: p } = s;
  const open = (state: string) => onState && (() => onState(state));
  return (
    <section aria-label="Attendance figures" className="card grid grid-cols-2 gap-px overflow-hidden bg-line lg:grid-cols-3 xl:grid-cols-6">
      <Score icon={CalendarCheck2} label="Attendance days" value={whole(t.expected)} note={`expected from ${whole(t.staff)} staff`} now={t.expected} before={p.expected} onOpen={open("")} />
      <Score icon={CheckCheck} label="Days completed" value={whole(t.completed)} note={share(t.completed, t.expected)} now={t.completed} before={p.completed} good="up" onOpen={open("DONE")} />
      <Score icon={Clock3} label="Late days" value={whole(t.lateDays)} note={share(t.lateDays, t.expected)} now={t.lateDays} before={p.lateDays} good="down" onOpen={open("LATE")} />
      <Score icon={Timer} label="Late minutes" value={whole(t.lateMinutes)} note={t.lateDays > 0 ? `${duration(t.lateMinutes)}, ${Math.round(t.lateMinutes / t.lateDays)} min each time` : "Nobody was late"} now={t.lateMinutes} before={p.lateMinutes} good="down" onOpen={open("LATE")} />
      <Score icon={CalendarX2} label="Absent days" value={whole(t.absent)} note={share(t.absent, t.expected)} now={t.absent} before={p.absent} good="down" onOpen={open("ABSENT")} />
      <Score icon={LogOut} label="Half days" value={whole(t.half)} note="clocked out early" now={t.half} before={p.half} good="down" onOpen={open("LEFT_EARLY")} />
    </section>
  );
}

function DayChart({ s }: { s: Summary }) {
  const cols = useMemo(() => columnsFor(s.days, s.period.from, s.period.to), [s]);
  const [at, setAt] = useState<number | null>(null);
  const lines = axis(Math.max(...cols.map((c) => c.onTime + c.lateDays + c.absent)));
  const top = lines[lines.length - 1];
  const every = Math.ceil(cols.length / 8);
  const hover = at === null ? null : cols[at];
  const short = (d: string) => new Intl.DateTimeFormat("en-NG", { day: "numeric", month: "short" }).format(new Date(`${d}T12:00:00`));
  return (
    <figure>
      <div className="relative ml-8 h-56" onMouseLeave={() => setAt(null)}>
        {lines.map((l) => <div key={l} className="absolute inset-x-0 border-t border-line" style={{ bottom: `${(l / top) * 100}%` }}><span className="num absolute -left-8 w-6 -translate-y-1/2 text-right text-xs text-slate">{l}</span></div>)}
        <div className="absolute inset-0 flex">
          {cols.map((c, i) => {
            const parts = MARKS.filter(([k]) => c[k] > 0);
            return (
              <button key={c.workDate} className="group relative flex h-full flex-1 items-end justify-center outline-none focus-visible:bg-cloud" onMouseEnter={() => setAt(i)} onFocus={() => setAt(i)} onBlur={() => setAt(null)}
                aria-label={`${date(c.workDate)}${c.until !== c.workDate ? ` to ${date(c.until)}` : ""}: ${c.onTime} on time, ${c.lateDays} late, ${c.absent} absent`}>
                <span className={clsx("flex w-[70%] max-w-6 flex-col-reverse gap-0.5 transition-opacity", at !== null && at !== i && "opacity-50")} style={{ height: `${((c.onTime + c.lateDays + c.absent) / top) * 100}%` }}>
                  {parts.map(([k, , colour], n) => <span key={k} className={clsx("min-h-0.5 basis-0", n === parts.length - 1 && "rounded-t")} style={{ flexGrow: c[k], background: colour }} />)}
                </span>
              </button>
            );
          })}
        </div>
        {hover && at !== null && (
          <div className="pointer-events-none absolute top-0 z-10 w-44 rounded-xl border border-line bg-white p-3 text-xs shadow-lg" style={at < cols.length / 2 ? { left: `calc(${((at + 1) / cols.length) * 100}% + 6px)` } : { right: `calc(${((cols.length - at) / cols.length) * 100}% + 6px)` }}>
            <p className="mb-1.5 font-semibold text-navy">{date(hover.workDate)}{hover.until !== hover.workDate && ` to ${short(hover.until)}`}</p>
            {MARKS.map(([k, l, colour]) => <p key={k} className="flex items-center gap-2"><i className="size-2.5 rounded-sm" style={{ background: colour }} />{l}<b className="num ml-auto text-navy">{hover[k]}</b></p>)}
            <p className="mt-1.5 flex justify-between border-t border-line pt-1.5 text-slate">Late minutes<b className="num text-navy">{whole(hover.lateMinutes)}</b></p>
          </div>
        )}
      </div>
      <div className="ml-8 mt-1.5 flex" aria-hidden>{cols.map((c, i) => <span key={c.workDate} className="relative h-4 flex-1">{i % every === 0 && <span className={clsx("num absolute left-1/2 -translate-x-1/2 whitespace-nowrap text-xs text-slate", (i / every) % 2 === 1 && "hidden sm:inline")}>{short(c.workDate)}</span>}</span>)}</div>
      <figcaption className="mt-3 flex flex-wrap gap-4 text-xs text-slate">{MARKS.map(([k, l, colour]) => <span key={k} className="flex items-center gap-1.5"><i className="size-2.5 rounded-sm" style={{ background: colour }} />{l}</span>)}{cols.length > 0 && cols[0].until !== cols[0].workDate && <span>Each column is {cols.length > 26 ? "two weeks" : "one week"}.</span>}</figcaption>
    </figure>
  );
}

function RateBars({ rows, measure }: { rows: { id: string; name: string; s: Sums }[]; measure: "attendanceRate" | "punctuality" }) {
  const sorted = [...rows].filter((r) => r.s[measure] !== null).sort((a, b) => Number(b.s[measure]) - Number(a.s[measure]));
  if (!sorted.length) return <p className="py-8 text-center text-sm text-slate">Nothing to compare in this period yet.</p>;
  return (
    <ul className="flex flex-col gap-3">
      {sorted.map((r) => (
        <li key={r.id} title={`${r.name}: ${r.s.expected} expected, ${r.s.lateDays} late, ${r.s.absent} absent`}>
          <div className="mb-1 flex justify-between gap-3 text-sm"><span className="truncate font-medium text-navy">{r.name}</span><span className="num font-semibold text-navy">{Number(r.s[measure])}%</span></div>
          <div className="h-2.5 rounded-r bg-cloud"><div className="h-full rounded-r" style={{ width: `${Number(r.s[measure])}%`, background: MARKS[0][2] }} /></div>
        </li>
      ))}
    </ul>
  );
}

function Rank({ rows, value, note, onOpen }: { rows: { employeeId: number; employeeName: string; departmentName: string }[]; value: (i: number) => string; note: (i: number) => string; onOpen: (id: number) => void }) {
  return (
    <ol className="divide-y divide-line">
      {rows.map((r, i) => (
        <li key={r.employeeId}><button className="flex w-full items-center gap-3 py-2.5 text-left hover:bg-cloud" onClick={() => onOpen(r.employeeId)}>
          <span className="num w-5 text-center text-sm font-bold text-slate">{i + 1}</span>
          <span className="min-w-0 flex-1"><span className="block truncate font-semibold text-navy">{r.employeeName}</span><span className="block truncate text-xs text-slate">{r.departmentName}</span></span>
          <span className="shrink-0 text-right"><span className="num block font-semibold text-navy">{value(i)}</span><span className="num block text-xs text-slate">{note(i)}</span></span>
        </button></li>
      ))}
    </ol>
  );
}

const SORTS: Record<string, [string, (a: PersonSums, b: PersonSums) => number]> = {
  name: ["Name", (a, b) => a.employeeName.localeCompare(b.employeeName)], late: ["Most late days", (a, b) => b.lateDays - a.lateDays || b.lateMinutes - a.lateMinutes], minutes: ["Most late minutes", (a, b) => b.lateMinutes - a.lateMinutes],
  absent: ["Most absent days", (a, b) => b.absent - a.absent], half: ["Most half days", (a, b) => b.half - a.half], complete: ["Most days completed", (a, b) => b.completed - a.completed],
};

export function AttendanceOverview() {
  const { f, set } = useAttendanceFilter("month");
  const { today } = useHospitalTime();
  const [by, setBy] = useState<"department" | "branch">("department");
  const [measure, setMeasure] = useState<"attendanceRate" | "punctuality">("attendanceRate");
  const [rank, setRank] = useState<"all" | "department" | "branch">("all");
  const [sort, setSort] = useState("name");
  const [page, setPage] = useState(0);
  // A period still running is compared with one of the same length, so it is only counted up to today.
  const upTo = f.to > today && f.from <= today ? { ...f, to: today } : f;
  const q = useH<Summary>(`/attendance/summary${query({ from: upTo.from, to: upTo.to, branchId: f.branchId, departmentId: f.departmentId, employeeId: f.employeeId })}`, { keep: true, every: 120_000 });
  const s = q.data;
  const change = (c: Parameters<typeof set>[0]) => { setPage(0); set(c); };
  const person = (id: number) => set({ employeeId: String(id), tab: "register", state: "" });
  const people = useMemo(() => [...(s?.staff ?? [])].sort(SORTS[sort][1]), [s, sort]);
  const branches = (s?.branches.length ?? 0) > 1;
  const groups = rank === "department" ? s?.punctualByDepartment : s?.punctualByBranch;
  return (
    <div className={clsx("flex flex-col gap-6 transition-opacity", q.isPlaceholderData && "opacity-60")}>
      <div className="flex flex-wrap items-center gap-2"><AttendanceFilters f={f} set={change} /><div className="flex gap-2 xl:ml-auto"><Downloads report="ATTENDANCE_SUMMARY" f={upTo} /></div></div>
      {q.isLoading ? <Spinner /> : q.error || !s ? <Alert tone="error">{errorMessage(q.error)}</Alert> : s.staff.length === 0 ? <Card><Empty title="No attendance in this period">Plan shifts for your staff, or choose another period, department or employee.</Empty></Card> : <>
        <Scorecards s={s} onState={(state) => set({ tab: "register", state })} />
        <div className="grid items-start gap-6 lg:grid-cols-[1.7fr_1fr]">
          <Card title="Attendance by day" description={`${date(s.period.from)} to ${date(s.period.to)}`}>{s.days.length === 0 ? <p className="py-8 text-center text-sm text-slate">No planned shifts have started in this period.</p> : <DayChart s={s} />}</Card>
          <Card title="What stands out">
            {s.insights.length === 0 ? <p className="text-sm text-slate">Nothing unusual in this period.</p> : <ul className="flex flex-col gap-3 text-sm">{s.insights.map((i) => <li key={i} className="flex gap-2.5"><Lightbulb className="mt-0.5 size-4 shrink-0 text-emerald-600" aria-hidden />{i}</li>)}</ul>}
            <dl className="mt-5 grid grid-cols-2 gap-4 border-t border-line pt-4 text-sm">{([["Attendance", s.totals.attendanceRate], ["Punctuality", s.totals.punctuality]] as const).map(([l, v]) => <div key={l}><dt className="text-slate">{l}</dt><dd className="num font-display text-2xl font-extrabold text-navy">{v === null ? "—" : `${Number(v)}%`}</dd></div>)}</dl>
          </Card>
        </div>
        <div className="grid items-start gap-6 lg:grid-cols-3">
          <Card title="Compare" actions={<Pick label="Measure" value={measure} onChange={(v) => setMeasure(v as typeof measure)} options={[["attendanceRate", "Attendance"], ["punctuality", "Punctuality"]]} />}>
            {branches && <div className="mb-4"><Pick label="Compare by" value={by} onChange={(v) => setBy(v as typeof by)} options={[["department", "By department"], ["branch", "By branch"]]} /></div>}
            <RateBars measure={measure} rows={(by === "branch" && branches ? s.branches : s.departments).map((g) => ({ id: String(g.departmentId ?? g.branchId ?? "none"), name: (by === "branch" && branches ? g.branchName : g.departmentName) ?? "", s: g }))} />
          </Card>
          <Card title="Most punctual" description={`On time and present, at least ${s.fewestDays} expected day${s.fewestDays === 1 ? "" : "s"}`}>
            <div className="mb-3"><Pick label="Group punctual staff" value={rank} onChange={(v) => setRank(v as typeof rank)} options={[["all", "Everyone"], ["department", "By department"], ...(branches ? [["branch", "By branch"] as [string, string]] : [])]} /></div>
            {rank === "all" ? (s.punctual.length ? <Rank rows={s.punctual} value={(i) => `${Number(s.punctual[i].score)}%`} note={(i) => `${s.punctual[i].onTime} of ${s.punctual[i].expected} days`} onOpen={person} /> : <p className="text-sm text-slate">Nobody has enough days yet.</p>)
              : <div className="flex max-h-[32rem] flex-col gap-5 overflow-y-auto">{groups?.filter((g) => g.staff.length).map((g) => <section key={g.id ?? "none"}><h3 className="text-sm font-bold">{g.name}</h3><Rank rows={g.staff} value={(i) => `${Number(g.staff[i].score)}%`} note={(i) => `${g.staff[i].onTime} of ${g.staff[i].expected} days`} onOpen={person} /></section>)}</div>}
          </Card>
          <Card title="Most often late">{s.late.length === 0 ? <p className="text-sm text-slate">Nobody was late.</p> : <Rank rows={s.late} value={(i) => `${s.late[i].lateDays} day${s.late[i].lateDays === 1 ? "" : "s"}`} note={(i) => duration(s.late[i].lateMinutes)} onOpen={person} />}</Card>
        </div>
        <Card title="Every member of staff" actions={<Pick label="Sort by" value={sort} onChange={(v) => { setSort(v); setPage(0); }} options={Object.entries(SORTS).map(([k, [l]]) => [k, l])} />}>
          <List rows={people.slice(page * 25, page * 25 + 25)} empty="" keyOf={(r) => r.employeeId} onOpen={(r) => person(r.employeeId)} cols={[
            { head: "Name", main: true, cell: (r) => <>{r.employeeName}<span className="block text-xs font-normal text-slate">{r.departmentName}{branches && `, ${r.branchName}`}</span></> },
            { head: "Expected", right: true, cell: (r) => r.expected }, { head: "Completed", right: true, cell: (r) => r.completed }, { head: "Late days", right: true, cell: (r) => r.lateDays }, { head: "Late minutes", right: true, cell: (r) => whole(r.lateMinutes) },
            { head: "Absent", right: true, cell: (r) => <span className={clsx(r.absent > 0 && "font-semibold text-danger")}>{r.absent}</span> }, { head: "Half days", right: true, cell: (r) => r.half }, { head: "On leave", right: true, cell: (r) => r.leaveDays }, { head: "Attendance", right: true, cell: (r) => (r.attendanceRate === null ? "—" : `${Number(r.attendanceRate)}%`) },
          ]} />
          <Pager page={page} size={25} total={people.length} onChange={setPage} />
        </Card>
      </>}
    </div>
  );
}
