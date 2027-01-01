import { useMutation, useQueries, useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { CalendarCheck, CalendarX, Check, CheckCircle2 } from "lucide-react";
import { useEffect, useState, type ReactNode } from "react";
import { useParams } from "react-router-dom";
import { Alert, Button, Dialog, Field, Input, Spinner } from "../../components/ui";
import { api, ApiError, errorMessage, get } from "../../lib/api";
import { newKey } from "../../lib/format";
import { DayAndTime, shownDay, type Day, type Slot, type Times } from "../hospital/clinical/DayAndTime";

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
const dayName = (iso: string) => new Intl.DateTimeFormat("en-NG", { weekday: "short", day: "numeric", month: "short", timeZone: "UTC" }).format(new Date(`${iso}T12:00:00Z`));
const initials = (name: string) => name.replace(/^(dr|prof|mr|mrs|miss|ms)\.?\s+/i, "").split(/\s+/).slice(0, 2).map((w) => w[0]).join("").toUpperCase();
const COMPLAINTS = ["General check-up", "Fever or malaria", "Pain", "Follow-up visit", "Pregnancy care", "Child's health", "Test results"];
const LIVE = 15_000;

/** One step of the form. It opens when the step before it is done, and a finished one shrinks to a line that can be changed. */
function Step({ n, title, done, open, onEdit, children }: { n: number; title: string; done?: ReactNode; open: boolean; onEdit?: () => void; children: ReactNode }) {
  return (
    <section aria-label={title} className={clsx("rounded-2xl bg-white ring-1 transition-shadow", open ? "shadow-lg shadow-navy/5 ring-line" : "ring-line/70")}>
      <div className="flex items-center gap-3 px-4 py-4 sm:px-6">
        <span className={clsx("flex size-8 shrink-0 items-center justify-center rounded-full text-sm font-extrabold transition-colors", done && !open ? "bg-emerald text-white" : open ? "bg-navy text-white" : "bg-cloud text-slate")}>{done && !open ? <Check className="size-4" aria-hidden /> : n}</span>
        <div className="min-w-0 flex-1"><h2 className={clsx("font-bold", open || done ? "text-navy" : "text-slate")}>{title}</h2>{done && !open && <p className="truncate text-sm text-slate">{done}</p>}</div>
        {done && !open && onEdit && <button type="button" onClick={onEdit} className="min-h-10 rounded-lg px-3 text-sm font-semibold text-emerald-600 hover:bg-emerald-50">Change</button>}
      </div>
      <div className={clsx("grid transition-[grid-template-rows] duration-300 ease-out motion-reduce:transition-none", open ? "grid-rows-[1fr]" : "grid-rows-[0fr]")}><div className="min-h-0 overflow-hidden" inert={!open}><div className="px-4 pb-5 sm:px-6 sm:pb-6">{children}</div></div></div>
    </section>
  );
}

/** When a day is full: the same doctor's next open days, and other doctors who are free on the day asked for. */
function Instead({ slug, page, doctor, day, days, onDay, onDoctor }: { slug: string; page: PageData; doctor: PageData["doctors"][number]; day: Day; days: Day[]; onDay: (d: string) => void; onDoctor: (id: number, s: Slot, d: Day) => void }) {
  const others = page.doctors.filter((x) => x.id !== doctor.id).sort((a, b) => Number(b.specialtyId === doctor.specialtyId) - Number(a.specialtyId === doctor.specialtyId)).slice(0, 4);
  const free = useQueries({ queries: others.map((o) => ({ queryKey: ["booking-times", slug, o.id, day.date], queryFn: () => get<Times>(`${ROOT}/booking/${slug}/times?doctorId=${o.id}&from=${day.date}`), refetchInterval: LIVE })) });
  const same = others.flatMap((o, i) => { const d = free[i].data?.days.find((x) => x.date === day.date); return d?.slots.length ? [{ o, d }] : []; });
  const later = days.filter((d) => d.slots.length && d.date !== day.date).slice(0, 4);
  return (
    <div role="status" className="mt-4 rounded-xl bg-gold-50 p-4 ring-1 ring-gold/40">
      <p className="font-bold text-navy">{doctor.displayName} is fully booked on {dayName(day.date)}</p>
      {later.length > 0 && <><p className="mt-3 text-sm text-slate">Open days with {doctor.displayName}</p><div className="mt-2 flex flex-wrap gap-2">{later.map((d) => <button key={d.date} type="button" onClick={() => onDay(d.date)} className="rounded-xl bg-white px-3.5 py-2 text-left text-sm font-semibold text-navy ring-1 ring-line hover:ring-2 hover:ring-emerald">{dayName(d.date)}<span className="block text-xs font-normal text-slate">{d.slots.length} free, from {d.slots[0].label}</span></button>)}</div></>}
      {same.length > 0 && <><p className="mt-4 text-sm text-slate">Other doctors free on {dayName(day.date)}</p><div className="mt-2 flex flex-wrap gap-2">{same.map(({ o, d }) => <button key={o.id} type="button" onClick={() => onDoctor(o.id, d.slots[0], d)} className="rounded-xl bg-white px-3.5 py-2 text-left text-sm font-semibold text-navy ring-1 ring-line hover:ring-2 hover:ring-emerald">{o.displayName}<span className="block text-xs font-normal text-slate">{o.specialtyName}, {d.slots[0].label}</span></button>)}</div></>}
    </div>
  );
}

export function BookingPage() {
  const { slug = "" } = useParams();
  const q = useQuery({ queryKey: ["booking", slug], queryFn: () => get<PageData>(`${ROOT}/booking/${slug}`), refetchInterval: 60_000 });
  const [asked, setStep] = useState<"doctor" | "time" | "why" | "you">("doctor");
  const [specialty, setSpecialty] = useState<number | null>(null);
  const [doctor, setDoctor] = useState<number | null>(null);
  const [from, setFrom] = useState("");
  const [picked, setPicked] = useState<Slot | null>(null);
  const [wanted, setWanted] = useState<string | null>(null);
  const [f, setF] = useState({ typeId: "", fullName: "", phone: "", email: "", dateOfBirth: "", sex: "", hospitalNumber: "", complaint: "", website: "", returning: null as boolean | null });
  const [wait, setWait] = useState(false);
  const [waiting, setWaiting] = useState(false);
  const [key, setKey] = useState(newKey);
  const p = q.data, d = p?.doctors.find((x) => x.id === doctor), start = from || p?.today || "";
  const times = useQuery({ queryKey: ["booking-times", slug, doctor, start], queryFn: () => get<Times>(`${ROOT}/booking/${slug}/times?doctorId=${doctor}&from=${start}`), enabled: !!doctor && !!start, refetchInterval: LIVE, refetchOnWindowFocus: true });
  const typeId = Number(f.typeId || p?.types[0]?.id);
  // The times are asked for again every few seconds. One that somebody else has just taken is given up at once, not when the form is sent.
  const days = times.data?.days ?? [], now = shownDay(days, wanted);
  const taken = !!picked && !!now && now.date === wanted && !now.slots.some((s) => s.startsAt === picked.startsAt);
  const slot = taken ? null : picked;
  const step = !slot && (asked === "why" || asked === "you") ? "time" : asked;
  const book = useMutation({
    mutationFn: () => api<Mine>("POST", `${ROOT}/booking/${slug}`, { idempotencyKey: key, body: { doctorId: doctor, typeId, startsAt: slot!.startsAt, fullName: f.fullName.trim(), phone: f.phone.trim(), email: f.email.trim() || null, dateOfBirth: f.dateOfBirth || null, sex: f.sex || null, returning: !!f.returning, hospitalNumber: f.hospitalNumber.trim() || null, complaint: f.complaint.trim() || null, website: f.website || null } }),
    onSuccess: () => window.scrollTo({ top: 0 }),
    onError: (e) => { if (e instanceof ApiError && e.status > 0) { setKey(newKey()); if (["DAY_FULL", "SLOT_TAKEN"].includes(e.code)) { void times.refetch(); setPicked(null); setStep("time"); } } },
  });
  const join = useMutation({ mutationFn: () => api("POST", `${ROOT}/booking/${slug}/wait`, { body: { doctorId: doctor, typeId, date: now!.date, fullName: f.fullName.trim(), phone: f.phone.trim(), email: f.email.trim() || null } }), onSuccess: () => { setWait(false); setWaiting(true); } });
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!p) return <Missing error={q.error} />;
  if (book.data) return <Shell hospital={p.hospital}><Ticket a={book.data} fresh email={!!f.email} /></Shell>;
  const specialties = [...new Map(p.doctors.map((x) => [x.specialtyId, x.specialtyName])).entries()];
  const shown = p.doctors.filter((x) => !specialty || x.specialtyId === specialty);
  const told = book.error instanceof ApiError && ["DAY_FULL", "SLOT_TAKEN"].includes(book.error.code);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const choose = (id: number, s: Slot | null = null, x: Day | null = null) => { setDoctor(id); setPicked(s); setWanted(x?.date ?? null); setFrom(x?.date ?? ""); setWaiting(false); book.reset(); setStep(s ? "why" : "time"); };
  const ready = !!d && !!slot && f.returning !== null && f.fullName.trim() !== "" && f.phone.trim().length >= 7;
  return (
    <Shell hospital={p.hospital}>
      <div className="mb-6"><h1 className="text-3xl font-extrabold tracking-tight">{p.heading ?? "Book a visit"}</h1><p className="mt-1.5 text-slate">{p.message ?? "Choose a doctor and a free time. It takes about a minute."}</p></div>
      {!p.doctors.length ? <Alert tone="info">No doctor is taking online bookings now. Please contact the hospital.</Alert> : (
        <form className="flex flex-col gap-3" onSubmit={(e) => { e.preventDefault(); if (ready) book.mutate(); }}>
          <Step n={1} title="Choose a doctor" open={step === "doctor"} done={d && `${d.displayName}, ${d.specialtyName}`} onEdit={() => setStep("doctor")}>
            {specialties.length > 1 && <div className="mb-4 flex flex-wrap gap-2" role="group" aria-label="Specialty">{[[null, "All"] as const, ...specialties].map(([k, l]) => <button key={l} type="button" aria-pressed={specialty === k} onClick={() => setSpecialty(k)} className={clsx("min-h-10 rounded-full px-4 py-2 text-sm font-semibold ring-1 ring-inset transition-colors", specialty === k ? "bg-navy text-white ring-navy" : "bg-white text-navy ring-line hover:bg-cloud")}>{l}</button>)}</div>}
            <ul className="grid gap-3 sm:grid-cols-2">{shown.map((x) => <li key={x.id}><button type="button" aria-pressed={doctor === x.id} onClick={() => choose(x.id)} className={clsx("flex h-full w-full items-start gap-3 rounded-xl p-4 text-left ring-1 transition hover:ring-2 hover:ring-emerald", doctor === x.id ? "bg-emerald-50 ring-2 ring-emerald" : "ring-line")}><span aria-hidden className="flex size-11 shrink-0 items-center justify-center rounded-full bg-emerald-50 font-bold text-emerald-600">{initials(x.displayName)}</span><span className="min-w-0 flex-1"><b className="block text-navy">{x.displayName}</b><span className="block text-sm text-slate">{[x.designation, x.specialtyName].filter(Boolean).join(", ")}</span><span className={clsx("mt-1.5 block text-sm font-semibold", x.nextFree ? "text-emerald-600" : "text-slate")}>{x.nextFree ? `Next free ${short(x.nextFree, p.zone)}` : "No free time soon"}</span></span></button></li>)}</ul>
          </Step>
          <Step n={2} title="Choose the day and time" open={step === "time" && !!d} done={slot && short(slot.startsAt, p.zone)} onEdit={() => setStep("time")}>
            {told ? <div className="mb-4"><Alert tone="warning">{errorMessage(book.error)} Your details are kept.</Alert></div> : taken && <div className="mb-4"><Alert tone="warning">Somebody has just taken {picked!.label}. Choose another time.</Alert></div>}
            {waiting && <div className="mb-4"><Alert tone="success" title="You are on the waiting list">The hospital will contact you if a place comes free.</Alert></div>}
            {p.types.length > 1 && <div className="mb-5"><Field label="Kind of visit" htmlFor="bt"><select id="bt" className="input" value={typeId} onChange={set("typeId")}>{p.types.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></Field></div>}
            {times.error ? <Alert tone="error">{errorMessage(times.error)}</Alert> : d && <DayAndTime date={wanted} onDate={(x) => { setWanted(x); setPicked(null); }} times={times.data} loading={times.isLoading} from={start} onFrom={setFrom} today={p.today} value={slot} onChange={(s, x) => { setPicked(s); setWanted(x?.date ?? null); setWaiting(false); if (s) { book.reset(); setStep("why"); } }} />}
            {d && now?.full && <Instead slug={slug} page={p} doctor={d} day={now} days={days} onDay={(x) => { setWanted(x); setPicked(null); }} onDoctor={choose} />}
            {p.waitlist && now?.full && !waiting && <Button type="button" className="mt-4" variant="secondary" onClick={() => setWait(true)}>Join the waiting list for this day</Button>}
            <p className="mt-4 flex items-center gap-2 text-xs text-slate"><span className="size-2 rounded-full bg-emerald motion-safe:animate-pulse" aria-hidden />Free times are kept up to date while you choose.</p>
          </Step>
          <Step n={3} title="What is the visit for?" open={step === "why" && !!slot} done={step === "you" && (f.complaint || "Not given")} onEdit={() => setStep("why")}>
            <div className="mb-4 flex flex-wrap gap-2" role="group" aria-label="Common reasons">{COMPLAINTS.map((c) => <button key={c} type="button" aria-pressed={f.complaint === c} onClick={() => setF({ ...f, complaint: f.complaint === c ? "" : c })} className={clsx("min-h-10 rounded-full px-4 py-2 text-sm font-semibold ring-1 ring-inset transition-colors", f.complaint === c ? "bg-emerald text-white ring-emerald" : "bg-white text-navy ring-line hover:bg-cloud")}>{c}</button>)}</div>
            <Field label="In your own words (optional)" htmlFor="bc" hint="A few words are enough. Leave private details for the doctor."><textarea id="bc" rows={3} maxLength={500} className="input" value={f.complaint} onChange={set("complaint")} /></Field>
            <Button type="button" className="mt-4" onClick={() => setStep("you")}>Continue</Button>
          </Step>
          <Step n={4} title="Your details" open={step === "you" && !!slot}>
            <div className="flex flex-col gap-4">
              <div><p className="label">Have you been to this hospital before?</p><div className="grid grid-cols-2 gap-2">{([[true, "Yes"], [false, "No"]] as const).map(([v, l]) => <button key={l} type="button" aria-pressed={f.returning === v} onClick={() => setF({ ...f, returning: v })} className={clsx("rounded-xl border-2 py-3 font-bold", f.returning === v ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line text-navy")}>{l}</button>)}</div></div>
              {f.returning && <Input label="Hospital number (if you know it)" value={f.hospitalNumber} maxLength={40} onChange={set("hospitalNumber")} />}
              <Input label="Full name" required maxLength={160} autoComplete="name" value={f.fullName} onChange={set("fullName")} />
              <div className="grid gap-4 sm:grid-cols-2"><Input label="Phone" type="tel" required pattern="[0-9+() \-]{7,40}" title="Use a phone number" autoComplete="tel" value={f.phone} onChange={set("phone")} /><Input label="Email (optional)" type="email" autoComplete="email" hint="For your confirmation and any change." value={f.email} onChange={set("email")} /></div>
              <div className="grid gap-4 sm:grid-cols-2"><Input label="Date of birth (optional)" type="date" max={p.today} value={f.dateOfBirth} onChange={set("dateOfBirth")} /><Field label="Sex (optional)" htmlFor="bs"><select id="bs" className="input" value={f.sex} onChange={set("sex")}><option value="">Choose…</option><option value="FEMALE">Female</option><option value="MALE">Male</option><option value="OTHER">Other</option></select></Field></div>
              <div className="absolute -left-[9999px]" aria-hidden><label>Website<input tabIndex={-1} autoComplete="off" value={f.website} onChange={set("website")} /></label></div>
            </div>
          </Step>
          {d && slot && step === "you" && <div className="mt-2 rounded-2xl bg-navy p-5 text-white sm:p-6">
            <p className="text-sm text-white/75">Your visit</p><p className="mt-0.5 font-display text-xl font-extrabold">{long(slot.startsAt, p.zone)}</p><p className="text-white/85">{d.displayName}, {d.specialtyName}</p>
            {book.error && !told && <div className="mt-4"><Alert tone="error">{errorMessage(book.error)}</Alert></div>}
            <Button type="submit" size="lg" className="mt-5 w-full" disabled={!ready} loading={book.isPending}>Book this visit</Button>
            <p className="mt-4 text-sm text-white/75">The hospital uses these details only to arrange your visit. In an emergency, do not book. Go to the nearest hospital now.</p>
          </div>}
        </form>
      )}
      {wait && now && <Dialog open onClose={() => setWait(false)} title="Join the waiting list" footer={<Button loading={join.isPending} disabled={!f.fullName.trim() || f.phone.trim().length < 7} onClick={() => join.mutate()}>Join</Button>}><div className="flex flex-col gap-4"><Input label="Full name" value={f.fullName} onChange={set("fullName")} /><Input label="Phone" type="tel" value={f.phone} onChange={set("phone")} /><Input label="Email (optional)" type="email" value={f.email} onChange={set("email")} />{join.error && <Alert tone="error">{errorMessage(join.error)}</Alert>}</div></Dialog>}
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
