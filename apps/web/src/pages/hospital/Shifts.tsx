import clsx from "clsx";
import { ChevronLeft, ChevronRight, Plus } from "lucide-react";
import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, Tabs, useCan } from "../../components/kit";
import { Alert, Button, Card, Dialog, PageHeader, Spinner } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import type { Page } from "../../lib/types";
import { departmentOptions, FormDialog, List, Pick, query, Status, useDepartments, useH, useHospitalTime, useSave, valuesFrom, type F } from "./kit";

export interface Shift { id: number; name: string; kind: string; startTime: string; endTime: string; breakMinutes: number; minStaff: number; colour: string; status: string }
interface Assigned { id: number; employeeId: number; employeeName: string; shiftId: number; shiftName: string; colour: string; startTime: string; endTime: string; departmentName: string | null; workDate: string }
interface Roster { items: Assigned[]; leave: { employeeId: number; employeeName: string; fromDate: string; toDate: string; status: string; leaveType: string }[]; gaps: { workDate: string; shiftName: string; minStaff: number; assigned: number }[] }
interface Person { id: number; fullName: string; employeeNo: string; departmentName: string | null }

const monday = (iso: string) => addDays(iso, -((new Date(`${iso}T12:00:00`).getDay() + 6) % 7));
const monthStart = (iso: string) => `${iso.slice(0, 7)}-01`;
const monthDays = (iso: string) => new Date(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)), 0).getDate();
const day = (iso: string, o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat("en-NG", o).format(new Date(`${iso}T12:00:00`));

export function Shifts() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const team = can("hospital.shifts.manage", "hospital.attendance.view");
  const tab = params.get("tab") ?? (team ? "roster" : "mine");
  return (
    <>
      <PageHeader title="Shifts" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "roster", label: "Roster", hidden: !team }, { value: "mine", label: "My shifts", hidden: !can("hospital.attendance.self") }, { value: "types", label: "Shift times", hidden: !can("hospital.shifts.manage") }]} />
      {tab === "roster" ? <Rosters /> : tab === "mine" ? <Mine /> : <Types />}
    </>
  );
}

function Mine() {
  const { today } = useHospitalTime();
  const q = useH<Assigned[]>(`/roster/mine${query({ from: today, to: addDays(today, 30) })}`);
  if (q.isLoading) return <Spinner />;
  if (q.error) return <Alert tone="info">{errorMessage(q.error)}</Alert>;
  return (
    <Card title="Next 30 days">
      <List q={q} rows={q.data} empty="No shifts are planned for you yet." cols={[{ head: "Date", main: true, cell: (r) => day(r.workDate, { weekday: "long", day: "numeric", month: "long" }) }, { head: "Shift", cell: (r) => <span className="flex items-center gap-2"><i className="size-2.5 rounded-full" style={{ background: r.colour }} />{r.shiftName}</span> }, { head: "Time", cell: (r) => <span className="num">{r.startTime} to {r.endTime}</span> }, { head: "Department", cell: (r) => r.departmentName ?? "—" }]} />
    </Card>
  );
}

