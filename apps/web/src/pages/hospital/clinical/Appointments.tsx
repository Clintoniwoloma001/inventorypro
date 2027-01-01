import { Copy, ExternalLink, Plus, Trash2 } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, NumInput, SearchBox, Tabs, useCan, useDebounced, useToast } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner, Toggle } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { useUserSession } from "../../../lib/session";
import { Combobox, DateRange, FormDialog, List, Pick, query, ReasonDialog, sentence, Status, useH, useHospitalTime, useSave, type F } from "../kit";
import { BookDialog, useDoctors, useSetup, type Appointment, type Doctor } from "./booking";
import { Chips, Trail } from "./shared";

const WEEK: [number, string][] = [[1, "Monday"], [2, "Tuesday"], [3, "Wednesday"], [4, "Thursday"], [5, "Friday"], [6, "Saturday"], [7, "Sunday"]];

export function Appointments() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const view = params.get("view") ?? "LIST", settings = can("appointments.settings"), manage = can("appointments.manage");
  const need = useH<Appointment[]>("/appointments/need-time", { every: 60_000 });
  const [booking, setBooking] = useState(false);
  return (
    <>
      <PageHeader title="Appointments" actions={manage && <Button onClick={() => setBooking(true)}><Plus className="size-4" aria-hidden />Book</Button>} />
      <Tabs value={view} onChange={(v) => setParams(v === "LIST" ? {} : { view: v })} tabs={[{ value: "LIST", label: "Bookings" }, { value: "NEEDS", label: `Need a new time${need.data?.length ? ` (${need.data.length})` : ""}` }, { value: "WAITING", label: "Waiting list" }, { value: "FOLLOW", label: "To call back" }, { value: "DOCTORS", label: "Doctors' schedules" }, { value: "DAYS", label: "Closed and extra days" }, { value: "LINKS", label: "Booking links", hidden: !settings }, { value: "KINDS", label: "Specialties and kinds", hidden: !settings }]} />
      {view === "LIST" ? <Bookings /> : view === "NEEDS" ? <Card description="The doctor is no longer available at these times. Each patient with an email has been asked to choose a new time. Nobody is moved without agreeing.">{<Rows q={need} empty="Nobody needs a new time" />}</Card> : view === "WAITING" ? <Waiting /> : view === "FOLLOW" ? <FollowUps /> : view === "DOCTORS" ? <Doctors /> : view === "DAYS" ? <Exceptions /> : view === "LINKS" ? <Links /> : <Kinds />}
      {booking && <BookDialog onClose={() => setBooking(false)} />}
    </>
  );
}

function Bookings() {
  const { today } = useHospitalTime();
  const [params] = useSearchParams();
  const start = params.get("date") ?? today;
  const can = useCan(), { me } = useUserSession();
  const both = !!me?.employee && can("clinical.consult") && can("clinical.assign", "management.view", "appointments.manage");
  const [f, setF] = useState({ from: start, to: start, doctorId: "", status: "", mine: both });
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const doctors = useDoctors();
  const list = useH<Appointment[]>(`/appointments${query({ ...f, q: term })}`, { every: 30_000, keep: true });
  const near: [string, string, string][] = [["Today", today, today], ["Tomorrow", addDays(today, 1), addDays(today, 1)], ["Next 7 days", today, addDays(today, 6)]];
  const rows = list.data ?? [], n = (...s: string[]) => rows.filter((r) => s.includes(r.status)).length;
  return (
    <>
    {both && <div className="mb-4"><Chips label="Whose" options={[["MINE", "My bookings"], ["ALL", "Whole hospital"]]} value={f.mine ? "MINE" : "ALL"} onChange={(v) => setF({ ...f, mine: v === "MINE", doctorId: "" })} /></div>}
    <Card>
      <div className="mb-4 flex flex-col gap-3">
        <div className="flex flex-wrap items-center gap-2">{near.map(([l, a, b]) => <Button key={l} size="sm" variant={f.from === a && f.to === b ? "navy" : "secondary"} onClick={() => setF({ ...f, from: a, to: b })}>{l}</Button>)}<DateRange from={f.from} to={f.to} onChange={(from, to) => setF({ ...f, from, to })} /></div>
        <div className="flex flex-wrap items-center gap-2"><SearchBox value={q} onChange={setQ} placeholder="Name, phone or reference" /><Combobox label="Doctor" all="All doctors" value={f.doctorId} options={(doctors.data ?? []).map((d) => ({ id: d.id, label: d.displayName, note: d.specialtyName }))} onChange={(doctorId) => setF({ ...f, doctorId })} /><Pick label="Status" value={f.status} onChange={(status) => setF({ ...f, status })} all="Any status" options={["CONFIRMED", "ARRIVED", "IN_PROGRESS", "COMPLETED", "NO_SHOW", "CANCELLED", "NEEDS_NEW_TIME"].map((s) => [s, { CONFIRMED: "Booked", ARRIVED: "Arrived", IN_PROGRESS: "In progress", COMPLETED: "Done", NO_SHOW: "Did not come", CANCELLED: "Cancelled", NEEDS_NEW_TIME: "Needs a new time" }[s]!] as [string, string])} /></div>
        {rows.length > 0 && <p className="text-sm text-slate">{rows.length} booked, {n("ARRIVED", "IN_PROGRESS", "COMPLETED")} came, {n("NO_SHOW")} did not come, {n("CANCELLED")} cancelled, {rows.filter((r) => r.source === "PUBLIC").length} booked online</p>}
      </div>
      <Rows q={list} empty="No appointments on these dates" />
    </Card>
    </>
  );
}

