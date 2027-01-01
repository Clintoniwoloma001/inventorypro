import clsx from "clsx";
import { ArrowLeft, Check, CheckCircle2, Trash2 } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { addDays, ExpiryDate, useDebounced } from "../../../components/kit";
import { Alert, Button, Card, Field, Input, Spinner } from "../../../components/ui";
import { api, ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { H, query, sentence, useH, useHospitalTime, useSave } from "../kit";
import { EmergencyAccess } from "./access";
import { DoseForm, doseReady, inWords, lineOf, PickMedicines, useSafety, type Dose } from "./prescribe";
import { EarlierMedicines } from "../PatientImport";
import { arrivalName, Chips, Fold, NOTE_LABELS, PatientBar, Results, TapList, VisitRecord, visitTitle, VitalsLine, YesNo, type EventRow, type PastVisit, type QueueRow, type Summary, type Ward } from "./shared";

interface Template { id: number; name: string; kind: string; sections: { key: string; label: string }[]; status: string }
interface Test { id: number; code: string; name: string; category: string; specimen: string; price: number | null }
interface Dx { system?: string | null; code?: string | null; title: string }
interface Draft {
  step: number; templateId: number | null; note: Record<string, string>; diagnoses: Dx[]; wantTests: boolean | null; tests: { testId: number | null; name: string }[]; orders: { kind: "IMAGING" | "PROCEDURE"; title: string }[]; testPriority: string; wantMedicines: boolean | null; medicines: Dose[];
  disposition: "OUTPATIENT" | "ADMIT" | "REFER" | null; wardId: string; bedId: string; admitReason: string; referTo: string; followUpOn: string; followUp: string; wait: boolean;
}
interface VisitPage extends QueueRow { draft: Partial<Draft> | null; draftAt: string | null; disposition: string | null; completedAt: string | null; patient: Summary; now: PastVisit; lastVisits: PastVisit[]; history: EventRow[] }
interface Finished { visitId: number; waiting: boolean; prescription?: { number: string }; tests?: { number: string }; admission?: { number: string }; orders?: { number: string }[]; nextAppointment?: { startsAt: string; doctorName: string } | null }

const EMPTY: Draft = { step: 0, templateId: null, note: {}, diagnoses: [], wantTests: null, tests: [], orders: [], testPriority: "ROUTINE", wantMedicines: null, medicines: [], disposition: null, wardId: "", bedId: "", admitReason: "", referTo: "", followUpOn: "", followUp: "", wait: false };
const STEPS = ["Findings", "Tests", "Medicines", "Doses", "Home or ward", "Finish"];
const PHRASES: Record<string, string[]> = {
  history: ["Started today", "2 days", "3 days", "1 week", "2 weeks", "Getting worse", "Getting better", "First time", "Has happened before", "No other complaint"],
  examination: ["Looks well", "Looks unwell", "Pale", "Not pale", "Jaundiced", "Dehydrated", "Well hydrated", "Chest clear", "Abdomen soft", "Tenderness", "Swelling"],
};

export function Visit() {
  const { id } = useParams();
  const nav = useNavigate();
  const q = useH<VisitPage>(`/clinical/visits/${id}`);
  const start = useSave<void, VisitPage>(() => ({ path: `/clinical/visits/${id}/start` }), { quiet: true });
  const v = q.data;
  const [done, setDone] = useState<Finished | null>(null);
  if (q.isLoading) return <Spinner />;
  if (!v) return q.error instanceof ApiError && q.error.status === 403 ? <EmergencyAccess error={q.error} /> : <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const last = v.lastVisits;
  const side = (
    <div className="flex flex-col gap-6">
      <Card title="This visit">
        <div className="flex flex-col gap-4">
          <p className="text-sm"><b className="text-navy">{v.complaint ?? "No complaint written"}</b><span className="block text-slate">{arrivalName(v.arrival)}{v.referredFrom && ` from ${v.referredFrom}`}{v.referralReason && `: ${v.referralReason}`}</span></p>
          <VitalsLine rows={v.now.vitals.length ? latest(v.now.vitals) : []} />
          {v.now.tests.filter((t) => t.results).map((t) => <div key={t.id}><p className="text-sm font-bold text-navy">{t.testName}</p><Results rows={t.results!} />{t.interpretation && <p className="mt-1 text-sm text-slate">{t.interpretation}</p>}</div>)}
          {v.now.tests.some((t) => !t.results) && <p className="text-sm text-slate">Waiting for {v.now.tests.filter((t) => !t.results).map((t) => t.testName).join(", ")}</p>}
          {v.now.orders.filter((o) => o.findings).map((o) => <p key={o.id} className="text-sm"><b className="text-navy">{o.title}:</b> {o.findings} {o.conclusion}</p>)}
        </div>
      </Card>
      {v.patient.taking.length > 0 && <Card title="Taking now"><ul className="flex flex-col gap-2 text-sm">{v.patient.taking.map((m) => <li key={m.id}><b className="text-navy">{m.medicineName}</b> <span className="text-slate">until {date(m.stopDate)}</span>{m.suppliedExpiry && <span className="block text-xs"><ExpiryDate on={m.suppliedExpiry} /></span>}</li>)}</ul></Card>}
      <EarlierMedicines id={v.patientId} onMore={() => nav(`/hospital/clinical/patients/${v.patientId}?tab=before`)} />
      {v.patient.history.length > 0 && <Card title="Known history"><ul className="flex flex-col gap-1.5 text-sm">{v.patient.history.map((h) => <li key={h.id}><span className="text-slate">{sentence(h.kind)}:</span> {h.details}</li>)}</ul></Card>}
      <Card title="Earlier visits" description={last.length ? undefined : "This is the patient's first visit recorded here."}>
        {last.map((p, i) => <Fold key={p.id} open={i === 0} title={visitTitle(p)} note={[p.clinicianName, p.departmentName].filter(Boolean).join(", ")}><VisitRecord v={p} /></Fold>)}
      </Card>
    </div>
  );
  return (
    <>
      <Link to="/hospital/clinical/queue" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Waiting patients</Link>
      <PatientBar p={v.patient} />
      <div className="grid items-start gap-6 xl:grid-cols-[minmax(0,1.6fr)_minmax(320px,1fr)]">
        <div className="min-w-0">
          {last[0] && !done && <div className="card mb-5 px-5 xl:hidden"><Fold title={`Last visit: ${visitTitle(last[0])}`} note={last[0].clinicianName}><VisitRecord v={last[0]} /></Fold></div>}
          {done ? <Done r={done} name={v.patientName} /> : v.status === "COMPLETED" || v.status === "CANCELLED" ? <Card title={`Visit ${v.encounterNo}, finished`}><VisitRecord v={v.now} /></Card>
            : v.stage === "WITH_DOCTOR" ? <Wizard key={v.id} v={v} onDone={setDone} />
            : <Card><div className="flex flex-col items-start gap-4"><p className="text-lg font-bold text-navy">{v.status === "AWAITING_REVIEW" ? "The results are ready" : v.testsWaiting > 0 ? `${v.testsWaiting} test${v.testsWaiting > 1 ? "s" : ""} still to come` : "Ready to be seen"}</p><Button size="lg" loading={start.isPending} onClick={() => start.mutate()}>{v.startedAt ? "Continue with this patient" : "Start seeing this patient"}</Button>{start.error && <Alert tone="error">{errorMessage(start.error)}</Alert>}</div></Card>}
        </div>
        {side}
      </div>
    </>
  );
}

function latest(rows: PastVisit["vitals"]) {
  const seen = new Set<string>();
  return rows.filter((r) => !seen.has(r.code) && seen.add(r.code));
}

function Done({ r, name }: { r: Finished; name: string }) {
  const nav = useNavigate();
  const { stamp } = useHospitalTime();
  const next = useH<QueueRow[]>("/clinical/queue?stage=DOCTOR&mine=true");
  const first = next.data?.find((x) => x.id !== r.visitId);
  return (
    <Card>
      <div className="flex flex-col gap-4">
        <p className="flex items-center gap-2.5 text-xl font-extrabold text-navy"><CheckCircle2 className="size-6 text-emerald" aria-hidden />{r.waiting ? `${name} is going for tests` : `Finished with ${name}`}</p>
        <ul className="flex flex-col gap-2 text-sm">
          {r.admission && <li>Admitted, {r.admission.number}. The ward nurses have been told.</li>}
          {r.tests && <li>Laboratory request {r.tests.number} sent.{r.waiting && " The patient comes back to your list when the results are out."}</li>}
          {r.orders?.map((o) => <li key={o.number}>Request {o.number} sent.</li>)}
          {r.prescription && <li>Prescription {r.prescription.number} sent to the pharmacy.</li>}
          {r.nextAppointment && <li>Next visit booked for {stamp(r.nextAppointment.startsAt)} with {r.nextAppointment.doctorName}.</li>}
        </ul>
        <div className="flex flex-wrap gap-2">{first && <Button onClick={() => nav(`/hospital/clinical/visit/${first.id}`)}>Next patient, {first.patientName}</Button>}<Button variant="secondary" onClick={() => nav("/hospital/clinical/queue")}>Waiting patients</Button></div>
      </div>
    </Card>
  );
}

function Wizard({ v, onDone }: { v: VisitPage; onDone: (r: Finished) => void }) {
  const { today, time } = useHospitalTime();
  const returning = v.now.notes.length > 0;
  const [d, setD] = useState<Draft>(() => ({ ...EMPTY, ...(v.draft ?? {}) }));
  const set = (p: Partial<Draft>) => setD((x) => ({ ...x, ...p }));
  const templates = useH<Template[]>("/clinical/templates");
  const wards = useH<Ward[]>(d.disposition === "ADMIT" ? "/clinical/wards" : null);
  const consults = (templates.data ?? []).filter((t) => t.kind === "CONSULTATION" && t.status === "ACTIVE");
  const template = consults.find((t) => t.id === d.templateId) ?? consults[0];
  const sections = (template?.sections ?? [{ key: "history", label: "History" }, { key: "examination", label: "Findings" }]).filter((s) => s.key !== "complaint");
  const safety = useSafety(v.patientId, d.medicines, true);

  // Saved a moment after each change, so a closed page or a dead battery loses nothing.
  const quiet = useDebounced(d, 1200);
  const [saved, setSaved] = useState<string | null>(v.draftAt);
  const [lost, setLost] = useState(false);
  const first = useRef(true), sent = useRef(false);
  useEffect(() => {
    if (first.current) { first.current = false; return; }
    if (sent.current) return;
    api<{ at: string }>("PUT", `${H}/clinical/visits/${v.id}/draft`, { body: quiet }).then((r) => { setSaved(r.at); setLost(false); }, () => setLost(!sent.current));
  }, [quiet, v.id]);

  const finish = useSave<void, Finished>(() => ({
    path: `/clinical/visits/${v.id}/finish`,
    body: {
      note: Object.fromEntries(Object.entries({ ...(v.complaint && !returning ? { complaint: v.complaint } : {}), ...d.note }).filter(([, x]) => x?.trim())), templateId: template?.id ?? null, diagnoses: d.diagnoses, tests: d.wantTests && d.tests.length ? { tests: d.tests, priority: d.testPriority } : null, orders: d.wantTests ? d.orders.map((o) => ({ ...o, priority: d.testPriority })) : [],
      medicines: d.wantMedicines ? d.medicines.map(lineOf) : [], disposition: d.disposition, admit: d.disposition === "ADMIT" ? { wardId: Number(d.wardId), bedId: d.bedId ? Number(d.bedId) : null, reason: d.admitReason || null } : null, referTo: d.disposition === "REFER" ? d.referTo : null, followUpOn: d.followUpOn || null, followUp: d.followUp || null, waitForResults: d.wait && d.disposition !== "ADMIT",
    },
  }), { quiet: true, then: (r) => { sent.current = true; onDone(r); } });

  const written = sections.some((s) => d.note[s.key]?.trim());
  const open = d.wantTests ? d.tests.length + d.orders.length > 0 : d.wantTests === false;
  const ok = [written || returning, open, d.wantMedicines === false || (d.wantMedicines === true && d.medicines.length > 0), !d.wantMedicines || (d.medicines.every(doseReady) && safety.fresh && !safety.blocked), d.disposition === "OUTPATIENT" || (d.disposition === "ADMIT" && !!d.wardId) || (d.disposition === "REFER" && d.referTo.trim().length > 1), true];
  const go = (n: number) => { set({ step: n }); window.scrollTo({ top: 0, behavior: "smooth" }); };
  const next = () => go(d.step === 2 && !d.wantMedicines ? 4 : d.step + 1);
  const back = () => go(d.step === 4 && !d.wantMedicines ? 2 : d.step - 1);
  const addText = (k: string, t: string) => { const now = d.note[k]?.trim() ?? ""; set({ note: { ...d.note, [k]: now ? `${now}${/[.,;]$/.test(now) ? " " : ", "}${now.endsWith(".") ? t : t.toLowerCase()}` : t } }); };

  return (
    <section className="card" aria-label="Consultation">
      <ol className="flex gap-1 overflow-x-auto border-b border-line p-3">
        {STEPS.map((s, i) => {
          const skip = i === 3 && !d.wantMedicines, reach = i <= d.step || ok.slice(0, i).every(Boolean);
          return <li key={s} className="flex-1"><button type="button" disabled={skip || !reach} aria-current={d.step === i ? "step" : undefined} onClick={() => go(i)} className={clsx("flex w-full items-center justify-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 py-2 text-sm font-semibold transition disabled:opacity-40", d.step === i ? "bg-navy text-white" : "text-slate hover:bg-cloud")}>{i < d.step && ok[i] && !skip && <Check className="size-4 text-emerald" aria-hidden />}{s}</button></li>;
        })}
      </ol>
      <div className="flex flex-col gap-6 p-5 sm:p-6">
        {d.step === 0 && <>
          {returning && <Alert tone="info">What you wrote earlier in this visit is signed and stays on the record. Add only what is new.</Alert>}
          {consults.length > 1 && <Fold title={template?.name ?? "Note"} note="Change the kind of note"><Chips label="Kind of note" options={consults.map((t) => [t.id, t.name] as const)} value={template?.id ?? null} onChange={(templateId) => set({ templateId })} /></Fold>}
          {sections.map((s) => (
            <div key={s.key}>
              <Field label={s.label || NOTE_LABELS[s.key]} htmlFor={`n-${s.key}`}><textarea id={`n-${s.key}`} rows={s.key === "history" ? 4 : 3} maxLength={8000} className="input" value={d.note[s.key] ?? ""} onChange={(e) => set({ note: { ...d.note, [s.key]: e.target.value } })} /></Field>
              {PHRASES[s.key] && <div className="mt-2 flex flex-wrap gap-1.5">{PHRASES[s.key].map((t) => <button key={t} type="button" className="btn-chip" onClick={() => addText(s.key, t)}>{t}</button>)}</div>}
            </div>
          ))}
          <Diagnoses rows={d.diagnoses} onChange={(diagnoses) => set({ diagnoses })} />
        </>}
        {d.step === 1 && <>
          <YesNo question="Does the patient need tests?" value={d.wantTests} onChange={(wantTests) => set({ wantTests })} />
          {d.wantTests && <PickTests d={d} set={set} />}
        </>}
        {d.step === 2 && <>
          <YesNo question="Do you want to prescribe medicine?" value={d.wantMedicines} onChange={(wantMedicines) => set({ wantMedicines })} />
          {d.wantMedicines && <PickMedicines chosen={d.medicines} onChange={(medicines) => set({ medicines })} />}
        </>}
        {d.step === 3 && <>
          {d.medicines.map((m) => <DoseForm key={m.key} d={m} alerts={safety.of(m.key)} onChange={(n) => set({ medicines: d.medicines.map((x) => (x.key === m.key ? n : x)) })} />)}
          {safety.fresh && !d.medicines.some((m) => safety.of(m.key)?.length) && <Alert tone="success">No warning in the patient's record or the hospital's rules.</Alert>}
          {safety.error && <Alert tone="error">{errorMessage(safety.error)}</Alert>}
        </>}
        {d.step === 4 && <>
          <div><p className="mb-3 text-lg font-bold text-navy">{v.patient.admissionId ? "The patient is on admission. What next?" : "Should this patient be admitted, or go home?"}</p>
            <div className="grid gap-3 sm:grid-cols-3">{([["OUTPATIENT", v.patient.admissionId ? "Stays on the ward" : "Goes home", "Outpatient"], ["ADMIT", "Admit", "Inpatient"], ["REFER", "Refer out", "Another hospital"]] as const).filter(([k]) => !(v.patient.admissionId && k === "ADMIT")).map(([k, l, n]) => <button key={k} type="button" aria-pressed={d.disposition === k} onClick={() => set({ disposition: k })} className={clsx("rounded-xl border-2 px-4 py-3.5 text-left transition", d.disposition === k ? "border-emerald bg-emerald-50" : "border-line hover:border-slate/40")}><b className="block text-navy">{l}</b><span className="text-sm text-slate">{n}</span></button>)}</div></div>
          {d.disposition === "ADMIT" && (wards.isLoading ? <Spinner /> : <BedPicker wards={wards.data ?? []} wardId={d.wardId} bedId={d.bedId} onChange={(wardId, bedId) => set({ wardId, bedId })} />)}
          {d.disposition === "ADMIT" && <Input label="Reason for admission (optional)" value={d.admitReason} placeholder={v.complaint ?? ""} onChange={(e) => set({ admitReason: e.target.value })} />}
          {d.disposition === "REFER" && <Input label="Referred to" placeholder="Hospital or specialist" value={d.referTo} onChange={(e) => set({ referTo: e.target.value })} />}
          {d.disposition && d.disposition !== "ADMIT" && <div className="flex flex-col gap-3"><p className="text-lg font-bold text-navy">When should the patient come back?</p>
            <Chips label="Next visit" options={[["", "No date"], [addDays(today, 3), "3 days"], [addDays(today, 7), "1 week"], [addDays(today, 14), "2 weeks"], [addDays(today, 21), "3 weeks"], [addDays(today, 30), "1 month"], [addDays(today, 90), "3 months"]]} value={d.followUpOn} onChange={(followUpOn) => set({ followUpOn })} />
            <input type="date" aria-label="Next visit on" min={today} className="input w-auto self-start" value={d.followUpOn} onChange={(e) => set({ followUpOn: e.target.value })} /></div>}
          <Field label="Advice (optional)" htmlFor="fu"><textarea id="fu" rows={2} maxLength={1000} className="input" value={d.followUp} onChange={(e) => set({ followUp: e.target.value })} /></Field>
        </>}
        {d.step === 5 && <Review d={d} sections={sections} go={go} />}
        {d.step === 5 && d.wantTests && d.disposition !== "ADMIT" && <label className="flex items-start gap-2.5 rounded-xl bg-cloud p-4 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={d.wait} onChange={(e) => set({ wait: e.target.checked })} /><span><b className="text-navy">See the patient again today when the results are out</b><span className="block text-slate">The visit stays open and comes back to your list.</span></span></label>}
        {finish.error && <Alert tone="error">{errorMessage(finish.error)}</Alert>}
      </div>
      <div className="sticky bottom-[60px] flex flex-wrap items-center gap-3 rounded-b-2xl border-t border-line bg-white p-4 lg:bottom-0">
        {d.step > 0 && <Button variant="secondary" onClick={back}>Back</Button>}
        <span className={clsx("mr-auto text-xs", lost ? "font-semibold text-danger" : "text-slate")}>{lost ? "Not saved. Check your connection." : saved ? `Saved ${time(saved)}` : ""}</span>
        {d.step === 3 && !safety.fresh ? <Button size="lg" disabled={!d.medicines.every(doseReady)} loading={safety.pending} onClick={() => safety.check()}>Check safety</Button>
          : d.step < 5 ? <Button size="lg" disabled={!ok[d.step]} onClick={next}>Next</Button>
          : <Button size="lg" disabled={!ok.every(Boolean)} loading={finish.isPending} onClick={() => finish.mutate()}>{d.wait && d.wantTests ? "Send for tests" : "Finish with patient"}</Button>}
      </div>
    </section>
  );
}

function Diagnoses({ rows, onChange }: { rows: Dx[]; onChange: (r: Dx[]) => void }) {
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const codes = useH<{ id: number; system: string; code: string; title: string }[]>(`/clinical/codes${query({ q: term })}`, { keep: true });
  const key = (x: Dx) => x.code ?? x.title.toLowerCase();
  const toggle = (x: Dx) => onChange(rows.some((r) => key(r) === key(x)) ? rows.filter((r) => key(r) !== key(x)) : [...rows, x]);
  return (
    <div>
      <p className="label">Diagnosis</p>
      {rows.length > 0 && <ul className="mb-3 flex flex-wrap gap-2">{rows.map((r) => <li key={key(r)} className="inline-flex items-center gap-1 rounded-xl bg-emerald-50 py-1.5 pl-3 pr-1.5 text-sm font-semibold text-emerald-600">{r.title}<button type="button" className="rounded p-1 hover:text-danger" aria-label={`Remove ${r.title}`} onClick={() => toggle(r)}><Trash2 className="size-3.5" /></button></li>)}</ul>}
      <TapList label="Diagnosis" placeholder="Search by name or ICD-10 code" onSearch={setQ} chosen={rows.map(key)} options={(codes.data ?? []).slice(0, 8).map((c) => ({ key: c.code, name: c.title, note: c.code }))} onToggle={(o) => { const c = codes.data?.find((x) => x.code === o.key); if (c) toggle({ system: c.system, code: c.code, title: c.title }); }} onType={(title) => toggle({ title })} />
    </div>
  );
}

function PickTests({ d, set }: { d: Draft; set: (p: Partial<Draft>) => void }) {
  const tests = useH<Test[]>("/lab/tests");
  const scans = useH<{ id: number; label: string }[]>("/clinical/choices?kind=IMAGING");
  const common = ["Chest X-ray", "Abdominal ultrasound", "Pelvic ultrasound", "ECG", "CT scan of the head"];
  const keyOf = (t: { testId: number | null; name: string }) => (t.testId ? `i${t.testId}` : `t${t.name.toLowerCase()}`);
  const toggle = (t: { testId: number | null; name: string }) => set({ tests: d.tests.some((x) => keyOf(x) === keyOf(t)) ? d.tests.filter((x) => keyOf(x) !== keyOf(t)) : [...d.tests, t] });
  const images = [...new Set([...(scans.data ?? []).map((s) => s.label), ...common])];
  const scan = (title: string) => set({ orders: d.orders.some((o) => o.title === title) ? d.orders.filter((o) => o.title !== title) : [...d.orders, { kind: "IMAGING", title }] });
  return (
    <>
      <div><p className="label">Laboratory</p>
        <TapList label="Laboratory tests" placeholder="Search tests" loading={tests.isLoading} typeWord="test" chosen={d.tests.map(keyOf)} options={[...d.tests.filter((t) => !t.testId).map((t) => ({ key: keyOf(t), name: t.name, note: "New test" })), ...(tests.data ?? []).map((t) => ({ key: `i${t.id}`, name: t.name, note: [sentence(t.category), t.specimen].join(" · ") }))]} onToggle={(o) => { const t = tests.data?.find((x) => `i${x.id}` === o.key); toggle(t ? { testId: t.id, name: t.name } : { testId: null, name: o.name }); }} onType={(name) => toggle({ testId: null, name })} /></div>
      <div><p className="label">Scans and X-rays</p><TapList label="Scans" placeholder="Search or type a scan" typeWord="scan" chosen={d.orders.map((o) => o.title)} options={[...new Set([...d.orders.map((o) => o.title), ...images])].map((i) => ({ key: i, name: i }))} onToggle={(o) => scan(o.name)} onType={scan} /></div>
      <div><p className="label">How soon?</p><Chips label="Priority" options={[["ROUTINE", "Routine"], ["URGENT", "Urgent"], ["STAT", "Now"]]} value={d.testPriority} onChange={(testPriority) => set({ testPriority })} /></div>
    </>
  );
}

export function BedPicker({ wards, wardId, bedId, onChange }: { wards: Ward[]; wardId: string; bedId: string; onChange: (wardId: string, bedId: string) => void }) {
  const open = wards.filter((w) => w.status === "ACTIVE" && w.kind !== "THEATRE");
  const ward = open.find((w) => String(w.id) === wardId);
  const free = (w: Ward) => w.beds.filter((b) => b.status === "ACTIVE" && !b.admissionId);
  if (!open.length) return <Alert tone="warning">No wards are set up yet. An administrator adds them in clinical settings.</Alert>;
  return (
    <div className="flex flex-col gap-4">
      <div><p className="label">Ward</p><Chips label="Ward" options={open.map((w) => [String(w.id), `${w.name}, ${free(w).length} free`] as const)} value={wardId} onChange={(w) => onChange(w, "")} /></div>
      {ward && free(ward).length > 0 && <div><p className="label">Bed (optional)</p><Chips label="Bed" options={free(ward).map((b) => [String(b.id), b.label] as const)} value={bedId} onChange={(b) => onChange(wardId, b === bedId ? "" : b)} /></div>}
    </div>
  );
}

function Review({ d, sections, go }: { d: Draft; sections: { key: string; label: string }[]; go: (n: number) => void }) {
  const row = (title: string, step: number, body: React.ReactNode) => <div className="flex items-start gap-4 border-b border-line py-3 last:border-0"><div className="min-w-0 flex-1 text-sm"><p className="mb-1 font-bold text-navy">{title}</p>{body}</div><button type="button" className="text-sm font-semibold text-emerald-600 hover:underline" onClick={() => go(step)}>Change</button></div>;
  return (
    <div>
      <p className="mb-2 text-lg font-bold text-navy">Check, then finish</p>
      {row("Findings", 0, <dl>{sections.filter((s) => d.note[s.key]?.trim()).map((s) => <div key={s.key}><dt className="inline text-slate">{s.label}: </dt><dd className="inline whitespace-pre-wrap">{d.note[s.key]}</dd></div>)}</dl>)}
      {row("Diagnosis", 0, d.diagnoses.length ? d.diagnoses.map((x) => x.title).join(", ") : <span className="text-slate">None given</span>)}
      {row("Tests", 1, d.wantTests ? [...d.tests.map((t) => t.name), ...d.orders.map((o) => o.title)].join(", ") : "None")}
      {row("Medicines", 2, d.wantMedicines ? <ul>{d.medicines.map((m) => <li key={m.key}><b>{m.name}</b> {inWords(m)}{m.instructions && `. ${m.instructions}`}</li>)}</ul> : "None")}
      {row("After this", 4, [d.disposition === "ADMIT" ? "Admitted" : d.disposition === "REFER" ? `Referred to ${d.referTo}` : "Goes home", d.disposition !== "ADMIT" && d.followUpOn && `next visit ${date(d.followUpOn)}`, d.followUp].filter(Boolean).join(", "))}
    </div>
  );
}
