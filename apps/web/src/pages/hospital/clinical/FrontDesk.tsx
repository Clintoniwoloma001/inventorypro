import clsx from "clsx";
import { ArrowRight, CalendarPlus, LogIn, UserPlus } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { query, ReasonDialog, sentence, Status, useH, useHospitalTime, useSave } from "../kit";
import { PatientForm } from "../Patients";
import { Give } from "./CareTeam";
import { BookDialog, useDoctors, type Appointment } from "./booking";
import { Chips, PatientPicker, PersonPicker, stageName, TRIAGE_CHOICES, TriageDot, waited, who, type Person, type QueueRow } from "./shared";

interface Desk { date: string; waiting: { stage: string; n: number; since: string }[]; seenToday: number; beds: { total: number; taken: number } }

export function Tile({ label, value, note, warn, to }: { label: string; value: React.ReactNode; note?: React.ReactNode; warn?: boolean; to?: string }) {
  const body = <><p className="text-sm font-medium text-slate">{label}</p><p className={clsx("num mt-1 font-display text-2xl font-extrabold", warn ? "text-danger" : "text-navy")}>{value}</p>{note && <p className="mt-0.5 text-xs text-slate">{note}</p>}</>;
  return to ? <Link to={to} className="bg-white p-4 transition hover:bg-cloud">{body}</Link> : <div className="bg-white p-4">{body}</div>;
}
export function Tiles({ children }: { children: React.ReactNode }) {
  return <div className="card mb-6 grid grid-cols-2 gap-px overflow-hidden bg-line sm:grid-cols-3 lg:auto-cols-fr lg:grid-flow-col lg:grid-cols-none">{children}</div>;
}