function Rows({ q, empty }: { q: { data?: Appointment[]; isLoading: boolean; error: unknown }; empty: string }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [open, setOpen] = useState<Appointment | null>(null);
  const [move, setMove] = useState<Appointment | null>(null);
  const [close, setClose] = useState<[Appointment, "CANCELLED" | "NO_SHOW"] | null>(null);
  const manage = can("appointments.manage");
  return (
    <>
      <List q={q} rows={q.data} onOpen={setOpen} empty={empty} cols={[{ head: "When", main: true, cell: (r) => stamp(r.startsAt) }, { head: "Patient", cell: (r) => <>{r.patientName ?? r.fullName}<span className="block text-xs text-slate">{r.patientNo ?? r.phone}</span></> }, { head: "Doctor", cell: (r) => <>{r.doctorName}<span className="block text-xs text-slate">{r.specialtyName}</span></> }, { head: "For", cell: (r) => <>{r.typeName}{r.complaint && <span className="block text-xs text-slate">{r.complaint}</span>}</> }, { head: "Status", cell: (r) => <span className="flex flex-wrap gap-1"><Status value={r.status} />{r.source === "PUBLIC" && <Badge>Online</Badge>}{r.exceptionReason && <Badge tone="gold">Beyond the limit</Badge>}</span> }]}
        actions={manage ? (r) => ["PENDING", "CONFIRMED", "NEEDS_NEW_TIME"].includes(r.status) && <><Button size="sm" variant="secondary" onClick={() => setMove(r)}>Move</Button>{r.status !== "NEEDS_NEW_TIME" && new Date(r.startsAt) < new Date() && <Button size="sm" variant="ghost" onClick={() => setClose([r, "NO_SHOW"])}>Did not come</Button>}<Button size="sm" variant="ghost" onClick={() => setClose([r, "CANCELLED"])}>Cancel</Button></> : undefined} />
      {open && <Details id={open.id} onClose={() => setOpen(null)} />}
      {move && <BookDialog move={move} onClose={() => setMove(null)} />}
      {close && <ReasonDialog title={close[1] === "CANCELLED" ? `Cancel ${close[0].fullName}'s appointment?` : `${close[0].fullName} did not come?`} danger={close[1] === "CANCELLED"} required={close[1] === "CANCELLED"} submit={close[1] === "CANCELLED" ? "Cancel the appointment" : "Record"} path={`/appointments/${close[0].id}/close`} extra={{ status: close[1] }} say="Recorded" onClose={() => setClose(null)} />}
    </>
  );
}

