import clsx from "clsx";
import { AlertTriangle, CheckCircle2, ScanLine } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { ExpiryDate, NumInput, ScanButton, Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { FormDialog, query, ReasonDialog, useH, useHospitalTime, useSave } from "../kit";
import { FREQUENCIES } from "./prescribe";
import { VitalsDialog } from "./Queue";
import { Chips, waited, Where, who, type MedLine, type Now, type Person, type Ward as WardRow } from "./shared";
import { TraceDialog } from "./trace";
import { BedPicker } from "./Visit";
import { DietForm } from "../care/Kitchen";

interface DoseRow { id: number; dueAt: string; status: string; givenAt: string | null; nurseName: string | null; reason: string | null }
interface RoundLine extends MedLine { patientId: number; patientName: string; patientNo: string; bedLabel: string | null; wardName: string; allergies: string | null; onHand: number; expiredOnHand: number; wardStock: number; clinicianName: string; doses: DoseRow[]; given: { id: number; doseId: number | null; outcome: string; dose: number | null; doseUnit: string; givenAt: string; nurseName: string; reason: string | null }[] }
interface Round { date: string; lines: RoundLine[]; due: number; overdue: number; missed: number; checks: string[] }
type Inpatient = Person & Now & { clinicianName: string | null; triage: string | null };

export function Ward() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const nurse = can("clinical.nursing");
  const wards = useH<WardRow[]>(`/clinical/wards${query({ mine: nurse && !can("clinical.queue", "clinical.settings") })}`);
  const mine = useH<WardRow[]>(nurse ? "/clinical/wards?mine=true" : null);
  const list = (wards.data ?? []).filter((w) => w.status === "ACTIVE" && w.kind !== "THEATRE");
  const own = (mine.data ?? []).filter((w) => w.status === "ACTIVE" && w.kind !== "THEATRE");
  const id = params.get("ward") ?? String((own[0] ?? list[0])?.id ?? "");
  const ward = list.find((w) => String(w.id) === id) ?? own.find((w) => String(w.id) === id);
  const tab = params.get("tab") ?? (can("clinical.chart") ? "round" : "patients");
  const go = (t: string) => setParams({ ward: id, tab: t });
  if (wards.isLoading) return <Spinner />;
  return (
    <>
      <PageHeader title={ward?.name ?? "Wards"} description={ward && `${ward.patients} patient${Number(ward.patients) === 1 ? "" : "s"}, ${ward.beds.filter((b) => b.status === "ACTIVE" && !b.admissionId).length} free beds`} actions={<>{nurse && <Link to={`/hospital/clinical/handover?ward=${id}`}><Button variant="secondary">Hand over</Button></Link>}{can("hospital.stock.use") && <Link to={`/hospital/usage?store=${ward?.warehouseId ?? ""}`}><Button variant="secondary">Record items used</Button></Link>}</>} />
      {!ward ? <Empty title="You are not assigned to a ward yet">An administrator does this in clinical settings.</Empty> : (
        <>
          {list.length > 1 && <div className="mb-4"><Chips wrap={false} label="Ward" options={[...own, ...list.filter((l) => !own.some((o) => o.id === l.id))].map((w) => [String(w.id), w.name] as const)} value={id} onChange={(w) => setParams({ ward: w, tab })} /></div>}
          <Tabs value={tab} onChange={go} tabs={[{ value: "round", label: "Medicines", hidden: !can("clinical.chart") }, { value: "patients", label: "Patients and beds" }]} />
          {tab === "round" ? <Medicines wardId={id} /> : <Beds ward={ward} wards={list} />}
        </>
      )}
    </>
  );
}

const TONE: Record<string, string> = { OVERDUE: "bg-danger text-white", MISSED_UNRECORDED: "bg-danger-50 text-danger ring-1 ring-inset ring-danger/40", DUE_NOW: "bg-gold text-[#3b2a00]", LATER: "bg-cloud text-slate", GIVEN: "bg-emerald-50 text-emerald-600" };