function Rosters() {
  const can = useCan();
  const manage = can("hospital.shifts.manage");
  const { today } = useHospitalTime();
  const [span, setSpan] = useState<"week" | "month">("week");
  const [start, setStart] = useState(monday(today));
  const [dep, setDep] = useState("");
  const [adding, setAdding] = useState<{ employeeId?: number; date?: string } | null>(null);
  const [removing, setRemoving] = useState<Assigned | null>(null);
  const departments = useDepartments();
  const count = span === "week" ? 7 : monthDays(start);
  const days = useMemo(() => Array.from({ length: count }, (_, i) => addDays(start, i)), [start, count]);
  const q = useH<Roster>(`/roster${query({ from: days[0], to: days[count - 1], departmentId: dep })}`);
  const staff = useH<Page<Person>>(can("hospital.staff.view", "hospital.shifts.manage") ? `/staff${query({ departmentId: dep, status: "ACTIVE", size: 100 })}` : null);
  const remove = useSave<number>((id) => ({ method: "DELETE", path: `/roster/${id}` }), { say: "Shift removed", then: () => setRemoving(null) });
  const items = useMemo(() => q.data?.items ?? [], [q.data]);
  const people = useMemo(() => {
    const m = new Map<number, string>();
    staff.data?.items.forEach((p) => m.set(p.id, p.fullName));
    items.forEach((a) => m.set(a.employeeId, a.employeeName));
    return [...m].sort((a, b) => a[1].localeCompare(b[1]));
  }, [staff.data, items]);
  const at = useMemo(() => {
    const m = new Map<string, Assigned[]>();
    items.forEach((a) => { const k = `${a.employeeId}/${a.workDate}`; m.set(k, [...(m.get(k) ?? []), a]); });
    return m;
  }, [items]);
  const away = (id: number, d: string) => q.data?.leave.find((l) => l.employeeId === id && l.fromDate <= d && l.toDate >= d);
  const move = (n: number) => setStart((s) => (span === "week" ? addDays(s, 7 * n) : monthStart(addDays(s, n > 0 ? monthDays(s) : -1))));
  const gaps = q.data?.gaps ?? [];
  return (
    <Card>
      <div className="mb-5 flex flex-wrap items-center gap-2">
        <div className="flex items-center rounded-xl ring-1 ring-line">
          <button className="p-2.5 text-slate hover:text-navy" onClick={() => move(-1)} aria-label="Earlier"><ChevronLeft className="size-4" /></button>
          <span className="num min-w-36 text-center text-sm font-semibold">{span === "week" ? `${day(days[0], { day: "numeric", month: "short" })} to ${day(days[6], { day: "numeric", month: "short" })}` : day(start, { month: "long", year: "numeric" })}</span>
          <button className="p-2.5 text-slate hover:text-navy" onClick={() => move(1)} aria-label="Later"><ChevronRight className="size-4" /></button>
        </div>
        <Pick label="Period" value={span} onChange={(v) => { setSpan(v as "week" | "month"); setStart(v === "week" ? monday(today) : monthStart(today)); }} options={[["week", "Week"], ["month", "Month"]]} />
        <Pick label="Department" value={dep} onChange={setDep} all="All departments" options={departmentOptions(departments.data)} />
        <div className="ml-auto flex gap-2">
          <Button variant="secondary" onClick={() => {
            const cell = (s: string) => (/^[=+\-@\t\r]/.test(s) ? `'${s}` : s).replace(/"/g, '""');
            const csv = [["Name", ...days], ...people.map(([id, n]) => [n, ...days.map((d) => (at.get(`${id}/${d}`) ?? []).map((a) => `${a.shiftName} ${a.startTime}-${a.endTime}`).join("; ") || (away(id, d) ? "Leave" : ""))])].map((r) => r.map((c) => `"${cell(c)}"`).join(",")).join("\n");
            const url = URL.createObjectURL(new Blob(["\ufeff" + csv], { type: "text/csv" }));
            const a = document.createElement("a"); a.href = url; a.download = `roster-${days[0]}.csv`; a.click(); setTimeout(() => URL.revokeObjectURL(url), 5000);
          }}>Export</Button>
          {manage && <Button onClick={() => setAdding({})}><Plus className="size-4" aria-hidden />Plan shifts</Button>}
        </div>
      </div>
      {gaps.length > 0 && <div className="mb-5"><Alert tone="warning" title={`${gaps.length} shift${gaps.length === 1 ? " is" : "s are"} short of staff`}>{gaps.slice(0, 4).map((g) => `${day(g.workDate, { weekday: "short", day: "numeric", month: "short" })} ${g.shiftName}: ${g.assigned} of ${g.minStaff}`).join("; ")}{gaps.length > 4 && `; and ${gaps.length - 4} more`}</Alert></div>}
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="-mx-5 overflow-x-auto sm:-mx-6">
          <table className="w-full border-separate border-spacing-0 text-sm">
            <thead><tr>
              <th className="table-head sticky left-0 z-10 min-w-36 border-b border-line bg-white px-5 py-2">Name</th>
              {days.map((d) => <th key={d} className={clsx("border-b border-line px-1.5 py-2 text-center text-xs font-semibold", span === "week" ? "min-w-24" : "min-w-9", d === today ? "bg-emerald-50 text-emerald-600" : "text-slate")}>{day(d, { weekday: span === "week" ? "short" : "narrow" })}<span className="num block text-sm text-navy">{Number(d.slice(8))}</span></th>)}
            </tr></thead>
            <tbody>
              {people.map(([id, name]) => (
                <tr key={id}>
                  <th scope="row" className="sticky left-0 z-10 border-b border-line/70 bg-white px-5 py-1.5 text-left font-medium text-navy">{name}</th>
                  {days.map((d) => {
                    const here = at.get(`${id}/${d}`) ?? [];
                    const off = away(id, d);
                    return (
                      <td key={d} className={clsx("h-12 border-b border-l border-line/70 p-1 text-center align-middle", d === today && "bg-emerald-50/50")}>
                        {here.map((a) => (
                          <button key={a.id} disabled={!manage || d < today} onClick={() => setRemoving(a)} title={`${a.shiftName}, ${a.startTime} to ${a.endTime}`} className="block w-full truncate rounded-md border-l-4 bg-cloud px-1.5 py-1 text-xs font-semibold text-navy" style={{ borderColor: a.colour }}>{span === "week" ? <>{a.shiftName}<span className="num block font-normal text-slate">{a.startTime}</span></> : a.shiftName.charAt(0)}</button>
                        ))}
                        {here.length === 0 && (off ? <span className="block rounded-md bg-navy/5 px-1 py-1 text-xs text-slate" title={`${off.leaveType}${off.status === "PENDING" ? ", not approved yet" : ""}`}>{span === "week" ? (off.status === "PENDING" ? "Leave?" : "Leave") : "L"}</span>
                          : manage && d >= today && <button className="size-8 rounded-md text-line hover:bg-cloud hover:text-navy focus-visible:text-navy" aria-label={`Plan ${name} on ${date(d)}`} onClick={() => setAdding({ employeeId: id, date: d })}><Plus className="mx-auto size-4" /></button>)}
                      </td>
                    );
                  })}
                </tr>
              ))}
            </tbody>
          </table>
          {people.length === 0 && <p className="py-10 text-center text-slate">No staff in this department yet.</p>}
        </div>
      )}
      {adding && <Plan start={adding} people={people} days={days.filter((d) => d >= today)} onClose={() => setAdding(null)} />}
      <Dialog open={!!removing} onClose={() => setRemoving(null)} title="Remove this shift?" footer={<><Button variant="secondary" onClick={() => setRemoving(null)}>Keep it</Button><Button variant="danger" loading={remove.isPending} onClick={() => remove.mutate(removing!.id)}>Remove</Button></>}>
        {removing && <p>{removing.employeeName}, {removing.shiftName}, {date(removing.workDate)}.</p>}
      </Dialog>
    </Card>
  );
}