function Details({ id, onClose }: { id: number; onClose: () => void }) {
  const { stamp } = useHospitalTime();
  const q = useH<Appointment>(`/appointments/${id}`);
  const a = q.data;
  return <Dialog open onClose={onClose} size="lg" title={a ? `${a.fullName}, ${a.bookingRef}` : "Appointment"}>{!a ? <Spinner /> : <div className="flex flex-col gap-5"><p className="text-sm"><b className="text-navy">{stamp(a.startsAt)}</b> with {a.doctorName}<span className="block text-slate">{[a.phone, a.email, a.returningPatient && "says they have been here before", a.claimedMrn && `gave number ${a.claimedMrn}`].filter(Boolean).join(" · ")}</span></p>{a.complaint && <p className="text-sm">{a.complaint}</p>}{a.exceptionReason && <Alert tone="warning" title="Booked beyond the daily limit">{a.exceptionByName}: {a.exceptionReason}</Alert>}<CopyLine label="The patient's own page" text={location.origin + new URL(a.link, location.origin).pathname} /><Trail rows={(a.history ?? [])} /></div>}</Dialog>;
}

function CopyLine({ label, text, open }: { label: string; text: string; open?: boolean }) {
  const toast = useToast();
  return <div><p className="label">{label}</p><div className="flex gap-2"><input readOnly className="input num min-w-0 flex-1 text-sm" aria-label={label} value={text} onFocus={(e) => e.target.select()} /><Button variant="secondary" aria-label={`Copy ${label.toLowerCase()}`} onClick={() => navigator.clipboard.writeText(text).then(() => toast({ tone: "success", title: "Copied" }))}><Copy className="size-4" /></Button>{open && <a href={text} target="_blank" rel="noreferrer"><Button variant="secondary" aria-label="Open the page"><ExternalLink className="size-4" /></Button></a>}</div></div>;
}

interface Wait { id: number; fullName: string; phone: string; email: string | null; wantedDate: string; doctorId: number; doctorName: string; typeName: string; status: string }
function Waiting() {
  const q = useH<Wait[]>("/appointments/waiting");
  const save = useSave<{ id: number; status: string }, unknown>((v) => ({ path: `/appointments/waiting/${v.id}`, body: { status: v.status } }), { say: "Saved" });
  const [book, setBook] = useState<Wait | null>(null);
  return <Card><List q={q} rows={q.data} empty="Nobody is waiting for a place" cols={[{ head: "Person", main: true, cell: (r) => <>{r.fullName}<span className="num block text-xs font-normal text-slate">{r.phone}</span></> }, { head: "Wants", cell: (r) => `${r.doctorName}, ${date(r.wantedDate)}` }, { head: "Kind", cell: (r) => r.typeName }, { head: "Status", cell: (r) => <Badge tone={r.status === "CONTACTED" ? "navy" : "gold"}>{r.status === "CONTACTED" ? "Called" : "Waiting"}</Badge> }]} actions={(r) => <>{r.status === "WAITING" && <Button size="sm" variant="secondary" onClick={() => save.mutate({ id: r.id, status: "CONTACTED" })}>Called</Button>}<Button size="sm" onClick={() => setBook(r)}>Book</Button><Button size="sm" variant="ghost" onClick={() => save.mutate({ id: r.id, status: "CLOSED" })}>Remove</Button></>} />{book && <BookDialog doctorId={book.doctorId} title={`Book ${book.fullName}, ${book.phone}`} onClose={() => setBook(null)} onDone={() => save.mutate({ id: book.id, status: "BOOKED" })} />}</Card>;
}

interface Follow { encounterId: number; followUpOn: string; patientId: number; patientNo: string; patientName: string; phone: string | null; clinicianName: string | null; doctorId: number | null }
function FollowUps() {
  const q = useH<Follow[]>("/appointments/follow-ups");
  const { today } = useHospitalTime();
  const [book, setBook] = useState<Follow | null>(null);
  return <Card description="Patients a doctor asked to come back, with no appointment yet."><List q={q} rows={q.data} keyOf={(r) => r.encounterId} empty="Nobody to call back this week" cols={[{ head: "Patient", main: true, cell: (r) => <>{r.patientName}<span className="num block text-xs font-normal text-slate">{r.patientNo}</span></> }, { head: "Phone", cell: (r) => r.phone ?? "—" }, { head: "Due", cell: (r) => <span className={r.followUpOn < today ? "font-semibold text-danger" : ""}>{date(r.followUpOn)}</span> }, { head: "Doctor", cell: (r) => r.clinicianName ?? "—" }]} actions={(r) => <Button size="sm" onClick={() => setBook(r)}>Book</Button>} />{book && <BookDialog doctorId={book.doctorId ?? undefined} patient={{ id: book.patientId, patientNo: book.patientNo, fullName: book.patientName, sex: null, dateOfBirth: null }} title={`Book ${book.patientName}`} onClose={() => setBook(null)} />}</Card>;
}

