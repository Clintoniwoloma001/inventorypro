import { X } from "lucide-react";
import { useId, useState } from "react";
import { addDays, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import type { Page } from "../../lib/types";
import { Tile, Tiles } from "./clinical/FrontDesk";
import { TapList } from "./clinical/shared";
import { bodyFrom, DateRange, type F, Fields, List, Pick, query, ReasonDialog, useDepartments, useH, useHospitalTime, useSave, type Values } from "./kit";

interface Named { id: number; name: string }
interface Rule { id: number; name: string; appliesTo: "EVERYBODY" | "CHOSEN"; method: "CASH" | "LEAVE" | "NONE"; freeTimes: number; minMinutes: number; amount: number | null; everyTimes: number; leaveDays: number | null; startsOn: string; endsOn: string | null; setByName: string; endedByName: string | null; people: Named[] | null; leaveTypes: Named[] | null; state: "RUNNING" | "LATER" | "ENDED" | "REPLACED" }
interface Penalty { id: number; fullName: string; employeeNo: string; departmentName: string | null; workDate: string; minutesLate: number; timesLate: number; method: string; amount: number | null; leaveName: string | null; leaveDays: number | null; status: "ACTIVE" | "WAIVED" | "CORRECTED"; endedByName: string | null; endedReason: string | null; ruleName: string; runNo: string | null; runStatus: string | null; refundRunNo: string | null; refundDue: boolean }
interface MyLateness { rule: (Omit<Rule, "leaveTypes"> & { leaveTypes: string[] }) | null; timesLate?: number; penalties: Penalty[] }

const times = (n: number) => (n === 1 ? "once" : n === 2 ? "twice" : `${n} times`);
const days = (n: number) => `${n} ${n === 1 ? "day" : "days"}`;

/** The rule in one or two sentences, the same for the people who set it and the people it applies to. */
export function ruleText(r: Pick<Rule, "method" | "freeTimes" | "minMinutes" | "amount" | "everyTimes" | "leaveDays">, leave: string[]) {
  if (r.method === "NONE") return "No penalty for lateness.";
  const each = r.everyTimes > 1 ? `every ${r.everyTimes} times late` : "each time late";
  const what = r.method === "CASH" ? `${money(r.amount)} is taken from pay for ${each}` : `${days(r.leaveDays ?? 1)} of leave ${r.leaveDays === 1 ? "is" : "are"} taken for ${each}`;
  return [r.freeTimes ? `After being late ${times(r.freeTimes)} in a month, ${what}.` : `${what.charAt(0).toUpperCase()}${what.slice(1)}.`, r.method === "LEAVE" && leave.length && `Taken from ${leave.join(", then ").toLowerCase()}.`, r.minMinutes > 1 && `Counted from ${r.minMinutes} minutes late.`].filter(Boolean).join(" ");
}

const taken = (p: Penalty) => (p.method === "CASH" ? money(p.amount) : p.leaveName ? `${days(p.leaveDays ?? 1)} of ${p.leaveName.toLowerCase()}` : "No leave left to take");
const where = (p: Penalty) => (p.status === "WAIVED" ? `Waived by ${p.endedByName}: ${p.endedReason}` : p.status === "CORRECTED" ? "No longer applies after a change" : p.method !== "CASH" ? "Taken from leave" : !p.runNo ? "On the next payroll" : p.runStatus === "DRAFT" ? `On ${p.runNo}, not approved yet` : `Taken on ${p.runNo}`);
const returned = (p: Penalty) => (p.refundRunNo ? `Given back on ${p.refundRunNo}` : p.refundDue ? "To be given back on the next payroll" : null);

const STATE: Record<Rule["state"], ["green" | "navy" | "slate", string]> = { RUNNING: ["green", "In force"], LATER: ["navy", "Starts later"], ENDED: ["slate", "Ended"], REPLACED: ["slate", "Replaced"] };

export function Lateness() {
  const { today } = useHospitalTime();
  const [range, setRange] = useState([`${addDays(`${today.slice(0, 7)}-01`, -1).slice(0, 7)}-01`, today]);
  const [department, setDepartment] = useState("");
  const [adding, setAdding] = useState(false);
  const [ending, setEnding] = useState<Rule | null>(null);
  const [waive, setWaive] = useState<Penalty | null>(null);
  const [old, setOld] = useState(false);
  const departments = useDepartments();
  const rules = useH<{ rules: Rule[]; mayDecide: boolean; leaveTypes: Named[] }>("/attendance/lateness/rules");
  const q = useH<{ rows: Penalty[]; cash: number; days: number; people: number }>(`/attendance/lateness/penalties${query({ from: range[0], to: range[1], departmentId: department })}`, { keep: true });
  const end = useSave<number>((id) => ({ path: `/attendance/lateness/rules/${id}/end` }), { say: "Penalty ended", then: () => setEnding(null) });
  const may = !!rules.data?.mayDecide, all = rules.data?.rules ?? [], now = all.filter((r) => r.state === "RUNNING" || r.state === "LATER"), shown = old ? all : now;
  return (
    <div className="flex flex-col gap-6">
      <Card title="Penalties for lateness" description={may ? "Set one for everybody, and others for chosen people. A person's own rule is used instead of the one for everybody." : "Set by the hospital's owner or administrator."}
        actions={may && <Button onClick={() => setAdding(true)}>Set a penalty</Button>}>
        <List q={rules} rows={shown} empty="No penalty is set. Lateness is recorded, and nothing is taken." cols={[
          { head: "Penalty", main: true, cell: (r) => <><b className="text-navy">{r.name}</b><span className="mt-0.5 block max-w-md text-sm font-normal text-charcoal">{ruleText(r, (r.leaveTypes ?? []).map((t) => t.name))}</span></> },
          { head: "For", cell: (r) => (r.appliesTo === "EVERYBODY" ? "Everybody" : (r.people ?? []).length > 4 ? <details><summary className="cursor-pointer">{r.people!.length} people</summary>{r.people!.map((p) => p.name).join(", ")}</details> : (r.people ?? []).map((p) => p.name).join(", ")) },
          { head: "From", cell: (r) => <>{date(r.startsOn)}{r.endsOn && r.state !== "REPLACED" && ` to ${date(r.endsOn)}`}<span className="block text-xs text-slate">Set by {r.setByName}</span></> },
          { head: "State", cell: (r) => <span className="whitespace-nowrap"><Badge tone={STATE[r.state][0]}>{STATE[r.state][1]}</Badge></span> },
        ]} actions={may ? (r) => ((r.state === "RUNNING" || r.state === "LATER") && !r.endsOn ? <Button size="sm" variant="secondary" className="whitespace-nowrap" onClick={() => setEnding(r)}>End it</Button> : null) : undefined} />
        {all.length > now.length && <button type="button" className="mt-4 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setOld(!old)}>{old ? "Hide the ended ones" : `Show ${all.length - now.length} ended`}</button>}
      </Card>

      <div>
        <div className="mb-4 flex flex-wrap items-center gap-2"><DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => setRange([a, b])} /><Pick label="Department" value={department} onChange={setDepartment} all="All departments" options={(departments.data ?? []).map((d) => [d.id, d.name])} /></div>
        {q.data && <Tiles><Tile label="People penalised" value={q.data.people} /><Tile label="Cash" value={money(q.data.cash)} /><Tile label="Leave" value={days(q.data.days)} /></Tiles>}
        <Card title="What was taken">
          <List q={q} rows={q.data?.rows} empty="No penalties in these dates." cols={[
            { head: "Name", main: true, cell: (p) => <>{p.fullName}<span className="block text-xs font-normal text-slate">{[p.employeeNo, p.departmentName].filter(Boolean).join(" · ")}</span></> },
            { head: "Day", cell: (p) => date(p.workDate) }, { head: "Late by", right: true, cell: (p) => `${p.minutesLate} min` }, { head: "Times that month", right: true, cell: (p) => p.timesLate },
            { head: "Penalty", cell: (p) => <span className={p.status === "ACTIVE" ? "font-semibold text-navy" : "text-slate line-through"}>{taken(p)}</span> },
            { head: "Where", cell: (p) => <>{where(p)}{returned(p) && <span className="block text-xs text-slate">{returned(p)}</span>}</> },
          ]} actions={may ? (p) => (p.status === "ACTIVE" ? <Button size="sm" variant="ghost" onClick={() => setWaive(p)}>Waive</Button> : null) : undefined} />
        </Card>
      </div>

      {adding && <SetPenalty leaveTypes={rules.data!.leaveTypes} onClose={() => setAdding(false)} />}
      {waive && <ReasonDialog title={`Waive this penalty for ${waive.fullName}?`} intro={`${taken(waive)}, for ${date(waive.workDate)}. ${waive.method === "CASH" ? (waive.runStatus && waive.runStatus !== "DRAFT" ? "It was already taken from pay, so it is added to the next payroll." : "It will not be taken from pay.") : "The leave is put back."}`} submit="Waive it" path={`/attendance/lateness/penalties/${waive.id}/waive`} say="Penalty waived" onClose={() => setWaive(null)} />}
      <Dialog open={!!ending} onClose={() => setEnding(null)} title={`End “${ending?.name ?? ""}”?`} footer={<><Button variant="secondary" onClick={() => setEnding(null)}>Keep it</Button><Button loading={end.isPending} onClick={() => end.mutate(ending!.id)}>End it</Button></>}>
        <p>Nobody is penalised by it from tomorrow. What it has already taken stays, unless you waive it.</p>
      </Dialog>
    </div>
  );
}

const FIELDS = (today: string): F[] => [
  { name: "name", label: "Name", required: true, wide: true, hint: "Staff see this name." },
  { name: "freeTimes", label: "Times late allowed each month", type: "number", min: 0, max: 31, step: 1, required: true, hint: "With 3, the fourth time late is the first one penalised." },
  { name: "minMinutes", label: "Counts as late from (minutes)", type: "number", min: 1, max: 600, step: 1, required: true, show: (v) => v.method !== "NONE" },
  { name: "amount", label: "Amount to take (₦)", type: "number", min: 1, step: "0.01", required: true, show: (v) => v.method === "CASH" },
  { name: "leaveDays", label: "Days of leave to take", type: "number", min: 1, max: 30, step: 1, required: true, show: (v) => v.method === "LEAVE" },
  { name: "everyTimes", label: "For every how many times late", type: "number", min: 1, max: 31, step: 1, required: true, hint: "1 means each time." },
  { name: "startsOn", label: "From", type: "date", min: `${today.slice(0, 7)}-01`, required: true, hint: "It can go back to the first of this month." },
];

function Choice({ legend, value, onChange, options }: { legend: string; value: string; onChange: (v: string) => void; options: [string, string, string?][] }) {
  const name = useId();
  return (
    <fieldset>
      <legend className="label">{legend}</legend>
      <div className="grid gap-2 sm:grid-cols-3">
        {options.map(([k, l, note]) => (
          <label key={k} className={`flex cursor-pointer items-start gap-2.5 rounded-xl border px-3.5 py-2.5 text-sm ${value === k ? "border-emerald bg-emerald-50" : "border-line hover:bg-cloud"}`}>
            <input type="radio" name={name} className="mt-0.5 accent-[var(--color-emerald)]" checked={value === k} onChange={() => onChange(k)} />
            <span><b className="block text-navy">{l}</b>{note && <span className="text-xs text-slate">{note}</span>}</span>
          </label>
        ))}
      </div>
    </fieldset>
  );
}

interface StaffRow { id: number; fullName: string; employeeNo: string; departmentName: string | null }

function SetPenalty({ leaveTypes, onClose }: { leaveTypes: Named[]; onClose: () => void }) {
  const { today } = useHospitalTime();
  const form = useId();
  const [v, setV] = useState<Values>({ name: "Late coming", appliesTo: "EVERYBODY", method: "CASH", freeTimes: "3", minMinutes: "1", amount: "1000", leaveDays: "1", everyTimes: "1", startsOn: today });
  const [people, setPeople] = useState<Map<number, string>>(new Map());
  const [types, setTypes] = useState<number[]>([]);
  const [q, setQ] = useState("");
  const [department, setDepartment] = useState("");
  const term = useDebounced(q, 250);
  const chosen = v.appliesTo === "CHOSEN";
  const departments = useDepartments();
  const staff = useH<Page<StaffRow>>(chosen ? `/staff${query({ q: term, departmentId: department, size: 100 })}` : null, { keep: true });
  const found = staff.data?.items ?? [];
  const fields = FIELDS(today).filter((f) => v.method !== "NONE" || ["name", "startsOn"].includes(f.name));
  const save = useSave<void>(() => ({ path: "/attendance/lateness/rules", body: { freeTimes: 0, ...bodyFrom(fields, v), appliesTo: v.appliesTo, method: v.method, employeeIds: chosen ? [...people.keys()] : null, leaveTypeIds: v.method === "LEAVE" ? types : null } }), { say: "Penalty set", quiet: true, then: onClose });
  const toggle = (id: number, name: string) => setPeople((had) => { const m = new Map(had); if (!m.delete(id)) m.set(id, name); return m; });
  const n = (k: string) => Number(v[k]) || 0;
  return (
    <Dialog open onClose={onClose} title="Set a penalty for lateness" size="lg" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form={form} loading={save.isPending} disabled={(chosen && !people.size) || (v.method === "LEAVE" && !types.length)}>Set penalty</Button></>}>
      <form id={form} className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        <Choice legend="Who it is for" value={String(v.appliesTo)} onChange={(appliesTo) => setV({ ...v, appliesTo, method: appliesTo === "EVERYBODY" && v.method === "NONE" ? "CASH" : v.method })} options={[["EVERYBODY", "Everybody", "Replaces the one for everybody"], ["CHOSEN", "Chosen staff", "One person or many"]]} />
        {chosen && (
          <div>
            {people.size > 0 && <ul className="mb-3 flex flex-wrap gap-1.5" aria-label="Chosen">{[...people].map(([id, name]) => <li key={id}><button type="button" onClick={() => toggle(id, name)} aria-label={`Remove ${name}`} className="inline-flex items-center gap-1 rounded-full bg-emerald-50 py-1 pl-3 pr-2 text-sm font-semibold text-emerald-600 ring-1 ring-emerald/30">{name}<X className="size-3.5" aria-hidden /></button></li>)}</ul>}
            <div className="mb-3 flex flex-wrap items-center gap-2"><Pick label="Department" value={department} onChange={setDepartment} all="All departments" options={(departments.data ?? []).map((d) => [d.id, d.name])} />{found.length > 1 && <Button type="button" size="sm" variant="secondary" onClick={() => setPeople(new Map([...people, ...found.map((p) => [p.id, p.fullName] as const)]))}>Choose all {found.length} listed</Button>}</div>
            <TapList label="Staff" placeholder="Search staff by name or number" loading={staff.isFetching && !staff.data} onSearch={setQ} chosen={[...people.keys()].map(String)} options={found.map((p) => ({ key: String(p.id), name: p.fullName, note: [p.employeeNo, p.departmentName].filter(Boolean).join(" · ") }))} onToggle={(o) => toggle(Number(o.key), o.name)} />
          </div>
        )}
        <Choice legend="What is taken" value={String(v.method)} onChange={(method) => setV({ ...v, method })} options={[["CASH", "Cash", "Comes off their pay"], ["LEAVE", "Leave", "Comes off their leave balance"], ...(chosen ? [["NONE", "Nothing", "Leave these people out"] as [string, string, string]] : [])]} />
        {v.method === "LEAVE" && (
          <fieldset>
            <legend className="label">Take it from</legend>
            <div className="flex flex-wrap gap-2">{leaveTypes.map((t) => { const at = types.indexOf(t.id); return <button key={t.id} type="button" aria-pressed={at >= 0} onClick={() => setTypes(at >= 0 ? types.filter((x) => x !== t.id) : [...types, t.id])} className={`rounded-xl border px-3.5 py-2 text-sm font-semibold ${at >= 0 ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line text-navy hover:bg-cloud"}`}>{at >= 0 && types.length > 1 && `${at + 1}. `}{t.name}</button>; })}</div>
            <p className="mt-1.5 text-sm text-slate">If you choose more than one, the first is used until it runs out, then the next.</p>
          </fieldset>
        )}
        <Fields fields={fields} values={v} set={setV} />
        <p className="rounded-xl bg-cloud px-4 py-3 text-sm font-medium text-navy">{ruleText({ method: v.method as Rule["method"], freeTimes: n("freeTimes"), minMinutes: n("minMinutes"), amount: n("amount"), everyTimes: n("everyTimes"), leaveDays: n("leaveDays") }, types.map((id) => leaveTypes.find((t) => t.id === id)!.name))}</p>
        {v.method === "CASH" && <p className="text-sm text-slate">It is taken on the next payroll and shown on the payslip. Nigerian labour law limits what may be taken from wages as a fine, so check this with your lawyer and your staff contracts first.</p>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

/** On a person's own attendance page: how often late this month, and what it has cost. */
export function MyLateness() {
  const q = useH<MyLateness>("/attendance/lateness/mine");
  if (q.isLoading) return <Spinner />;
  const d = q.data;
  if (!d?.rule && !d?.penalties.length) return null;
  const late = d.timesLate ?? 0;
  return (
    <Card title="Lateness this month" description={d.rule ? ruleText(d.rule, d.rule.leaveTypes) : undefined}>
      <p className="text-sm">{late ? <>You have been late <b className="text-navy">{times(late)}</b>{d.rule && (late <= d.rule.freeTimes ? `, of the ${d.rule.freeTimes} allowed.` : ", which is more than is allowed.")}{!d.rule && "."}</> : "You have not been late."}</p>
      {d.penalties.length > 0 && <div className="mt-4"><List rows={d.penalties} empty="" cols={[{ head: "Day", main: true, cell: (p) => date(p.workDate) }, { head: "Late by", right: true, cell: (p) => `${p.minutesLate} min` }, { head: "Penalty", cell: (p) => <span className={p.status === "ACTIVE" ? "" : "line-through"}>{taken(p)}</span> }, { head: "Where", cell: (p) => <>{where(p)}{returned(p) && <span className="block text-xs text-slate">{returned(p)}</span>}</> }]} /></div>}
    </Card>
  );
}