function Medicines({ wardId }: { wardId: string }) {
  const can = useCan();
  const { time } = useHospitalTime();
  const q = useH<Round>(`/clinical/round?wardId=${wardId}`, { every: 30_000, keep: true });
  const [only, setOnly] = useState("DUE");
  const [give, setGive] = useState<{ line: RoundLine; dose: DoseRow | null } | null>(null);
  const [lose, setLose] = useState<RoundLine | null>(null);
  const [trace, setTrace] = useState<number | null>(null);
  const r = q.data;
  if (q.isLoading) return <Spinner />;
  if (!r) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const waiting = (l: RoundLine) => l.doses.filter((d) => ["DUE_NOW", "OVERDUE", "MISSED_UNRECORDED"].includes(d.status));
  const shown = r.lines.filter((l) => only === "ALL" || waiting(l).length > 0 || (only === "DUE" && l.frequency === "AS_NEEDED"));
  const people = [...new Map(shown.map((l) => [l.patientId, l])).values()];
  const nurse = can("clinical.nursing");
  return (
    <>
      <div className="mb-4 flex flex-wrap items-center gap-3">
        <Chips label="Show" options={[["DUE", `To give now, ${r.due + r.overdue + r.missed}`], ["ALL", "Whole day"]]} value={only} onChange={setOnly} />
        {r.overdue > 0 && <Badge tone="red">{r.overdue} late</Badge>}{r.missed > 0 && <Badge tone="red">{r.missed} not recorded</Badge>}
      </div>
      {!people.length ? <Card><Empty title={only === "DUE" ? "No medicine is due now" : "No medicines prescribed on this ward"} /></Card> : (
        <div className="flex flex-col gap-4">
          {people.map((p) => (
            <section key={p.patientId} className="card overflow-hidden" aria-label={p.patientName}>
              <div className="flex flex-wrap items-center gap-x-4 gap-y-1 border-b border-line px-5 py-3"><span className="num rounded-lg bg-navy px-2.5 py-1 text-sm font-bold text-white">{p.bedLabel ?? "No bed"}</span><Link to={`/hospital/clinical/patients/${p.patientId}`} className="font-display font-bold text-navy hover:underline">{p.patientName}</Link><span className="num text-sm text-slate">{p.patientNo}</span>{p.allergies && !/^(none|no|nil)/i.test(p.allergies) && <span className="flex items-center gap-1 text-sm font-semibold text-danger"><AlertTriangle className="size-4" aria-hidden />{p.allergies}</span>}</div>
              <ul className="divide-y divide-line">
                {shown.filter((l) => l.patientId === p.patientId).map((l) => (
                  <li key={l.id} className="flex flex-wrap items-center gap-x-5 gap-y-3 px-5 py-4">
                    <div className="min-w-56 flex-1"><p className="font-bold text-navy">{l.medicineName}</p><p className="text-sm">{Number(l.dose)} {l.doseUnit}, {l.route.toLowerCase()}, {FREQUENCIES.find(([k]) => k === l.frequency)?.[1].toLowerCase()}{l.rate && `, ${l.rate}`}</p>{l.instructions && <p className="text-sm text-slate">{l.instructions}</p>}
                      <p className={clsx("num mt-0.5 text-xs", Number(l.onHand) > 0 ? "text-slate" : "font-semibold text-danger")}>{Number(l.onHand) > 0 ? `${Number(l.onHand)} ${l.unitCode} here for this patient` : `Not from the pharmacy yet${Number(l.wardStock) > 0 ? `, ${Number(l.wardStock)} in ward stock` : ""}`}</p>{l.suppliedExpiry && <p className="num text-xs"><ExpiryDate on={l.suppliedExpiry} /></p>}{Number(l.expiredOnHand) > 0 && <p className="text-xs font-semibold text-danger">{Number(l.expiredOnHand)} {l.unitCode} here have expired. Do not give them; use Return or waste.</p>}</div>
                    <div className="flex flex-wrap items-center gap-2">
                      {l.doses.map((d) => {
                        const open = ["DUE_NOW", "OVERDUE", "MISSED_UNRECORDED", "LATER"].includes(d.status);
                        return <button key={d.id} type="button" disabled={!open || !nurse} title={d.nurseName ? `${d.nurseName}${d.reason ? `: ${d.reason}` : ""}` : undefined} onClick={() => setGive({ line: l, dose: d })} className={clsx("num min-h-12 rounded-xl px-3.5 py-1.5 text-left text-sm font-bold", TONE[d.status] ?? "bg-gold-50 text-[#8a5f00]", open && nurse && "hover:brightness-95")}>{time(d.dueAt)}<span className="block text-[11px] font-semibold"><DoseWord s={d.status} /></span></button>;
                      })}
                      {nurse && l.frequency === "AS_NEEDED" && <Button size="sm" onClick={() => setGive({ line: l, dose: null })}>Give when needed</Button>}
                      <span className="flex gap-1">{nurse && Number(l.onHand) > 0 && <Button size="sm" variant="ghost" onClick={() => setLose(l)}>Return or waste</Button>}<Button size="sm" variant="ghost" onClick={() => setTrace(l.id)}>Full story</Button></span>
                    </div>
                  </li>
                ))}
              </ul>
            </section>
          ))}
        </div>
      )}
      {give && <Give {...give} checks={r.checks} onClose={() => setGive(null)} />}
      {lose && <FormDialog title={`${lose.medicineName}, ${lose.patientName}`} intro={`${Number(lose.onHand)} ${lose.unitCode} not used. A return goes back to stock only after the pharmacy inspects it.`} fields={[{ name: "kind", label: "What happened", type: "select", required: true, options: [["RETURN", "Return to the pharmacy"], ["WASTAGE", "Wasted"], ["DAMAGED", "Damaged"], ["SPILLAGE", "Spilt"], ["PART_USED", "Rest of a used vial"], ["EXPIRED", "Expired"]] }, { name: "quantity", label: `How many ${lose.unitCode}`, type: "number", required: true, min: 0 }, { name: "opened", label: "The pack was opened", type: "check" }, { name: "reason", label: "Why", required: true, wide: true }]} say="Recorded" onClose={() => setLose(null)} send={(b) => ({ path: "/clinical/losses", body: { medicationLineId: lose.id, ...b } })} />}
      {trace && <TraceDialog lineId={trace} onClose={() => setTrace(null)} />}
    </>
  );
}
const DoseWord = ({ s }: { s: string }) => <>{{ DUE_NOW: "Due now", OVERDUE: "Late", MISSED_UNRECORDED: "Not recorded", LATER: "Later", GIVEN: "Given", PARTIAL: "Part given", WITHHELD: "Withheld", REFUSED: "Refused", MISSED: "Missed", NOT_AVAILABLE: "No medicine" }[s] ?? s}</>;