function Doctors() {
  const can = useCan();
  const q = useDoctors();
  const [edit, setEdit] = useState<Doctor | "new" | null>(null);
  const settings = can("appointments.settings"), t = (s: string) => s.slice(0, 5);
  return (
    <Card actions={settings && <Button size="sm" onClick={() => setEdit("new")}>Add a doctor</Button>} title="Doctors' schedules">
      {q.isLoading ? <Spinner /> : !q.data?.length ? <Empty title="No doctor has a schedule yet" /> : <ul className="divide-y divide-line">{q.data.map((d) => <li key={d.id} className="flex flex-wrap items-start gap-4 py-4 first:pt-0"><div className="min-w-48 flex-1"><b className="text-navy">{d.displayName}</b><p className="text-sm text-slate">{[d.specialtyName, d.designation].filter(Boolean).join(", ")}</p><p className="mt-1 flex flex-wrap gap-1.5"><Badge tone="navy">{d.maxPerDay} patients a day</Badge><Badge>{d.slotMinutes} min each</Badge>{d.publicBooking ? <Badge tone="green">Online booking on</Badge> : <Badge>Staff booking only</Badge>}{d.followRoster && <Badge>Follows shifts</Badge>}</p></div><ul className="min-w-56 flex-1 text-sm">{WEEK.filter(([w]) => d.sessions.some((s) => s.weekday === w)).map(([w, l]) => <li key={w} className="flex gap-3"><span className="w-24 text-slate">{l}</span><span className="num">{d.sessions.filter((s) => s.weekday === w).map((s) => `${t(s.startTime)} to ${t(s.endTime)}${s.breakStart ? ` (break ${t(s.breakStart)} to ${t(s.breakEnd!)})` : ""}`).join(", ")}</span></li>)}</ul>{settings && <Button size="sm" variant="secondary" onClick={() => setEdit(d)}>Change</Button>}</li>)}</ul>}
      {edit && <Schedule doctor={edit === "new" ? undefined : edit} onClose={() => setEdit(null)} />}
    </Card>
  );
}

