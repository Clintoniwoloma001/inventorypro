import { Activity, AlertTriangle, ArrowLeft, FlaskConical, Pill } from "lucide-react";
import { useState } from "react";
import { Link, useParams, useSearchParams } from "react-router-dom";
import { ExpiryDate, Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { EarlierMedicines, PreviousRecords } from "../PatientImport";
import { Attachments, DateRange, FormDialog, List, Pick, query, ReasonDialog, sentence, Status, useH, useHospitalTime, useSave } from "../kit";
import { EmergencyAccess } from "./access";
import { TrendLine } from "./charts";
import { PrescribeDialog } from "./prescribe";
import { VitalsDialog } from "./Queue";
import { BloodRequest } from "../care/Blood";
import { VaccineCard } from "../care/Immunisation";
import { FertilityCard } from "../specialty/Fertility";
import { WomensCare } from "../specialty/Maternity";
import { CareTeam } from "./CareTeam";
import { Chips, Fold, NOTE_LABELS, NoteText, PatientBar, TapList, VisitRecord, visitTitle, VitalsLine, type Summary, type Vital } from "./shared";
import { TraceDialog } from "./trace";
import { BedPicker } from "./Visit";
import type { Ward } from "./shared";

interface Event { kind: string; refId: number; at: string; title: string; detail: string | null; who: string | null; status: string }
const KINDS: [string, string][] = [["VISIT", "Visits"], ["NOTE", "Notes"], ["DIAGNOSIS", "Diagnoses"], ["PRESCRIPTION", "Prescriptions"], ["DISPENSED", "Dispensed"], ["GIVEN", "Doses given"], ["VITALS", "Vitals"], ["LAB", "Laboratory"], ["IMAGING", "Scans"], ["PROCEDURE", "Procedures"], ["THEATRE", "Theatre"], ["ADMISSION", "Admissions"], ["DISCHARGE", "Discharges"], ["CARE_PLAN", "Care plans"], ["ALLERGY", "Allergies"], ["HISTORY", "History"], ["REFERRAL", "Referrals"], ["SPECIALTY", "Maternity and fertility"], ["PREVIOUS", "From the previous system"], ["APPOINTMENT", "Appointments"], ["DOCUMENT", "Documents"], ["REGISTRATION", "Registration"]];
type Open = "vitals" | "note" | "prescribe" | "tests" | "admit" | "discharge" | "allergy" | "history" | "plan" | "concern" | "blood" | null;

export function Chart() {
  const { id } = useParams();
  const can = useCan();
  const { stamp } = useHospitalTime();
  const q = useH<Summary>(`/clinical/patients/${id}/chart?visits=20`);
  const [tab, setTab] = useState(useSearchParams()[0].get("tab") ?? "now");
  const [open, setOpen] = useState<Open>(null);
  const [note, setNote] = useState<{ id: number; title: string } | null>(null);
  const before = useH<unknown[]>(`/imports/patients/${id}/kinds`);
  const [trace, setTrace] = useState<number | null>(null);
  const [settle, setSettle] = useState<{ what: "allergy" | "history"; id: number; name: string } | null>(null);
  const [answer, setAnswer] = useState<number | null>(null);
  const p = q.data;
  if (q.isLoading) return <Spinner />;
  if (!p) return q.error instanceof ApiError && q.error.status === 403 ? <EmergencyAccess error={q.error} patientId={Number(id)} /> : <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const care = can("clinical.consult", "clinical.nursing"), close = () => setOpen(null), visits = p.visits ?? [];
  return (
    <>
      <Link to="/hospital/patients" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Patients</Link>
      <PatientBar p={p} link={false}>
        {care && <Button size="sm" variant="secondary" onClick={() => setOpen("vitals")}><Activity className="size-4" aria-hidden />Vitals</Button>}
        {care && <Button size="sm" variant="secondary" onClick={() => setOpen("note")}>Add a note</Button>}
        {can("clinical.consult") && <Button size="sm" variant="secondary" onClick={() => setOpen("tests")}><FlaskConical className="size-4" aria-hidden />Tests</Button>}
        {can("clinical.prescribe") && <Button size="sm" variant="secondary" onClick={() => setOpen("blood")}>Blood</Button>}
        {can("clinical.prescribe") && <Button size="sm" onClick={() => setOpen("prescribe")}><Pill className="size-4" aria-hidden />Prescribe</Button>}
      </PatientBar>
      {p.escalations.map((e) => <div key={e.id} className="mb-4"><Alert tone={e.level === "CONCERN" ? "warning" : "error"} title={`${sentence(e.level)}, raised by ${e.raisedByName}, ${stamp(e.createdAt)}`}>{e.concern}{can("clinical.consult") && <> <button type="button" className="font-semibold underline" onClick={() => setAnswer(e.id)}>Answer</button></>}</Alert></div>)}
      <Tabs value={tab} onChange={setTab} tabs={[{ value: "now", label: "Now" }, { value: "visits", label: "Visits" }, { value: "time", label: "Everything by date" }, { value: "before", label: "Before", hidden: !before.data?.length }, { value: "vitals", label: "Vitals" }, { value: "plans", label: "Care plans" }, { value: "vaccines", label: "Vaccines", hidden: !can("immunisation.give") }, { value: "women", label: p.sex === "MALE" ? "Fertility" : "Maternity and fertility", hidden: !(p.sex === "MALE" ? can("fertility.care") : can("maternity.care", "fertility.care")) }, { value: "log", label: "Who opened this", hidden: !can("clinical.access_review") }]} />
      {tab === "vaccines" && <VaccineCard id={p.id} />}
      {tab === "women" && <div className="flex flex-col gap-6">{p.sex !== "MALE" && can("maternity.care") && <WomensCare id={p.id} name={p.fullName} />}{can("fertility.care") && <FertilityCard id={p.id} name={p.fullName} male={p.sex === "MALE"} />}</div>}
      {tab === "now" && (
        <div className="grid items-start gap-6 lg:grid-cols-2">
          <Card title="Last visit" description={visits[0] && visitTitle(visits[0])}>{visits[0] ? <VisitRecord v={visits[0]} onNote={setNote} /> : <Empty title="No visit recorded yet" />}</Card>
          <div className="flex flex-col gap-6">
            <Card title="Latest vitals"><VitalsLine rows={p.vitals} />{p.vitals[0] && <p className="mt-2 text-xs text-slate">{stamp(p.vitals[0].takenAt)}, {p.vitals[0].recordedByName}</p>}</Card>
            <Card title="Problems">{p.diagnoses.length ? <ul className="flex flex-col gap-2 text-sm">{p.diagnoses.map((d) => <li key={d.id} className="flex flex-wrap items-center gap-2"><b className="text-navy">{d.title}</b><span className="text-slate">{[d.code, d.diagnosedOn && date(d.diagnosedOn)].filter(Boolean).join(", ")}</span><Badge tone={d.certainty === "CONFIRMED" ? "navy" : "slate"}>{sentence(d.certainty)}</Badge></li>)}</ul> : <p className="text-sm text-slate">None recorded.</p>}</Card>
            <Card title="Medicines now">{p.taking.length ? <ul className="flex flex-col gap-2.5 text-sm">{p.taking.map((m) => <li key={m.id}><button type="button" className="text-left font-bold text-navy hover:underline" onClick={() => setTrace(m.id)}>{m.medicineName}</button><span className="block text-slate">{m.directions ?? `${Number(m.dose)} ${m.doseUnit}`} · until {date(m.stopDate)}{m.suppliedExpiry && <span className="block text-xs"><ExpiryDate on={m.suppliedExpiry} /></span>}</span></li>)}</ul> : <p className="text-sm text-slate">None prescribed here.</p>}
              {p.holding.length > 0 && <div className="mt-4 border-t border-line pt-3"><p className="mb-1.5 text-xs font-bold uppercase tracking-wide text-slate">Collected from the pharmacy</p><ul className="flex flex-col gap-1 text-sm">{p.holding.map((h) => <li key={h.productId}>{Number(h.quantity)} {h.unitCode} {h.productName}, next due {date(h.nextRefillDate)}</li>)}</ul></div>}</Card>
            <CareTeam patientId={p.id} name={p.fullName} />
            {!!before.data?.length && <EarlierMedicines id={p.id} onMore={() => setTab("before")} />}
            <Card title="Allergies" actions={care && <Button size="sm" variant="secondary" onClick={() => setOpen("allergy")}>Add</Button>}>{p.allergyList.length ? <ul className="flex flex-col gap-2 text-sm">{p.allergyList.map((a) => <li key={a.id} className="flex flex-wrap items-center gap-2"><AlertTriangle className="size-4 text-danger" aria-hidden /><b className="text-navy">{a.substance}</b><span className="text-slate">{[a.reaction, sentence(a.severity).toLowerCase()].filter(Boolean).join(", ")}</span>{care && <button type="button" className="text-xs font-semibold text-slate hover:underline" onClick={() => setSettle({ what: "allergy", id: a.id, name: a.substance })}>Change</button>}</li>)}</ul> : <p className="text-sm text-slate">{p.allergies || "Not asked yet."}</p>}</Card>
            <Card title="Known history" actions={care && <Button size="sm" variant="secondary" onClick={() => setOpen("history")}>Add</Button>}>{p.history.length ? <ul className="flex flex-col gap-2 text-sm">{p.history.map((h) => <li key={h.id}><span className="text-slate">{sentence(h.kind)}{h.since && `, since ${h.since}`}:</span> {h.details} {care && <button type="button" className="text-xs font-semibold text-slate hover:underline" onClick={() => setSettle({ what: "history", id: h.id, name: h.details })}>Change</button>}</li>)}</ul> : <p className="text-sm text-slate">None recorded.</p>}</Card>
            <Card title={p.admissionId ? "On admission" : "Next appointment"}>
              {p.admissionId ? <div className="flex flex-col items-start gap-3 text-sm"><p><b className="text-navy">{p.wardName}{p.bedLabel && `, bed ${p.bedLabel}`}</b> since {stamp(p.admittedAt)}<span className="block text-slate">{p.admissionReason}</span></p><div className="flex gap-2">{care && <Button size="sm" variant="danger" onClick={() => setOpen("concern")}>Raise a concern</Button>}{can("clinical.consult") && <Button size="sm" variant="secondary" onClick={() => setOpen("discharge")}>Discharge</Button>}</div></div>
                : <div className="flex flex-col items-start gap-3 text-sm"><p>{p.nextAppointment ? `${stamp(p.nextAppointment.startsAt)} with ${p.nextAppointment.doctorName}` : "None booked."}</p>{can("clinical.consult") && <Button size="sm" variant="secondary" onClick={() => setOpen("admit")}>Admit to a ward</Button>}</div>}
            </Card>
            <Card><Attachments type="PATIENT" id={p.id} canAdd={care} /></Card>
          </div>
        </div>
      )}
      {tab === "visits" && <Card>{visits.length ? visits.map((v, i) => <Fold key={v.id} open={i === 0} title={visitTitle(v)} note={[v.encounterNo, v.clinicianName, v.departmentName, v.referredFrom && `referred from ${v.referredFrom}`].filter(Boolean).join(", ")}><VisitRecord v={v} onNote={setNote} /></Fold>) : <Empty title="No visit recorded yet" />}</Card>}
      {tab === "time" && <Timeline id={p.id} onNote={setNote} onTrace={setTrace} />}
      {tab === "before" && <PreviousRecords id={p.id} />}
      {tab === "vitals" && <Trends id={p.id} canFix={care} />}
      {tab === "plans" && <Plans id={p.id} care={care} adding={open === "plan"} add={() => setOpen("plan")} close={close} />}
      {tab === "log" && <AccessLog id={p.id} />}

      {open === "vitals" && <VitalsDialog patientId={p.id} name={p.fullName} onClose={close} />}
      {open === "blood" && <BloodRequest patientId={p.id} name={p.fullName} onClose={close} />}
      {open === "prescribe" && <PrescribeDialog patientId={p.id} name={p.fullName} encounterId={p.encounterId} onClose={close} />}
      {open === "note" && <FormDialog title="Add a signed note" size="lg" fields={[{ name: "text", label: "Note", type: "textarea", required: true, wide: true }]} submit="Sign and save" say="Note signed" onClose={close} send={(b) => ({ path: "/clinical/notes", body: { patientId: p.id, encounterId: p.encounterId, kind: can("clinical.consult") ? "PROGRESS" : "NURSING", content: { note: b.text } } })} />}
      {open === "tests" && <TestsDialog patientId={p.id} visitId={p.encounterId} onClose={close} />}
      {open === "admit" && <AdmitDialog patientId={p.id} name={p.fullName} encounterId={p.encounterId} onClose={close} />}
      {open === "discharge" && <Discharge id={p.admissionId!} name={p.fullName} onClose={close} />}
      {open === "allergy" && <FormDialog title="Add an allergy" fields={[{ name: "substance", label: "Allergic to", required: true }, { name: "reaction", label: "What happens" }, { name: "severity", label: "How bad", type: "select", required: true, options: [["MILD", "Mild"], ["MODERATE", "Moderate"], ["SEVERE", "Severe"], ["UNKNOWN", "Not known"]] }]} say="Allergy added" onClose={close} send={() => ({ path: `/clinical/patients/${p.id}/allergies` })} />}
      {open === "history" && <FormDialog title="Add history" fields={[{ name: "kind", label: "Kind", type: "select", required: true, options: [["MEDICAL", "Medical"], ["SURGICAL", "Surgical"], ["FAMILY", "Family"], ["SOCIAL", "Social"], ["CONDITION", "Long-term condition"]] }, { name: "since", label: "Since" }, { name: "details", label: "Details", type: "textarea", required: true, wide: true }]} say="History added" onClose={close} send={() => ({ path: `/clinical/patients/${p.id}/history` })} />}
      {open === "concern" && <FormDialog title="Raise a concern to the doctors" fields={[{ name: "level", label: "How urgent", type: "select", required: true, options: [["CONCERN", "Concern"], ["URGENT", "Urgent"], ["EMERGENCY", "Emergency"]] }, { name: "concern", label: "What is wrong", type: "textarea", required: true, wide: true }]} submit="Send" say="The doctors have been alerted" onClose={close} send={(b) => ({ path: "/clinical/escalations", body: { patientId: p.id, ...b } })} />}
      {settle && <FormDialog title={`Change “${settle.name}”`} intro="The earlier entry stays in the history." fields={[{ name: "status", label: "It is", type: "select", required: true, options: [["RESOLVED", "No longer true"], ["ENTERED_IN_ERROR", "Entered by mistake"], ["ACTIVE", "Still true"]] }, { name: "reason", label: "Reason", required: true }]} say="Changed" onClose={() => setSettle(null)} send={() => ({ path: `/clinical/${settle.what}/${settle.id}/status` })} />}
      {answer && <ReasonDialog title="Answer this concern" submit="Send the answer" field="text" label="What should be done" path={`/clinical/escalations/${answer}/answer`} say="Answered" onClose={() => setAnswer(null)} />}
      {note && <NoteDialog {...note} onClose={() => setNote(null)} />}
      {trace && <TraceDialog lineId={trace} onClose={() => setTrace(null)} />}
    </>
  );
}

function Timeline({ id, onNote, onTrace }: { id: number; onNote: (n: { id: number; title: string }) => void; onTrace: (line: number) => void }) {
  const { stamp, today } = useHospitalTime();
  const [kind, setKind] = useState("");
  const [range, setRange] = useState(["", ""]);
  const q = useH<Event[]>(`/clinical/patients/${id}/timeline${query({ kind, from: range[0], to: range[1] })}`, { keep: true });
  return (
    <Card>
      <div className="mb-5 flex flex-wrap items-center gap-2"><Pick label="What" value={kind} onChange={setKind} all="Everything" options={KINDS} />{range[0] ? <><DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => setRange([a, b])} /><Button size="sm" variant="ghost" onClick={() => setRange(["", ""])}>All dates</Button></> : <Button size="sm" variant="secondary" onClick={() => setRange([`${today.slice(0, 4)}-01-01`, today])}>Choose dates</Button>}</div>
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !q.data?.length ? <Empty title="Nothing recorded" /> : (
        <ol className="flex flex-col gap-4 border-l-2 border-line pl-5">
          {q.data.map((e) => (
            <li key={`${e.kind}${e.refId}`} className="relative text-sm before:absolute before:-left-[26px] before:top-1.5 before:size-2.5 before:rounded-full before:bg-emerald">
              <p className="text-xs text-slate"><span className="num">{stamp(e.at)}</span> · {KINDS.find(([k]) => k === e.kind)?.[1] ?? sentence(e.kind)}{e.who && ` · ${e.who}`}</p>
              <p className="font-semibold text-navy">{["NOTE", "PRESCRIPTION"].includes(e.kind) ? <button type="button" className="text-left hover:underline" onClick={() => (e.kind === "NOTE" ? onNote({ id: e.refId, title: e.title }) : onTrace(e.refId))}>{e.title}</button> : e.title}{["GIVEN", "LAB", "PRESCRIPTION", "APPOINTMENT"].includes(e.kind) && <span className="ml-2"><Status value={e.status} /></span>}</p>
              {e.detail && <p className="whitespace-pre-wrap text-charcoal">{e.detail}</p>}
            </li>
          ))}
        </ol>
      )}
    </Card>
  );
}