export function FrontDesk() {
  const can = useCan();
  const { today, time } = useHospitalTime();
  const desk = useH<Desk>("/clinical/desk", { every: 30_000 });
  const appts = useH<Appointment[]>(can("appointments.view") ? `/appointments${query({ from: today, to: today })}` : null, { every: 30_000 });
  const doctors = useDoctors(today);
  const queue = useH<QueueRow[]>("/clinical/queue", { every: 20_000 });
  const [arriving, setArriving] = useState<Appointment | "walk-in" | null>(null);
  const [booking, setBooking] = useState(false);
  const [registering, setRegistering] = useState(false);
  const [giving, setGiving] = useState<QueueRow | null>(null);
  const at = (s: string) => desk.data?.waiting.find((w) => w.stage === s);
  const list = appts.data ?? [];
  const todo = list.filter((a) => ["PENDING", "CONFIRMED", "NEEDS_NEW_TIME"].includes(a.status));
  const working = (doctors.data ?? []).filter((d) => d.employeeStatus === "ACTIVE");
  return (
    <>
      <PageHeader title="Front desk" actions={<>{can("hospital.patients.manage") && <Button variant="secondary" onClick={() => setRegistering(true)}><UserPlus className="size-4" aria-hidden />Register</Button>}{can("appointments.manage") && <Button variant="secondary" onClick={() => setBooking(true)}><CalendarPlus className="size-4" aria-hidden />Book</Button>}<Button onClick={() => setArriving("walk-in")}><LogIn className="size-4" aria-hidden />Check in a patient</Button></>} />
      <Tiles>
        <Tile label="Still to arrive" value={todo.length} note={`${list.length} booked today`} />
        <Tile label="For vitals" value={at("VITALS")?.n ?? 0} note={at("VITALS") && `longest ${waited(at("VITALS")!.since)}`} to="/hospital/clinical/queue?stage=VITALS" />
        <Tile label="For a doctor" value={at("DOCTOR")?.n ?? 0} note={at("DOCTOR") && `longest ${waited(at("DOCTOR")!.since)}`} to="/hospital/clinical/queue?stage=DOCTOR" />
        <Tile label="Waiting for results" value={at("TESTS")?.n ?? 0} to="/hospital/clinical/queue?stage=TESTS" />
        <Tile label="Seen today" value={desk.data?.seenToday ?? 0} />
        <Tile label="Free beds" value={desk.data ? Number(desk.data.beds.total) - Number(desk.data.beds.taken) : "…"} note={desk.data && `of ${desk.data.beds.total}`} to="/hospital/clinical/ward" />
      </Tiles>
      <div className="grid items-start gap-6 lg:grid-cols-[1.35fr_1fr]">
        <Card title="Today's appointments" actions={<Link to="/hospital/appointments" className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline">All appointments<ArrowRight className="size-4" aria-hidden /></Link>}>
          {appts.isLoading ? <Spinner /> : !list.length ? <Empty title="Nobody is booked today" /> : (
            <ul className="divide-y divide-line">
              {list.map((a) => {
                const waiting = todo.includes(a);
                return (
                  <li key={a.id} className={clsx("flex flex-wrap items-center gap-x-4 gap-y-2 py-3 first:pt-0", !waiting && "opacity-70")}>
                    <span className="num w-16 font-bold text-navy">{time(a.startsAt)}</span>
                    <span className="min-w-40 flex-1"><b className="text-navy">{a.patientName ?? a.fullName}</b>{!a.patientId && <span className="ml-2"><Badge tone="gold">New, not linked</Badge></span>}{a.urgent && <span className="ml-2"><Badge tone="red">Urgent</Badge></span>}<span className="block text-xs text-slate">{[a.patientNo ?? a.phone, a.doctorName, a.complaint].filter(Boolean).join(" · ")}</span></span>
                    {waiting && a.status !== "NEEDS_NEW_TIME" ? <Button size="sm" onClick={() => setArriving(a)}>Check in</Button> : <Status value={a.status} />}
                  </li>
                );
              })}
            </ul>
          )}
        </Card>
        <Card title="Doctors today">
          {doctors.isLoading ? <Spinner /> : !working.length ? <Empty title="No doctor schedules yet">Set them on the appointments page.</Empty> : (
            <ul className="divide-y divide-line text-sm">
              {working.map((d) => {
                const on = !d.day.closed, left = Math.max(0, d.day.capacity - d.day.booked);
                return <li key={d.id} className={clsx("flex items-center gap-3 py-2.5 first:pt-0", !on && "opacity-60")}><span className="min-w-0 flex-1"><b className="block truncate text-navy">{d.displayName}</b><span className="text-xs text-slate">{d.specialtyName}{on && d.sessions.length > 0 && hours(d, today)}</span></span>
                  {on ? <Badge tone={left ? "green" : "gold"}>{left ? `${left} of ${d.day.capacity} left` : "Full"}</Badge> : <span className="text-xs text-slate">{d.day.closed}</span>}</li>;
              })}
            </ul>
          )}
        </Card>
      </div>
      <div className="mt-6"><Card title="Patients here now"><QueueList rows={queue.data} loading={queue.isLoading} error={queue.error} open={(r) => can("clinical.assign") && <Button size="sm" variant="ghost" onClick={() => setGiving(r)}>Give to</Button>} /></Card></div>
      {arriving && <CheckIn appointment={arriving === "walk-in" ? undefined : arriving} onClose={() => setArriving(null)} />}
      {giving && <Give patientId={giving.patientId} name={giving.patientName} onClose={() => setGiving(null)} />}
      {booking && <BookDialog onClose={() => setBooking(false)} />}
      {registering && <PatientForm onClose={() => setRegistering(false)} />}
    </>
  );
}

function hours(d: { sessions: { weekday: number; startTime: string; endTime: string }[] }, today: string) {
  const w = new Date(`${today}T12:00:00`).getDay() || 7;
  const s = d.sessions.filter((x) => x.weekday === w);
  return s.length ? ` · ${s.map((x) => `${x.startTime.slice(0, 5)} to ${x.endTime.slice(0, 5)}`).join(", ")}` : "";
}

export function QueueList({ rows, loading, error, open }: { rows?: QueueRow[]; loading: boolean; error: unknown; open?: (r: QueueRow) => React.ReactNode }) {
  const can = useCan();
  const [sending, setSending] = useState<QueueRow | null>(null);
  const [leaving, setLeaving] = useState<QueueRow | null>(null);
  if (loading) return <Spinner />;
  if (error) return <Alert tone="error">{errorMessage(error)}</Alert>;
  if (!rows?.length) return <Empty title="Nobody is waiting" />;
  return (
    <>
      <ul className="divide-y divide-line">
        {rows.map((r) => (
          <li key={r.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3 first:pt-0 last:pb-0">
            <span className="min-w-52 flex-1">
              <span className="flex flex-wrap items-center gap-2"><b className="text-navy">{r.patientName}</b><TriageDot value={r.triage} />{r.arrival === "EMERGENCY" && <Badge tone="red">Emergency</Badge>}{r.arrival === "REFERRED" && <Badge tone="gold">Referred</Badge>}{r.arrival === "INPATIENT" && <Badge tone="navy">Inpatient</Badge>}{r.status === "AWAITING_REVIEW" && <Badge tone="green">Results ready</Badge>}</span>
              <span className="block text-sm text-slate">{[r.patientNo, who(r), r.complaint].filter(Boolean).join(" · ")}</span>
              {r.referredFrom && <span className="block text-xs text-slate">From {r.referredFrom}{r.referralReason && `: ${r.referralReason}`}</span>}
            </span>
            <span className="min-w-36 text-sm"><b className="block text-navy">{stageName(r.stage)}</b><span className="text-xs text-slate">{waited(r.stageAt)}{r.clinicianName && ` · ${r.clinicianName}`}</span></span>
            <span className="flex flex-wrap gap-2">{open?.(r)}{can("clinical.queue") && r.stage !== "WITH_DOCTOR" && <Button size="sm" variant="secondary" onClick={() => setSending(r)}>Send on</Button>}{can("clinical.queue") && ["FRONT_DESK", "VITALS", "DOCTOR"].includes(r.stage) && <Button size="sm" variant="ghost" onClick={() => setLeaving(r)}>Left</Button>}</span>
          </li>
        ))}
      </ul>
      {sending && <SendOn visit={sending} onClose={() => setSending(null)} />}
      {leaving && <ReasonDialog title={`${leaving.patientName} left without being seen?`} submit="Close the visit" danger path={`/clinical/visits/${leaving.id}/cancel`} say="Visit closed" onClose={() => setLeaving(null)} />}
    </>
  );
}

export function SendOn({ visit, onClose, to = "DOCTOR" }: { visit: QueueRow; onClose: () => void; to?: string }) {
  const [stage, setStage] = useState(visit.stage === "FRONT_DESK" ? "VITALS" : to);
  const [doctor, setDoctor] = useState(visit.clinicianId ? String(visit.clinicianId) : "");
  const save = useSave<void, QueueRow>(() => ({ path: `/clinical/visits/${visit.id}/send`, body: { stage, clinicianId: doctor ? Number(doctor) : null } }), { say: "Sent on", then: onClose });
  return (
    <Dialog open onClose={onClose} title={`Send ${visit.patientName} to`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Send</Button></>}>
      <div className="flex flex-col gap-5"><Chips label="Where" options={[["FRONT_DESK", "Front desk"], ["VITALS", "Vitals"], ["DOCTOR", "Doctor"], ["TESTS", "Tests"]]} value={stage} onChange={setStage} />
        {stage === "DOCTOR" && <div><p className="label">Doctor</p><PersonPicker can="clinical.consult" label="Doctor" value={doctor} onChange={setDoctor} all="Any free doctor" /></div>}</div>
    </Dialog>
  );
}

const ARRIVED = [["WALK_IN", "Walked in"], ["REFERRED", "Referred by another clinic"], ["EMERGENCY", "Emergency"]] as const;

function CheckIn({ appointment: a, onClose }: { appointment?: Appointment; onClose: () => void }) {
  const matches = useH<(Person & { phone: string })[]>(a && !a.patientId ? `/appointments/${a.id}/matches` : null);
  const common = useH<{ id: number; label: string }[]>("/clinical/choices?kind=COMPLAINT");
  const [patient, setPatient] = useState(a?.patientId ? String(a.patientId) : "");
  const [name, setName] = useState<string | undefined>(a?.patientName ?? undefined);
  const [how, setHow] = useState<string>(a ? "APPOINTMENT" : "WALK_IN");
  const [from, setFrom] = useState(""), [why, setWhy] = useState(""), [complaint, setComplaint] = useState(a?.complaint ?? ""), [doctor, setDoctor] = useState(""), [triage, setTriage] = useState<string | null>(null);
  const [creating, setCreating] = useState(false);
  const save = useSave<string, QueueRow>((to) => ({ path: "/clinical/visits", body: { patientId: Number(patient), arrival: how, referredFrom: how === "REFERRED" ? from : null, referralReason: how === "REFERRED" ? why || null : null, triage, complaint: complaint || null, clinicianId: doctor ? Number(doctor) : null, appointmentId: a?.id ?? null, sendTo: to } }), { say: (v) => `${v.patientName} checked in`, quiet: true, then: onClose });
  const ready = !!patient && (how !== "REFERRED" || from.trim().length > 1);
  return (
    <>
      <Dialog open onClose={onClose} size="lg" title={a ? `Check in ${a.fullName}` : "Check in a patient"} footer={<><Button variant="secondary" loading={save.isPending} disabled={!ready} onClick={() => save.mutate("DOCTOR")}>Straight to a doctor</Button><Button loading={save.isPending} disabled={!ready} onClick={() => save.mutate("VITALS")}>Send for vitals</Button></>}>
        <div className="flex flex-col gap-5">
          {a && !a.patientId && (
            <div>
              <p className="label">Is this one of our patients?</p>
              {matches.isLoading ? <p className="text-sm text-slate">Looking…</p> : <Chips label="Matching records" options={(matches.data ?? []).map((m) => [String(m.id), `${m.fullName}, ${m.patientNo}${who(m) ? `, ${who(m)}` : ""}`] as const)} value={patient} onChange={(v) => { setPatient(v); setName(matches.data?.find((m) => String(m.id) === v)?.fullName); }} />}
              {!matches.isLoading && !matches.data?.length && <p className="text-sm text-slate">No record has this name or phone. Find the patient below or register them.</p>}
            </div>
          )}
          {!a?.patientId && <div><p className="label">Patient</p><PatientPicker value={patient} name={name} onChange={(v, p) => { setPatient(v); setName(p?.fullName); }} onCreate={() => setCreating(true)} /></div>}
          {!a && <div><p className="label">How did they come?</p><Chips label="How they came" options={ARRIVED} value={how as "WALK_IN"} onChange={setHow} /></div>}
          {how === "REFERRED" && <div className="grid gap-4 sm:grid-cols-2"><Input label="Referred by" placeholder="Clinic or hospital" value={from} onChange={(e) => setFrom(e.target.value)} /><Input label="Why (optional)" value={why} onChange={(e) => setWhy(e.target.value)} /></div>}
          {how === "EMERGENCY" && <div><p className="label">How urgent?</p><Chips label="Urgency" options={TRIAGE_CHOICES} value={triage} onChange={setTriage} /></div>}
          <Field label="What is the problem?" htmlFor="ci-c"><textarea id="ci-c" rows={2} maxLength={1000} className="input" value={complaint} onChange={(e) => setComplaint(e.target.value)} /></Field>
          {!!common.data?.length && <Chips label="Common problems" options={common.data.slice(0, 10).map((c) => [c.label, c.label] as const)} value={complaint} onChange={(v) => setComplaint(complaint === v ? "" : complaint ? `${complaint}, ${v.toLowerCase()}` : v)} />}
          {!a && <div><p className="label">Doctor (optional)</p><PersonPicker can="clinical.consult" label="Doctor" value={doctor} onChange={setDoctor} all="Any free doctor" /></div>}
          {a && <p className="text-sm text-slate">Booked with {a.doctorName}, {sentence(a.typeName).toLowerCase()}.</p>}
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        </div>
      </Dialog>
      {creating && <PatientForm start={a ? { fullName: a.fullName, phone: a.phone, email: a.email ?? "", dateOfBirth: a.dateOfBirth ?? "", sex: a.sex ?? "" } : undefined} onClose={() => setCreating(false)} onDone={(id, n) => { setPatient(String(id)); setName(n); }} />}
    </>
  );
}