interface Sess { weekday: number; startTime: string; endTime: string; breakStart: string; breakEnd: string; maxPatients: string }
function Schedule({ doctor: d, onClose }: { doctor?: Doctor; onClose: () => void }) {
  const setup = useSetup();
  const [f, setF] = useState({ employeeId: String(d?.employeeId ?? ""), specialtyId: String(d?.specialtyId ?? ""), displayName: d?.displayName ?? "", designation: d?.designation ?? "", bio: d?.bio ?? "", publicBooking: d?.publicBooking ?? true, slotMinutes: String(d?.slotMinutes ?? 20), maxPerDay: String(d?.maxPerDay ?? 15), followRoster: d?.followRoster ?? false });
  const [s, setS] = useState<Sess[]>(() => (d?.sessions ?? []).map((x) => ({ weekday: x.weekday, startTime: x.startTime.slice(0, 5), endTime: x.endTime.slice(0, 5), breakStart: x.breakStart?.slice(0, 5) ?? "", breakEnd: x.breakEnd?.slice(0, 5) ?? "", maxPatients: x.maxPatients ? String(x.maxPatients) : "" })));
  const save = useSave<void, unknown>(() => ({ method: d ? "PUT" : "POST", path: d ? `/appointments/doctors/${d.id}` : "/appointments/doctors", body: { ...f, employeeId: Number(f.employeeId), specialtyId: Number(f.specialtyId), slotMinutes: Number(f.slotMinutes), maxPerDay: Number(f.maxPerDay), designation: f.designation || null, bio: f.bio || null, sessions: s.map((x) => ({ ...x, breakStart: x.breakStart || null, breakEnd: x.breakEnd || null, maxPatients: x.maxPatients ? Number(x.maxPatients) : null })) } }), { say: "Schedule saved", quiet: true, then: onClose });
  const change = (i: number, p: Partial<Sess>) => setS(s.map((x, n) => (n === i ? { ...x, ...p } : x)));
  const last = s[s.length - 1];
  return (
    <Dialog open onClose={onClose} size="xl" title={d ? `${d.displayName}'s schedule` : "Add a doctor"} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!f.employeeId || !f.specialtyId || !f.displayName.trim()} loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="flex flex-col gap-5">
        <div className="grid gap-4 sm:grid-cols-2">
          {!d && <div><p className="label">Staff member</p><Combobox wide label="Staff member" all="Choose" value={f.employeeId} options={(setup.data?.staff ?? []).map((x) => ({ id: x.id, label: x.fullName, note: x.jobTitle }))} onChange={(employeeId) => setF({ ...f, employeeId, displayName: f.displayName || (setup.data?.staff.find((x) => String(x.id) === employeeId)?.fullName ?? "") })} /></div>}
          <Input label="Name patients see" value={f.displayName} onChange={(e) => setF({ ...f, displayName: e.target.value })} />
          <Field label="Specialty" htmlFor="sp"><select id="sp" className="input" value={f.specialtyId} onChange={(e) => setF({ ...f, specialtyId: e.target.value })}><option value="">Choose…</option>{(setup.data?.specialties ?? []).filter((x) => x.status === "ACTIVE").map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</select></Field>
          <Input label="Title (optional)" placeholder="Consultant" value={f.designation} onChange={(e) => setF({ ...f, designation: e.target.value })} />
          <Field label="Most patients in a day" hint="New bookings go to the next free day once this is reached."><NumInput label="Most patients in a day" min={1} value={f.maxPerDay} onChange={(v) => setF({ ...f, maxPerDay: v })} /></Field>
          <Field label="Minutes for each patient"><NumInput label="Minutes for each patient" min={5} value={f.slotMinutes} onChange={(v) => setF({ ...f, slotMinutes: v })} /></Field>
        </div>
        <Field label="About the doctor (optional)" htmlFor="bio"><textarea id="bio" rows={2} className="input" value={f.bio} onChange={(e) => setF({ ...f, bio: e.target.value })} /></Field>
        <Toggle checked={f.publicBooking} onChange={(publicBooking) => setF({ ...f, publicBooking })} label="Patients can book online" />
        <Toggle checked={f.followRoster} onChange={(followRoster) => setF({ ...f, followRoster })} label="Only on days with a shift" description="Days without a planned shift are closed for booking." />
        <div><p className="label">Weekly hours</p><ul className="flex flex-col gap-2">{s.map((x, i) => <li key={i} className="flex flex-wrap items-center gap-2 rounded-xl bg-cloud p-2.5 text-sm"><select aria-label="Day" className="input w-auto py-2" value={x.weekday} onChange={(e) => change(i, { weekday: Number(e.target.value) })}>{WEEK.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select><input type="time" aria-label="From" className="input w-auto py-2" value={x.startTime} onChange={(e) => change(i, { startTime: e.target.value })} />to<input type="time" aria-label="To" className="input w-auto py-2" value={x.endTime} onChange={(e) => change(i, { endTime: e.target.value })} /><span className="ml-2 text-slate">break</span><input type="time" aria-label="Break from" className="input w-auto py-2" value={x.breakStart} onChange={(e) => change(i, { breakStart: e.target.value })} /><input type="time" aria-label="Break to" className="input w-auto py-2" value={x.breakEnd} onChange={(e) => change(i, { breakEnd: e.target.value })} /><NumInput label="Most in this session" placeholder="Most" className="w-20" min={1} value={x.maxPatients} onChange={(v) => change(i, { maxPatients: v })} /><button type="button" className="ml-auto p-1.5 text-slate hover:text-danger" aria-label="Remove" onClick={() => setS(s.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></li>)}</ul>
          <Button size="sm" variant="secondary" className="mt-2" onClick={() => setS([...s, last ? { ...last, weekday: last.weekday % 7 + 1 } : { weekday: 1, startTime: "09:00", endTime: "13:00", breakStart: "", breakEnd: "", maxPatients: "" }])}><Plus className="size-4" aria-hidden />Add hours</Button></div>
        {d && <p className="text-sm text-slate">Patients already booked keep their times. To cancel a day, use Closed and extra days.</p>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

interface Exc { id: number; doctorName: string | null; kind: string; fromDate: string; toDate: string; startTime: string | null; endTime: string | null; maxPatients: number | null; reason: string }
const EXC: Record<string, string> = { BLOCKED: "Not available", HOLIDAY: "Hospital closed", EXTRA: "Extra hours", LIMIT: "Different daily limit" };
function Exceptions() {
  const can = useCan();
  const { today } = useHospitalTime();
  const q = useH<Exc[]>("/appointments/exceptions");
  const doctors = useDoctors();
  const [open, setOpen] = useState(false);
  const [f, setF] = useState({ doctorId: "", kind: "BLOCKED", from: today, to: today, start: "", end: "", max: "", reason: "" });
  const [told, setTold] = useState<{ affected: number; withoutEmail: number } | null>(null);
  const save = useSave<boolean, { affected: number; withoutEmail: number }>((confirmed) => ({ path: "/appointments/exceptions", body: { doctorId: f.doctorId ? Number(f.doctorId) : null, kind: f.kind, fromDate: f.from, toDate: f.to, startTime: f.start || null, endTime: f.end || null, maxPatients: f.max ? Number(f.max) : null, reason: f.reason, confirmed } }), { say: "Saved", quiet: true, then: (r) => { setOpen(false); if (Number(r.affected) > 0) setTold(r); } });
  const drop = useSave<number, unknown>((id) => ({ method: "DELETE", path: `/appointments/exceptions/${id}` }), { say: "Removed" });
  const booked = save.error instanceof ApiError && save.error.code === "PATIENTS_BOOKED";
  return (
    <Card title="Closed and extra days" actions={can("appointments.exceptions", "appointments.settings") && <Button size="sm" onClick={() => { save.reset(); setOpen(true); }}>Add</Button>}>
      {told && <div className="mb-4"><Alert tone="warning" title={`${told.affected} patient${Number(told.affected) === 1 ? "" : "s"} must choose a new time`}>Those with an email have been asked. {Number(told.withoutEmail) > 0 && `Call the ${told.withoutEmail} without one, from Need a new time.`}</Alert></div>}
      <List q={q} rows={q.data} empty="No closed or extra days ahead" cols={[{ head: "Who", main: true, cell: (r) => r.doctorName ?? "The whole hospital" }, { head: "What", cell: (r) => `${EXC[r.kind]}${r.maxPatients ? `, ${r.maxPatients} patients` : ""}` }, { head: "When", cell: (r) => `${date(r.fromDate)}${r.toDate !== r.fromDate ? ` to ${date(r.toDate)}` : ""}${r.startTime ? `, ${r.startTime.slice(0, 5)} to ${r.endTime!.slice(0, 5)}` : ""}` }, { head: "Why", cell: (r) => r.reason }]} actions={can("appointments.exceptions", "appointments.settings") ? (r) => <Button size="sm" variant="ghost" onClick={() => drop.mutate(r.id)}>Remove</Button> : undefined} />
      {open && <Dialog open onClose={() => setOpen(false)} size="lg" title="Closed or extra day" footer={<><Button variant="secondary" onClick={() => setOpen(false)}>Cancel</Button><Button variant={booked ? "danger" : "primary"} disabled={f.reason.trim().length < 3 || (["EXTRA", "LIMIT"].includes(f.kind) && !f.doctorId)} loading={save.isPending} onClick={() => save.mutate(booked)}>{booked ? "Close it and ask patients to choose again" : "Save"}</Button></>}>
        <div className="flex flex-col gap-4"><div className="grid gap-4 sm:grid-cols-2"><Field label="What" htmlFor="xk"><select id="xk" className="input" value={f.kind} onChange={(e) => { save.reset(); setF({ ...f, kind: e.target.value, doctorId: e.target.value === "HOLIDAY" ? "" : f.doctorId }); }}>{Object.entries(EXC).map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></Field>{f.kind !== "HOLIDAY" && <div><p className="label">Doctor</p><Combobox wide label="Doctor" all="Choose a doctor" value={f.doctorId} options={(doctors.data ?? []).map((d) => ({ id: d.id, label: d.displayName }))} onChange={(doctorId) => setF({ ...f, doctorId })} /></div>}<Input label="From" type="date" min={today} value={f.from} onChange={(e) => setF({ ...f, from: e.target.value, to: f.to < e.target.value ? e.target.value : f.to })} /><Input label="To" type="date" min={f.from} value={f.to} onChange={(e) => setF({ ...f, to: e.target.value })} />{f.kind === "LIMIT" ? <Field label="Most patients"><NumInput label="Most patients" min={1} value={f.max} onChange={(max) => setF({ ...f, max })} /></Field> : f.kind !== "HOLIDAY" && <><Input label={f.kind === "EXTRA" ? "Start" : "Start (empty for all day)"} type="time" value={f.start} onChange={(e) => setF({ ...f, start: e.target.value })} /><Input label="End" type="time" value={f.end} onChange={(e) => setF({ ...f, end: e.target.value })} /></>}</div><Input label="Reason" value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} />{save.error && <Alert tone={booked ? "warning" : "error"}>{errorMessage(save.error)}</Alert>}</div>
      </Dialog>}
    </Card>
  );
}

interface LinkRow { id: number; slug: string; name: string; specialtyId: number | null; doctorId: number | null; specialtyName: string | null; doctorName: string | null; heading: string | null; message: string | null; expiresOn: string | null; status: string; booked: number; createdAt: string }
function Links() {
  const q = useH<LinkRow[]>("/appointments/links");
  const setup = useSetup(), doctors = useDoctors();
  const [edit, setEdit] = useState<LinkRow | "new" | null>(null);
  const [share, setShare] = useState<LinkRow | null>(null);
  const [swap, setSwap] = useState<LinkRow | null>(null);
  const body = (l: LinkRow) => ({ name: l.name, specialtyId: l.specialtyId, doctorId: l.doctorId, heading: l.heading, message: l.message, expiresOn: l.expiresOn });
  const save = useSave<[LinkRow, string], unknown>(([l, status]) => ({ method: "PUT", path: `/appointments/links/${l.id}`, body: { ...body(l), status } }), { say: "Saved" });
  const fresh = useSave<LinkRow>((l) => ({ path: "/appointments/links", body: { ...body(l), status: "ACTIVE" } }), { say: "New address made, the old one is off", then: (_, l) => { save.mutate([l, "INACTIVE"]); setSwap(null); } });
  const fields: F[] = [{ name: "name", label: "Name for staff", required: true }, { name: "expiresOn", label: "Works until", type: "date", hint: "Empty means it does not end." }, { name: "specialtyId", label: "Only this specialty", type: "select", options: (setup.data?.specialties ?? []).map((s) => [s.id, s.name]) }, { name: "doctorId", label: "Only this doctor", type: "select", options: (doctors.data ?? []).map((d) => [d.id, d.displayName]) }, { name: "heading", label: "Heading on the page", wide: true }, { name: "message", label: "Message on the page", type: "textarea", wide: true }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "On"], ["INACTIVE", "Off"]] }];
  const url = (l: LinkRow) => `${location.origin}/book/${l.slug}`;
  return (
    <Card title="Booking links" description="Each address opens only the booking page. It never leads into the hospital's own system." actions={<Button size="sm" onClick={() => setEdit("new")}>New link</Button>}>
      <List q={q} rows={q.data} empty="No booking link yet" cols={[{ head: "Link", main: true, cell: (r) => r.name }, { head: "For", cell: (r) => r.doctorName ?? r.specialtyName ?? "Every doctor online" }, { head: "Booked", right: true, cell: (r) => r.booked }, { head: "Works until", cell: (r) => (r.expiresOn ? date(r.expiresOn) : "No end") }, { head: "Status", cell: (r) => <Badge tone={r.status === "ACTIVE" ? "green" : "slate"}>{r.status === "ACTIVE" ? "On" : "Off"}</Badge> }]} actions={(r) => <>{r.status === "ACTIVE" && <Button size="sm" onClick={() => setShare(r)}>Share</Button>}<Button size="sm" variant="secondary" onClick={() => setEdit(r)}>Change</Button>{r.status === "ACTIVE" && <Button size="sm" variant="ghost" onClick={() => setSwap(r)}>New address</Button>}<Button size="sm" variant="ghost" onClick={() => save.mutate([r, r.status === "ACTIVE" ? "INACTIVE" : "ACTIVE"])}>{r.status === "ACTIVE" ? "Turn off" : "Turn on"}</Button></>} />
      {edit && <FormDialog title={edit === "new" ? "New booking link" : "Change the link"} fields={fields} initial={edit === "new" ? { name: "", expiresOn: "", specialtyId: "", doctorId: "", heading: "", message: "", status: "ACTIVE" } : Object.fromEntries(fields.map((x) => [x.name, String((edit as unknown as Record<string, unknown>)[x.name] ?? "")]))} say="Link saved" onClose={() => setEdit(null)} send={() => ({ method: edit === "new" ? "POST" : "PUT", path: edit === "new" ? "/appointments/links" : `/appointments/links/${edit.id}` })} />}
      {share && <Dialog open onClose={() => setShare(null)} size="lg" title={share.name}><div className="flex flex-col gap-5"><CopyLine open label="Address" text={url(share)} /><CopyLine label="For your website" text={`<iframe src="${url(share)}" title="Book an appointment" style="width:100%;height:900px;border:0"></iframe>`} /><div><p className="label">How it looks</p><iframe src={`/book/${share.slug}`} title="Booking page" className="h-96 w-full rounded-xl border border-line" /></div></div></Dialog>}
      {swap && <Dialog open onClose={() => setSwap(null)} title="Make a new address?" footer={<><Button variant="secondary" onClick={() => setSwap(null)}>Keep the old one</Button><Button loading={fresh.isPending} onClick={() => fresh.mutate(swap)}>Make a new address</Button></>}><p className="text-sm">The old address stops working at once. Patients already booked keep their appointments.</p></Dialog>}
    </Card>
  );
}

function Kinds() {
  const q = useSetup();
  const [spec, setSpec] = useState<{ id?: number; row?: object } | null>(null), [kind, setKind] = useState<{ id?: number; row?: object } | null>(null);
  const on: F = { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "In use"], ["INACTIVE", "Not in use"]] };
  const first = (row: object | undefined, names: string[]) => Object.fromEntries(names.map((n) => { const v = (row as Record<string, unknown> | undefined)?.[n]; return [n, typeof v === "boolean" ? v : String(v ?? (n === "status" ? "ACTIVE" : n === "encounterKind" ? "OUTPATIENT" : ""))]; }));
  return (
    <div className="grid items-start gap-6 lg:grid-cols-2">
      <Card title="Specialties" actions={<Button size="sm" onClick={() => setSpec({})}>Add</Button>}><List q={q} rows={q.data?.specialties} onOpen={(r) => setSpec({ id: r.id, row: r })} empty="None yet" cols={[{ head: "Specialty", main: true, cell: (r) => r.name }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} /></Card>
      <Card title="Kinds of appointment" actions={<Button size="sm" onClick={() => setKind({})}>Add</Button>}><List q={q} rows={q.data?.types} onOpen={(r) => setKind({ id: r.id, row: r })} empty="None yet" cols={[{ head: "Kind", main: true, cell: (r) => r.name }, { head: "Visit", cell: (r) => sentence(r.encounterKind) }, { head: "Online", cell: (r) => (r.publicBooking ? "Yes" : "No") }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} /></Card>
      {spec && <FormDialog title="Specialty" fields={[{ name: "name", label: "Name", required: true }, on, { name: "description", label: "Description", wide: true }]} initial={first(spec.row, ["name", "status", "description"])} say="Saved" onClose={() => setSpec(null)} send={() => ({ method: spec.id ? "PUT" : "POST", path: `/appointments/specialties${spec.id ? `/${spec.id}` : ""}` })} />}
      {kind && <FormDialog title="Kind of appointment" fields={[{ name: "name", label: "Name", required: true }, { name: "encounterKind", label: "Opens as", type: "select", required: true, options: [["OUTPATIENT", "Outpatient visit"], ["SPECIALIST", "Specialist visit"], ["FOLLOW_UP", "Follow-up"], ["TELECONSULTATION", "Phone or video"]] }, { name: "publicBooking", label: "Patients can choose it online", type: "check" }, on]} initial={{ ...first(kind.row, ["name", "encounterKind", "publicBooking", "status"]), ...(kind.id ? {} : { publicBooking: true }) }} say="Saved" onClose={() => setKind(null)} send={() => ({ method: kind.id ? "PUT" : "POST", path: `/appointments/types${kind.id ? `/${kind.id}` : ""}` })} />}
    </div>
  );
}