function Trends({ id, canFix }: { id: number; canFix: boolean }) {
  const { stamp, time } = useHospitalTime();
  const q = useH<(Vital & { id: number; mine: boolean; correctsId: number | null; correctionReason: string | null })[]>(`/clinical/patients/${id}/vitals`);
  const [fix, setFix] = useState<(Vital & { id: number }) | null>(null);
  const types = useH<{ code: string; refLow: number | null; refHigh: number | null; refSource: string | null }[]>("/clinical/observation-types");
  if (q.isLoading) return <Spinner />;
  const rows = q.data ?? [], codes = [...new Set(rows.map((r) => r.code))];
  if (!rows.length) return <Card><Empty title="No vitals recorded yet" /></Card>;
  return (
    <div className="flex flex-col gap-6">
      <div className="grid gap-4 md:grid-cols-2">{codes.map((c) => { const of = rows.filter((r) => r.code === c).reverse(), t = types.data?.find((x) => x.code === c); return <Card key={c}><TrendLine name={of[0].label} unit={of[0].unit} low={t?.refLow} high={t?.refHigh} points={of.slice(-40).map((r) => ({ x: r.takenAt, label: `${date(r.takenAt)}, ${time(r.takenAt)}`, y: Number(r.value), flag: r.outOfRange }))} />{t?.refLow != null && <p className="mt-1 text-xs text-slate">Shaded: {Number(t.refLow)} to {Number(t.refHigh)}{t.refSource && `, ${t.refSource}`}</p>}</Card>; })}</div>
      <Card title="Every reading"><List rows={rows} cols={[{ head: "When", main: true, cell: (r) => stamp(r.takenAt) }, { head: "What", cell: (r) => r.label }, { head: "Value", right: true, cell: (r) => <span className={r.outOfRange ? "font-bold text-danger" : ""}>{Number(r.value)} {r.unit}</span> }, { head: "Recorded by", cell: (r) => <>{r.recordedByName}{r.correctionReason && <span className="block text-xs text-slate">Corrected: {r.correctionReason}</span>}</> }]} empty="None" actions={canFix ? (r) => r.mine && <Button size="sm" variant="ghost" onClick={() => setFix(r)}>Correct</Button> : undefined} /></Card>
      {fix && <FormDialog title={`Correct ${fix.label.toLowerCase()}`} intro={`Recorded as ${Number(fix.value)} ${fix.unit ?? ""}. The first value stays on the record.`} fields={[{ name: "value", label: "Right value", type: "number", required: true }, { name: "reason", label: "Why", required: true }]} say="Corrected" onClose={() => setFix(null)} send={() => ({ path: `/clinical/vitals/${fix.id}/correct` })} />}
    </div>
  );
}