function Plan({ start, people, days, onClose }: { start: { employeeId?: number; date?: string }; people: [number, string][]; days: string[]; onClose: () => void }) {
  const shifts = useH<Shift[]>("/shifts");
  const { today } = useHospitalTime();
  const [who, setWho] = useState<number[]>(start.employeeId ? [start.employeeId] : []);
  const [which, setWhich] = useState<number[]>([]);
  const [from, setFrom] = useState(start.date ?? days[0] ?? today);
  const [to, setTo] = useState(start.date ?? days[days.length - 1] ?? today);
  const [week, setWeek] = useState<number[]>(start.date ? [0, 1, 2, 3, 4, 5, 6] : [1, 2, 3, 4, 5]);
  const [find, setFind] = useState("");
  const dates = useMemo(() => { const out: string[] = []; for (let d = from; d <= to && out.length < 62; d = addDays(d, 1)) if (week.includes(new Date(`${d}T12:00:00`).getDay())) out.push(d); return out; }, [from, to, week]);
  const save = useSave<boolean, { created: number; conflicts: { employeeName: string; date: string; reason: string }[] }>((skip) => ({ path: "/roster", body: { employeeIds: who, shiftIds: which, dates, skipConflicts: skip } }), { quiet: true, say: (r) => `${r.created} shift${r.created === 1 ? "" : "s"} planned${r.conflicts.length ? `, ${r.conflicts.length} skipped` : ""}`, then: onClose });
  const clash = save.error instanceof ApiError && save.error.code === "ROSTER_CONFLICT" ? (save.error.details.conflicts as { employeeName: string; date: string; reason: string }[]) : null;
  const flip = <T,>(l: T[], x: T) => (l.includes(x) ? l.filter((y) => y !== x) : [...l, x]);
  const chip = (on: boolean) => clsx("rounded-full px-3 py-1.5 text-sm font-semibold ring-1 transition", on ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy");
  const active = shifts.data?.filter((s) => s.status === "ACTIVE") ?? [];
  return (
    <Dialog open onClose={onClose} title="Plan shifts" size="lg" footer={<><span className="mr-auto self-center text-sm text-slate">{who.length * dates.length} shifts</span><Button variant="secondary" onClick={onClose}>Cancel</Button>
      {clash ? <Button loading={save.isPending} onClick={() => save.mutate(true)}>Plan the rest</Button> : <Button loading={save.isPending} disabled={!who.length || !which.length || !dates.length} onClick={() => save.mutate(false)}>Plan shifts</Button>}</>}>
      <div className="flex flex-col gap-5">
        <fieldset><legend className="label">Shift</legend><div className="flex flex-wrap gap-2">{active.map((s) => <button type="button" key={s.id} aria-pressed={which.includes(s.id)} className={chip(which.includes(s.id))} onClick={() => { save.reset(); setWhich(flip(which, s.id)); }}>{which.length > 1 && which.includes(s.id) && `${which.indexOf(s.id) + 1}. `}{s.name} <span className="num font-normal opacity-80">{s.startTime} to {s.endTime}</span></button>)}</div>{which.length > 1 && <p className="mt-2 text-sm text-slate">Each person rotates through these in order, one day after another.</p>}</fieldset>
        <div className="grid grid-cols-2 gap-4"><label className="text-sm font-medium">From<input type="date" className="input mt-1.5" min={today} value={from} onChange={(e) => { save.reset(); setFrom(e.target.value); if (e.target.value > to) setTo(e.target.value); }} /></label><label className="text-sm font-medium">To<input type="date" className="input mt-1.5" min={from} value={to} onChange={(e) => { save.reset(); setTo(e.target.value); }} /></label></div>
        <fieldset><legend className="label">Days</legend><div className="flex flex-wrap gap-1.5">{["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"].map((d, i) => { const n = (i + 1) % 7; return <button type="button" key={d} aria-pressed={week.includes(n)} className={chip(week.includes(n))} onClick={() => { save.reset(); setWeek(flip(week, n)); }}>{d}</button>; })}</div></fieldset>
        <fieldset><legend className="label">Staff ({who.length} chosen)</legend>
          <input className="input mb-2" placeholder="Find by name" aria-label="Find staff" value={find} onChange={(e) => setFind(e.target.value)} />
          <div className="max-h-48 overflow-y-auto rounded-xl ring-1 ring-line">{people.filter(([, n]) => n.toLowerCase().includes(find.toLowerCase())).map(([id, n]) => <label key={id} className="flex items-center gap-3 border-b border-line/70 px-3 py-2 text-sm last:border-0 hover:bg-cloud"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={who.includes(id)} onChange={() => { save.reset(); setWho(flip(who, id)); }} />{n}</label>)}</div></fieldset>
        {clash ? <Alert tone="warning" title={`${clash.length} clash. Nothing has been saved yet.`}><ul className="mt-1 max-h-32 overflow-y-auto">{clash.map((c, i) => <li key={i}>{c.employeeName}, {date(c.date)}: {c.reason}</li>)}</ul></Alert> : save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

const SHIFT_FIELDS: F[] = [
  { name: "name", label: "Name", required: true }, { name: "kind", label: "Kind", type: "select", required: true, options: [["MORNING", "Morning"], ["AFTERNOON", "Afternoon"], ["NIGHT", "Night"], ["ROTATIONAL", "Rotational"], ["WEEKEND", "Weekend"], ["CUSTOM", "Custom"]] },
  { name: "startTime", label: "Starts", type: "time", required: true }, { name: "endTime", label: "Ends", type: "time", required: true, hint: "A time before the start means the next day." },
  { name: "breakMinutes", label: "Break in minutes", type: "number", min: 0, max: 480, required: true }, { name: "minStaff", label: "Fewest staff needed", type: "number", min: 0, required: true, hint: "0 means no check." },
  { name: "colour", label: "Colour on the roster", type: "colour" }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "In use"], ["INACTIVE", "Not in use"]] },
];

function Types() {
  const q = useH<Shift[]>("/shifts");
  const [edit, setEdit] = useState<Shift | "new" | null>(null);
  return (
    <Card title="Shift times" actions={<Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add shift</Button>}>
      <List q={q} rows={q.data} onOpen={setEdit} empty="No shifts yet." cols={[{ head: "Shift", main: true, cell: (s) => <span className="flex items-center gap-2"><i className="size-3 rounded-full" style={{ background: s.colour }} />{s.name}</span> }, { head: "Time", cell: (s) => <span className="num">{s.startTime} to {s.endTime}</span> }, { head: "Break", right: true, cell: (s) => `${s.breakMinutes} min` }, { head: "Fewest staff", right: true, cell: (s) => s.minStaff || "—" }, { head: "Status", cell: (s) => <Status value={s.status} /> }]} />
      {edit && <FormDialog title={edit === "new" ? "Add shift" : `Edit ${edit.name}`} fields={SHIFT_FIELDS} initial={valuesFrom(SHIFT_FIELDS, edit === "new" ? null : edit, { colour: "#0b8a94", breakMinutes: "0", minStaff: "0", status: "ACTIVE", kind: "CUSTOM" })} say="Shift saved" onClose={() => setEdit(null)} send={() => (edit === "new" ? { path: "/shifts" } : { method: "PUT", path: `/shifts/${edit.id}` })} />}
    </Card>
  );
}