const OUTCOMES = [["GIVEN", "Given"], ["PARTIAL", "Part given"], ["REFUSED", "Patient refused"], ["WITHHELD", "Withheld"], ["NOT_AVAILABLE", "No medicine"], ["MISSED", "Missed"]] as const;
const WHY: Record<string, string[]> = { REFUSED: ["Patient refused", "Feels sick", "Was asleep"], WITHHELD: ["Doctor's instruction", "Vitals not safe", "Nil by mouth", "Vomiting"], NOT_AVAILABLE: ["Not supplied yet", "Out of stock"], MISSED: ["Patient was away", "In theatre", "Emergency on the ward"], PARTIAL: ["Vomited part", "Patient stopped", "Line came out"] };

function Give({ line: l, dose, checks, onClose }: { line: RoundLine; dose: DoseRow | null; checks: string[]; onClose: () => void }) {
  const { time } = useHospitalTime();
  const [outcome, setOutcome] = useState<string>("GIVEN");
  const [done, setDone] = useState<string[]>([]);
  const [how, setHow] = useState<"WRISTBAND" | "NAME_AND_NUMBER" | null>(null);
  const [code, setCode] = useState("");
  const [f, setF] = useState({ dose: String(Number(l.dose)), quantity: String(Number(l.unitsPerDose)), reason: "", response: "", reaction: "", site: "", witness: "" });
  const [more, setMore] = useState(false);
  const [stock, setStock] = useState(Number(l.onHand) - Number(l.expiredOnHand) <= 0 && Number(l.wardStock) > 0);
  const took = ["GIVEN", "PARTIAL"].includes(outcome), late = dose && ["OVERDUE", "MISSED_UNRECORDED"].includes(dose.status);
  const match = (c: string) => { setCode(c); if (c.trim().toUpperCase() === l.patientNo.toUpperCase()) setHow("WRISTBAND"); };
  const save = useSave<void, unknown>(() => ({ path: `/clinical/prescription-lines/${l.id}/give`, body: { doseId: dose?.id ?? null, outcome, dose: took ? Number(f.dose) : null, quantity: took ? Number(f.quantity) : null, route: took ? l.route : null, site: f.site || null, identityCheck: took ? how : null, checks: done, reason: f.reason || null, response: f.response || null, adverseReaction: f.reaction || null, witnessName: f.witness || null, fromWardStock: took && stock } }), { say: took ? "Dose recorded" : "Recorded", quiet: true, then: onClose });
  const wrong = code.trim().length >= l.patientNo.length && how !== "WRISTBAND";
  const ready = took ? !!how && done.length === checks.length && Number(f.dose) > 0 && Number(f.quantity) > 0 && (outcome !== "PARTIAL" || f.reason.trim().length > 2) : f.reason.trim().length > 2;
  return (
    <Dialog open onClose={onClose} size="lg" title={`${l.medicineName}${dose ? `, ${time(dose.dueAt)}` : ""}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button size="lg" disabled={!ready} loading={save.isPending} onClick={() => save.mutate()}>{took ? "Record as given" : "Record"}</Button></>}>
      <div className="flex flex-col gap-5">
        <div className="rounded-xl bg-cloud p-4"><p className="text-lg font-extrabold text-navy">{l.patientName}</p><p className="num text-sm text-slate">{[l.patientNo, l.bedLabel && `bed ${l.bedLabel}`].filter(Boolean).join(" · ")}</p><p className="mt-1.5 font-semibold">{Number(l.dose)} {l.doseUnit}, {l.route.toLowerCase()}{l.rate && `, ${l.rate}`}</p>{l.instructions && <p className="text-sm">{l.instructions}</p>}{l.allergies && !/^(none|no|nil)/i.test(l.allergies) && <p className="mt-1 text-sm font-bold text-danger">Allergies: {l.allergies}</p>}{l.suppliedExpiry && <p className="num mt-1 text-sm"><ExpiryDate on={l.suppliedExpiry} /></p>}{Number(l.expiredOnHand) > 0 && <p className="mt-1 text-sm font-bold text-danger">{Number(l.expiredOnHand)} {l.unitCode} held for this patient have expired and cannot be given.</p>}</div>
        <Chips label="Outcome" options={OUTCOMES} value={outcome as "GIVEN"} onChange={(o) => { setOutcome(o); setF({ ...f, reason: "" }); }} />
        {took && <>
          <Field label="Right patient" htmlFor="wb"><div className="flex flex-wrap items-center gap-2"><span className="relative"><ScanLine className="pointer-events-none absolute left-3 top-3 size-4 text-slate" aria-hidden /><input id="wb" className="input w-52 pl-9" placeholder="Scan the wristband" value={code} onChange={(e) => match(e.target.value)} /></span><ScanButton onScan={match} /><Chips label="Or" options={[["NAME_AND_NUMBER", "Checked name and number"]]} value={how === "NAME_AND_NUMBER" ? how : null} onChange={setHow} />{how === "WRISTBAND" && <span className="flex items-center gap-1 text-sm font-semibold text-emerald-600"><CheckCircle2 className="size-5" aria-hidden />Right patient</span>}</div></Field>
          {wrong && <Alert tone="error">This wristband belongs to somebody else.</Alert>}
          <div><div className="mb-1.5 flex items-center justify-between"><p className="label !mb-0">Checks</p>{done.length < checks.length && <button type="button" className="text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setDone(checks)}>All checked</button>}</div><Chips label="Checks" options={checks.map((c) => [c, c.trim()] as const)} value={done} onChange={(c) => setDone(done.includes(c) ? done.filter((x) => x !== c) : [...done, c])} /></div>
          <div className="grid gap-4 sm:grid-cols-2"><Field label={`Dose given, ${l.doseUnit}`}><NumInput label="Dose given" value={f.dose} onChange={(v) => setF({ ...f, dose: v })} /></Field><Field label={`Used, ${l.unitCode}`} hint={stock ? `${Number(l.wardStock)} in ward stock` : `${Number(l.onHand) - Number(l.expiredOnHand)} in date here for this patient`}><NumInput label="Quantity used" value={f.quantity} onChange={(v) => setF({ ...f, quantity: v })} /></Field></div>
          {(Number(l.onHand) <= 0 || stock) && Number(l.wardStock) > 0 && <label className="flex items-start gap-2.5 rounded-xl bg-gold-50 p-3.5 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={stock} onChange={(e) => setStock(e.target.checked)} /><span><b>Take it from ward stock</b><span className="block">It leaves the ward's stock now, for this patient.</span></span></label>}
        </>}
        {(!took || outcome === "PARTIAL" || late) && <div><p className="label">{late && took && outcome === "GIVEN" ? "Why late? (optional)" : "Why?"}</p>{WHY[outcome] && <div className="mb-2"><Chips label="Common reasons" options={WHY[outcome].map((w) => [w, w] as const)} value={f.reason} onChange={(reason) => setF({ ...f, reason })} /></div>}<input className="input" aria-label="Reason" value={f.reason} onChange={(e) => setF({ ...f, reason: e.target.value })} /></div>}
        {took && (more ? <div className="grid gap-4 sm:grid-cols-2"><Input label="Site" placeholder="Left arm" value={f.site} onChange={(e) => setF({ ...f, site: e.target.value })} /><Input label="Witness" value={f.witness} onChange={(e) => setF({ ...f, witness: e.target.value })} /><Input label="Response" value={f.response} onChange={(e) => setF({ ...f, response: e.target.value })} /><Input label="Bad reaction" value={f.reaction} onChange={(e) => setF({ ...f, reaction: e.target.value })} /></div> : <button type="button" className="self-start text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setMore(true)}>Add site, witness, response or a reaction</button>)}
        {save.error && <Alert tone="error">{errorMessage(save.error)}{save.error instanceof ApiError && save.error.code === "NOT_DISPENSED" && Number(l.wardStock) > 0 && <> <button type="button" className="font-semibold underline" onClick={() => setStock(true)}>Use ward stock</button></>}</Alert>}
      </div>
    </Dialog>
  );
}

function Beds({ ward, wards }: { ward: WardRow; wards: WardRow[] }) {
  const can = useCan();
  const q = useH<{ patients: Inpatient[] }>(`/clinical/board?wardId=${ward.id}`, { every: 60_000 });
  const [vitals, setVitals] = useState<Inpatient | null>(null);
  const [move, setMove] = useState<Inpatient | null>(null), [diet, setDiet] = useState<Inpatient | null>(null);
  const [concern, setConcern] = useState<Inpatient | null>(null);
  if (q.isLoading) return <Spinner />;
  if (q.error) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const people = (q.data?.patients ?? []).filter((p) => p.admissionId), nurse = can("clinical.nursing"), chart = can("clinical.chart");
  const free = ward.beds.filter((b) => b.status === "ACTIVE" && !b.admissionId);
  return (
    <>
      <Card>
        {!people.length ? <Empty title="No patient on this ward" /> : <ul className="divide-y divide-line">{people.map((p) => (
          <li key={p.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3.5 first:pt-0"><span className="num w-14 rounded-lg bg-navy px-2 py-1 text-center text-sm font-bold text-white">{p.bedLabel ?? "…"}</span>
            <div className="min-w-56 flex-1"><p className="flex flex-wrap items-center gap-2">{chart ? <Link to={`/hospital/clinical/patients/${p.id}`} className="font-bold text-navy hover:underline">{p.fullName}</Link> : <b className="text-navy">{p.fullName}</b>}<Where p={p} /></p><p className="text-sm text-slate">{[p.patientNo, who(p), p.clinicianName, p.admittedAt && `here ${waited(p.admittedAt)}`].filter(Boolean).join(" · ")}</p>{(p.procedureName || p.admissionReason || p.referredFrom) && <p className="text-sm">{[p.procedureName && `After ${p.procedureName}`, p.admissionReason, p.referredFrom && `Referred from ${p.referredFrom}`].filter(Boolean).join(". ")}</p>}</div>
            <div className="flex flex-wrap gap-1.5">{nurse && <Button size="sm" onClick={() => setVitals(p)}>Vitals</Button>}{nurse && <Button size="sm" variant="secondary" onClick={() => setConcern(p)}>Call the doctor</Button>}{can("clinical.queue", "clinical.nursing") && <Button size="sm" variant="ghost" onClick={() => setMove(p)}>Move</Button>}{can("kitchen.order") && <Button size="sm" variant="ghost" onClick={() => setDiet(p)}>Diet</Button>}</div></li>
        ))}</ul>}
        {free.length > 0 && <p className="mt-4 border-t border-line pt-3 text-sm text-slate">Free beds: {free.map((b) => b.label).join(", ")}</p>}
      </Card>
      {vitals && <VitalsDialog patientId={vitals.id} name={vitals.fullName} onClose={() => setVitals(null)} />}
      {concern && <FormDialog title={`Call the doctor about ${concern.fullName}`} fields={[{ name: "level", label: "How urgent", type: "select", required: true, options: [["CONCERN", "Concern"], ["URGENT", "Urgent"], ["EMERGENCY", "Emergency"]] }, { name: "concern", label: "What is wrong", type: "textarea", required: true, wide: true }]} submit="Send" say="The doctors have been alerted" onClose={() => setConcern(null)} send={(b) => ({ path: "/clinical/escalations", body: { patientId: concern.id, ...b } })} />}
      {diet && <DietForm patientId={diet.id} name={diet.fullName} onClose={() => setDiet(null)} />}
      {move && <MoveDialog p={move} wards={wards} onClose={() => setMove(null)} />}
    </>
  );
}

function MoveDialog({ p, wards, onClose }: { p: Inpatient; wards: WardRow[]; onClose: () => void }) {
  const [w, setW] = useState(""), [b, setB] = useState(""), [why, setWhy] = useState("");
  const save = useSave<void, unknown>(() => ({ path: `/clinical/admissions/${p.admissionId}/move`, body: { wardId: Number(w), bedId: b ? Number(b) : null, reason: why || null } }), { say: "Patient moved", quiet: true, then: onClose });
  return <Dialog open onClose={onClose} size="lg" title={`Move ${p.fullName}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!w} loading={save.isPending} onClick={() => save.mutate()}>Move</Button></>}><div className="flex flex-col gap-4"><BedPicker wards={wards} wardId={w} bedId={b} onChange={(x, y) => { setW(x); setB(y); }} /><Input label="Reason (optional)" value={why} onChange={(e) => setWhy(e.target.value)} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div></Dialog>;
}