interface Plan { id: number; kind: string; problem: string; goal: string | null; actions: string; response: string | null; reviewOn: string | null; status: string; authorName: string }
function Plans({ id, care, adding, add, close }: { id: number; care: boolean; adding: boolean; add: () => void; close: () => void }) {
  const q = useH<Plan[]>(`/clinical/patients/${id}/plans`);
  const [edit, setEdit] = useState<Plan | null>(null);
  const done = () => { setEdit(null); close(); };
  return (
    <Card title="Care plans" actions={care && <Button size="sm" onClick={add}>Add a plan</Button>}>
      {q.isLoading ? <Spinner /> : !q.data?.length ? <Empty title="No care plan yet" /> : <ul className="divide-y divide-line">{q.data.map((c) => <li key={c.id} className="flex flex-wrap items-start gap-3 py-3 text-sm first:pt-0"><div className="min-w-56 flex-1"><b className="text-navy">{c.problem}</b>{c.goal && <p>Goal: {c.goal}</p>}<p className="whitespace-pre-wrap">{c.actions}</p>{c.response && <p>Response: {c.response}</p>}<p className="text-xs text-slate">{c.authorName}{c.reviewOn && `, review ${date(c.reviewOn)}`}</p></div><Badge tone={c.status === "ACTIVE" ? "green" : "slate"}>{c.status === "MET" ? "Goal met" : sentence(c.status)}</Badge>{care && <Button size="sm" variant="secondary" onClick={() => setEdit(c)}>Update</Button>}</li>)}</ul>}
      {(adding || edit) && <FormDialog title={edit ? "Update the plan" : "Add a care plan"} fields={[{ name: "problem", label: "Problem", required: true, wide: true }, { name: "goal", label: "Goal", wide: true }, { name: "actions", label: "What will be done", type: "textarea", required: true, wide: true }, { name: "response", label: "How the patient responded", type: "textarea", wide: true }, { name: "reviewOn", label: "Review on", type: "date" }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Active"], ["MET", "Goal met"], ["STOPPED", "Stopped"]] }]}
        initial={{ problem: edit?.problem ?? "", goal: edit?.goal ?? "", actions: edit?.actions ?? "", response: edit?.response ?? "", reviewOn: edit?.reviewOn ?? "", status: edit?.status ?? "ACTIVE" }} say="Plan saved" onClose={done} send={(b) => ({ method: edit ? "PUT" : "POST", path: edit ? `/clinical/plans/${edit.id}` : "/clinical/plans", body: { patientId: id, kind: edit?.kind ?? "NURSING", ...b } })} />}
    </Card>
  );
}

const BASIS: Record<string, string> = { EMERGENCY_ACCESS: "Emergency access", ROLE: "By role" };
function AccessLog({ id }: { id: number }) {
  const { stamp } = useHospitalTime();
  const q = useH<{ userName: string; basis: string; createdAt: string }[]>(`/clinical/patients/${id}/access-log`);
  return <Card title="Who opened this record"><List q={q} rows={q.data?.map((r, i) => ({ ...r, id: i }))} cols={[{ head: "Who", main: true, cell: (r) => r.userName }, { head: "When", cell: (r) => stamp(r.createdAt) }, { head: "Why allowed", cell: (r) => BASIS[r.basis] ?? sentence(r.basis) }]} empty="Nobody yet" /></Card>;
}

interface Version { versionNo: number; content: Record<string, string>; reason: string | null; authorName: string; createdAt: string; mine: boolean }
export function NoteDialog({ id, title, onClose }: { id: number; title: string; onClose: () => void }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const q = useH<Version[]>(`/clinical/notes/${id}/versions`);
  const [edit, setEdit] = useState<Record<string, string> | null>(null);
  const [why, setWhy] = useState("");
  const save = useSave<void, number>(() => ({ path: `/clinical/notes/${id}/amend`, body: { content: edit, reason: why } }), { say: "Correction signed", quiet: true, then: () => { setEdit(null); setWhy(""); } });
  const now = q.data?.[0];
  return (
    <Dialog open onClose={onClose} size="lg" title={title} footer={edit ? <><Button variant="secondary" onClick={() => setEdit(null)}>Cancel</Button><Button loading={save.isPending} disabled={why.trim().length < 5} onClick={() => save.mutate()}>Sign the correction</Button></> : now?.mine && can("clinical.consult", "clinical.nursing") ? <Button variant="secondary" onClick={() => setEdit({ ...now.content })}>Correct this note</Button> : undefined}>
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : edit ? (
        <div className="flex flex-col gap-4">{Object.entries(edit).map(([k, v]) => <Field key={k} label={NOTE_LABELS[k] ?? sentence(k)} htmlFor={`am-${k}`}><textarea id={`am-${k}`} rows={4} className="input" value={v} onChange={(e) => setEdit({ ...edit, [k]: e.target.value })} /></Field>)}<Input label="Why is it being corrected?" value={why} hint="What was signed before stays readable." onChange={(e) => setWhy(e.target.value)} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
      ) : q.data!.map((v, i) => <Fold key={v.versionNo} open={i === 0} title={i === 0 ? "In use now" : `Version ${v.versionNo}`} note={`${v.authorName}, ${stamp(v.createdAt)}${v.reason ? `. ${v.reason}` : ""}`}><NoteText content={v.content} /></Fold>)}
    </Dialog>
  );
}

function TestsDialog({ patientId, visitId, onClose }: { patientId: number; visitId: number | null; onClose: () => void }) {
  const [kind, setKind] = useState("LAB");
  const [picked, setPicked] = useState<{ testId: number | null; name: string }[]>([]);
  const [priority, setPriority] = useState("ROUTINE");
  const [why, setWhy] = useState("");
  const tests = useH<{ id: number; name: string; specimen: string }[]>("/lab/tests");
  const typed = useH<{ id: number; label: string }[]>(kind === "LAB" ? null : `/clinical/choices?kind=${kind}`);
  const key = (t: { testId: number | null; name: string }) => (t.testId ? `i${t.testId}` : t.name);
  const toggle = (t: { testId: number | null; name: string }) => setPicked(picked.some((x) => key(x) === key(t)) ? picked.filter((x) => key(x) !== key(t)) : kind === "LAB" ? [...picked, t] : [t]);
  const save = useSave<void>(() => kind === "LAB" ? { path: `/lab/patients/${patientId}/orders${query({ visitId })}`, body: { tests: picked, priority, indication: why || null } } : { path: `/clinical/patients/${patientId}/orders${query({ visitId })}`, body: { kind, title: picked[0].name, priority, indication: why || null } }, { say: (r) => `Request ${r.number} sent`, quiet: true, then: onClose });
  const options = [...picked.filter((p) => !p.testId).map((p) => ({ key: p.name, name: p.name })), ...(kind === "LAB" ? (tests.data ?? []).map((t) => ({ key: `i${t.id}`, name: t.name, note: t.specimen })) : (typed.data ?? []).filter((t) => !picked.some((p) => p.name === t.label)).map((t) => ({ key: t.label, name: t.label })))];
  return (
    <Dialog open onClose={onClose} size="lg" title="Request a test or service" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!picked.length} loading={save.isPending} onClick={() => save.mutate()}>Send request</Button></>}>
      <div className="flex flex-col gap-5">
        <Chips label="Kind" options={[["LAB", "Laboratory"], ["IMAGING", "Scan or X-ray"], ["PROCEDURE", "Procedure"], ["REFERRAL", "Referral"], ["OTHER", "Other"]]} value={kind} onChange={(k) => { setKind(k); setPicked([]); }} />
        <TapList key={kind} label="What" placeholder="Search or type" typeWord="request" chosen={picked.map(key)} options={options} onToggle={(o) => toggle({ testId: o.key.startsWith("i") && kind === "LAB" ? Number(o.key.slice(1)) || null : null, name: o.name })} onType={(name) => toggle({ testId: null, name })} />
        <Chips label="Priority" options={[["ROUTINE", "Routine"], ["URGENT", "Urgent"], ["STAT", "Now"]]} value={priority} onChange={setPriority} />
        <Input label="Reason (optional)" value={why} onChange={(e) => setWhy(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

export function AdmitDialog({ patientId, name, encounterId, source, onClose }: { patientId: number; name: string; encounterId: number | null; source?: string; onClose: () => void }) {
  const wards = useH<Ward[]>("/clinical/wards");
  const [w, setW] = useState(""), [b, setB] = useState(""), [why, setWhy] = useState(""), [from, setFrom] = useState(source ?? "OUTPATIENT"), [clinic, setClinic] = useState("");
  const save = useSave<void>(() => ({ path: "/clinical/admissions", body: { patientId, encounterId, wardId: Number(w), bedId: b ? Number(b) : null, source: from, referredFrom: from === "REFERRED" ? clinic || null : null, reason: why } }), { say: `${name} admitted`, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title={`Admit ${name}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!w || !why.trim()} loading={save.isPending} onClick={() => save.mutate()}>Admit</Button></>}>
      <div className="flex flex-col gap-5">
        <div><p className="label">Coming from</p><Chips label="Coming from" options={[["OUTPATIENT", "Outpatients"], ["EMERGENCY", "Emergency"], ["REFERRED", "Another clinic"], ["THEATRE", "Theatre"], ["DIRECT", "Home"]]} value={from} onChange={setFrom} /></div>
        {from === "REFERRED" && <Input label="Which clinic?" value={clinic} onChange={(e) => setClinic(e.target.value)} />}
        {wards.isLoading ? <Spinner /> : <BedPicker wards={wards.data ?? []} wardId={w} bedId={b} onChange={(x, y) => { setW(x); setB(y); }} />}
        <Input label="Reason" value={why} onChange={(e) => setWhy(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function Discharge({ id, name, onClose }: { id: number; name: string; onClose: () => void }) {
  const [left, setLeft] = useState<{ id: number; medicineName: string; unitCode: string; onHand: number }[] | null>(null);
  const [f, setF] = useState({ outcome: "HOME", course: "", condition: "", advice: "", followUpOn: "" });
  const save = useSave<void, { unused: { id: number; medicineName: string; unitCode: string; onHand: number }[] }>(() => ({ path: `/clinical/admissions/${id}/discharge`, body: { outcome: f.outcome, summary: { course: f.course, condition: f.condition }, followUp: f.advice || null, followUpOn: f.followUpOn || null } }), { say: `${name} discharged`, quiet: true, then: (r) => (r.unused.length ? setLeft(r.unused) : onClose()) });
  if (left) return <Dialog open onClose={onClose} title="Medicines not used" footer={<Button onClick={onClose}>Close</Button>}><p className="text-sm">These were dispensed for the stay and never given. The ward returns them to the pharmacy or records what happened.</p><ul className="mt-3 flex flex-col gap-1 text-sm">{left.map((u) => <li key={u.id}><b className="text-navy">{Number(u.onHand)} {u.unitCode}</b> {u.medicineName}</li>)}</ul></Dialog>;
  const area = (k: "course" | "condition" | "advice", label: string) => <Field label={label} htmlFor={`d-${k}`}><textarea id={`d-${k}`} rows={2} className="input" value={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.value })} /></Field>;
  return (
    <Dialog open onClose={onClose} size="lg" title={`Discharge ${name}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!f.course.trim()} loading={save.isPending} onClick={() => save.mutate()}>Sign and discharge</Button></>}>
      <div className="flex flex-col gap-4">
        <Chips label="Outcome" options={[["HOME", "Home"], ["REFERRED_OUT", "Another hospital"], ["AGAINST_ADVICE", "Against advice"], ["ABSCONDED", "Left without notice"], ["DIED", "Died"]]} value={f.outcome} onChange={(outcome) => setF({ ...f, outcome })} />
        {area("course", "What was done during the stay")}{area("condition", "Condition on leaving (optional)")}
        {f.outcome !== "DIED" && <>{area("advice", "Advice (optional)")}<Input label="Next visit (optional)" type="date" value={f.followUpOn} onChange={(e) => setF({ ...f, followUpOn: e.target.value })} /></>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
