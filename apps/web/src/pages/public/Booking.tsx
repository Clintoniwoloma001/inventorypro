import { useMutation, useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { CalendarCheck, CalendarX, CheckCircle2, ChevronLeft, UserRound } from "lucide-react";
import { useEffect, useState, type ReactNode } from "react";
import { useParams } from "react-router-dom";
import { Alert, Button, Dialog, Field, Input, Spinner } from "../../components/ui";
import { api, ApiError, errorMessage, get } from "../../lib/api";
import { newKey } from "../../lib/format";
import { DayAndTime, type Day, type Slot, type Times } from "../hospital/clinical/DayAndTime";

/** The hospital's booking page and each patient's own appointment page. No sign-in, and nothing here leads into the hospital's system. */

const ROOT = "/api/public";
interface PageData { hospital: string; waitlist: boolean; heading: string | null; message: string | null; today: string; zone: string; doctors: { id: number; displayName: string; designation: string | null; bio: string | null; specialtyId: number; specialtyName: string; nextFree: string | null }[]; types: { id: number; name: string }[] }
interface Mine { hospital: string; token: string; bookingRef: string; status: string; startsAt: string; endsAt: string; doctorId: number; doctorName: string; designation: string | null; specialtyName: string; typeName: string; firstName: string; zone: string; canChange: boolean; reason: string | null }

const long = (v: string, timeZone: string) => new Intl.DateTimeFormat("en-NG", { weekday: "long", day: "numeric", month: "long", hour: "2-digit", minute: "2-digit", timeZone }).format(new Date(v));
const short = (v: string, timeZone: string) => new Intl.DateTimeFormat("en-NG", { weekday: "short", day: "numeric", month: "short", hour: "2-digit", minute: "2-digit", timeZone }).format(new Date(v));

function Shell({ hospital, children }: { hospital?: string; children: ReactNode }) {
  useEffect(() => { if (hospital) document.title = `Book an appointment, ${hospital}`; }, [hospital]);
  return <div className="theme-hospital min-h-dvh bg-cloud pb-16 text-charcoal"><header className="border-b border-line bg-white"><p className="mx-auto max-w-2xl px-4 py-4 font-display text-xl font-extrabold text-navy">{hospital ?? " "}</p></header><main className="mx-auto max-w-2xl px-4 py-6">{children}</main></div>;
}
function Missing({ error }: { error: unknown }) {
  const gone = error instanceof ApiError && error.status === 404;
  return <Shell><Alert tone="error" title={gone ? "This page is not available" : undefined}>{gone ? "The link may have ended. Please contact the hospital." : errorMessage(error)}</Alert></Shell>;
}
const Back = ({ onClick }: { onClick: () => void }) => <button type="button" className="mb-4 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy" onClick={onClick}><ChevronLeft className="size-4" aria-hidden />Back</button>;

export function BookingPage() {
  const { slug } = useParams();
  const q = useQuery({ queryKey: ["booking", slug], queryFn: () => get<PageData>(`${ROOT}/booking/${slug}`) });
  const [step, setStep] = useState<"doctor" | "time" | "you" | "check">("doctor");
  const [specialty, setSpecialty] = useState<number | null>(null);
  const [doctor, setDoctor] = useState<number | null>(null);
  const [from, setFrom] = useState("");
  const [slot, setSlot] = useState<Slot | null>(null);
  const [day, setDay] = useState<Day | null>(null);
  const [f, setF] = useState({ typeId: "", fullName: "", phone: "", email: "", dateOfBirth: "", sex: "", hospitalNumber: "", complaint: "", website: "", returning: null as boolean | null });
  const [wait, setWait] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [key, setKey] = useState(newKey);
  const p = q.data, d = p?.doctors.find((x) => x.id === doctor), start = from || p?.today || "";
  const times = useQuery({ queryKey: ["booking-times", slug, doctor, start], queryFn: () => get<Times>(`${ROOT}/booking/${slug}/times?doctorId=${doctor}&from=${start}`), enabled: !!doctor && !!start, placeholderData: (x) => x });
  const typeId = Number(f.typeId || p?.types[0]?.id);
  const book = useMutation({
    mutationFn: () => api<Mine>("POST", `${ROOT}/booking/${slug}`, { idempotencyKey: key, body: { doctorId: doctor, typeId, startsAt: slot!.startsAt, fullName: f.fullName.trim(), phone: f.phone.trim(), email: f.email.trim() || null, dateOfBirth: f.dateOfBirth || null, sex: f.sex || null, returning: !!f.returning, hospitalNumber: f.hospitalNumber.trim() || null, complaint: f.complaint.trim() || null, website: f.website || null } }),
    onError: (e) => { if (e instanceof ApiError && e.status > 0) { setKey(newKey()); if (["DAY_FULL", "SLOT_TAKEN"].includes(e.code)) { setSlot(null); times.refetch(); setStep("time"); } } },
  });
  const join = useMutation({ mutationFn: () => api("POST", `${ROOT}/booking/${slug}/wait`, { body: { doctorId: doctor, typeId, date: day!.date, fullName: f.fullName.trim(), phone: f.phone.trim(), email: f.email.trim() || null } }), onSuccess: () => { setWait(false); setWaiting(true); } });
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!p) return <Missing error={q.error} />;
  if (book.data) return <Shell hospital={p.hospital}><Ticket a={book.data} fresh email={!!f.email} /></Shell>;
  const specialties = [...new Map(p.doctors.map((x) => [x.specialtyId, x.specialtyName])).entries()];
  const shown = p.doctors.filter((x) => !specialty || x.specialtyId === specialty);
  const told = book.error instanceof ApiError && ["DAY_FULL", "SLOT_TAKEN"].includes(book.error.code);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  return (
    <Shell hospital={p.hospital}>
      {step === "doctor" && <>
        <h1 className="text-2xl font-extrabold">{p.heading ?? "Book an appointment"}</h1>{p.message && <p className="mt-1 text-slate">{p.message}</p>}
        {!p.doctors.length ? <div className="mt-6"><Alert tone="info">No doctor is taking online bookings now. Please contact the hospital.</Alert></div> : <>
          {specialties.length > 1 && <div className="mt-5 flex flex-wrap gap-2" role="group" aria-label="Specialty">{[[null, "All"] as const, ...specialties].map(([k, l]) => <button key={l} type="button" aria-pressed={specialty === k} onClick={() => setSpecialty(k)} className={clsx("rounded-xl px-3.5 py-2 text-sm font-semibold ring-1 ring-inset", specialty === k ? "bg-navy text-white ring-navy" : "bg-white text-navy ring-line")}>{l}</button>)}</div>}
          <ul className="mt-5 flex flex-col gap-3">{shown.map((x) => <li key={x.id}><button type="button" onClick={() => { setDoctor(x.id); setSlot(null); setFrom(""); setStep("time"); }} className="card flex w-full items-center gap-4 p-4 text-left transition hover:ring-2 hover:ring-emerald"><span className="flex size-12 shrink-0 items-center justify-center rounded-full bg-emerald-50 text-emerald-600"><UserRound className="size-6" aria-hidden /></span><span className="min-w-0 flex-1"><b className="block text-navy">{x.displayName}</b><span className="block text-sm text-slate">{[x.specialtyName, x.designation].filter(Boolean).join(", ")}</span>{x.bio && <span className="mt-1 block text-sm">{x.bio}</span>}</span><span className="text-right text-xs text-slate">{x.nextFree ? <>Next free<b className="block text-navy">{short(x.nextFree, p.zone)}</b></> : "Fully booked"}</span></button></li>)}</ul></>}
      </>}
      {step === "time" && d && <>
        <Back onClick={() => setStep("doctor")} /><h1 className="text-2xl font-extrabold">{d.displayName}</h1><p className="text-slate">{d.specialtyName}</p>
        {told && <div className="mt-4"><Alert tone="warning">{errorMessage(book.error)} Your details are kept. Choose another time.</Alert></div>}
        {waiting && <div className="mt-4"><Alert tone="success" title="You are on the waiting list">The hospital will contact you if a place comes free.</Alert></div>}
        <div className="card mt-5 p-4 sm:p-5">
          {p.types.length > 1 && <div className="mb-5"><Field label="Kind of visit" htmlFor="bt"><select id="bt" className="input" value={typeId} onChange={set("typeId")}>{p.types.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></Field></div>}
          {times.error ? <Alert tone="error">{errorMessage(times.error)}</Alert> : <DayAndTime times={times.data} loading={times.isLoading} from={start} onFrom={setFrom} today={p.today} value={slot} onChange={(s, x) => { setSlot(s); setDay(x); setWaiting(false); }} />}
          {p.waitlist && day?.full && !waiting && <Button className="mt-4" variant="secondary" onClick={() => setWait(true)}>Join the waiting list for this day</Button>}
        </div>
        <Button size="lg" className="mt-5 w-full" disabled={!slot} onClick={() => setStep(told ? "check" : "you")}>{slot ? `Continue with ${short(slot.startsAt, p.zone)}` : "Choose a time"}</Button>
      </>}
      {step === "you" && <form onSubmit={(e) => { e.preventDefault(); if (f.returning !== null) setStep("check"); }}>
        <Back onClick={() => setStep("time")} /><h1 className="text-2xl font-extrabold">About the patient</h1>
        <div className="card mt-5 flex flex-col gap-4 p-4 sm:p-5">
          <div><p className="label">Have you been to this hospital before?</p><div className="grid grid-cols-2 gap-2">{([[true, "Yes"], [false, "No"]] as const).map(([v, l]) => <button key={l} type="button" aria-pressed={f.returning === v} onClick={() => setF({ ...f, returning: v })} className={clsx("rounded-xl border-2 py-3 font-bold", f.returning === v ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line text-navy")}>{l}</button>)}</div></div>
          {f.returning && <Input label="Hospital number (if you know it)" value={f.hospitalNumber} maxLength={40} onChange={set("hospitalNumber")} />}
          <Input label="Full name" required maxLength={160} autoComplete="name" value={f.fullName} onChange={set("fullName")} /><Input label="Phone" type="tel" required pattern="[0-9+() \-]{7,40}" title="Use a phone number" autoComplete="tel" value={f.phone} onChange={set("phone")} /><Input label="Email (optional)" type="email" autoComplete="email" hint="For your confirmation and any change." value={f.email} onChange={set("email")} />
          <div className="grid gap-4 sm:grid-cols-2"><Input label="Date of birth (optional)" type="date" max={p.today} value={f.dateOfBirth} onChange={set("dateOfBirth")} /><Field label="Sex (optional)" htmlFor="bs"><select id="bs" className="input" value={f.sex} onChange={set("sex")}><option value="">Choose…</option><option value="FEMALE">Female</option><option value="MALE">Male</option><option value="OTHER">Other</option></select></Field></div>
          <Field label="Why do you want to see the doctor? (optional)" htmlFor="bc" hint="A few words are enough. Leave private details for the doctor."><textarea id="bc" rows={2} maxLength={500} className="input" value={f.complaint} onChange={set("complaint")} /></Field>
          <div className="absolute -left-[9999px]" aria-hidden><label>Website<input tabIndex={-1} autoComplete="off" value={f.website} onChange={set("website")} /></label></div>
        </div>
        <Button type="submit" size="lg" className="mt-5 w-full" disabled={f.returning === null}>Continue</Button>
      </form>}
      {step === "check" && d && slot && <>
        <Back onClick={() => setStep("you")} /><h1 className="text-2xl font-extrabold">Is this right?</h1>
        <div className="card mt-5 p-5"><p className="font-display text-lg font-extrabold text-navy">{long(slot.startsAt, p.zone)}</p><p>{d.displayName}, {d.specialtyName}</p><p className="mt-3 text-sm text-slate">{[f.fullName, f.phone, f.email].filter(Boolean).join(" · ")}</p>{f.complaint && <p className="mt-1 text-sm">{f.complaint}</p>}</div>
        <p className="mt-4 text-sm text-slate">The hospital uses these details only to arrange your visit. In an emergency, do not book. Go to the nearest hospital now.</p>
        {book.error && !told && <div className="mt-4"><Alert tone="error">{errorMessage(book.error)}</Alert></div>}
        <Button size="lg" className="mt-5 w-full" loading={book.isPending} onClick={() => book.mutate()}>Confirm the appointment</Button>
      </>}
      {wait && day && <Dialog open onClose={() => setWait(false)} title="Join the waiting list" footer={<Button loading={join.isPending} disabled={!f.fullName.trim() || f.phone.trim().length < 7} onClick={() => join.mutate()}>Join</Button>}><div className="flex flex-col gap-4"><Input label="Full name" value={f.fullName} onChange={set("fullName")} /><Input label="Phone" type="tel" value={f.phone} onChange={set("phone")} /><Input label="Email (optional)" type="email" value={f.email} onChange={set("email")} />{join.error && <Alert tone="error">{errorMessage(join.error)}</Alert>}</div></Dialog>}
    </Shell>
  );
}

const SAY: Record<string, string> = { PENDING: "Booked", CONFIRMED: "Your appointment is booked", NEEDS_NEW_TIME: "Please choose a new time", ARRIVED: "You have arrived", IN_PROGRESS: "You are with the doctor", COMPLETED: "This visit is finished", CANCELLED: "This appointment was cancelled", NO_SHOW: "This appointment was missed", RESCHEDULED: "This appointment was moved" };
function Ticket({ a, fresh, email }: { a: Mine; fresh?: boolean; email?: boolean }) {
  const off = ["CANCELLED", "NO_SHOW", "NEEDS_NEW_TIME"].includes(a.status);
  const url = `${location.origin}/appointment/${a.token}`;
  return (
    <div className="card p-5 sm:p-6">
      <p className={clsx("flex items-center gap-2.5 text-xl font-extrabold", off ? "text-danger" : "text-navy")}>{off ? <CalendarX className="size-6" aria-hidden /> : fresh ? <CheckCircle2 className="size-6 text-emerald" aria-hidden /> : <CalendarCheck className="size-6 text-emerald" aria-hidden />}{SAY[a.status] ?? a.status}</p>
      {a.reason && <p className="mt-2">{a.reason} Your old time is no longer held.</p>}
      <dl className="mt-5 grid gap-4 text-sm sm:grid-cols-2"><div><dt className="text-slate">When</dt><dd className={clsx("text-base font-bold text-navy", off && "line-through")}>{long(a.startsAt, a.zone)}</dd></div><div><dt className="text-slate">With</dt><dd className="text-base font-bold text-navy">{a.doctorName}<span className="block text-sm font-normal text-slate">{a.specialtyName}</span></dd></div><div><dt className="text-slate">Reference</dt><dd className="num text-base font-bold text-navy">{a.bookingRef}</dd></div></dl>
      {fresh && <p className="mt-5 rounded-xl bg-cloud p-3.5 text-sm">{email ? "We have also emailed you. " : ""}Keep this link to change or cancel: <a className="font-semibold text-emerald-600 underline [overflow-wrap:anywhere]" href={url}>{url}</a></p>}
    </div>
  );
}

export function AppointmentPage() {
  const { token } = useParams();
  const q = useQuery({ queryKey: ["appointment", token], queryFn: () => get<Mine>(`${ROOT}/appointment/${token}`) });
  const [moving, setMoving] = useState(false), [drop, setDrop] = useState(false), [from, setFrom] = useState(""), [slot, setSlot] = useState<Slot | null>(null);
  const [today] = useState(() => new Intl.DateTimeFormat("en-CA").format(new Date()));
  const a = q.data, open = moving || a?.status === "NEEDS_NEW_TIME";
  const times = useQuery({ queryKey: ["appointment-times", token, from], queryFn: () => get<Times>(`${ROOT}/appointment/${token}/times${from ? `?from=${from}` : ""}`), enabled: open, placeholderData: (x) => x });
  const choose = useMutation({ mutationFn: () => api("POST", `${ROOT}/appointment/${token}/time`, { body: { startsAt: slot!.startsAt } }), onSuccess: () => { setMoving(false); setSlot(null); q.refetch(); }, onError: () => times.refetch() });
  const cancel = useMutation({ mutationFn: () => api("POST", `${ROOT}/appointment/${token}/cancel`), onSuccess: () => { setDrop(false); q.refetch(); } });
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!a) return <Missing error={q.error} />;
  return (
    <Shell hospital={a.hospital}>
      <p className="mb-4 text-slate">Hello {a.firstName},</p><Ticket a={a} />
      {open && a.canChange ? <div className="card mt-5 p-4 sm:p-5"><h2 className="mb-4 text-lg font-bold">Choose a new time</h2><DayAndTime times={times.data} loading={times.isLoading} from={from || today} onFrom={setFrom} today={today} value={slot} onChange={setSlot} />{choose.error && <div className="mt-4"><Alert tone="error">{errorMessage(choose.error)}</Alert></div>}<div className="mt-5 flex flex-wrap gap-2"><Button disabled={!slot} loading={choose.isPending} onClick={() => choose.mutate()}>{slot ? `Take ${short(slot.startsAt, a.zone)}` : "Take this time"}</Button>{moving && <Button variant="secondary" onClick={() => setMoving(false)}>Keep my time</Button>}</div></div>
        : a.canChange && <div className="mt-5 flex flex-wrap gap-2"><Button onClick={() => setMoving(true)}>{a.status === "CANCELLED" ? "Book again" : "Change the time"}</Button>{a.status !== "CANCELLED" && <Button variant="secondary" onClick={() => setDrop(true)}>Cancel the appointment</Button>}</div>}
      {drop && <Dialog open onClose={() => setDrop(false)} title="Cancel your appointment?" footer={<><Button variant="secondary" onClick={() => setDrop(false)}>Keep it</Button><Button variant="danger" loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel it</Button></>}><p>{long(a.startsAt, a.zone)} with {a.doctorName}</p>{cancel.error && <Alert tone="error">{errorMessage(cancel.error)}</Alert>}</Dialog>}
    </Shell>
  );
}