// ------------------------------------------------------------------ handover

interface HandPatient { patientId: number; patientNo: string; fullName: string; bedLabel: string | null; reason: string | null; allergies: string; allergyList: string | null; diagnoses: string | null; vitals: string | null; dosesLate: number; dosesNext: string | null; testsWaiting: string | null; newMedicines: string | null; concerns: string | null }
interface Snapshot { patients: HandPatient[]; lowStock: { name: string; quantity: number; unitCode: string }[] }
interface HandoverRow { id: number; handoverNo: string; wardName: string; fromName: string; toName: string; status: string; mine: boolean; createdAt: string; acknowledgedAt: string | null; acknowledgeNote?: string | null; observations: string | null; unresolved: string | null; followUp: string | null; stockIssues: string | null; snapshot: Snapshot }

export function Handover() {
  const { stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const wards = useH<WardRow[]>("/clinical/wards?mine=true");
  const list = useH<HandoverRow[]>("/clinical/handovers");
  const [ward, setWard] = useState(params.get("ward") ?? "");
  const open = list.data?.find((h) => String(h.id) === params.get("open"));
  const [accept, setAccept] = useState<HandoverRow | null>(null);
  const close = () => setParams({});
  return (
    <>
      <PageHeader title="Shift handover" />
      <div className="grid items-start gap-6 lg:grid-cols-[1.3fr_1fr]">
        <Card title="Hand over my ward">
          {wards.isLoading ? <Spinner /> : !wards.data?.length ? <Empty title="You are not assigned to a ward yet" /> : <><Chips label="Ward" options={wards.data.map((w) => [String(w.id), w.name] as const)} value={ward} onChange={setWard} />{ward && <div className="mt-5"><Prepare key={ward} wardId={ward} /></div>}</>}
        </Card>
        <Card title="Handovers">
          {list.isLoading ? <Spinner /> : !list.data?.length ? <Empty title="None yet" /> : <ul className="divide-y divide-line">{list.data.map((h) => <li key={h.id} className="flex flex-wrap items-center gap-2 py-3 text-sm first:pt-0"><button type="button" className="min-w-44 flex-1 text-left" onClick={() => setParams({ open: String(h.id) })}><b className="text-navy">{h.wardName}</b><span className="block text-slate">{h.fromName} to {h.toName}, {stamp(h.createdAt)}</span></button>{h.status === "SUBMITTED" && h.mine ? <Button size="sm" onClick={() => setParams({ open: String(h.id) })}>Read and accept</Button> : <Badge tone={h.status === "ACKNOWLEDGED" ? "green" : "gold"}>{h.status === "ACKNOWLEDGED" ? "Accepted" : "Not accepted yet"}</Badge>}</li>)}</ul>}
        </Card>
      </div>
      {open && <Dialog open onClose={close} size="xl" title={`${open.wardName}, ${stamp(open.createdAt)}`} footer={open.status === "SUBMITTED" && open.mine ? <Button onClick={() => setAccept(open)}>Accept this handover</Button> : undefined}>
        <div className="flex flex-col gap-5"><p className="text-sm text-slate">{open.fromName} to {open.toName}{open.acknowledgedAt && `, accepted ${stamp(open.acknowledgedAt)}`}</p><Handed s={open.snapshot} />{([["Observations", open.observations], ["Not finished", open.unresolved], ["To follow up", open.followUp], ["Stock", open.stockIssues]] as const).filter(([, v]) => v).map(([k, v]) => <div key={k}><p className="label">{k}</p><p className="whitespace-pre-wrap text-sm">{v}</p></div>)}</div>
      </Dialog>}
      {accept && <ReasonDialog title="Accept this handover" intro="You are now responsible for these patients." submit="Accept" field="note" label="Note" required={false} path={`/clinical/handovers/${accept.id}/acknowledge`} say="Handover accepted" onClose={() => { setAccept(null); close(); }} />}
    </>
  );
}

function Handed({ s }: { s: Snapshot }) {
  return (
    <div>
      {!s.patients.length ? <p className="text-sm text-slate">No patients on the ward.</p> : <ul className="divide-y divide-line">{s.patients.map((p) => <li key={p.patientId} className="py-3 text-sm first:pt-0"><p><b className="text-navy">{p.bedLabel && `${p.bedLabel}. `}{p.fullName}</b> <span className="num text-slate">{p.patientNo}</span>{Number(p.dosesLate) > 0 && <span className="ml-2"><Badge tone="red">{p.dosesLate} late dose{Number(p.dosesLate) > 1 ? "s" : ""}</Badge></span>}</p>{(p.allergyList || p.allergies) && <p className="font-semibold text-danger">Allergies: {p.allergyList || p.allergies}</p>}
        {([["Here for", p.diagnoses ?? p.reason], ["Vitals", p.vitals], ["Medicines next", p.dosesNext], ["New medicines", p.newMedicines], ["Waiting for", p.testsWaiting], ["Concerns", p.concerns]] as const).filter(([, v]) => v).map(([k, v]) => <p key={k}><span className="text-slate">{k}:</span> {v}</p>)}</li>)}</ul>}
      {s.lowStock?.length > 0 && <div className="mt-3"><Alert tone="warning" title="Running low on the ward">{s.lowStock.map((l) => `${l.name} ${Number(l.quantity)} ${l.unitCode}`).join(", ")}</Alert></div>}
    </div>
  );
}

function Prepare({ wardId }: { wardId: string }) {
  const q = useH<Snapshot & { colleagues: { id: number; fullName: string; jobTitle: string | null }[] }>(`/clinical/handovers/prepare?wardId=${wardId}`);
  const [f, setF] = useState({ to: "", observations: "", unresolved: "", followUp: "", stockIssues: "" });
  const [sent, setSent] = useState(false);
  const save = useSave<void>(() => ({ path: "/clinical/handovers", body: { wardId: Number(wardId), toEmployeeId: Number(f.to), observations: f.observations || null, unresolved: f.unresolved || null, followUp: f.followUp || null, stockIssues: f.stockIssues || null } }), { say: "Handover sent", quiet: true, then: () => setSent(true) });
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  if (sent) return <Alert tone="success" title="Handover sent">It stays open until your colleague accepts it.</Alert>;
  const area = (k: "observations" | "unresolved" | "followUp" | "stockIssues", label: string) => <Field label={label} htmlFor={`h-${k}`}><textarea id={`h-${k}`} rows={2} className="input" value={f[k]} onChange={(e) => setF({ ...f, [k]: e.target.value })} /></Field>;
  return (
    <div className="flex flex-col gap-4">
      <Handed s={q.data} />
      {area("observations", "Anything to add? (optional)")}{area("unresolved", "Not finished (optional)")}{area("followUp", "To follow up (optional)")}{area("stockIssues", "Stock problems (optional)")}
      <div><p className="label">Hand over to</p>{q.data.colleagues.length ? <Chips label="Colleague" options={q.data.colleagues.map((c) => [String(c.id), c.fullName] as const)} value={f.to} onChange={(to) => setF({ ...f, to })} /> : <p className="text-sm text-slate">No colleague with a login works on this ward.</p>}</div>
      {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      <Button className="self-start" disabled={!f.to} loading={save.isPending} onClick={() => save.mutate()}>Send handover</Button>
    </div>
  );
}
