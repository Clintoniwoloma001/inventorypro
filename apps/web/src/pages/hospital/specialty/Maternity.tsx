import { ArrowLeft, Plus, Trash2 } from "lucide-react";
import { useId, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { addDays, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { EmergencyAccess } from "../clinical/access";
import { Bars, TrendLine, type Point } from "../clinical/charts";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { type EventRow, PatientBar, PatientPicker, type Summary, Trail } from "../clinical/shared";
import { bodyFrom, DateRange, type F, Facts, Fields, FormDialog, List, Pick, query, useH, useHospitalTime, useSave, valuesFrom, type Values } from "../kit";
import { ClinicalOnly, age, Entries, type Entry, EntryDialog, fieldsOf, momentOf, NextOn, type RecordForm, useDoctors, useForms } from "./shared";

export interface PregnancyRow { id: number; pregnancyNo: string; patientId: number; patientName: string; patientNo: string; phone: string | null; dueOn: string; risk: "NORMAL" | "HIGH"; riskReason: string | null; status: "EXPECTING" | "LABOUR" | "DELIVERED" | "ENDED"; endedOn: string | null; endKind: string | null; bookedOn: string; clinicianName: string | null; lastSeen: string | null; nextOn: string | null; visits: number; babies: number; weeks: number; days: number }
interface Baby { id: number; babyNo: number; bornAt: string; sex: string; outcome: "LIVE" | "STILLBORN" | "DIED"; weightG: number | null; lengthCm: number | null; headCm: number | null; apgar1: number | null; apgar5: number | null; apgar10: number | null; notes: string | null; patientId: number | null; fullName: string | null; patientNo: string | null }
interface Pregnancy extends Omit<PregnancyRow, "babies"> { patient: Summary; lastPeriod: string | null; dueFrom: string; timesPregnant: number | null; timesDelivered: number | null; earlier: string | null; birthPlan: string | null; partnerName: string | null; clinicianId: number | null; cycleId: number | null; endNote: string | null; entries: Entry[]; babies: Baby[]; events: EventRow[] }

const ENDS: [string, string][] = [["MISCARRIAGE", "Miscarriage"], ["ECTOPIC", "Ectopic pregnancy"], ["ENDED_MEDICALLY", "Ended for medical reasons"], ["CARE_ELSEWHERE", "Care moved to another hospital"], ["MISTAKE", "Booked by mistake"]];
const endName = (k: string | null) => (k === "BIRTH" ? "Birth" : ENDS.find(([x]) => x === k)?.[1] ?? "");
const SEX: Record<string, string> = { FEMALE: "Girl", MALE: "Boy", OTHER: "Not certain" };

export function PregnancyState({ g }: { g: Pick<PregnancyRow, "status" | "risk" | "endKind"> }) {
  return <span className="inline-flex flex-wrap gap-1.5"><Badge tone={g.status === "LABOUR" ? "gold" : g.status === "EXPECTING" ? "navy" : g.status === "DELIVERED" ? "green" : "slate"}>{g.status === "LABOUR" ? "In labour" : g.status === "EXPECTING" ? "Expecting" : g.status === "DELIVERED" ? "Delivered" : endName(g.endKind)}</Badge>{g.risk === "HIGH" && ["EXPECTING", "LABOUR"].includes(g.status) && <Badge tone="red">High risk</Badge>}</span>;
}

export function Maternity() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const care = can("maternity.care");
  const tab = care ? params.get("tab") ?? "pregnancies" : "figures";
  return (
    <>
      <PageHeader title="Maternity and gynaecology" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "pregnancies", label: "Pregnancies", hidden: !care }, { value: "gynae", label: "Gynaecology and family planning", hidden: !care }, { value: "figures", label: "Figures" }]} />
      {!care && <ClinicalOnly what="Pregnancy and gynaecology records" who="Doctors, nurses, midwives" />}
      {tab === "pregnancies" ? <Pregnancies /> : tab === "gynae" ? <Gynaecology /> : <Figures />}
    </>
  );
}

function Pregnancies() {
  const go = useNavigate();
  const { stamp } = useHospitalTime();
  const [show, setShow] = useState("EXPECTING");
  const [q, setQ] = useState("");
  const [booking, setBooking] = useState(false);
  const rows = useH<PregnancyRow[]>(`/maternity${query({ show, q: useDebounced(q, 250) })}`, { keep: true });
  const done = show === "DELIVERED" || show === "ENDED";
  return (
    <Card actions={<Button onClick={() => setBooking(true)}><Plus className="size-4" aria-hidden />Book a pregnancy</Button>} title="Pregnancies">
      <div className="mb-5 flex flex-wrap gap-2"><Pick label="Show" value={show} onChange={setShow} options={[["EXPECTING", "Expecting and in labour"], ["LABOUR", "In labour"], ["HIGH", "High risk"], ["MISSED", "Missed the next visit"], ["DELIVERED", "Delivered"], ["ENDED", "Ended"]]} /><input type="search" className="input w-full py-2 text-sm sm:w-64" aria-label="Search" placeholder="Name or number" value={q} onChange={(e) => setQ(e.target.value)} /></div>
      <List q={rows} rows={rows.data} empty="Nobody here." onOpen={(g) => go(`/hospital/maternity/${g.id}`)} cols={[
        { head: "Mother", main: true, cell: (g) => <>{g.patientName}<span className="num block text-xs font-normal text-slate">{g.patientNo} · {g.pregnancyNo}</span></> },
        { head: done ? "Ended" : "Now", cell: (g) => (done ? date(g.endedOn) : age(g)) }, { head: "Due", hidden: done, cell: (g) => date(g.dueOn) }, { head: "State", cell: (g) => <PregnancyState g={g} /> },
        { head: "Next visit", hidden: done, cell: (g) => (g.status === "LABOUR" ? "Here now" : <NextOn on={g.nextOn} />) }, { head: "Last seen", cell: (g) => (g.lastSeen ? stamp(g.lastSeen) : "Not yet") }, { head: "With", cell: (g) => g.clinicianName ?? "Nobody named" },
      ]} />
      {booking && <BookPregnancy onClose={() => setBooking(false)} onDone={(id) => go(`/hospital/maternity/${id}`)} />}
    </Card>
  );
}

export function BookPregnancy({ patient, cycleId, edit, onClose, onDone }: { patient?: { id: number; fullName: string }; cycleId?: number; edit?: Pregnancy; onClose: () => void; onDone?: (id: number) => void }) {
  const doctors = useDoctors();
  const { today } = useHospitalTime();
  const [pick, setPick] = useState(patient ? String(patient.id) : "");
  const fields: F[] = [
    { name: "lastPeriod", label: "First day of the last period", type: "date", max: today }, { name: "dueOn", label: "Due date", type: "date", hint: cycleId ? "Leave both dates empty to count from a fresh embryo transfer." : "Leave empty to work it out from the last period." },
    { name: "dueFrom", label: "Due date comes from", type: "select", options: [["SCAN", "A scan"], ["PERIOD", "The last period"], ["TRANSFER", "Embryo transfer"]], show: (v) => !!v.dueOn },
    { name: "clinicianId", label: "Doctor or midwife", type: "select", options: doctors }, { name: "timesPregnant", label: "Times pregnant, with this one", type: "number", min: 0, max: 30, step: 1 }, { name: "timesDelivered", label: "Births before", type: "number", min: 0, max: 25, step: 1 },
    { name: "risk", label: "Risk", type: "select", required: true, options: [["NORMAL", "Normal"], ["HIGH", "High"]] }, { name: "riskReason", label: "Why the risk is high", required: true, show: (v) => v.risk === "HIGH" },
    { name: "partnerName", label: "Partner's name" }, { name: "earlier", label: "Earlier pregnancies and births", type: "textarea", wide: true }, { name: "birthPlan", label: "Birth plan", type: "textarea", wide: true },
  ];
  return (
    <FormDialog<{ id: number }> title={edit ? "Change the pregnancy details" : patient ? `Book ${patient.fullName}'s pregnancy` : "Book a pregnancy"} fields={fields} initial={valuesFrom(fields, edit, { risk: "NORMAL" })} submit={edit ? "Save" : "Book"} say={edit ? "Saved" : "Pregnancy booked"} onClose={onClose} onDone={(r) => onDone?.(r.id)}
      intro={!patient && !edit && <PatientPicker value={pick} onChange={setPick} />}
      send={(b) => ({ method: edit ? "PUT" : "POST", path: edit ? `/maternity/${edit.id}` : "/maternity", body: { ...b, patientId: edit ? edit.patientId : Number(pick) || null, cycleId: edit ? edit.cycleId : cycleId ?? null } })} />
  );
}

const point = (e: Entry, key: string, stamp: (v: unknown) => string): Point => ({ x: e.happenedAt, label: stamp(e.happenedAt), y: Number(e.data[key]) });

export function PregnancyPage() {
  const { id } = useParams();
  const { stamp } = useHospitalTime();
  const go = useNavigate();
  const forms = useForms();
  const q = useH<Pregnancy>(`/maternity/${id}`);
  const [open, setOpen] = useState<string | null>(null);
  const [baby, setBaby] = useState<Baby | null>(null);
  if (q.isLoading) return <Spinner />;
  const g = q.data;
  if (!g) return q.error instanceof ApiError && q.error.status === 403 ? <EmergencyAccess error={q.error} /> : <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const form = (k: string) => forms?.find((f) => f.kind === k);
  const button = (k: string, label: string, main = false) => <Button key={k} size="sm" variant={main ? "primary" : "secondary"} disabled={!forms} onClick={() => setOpen(k)}>{label}</Button>;
  const live = g.entries.filter((e) => !e.voidReason), series = (kind: string, key: string) => live.filter((e) => e.kind === kind && e.data[key] !== undefined).reverse().map((e) => point(e, key, stamp));
  const close = () => setOpen(null), going = g.status === "EXPECTING" || g.status === "LABOUR";
  const charts: [string, Point[], string][] = [["Neck of the womb open", series("LABOUR_CHECK", "dilation"), "cm"], ["Baby's heart rate", series("LABOUR_CHECK", "fetalHeart"), "/min"], ["Contractions in 10 minutes", series("LABOUR_CHECK", "contractions"), ""]];
  const visits: [string, Point[], string][] = [["Blood pressure, upper", series("ANTENATAL", "systolic"), "mmHg"], ["Weight", series("ANTENATAL", "weight"), "kg"], ["Height of the womb", series("ANTENATAL", "fundal"), "cm"]];
  return (
    <>
      <Link to="/hospital/maternity" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Maternity</Link>
      <PatientBar p={g.patient}>
        {g.status === "LABOUR" && button("LABOUR_CHECK", "Labour check", true)}
        {going && button("birth", "Record the birth", false)}
        {g.status === "EXPECTING" && <>{button("LABOUR_START", "Start of labour")}{button("OBSTETRIC_SCAN", "Scan")}{button("ANTENATAL", "Antenatal visit", true)}</>}
        {g.status === "DELIVERED" && <>{button("POSTNATAL_BABY", "Check the baby")}{button("POSTNATAL_MOTHER", "Check the mother", true)}</>}
      </PatientBar>
      <div className="grid items-start gap-6 lg:grid-cols-[2fr_1fr]">
        <div className="flex min-w-0 flex-col gap-6">
          {charts.some(([, p]) => p.length > 1) && <Card title="Labour chart"><div className="flex flex-col gap-6">{charts.filter(([, p]) => p.length > 1).map(([name, p, unit]) => <TrendLine key={name} name={name} points={p} unit={unit} height={110} />)}</div></Card>}
          {g.babies.length > 0 && <Card title={g.babies.length === 1 ? "The baby" : "The babies"}>
            <ul className="flex flex-col divide-y divide-line">{g.babies.map((b) => (
              <li key={b.id} className="flex flex-wrap items-start gap-4 py-4 first:pt-0 last:pb-0">
                <div className="min-w-0 flex-1"><p className="mb-2 font-bold text-navy">{b.fullName ?? `${SEX[b.sex]}${g.babies.length > 1 ? `, baby ${b.babyNo}` : ""}`} {b.outcome !== "LIVE" && <Badge tone="slate">{b.outcome === "STILLBORN" ? "Stillborn" : "Died after birth"}</Badge>}</p>
                  <Facts items={[["Born", stamp(b.bornAt)], ["Weight", b.weightG && `${(b.weightG / 1000).toFixed(2)} kg`], ["Length", b.lengthCm && `${b.lengthCm} cm`], ["Round the head", b.headCm && `${b.headCm} cm`], ["Apgar at 1, 5 and 10 minutes", [b.apgar1, b.apgar5, b.apgar10].some((x) => x !== null) && [b.apgar1, b.apgar5, b.apgar10].map((x) => x ?? "not recorded").join(", ")], ["Note", b.notes]]} /></div>
                {b.patientId ? <Link to={`/hospital/clinical/patients/${b.patientId}?tab=vaccines`}><Button size="sm" variant="secondary">Open {b.patientNo}</Button></Link> : b.outcome !== "STILLBORN" && <Button size="sm" onClick={() => setBaby(b)}>Register as a patient</Button>}
              </li>))}</ul>
          </Card>}
          <Card title="Record"><Entries rows={g.entries} forms={forms} voidPath="/maternity/entries" empty="Nothing recorded since booking." /></Card>
        </div>
        <div className="flex flex-col gap-6">
          <Card title={g.pregnancyNo} actions={<PregnancyState g={g} />}>
            <p className="mb-4 font-display text-2xl font-extrabold text-navy">{g.endedOn ? `${g.status === "DELIVERED" ? "Delivered" : "Ended"} at ${age(g)}` : age(g)}</p>
            {g.risk === "HIGH" && <div className="mb-4"><Alert tone="warning" title="High risk">{g.riskReason}</Alert></div>}
            <Facts items={[["Due", date(g.dueOn)], ["Counted from", ({ PERIOD: "Last period", SCAN: "Scan", TRANSFER: "Embryo transfer" } as Record<string, string>)[g.dueFrom]], ["Times pregnant", g.timesPregnant], ["Births before", g.timesDelivered], ["With", g.clinicianName], ["Partner", g.partnerName], ["Booked", date(g.bookedOn)], ["Ended", g.endedOn && `${date(g.endedOn)}${g.status === "ENDED" ? `, ${endName(g.endKind).toLowerCase()}` : ""}`], ["Note", g.endNote]]} />
            {g.earlier && <div className="mt-4 text-sm"><p className="text-slate">Earlier pregnancies</p><p className="whitespace-pre-wrap">{g.earlier}</p></div>}
            {g.birthPlan && <div className="mt-4 text-sm"><p className="text-slate">Birth plan</p><p className="whitespace-pre-wrap">{g.birthPlan}</p></div>}
            {going && <div className="mt-5 flex flex-wrap gap-2"><Button size="sm" variant="secondary" onClick={() => setOpen("edit")}>Change details</Button><Button size="sm" variant="ghost" onClick={() => setOpen("end")}>Pregnancy ended without a birth</Button></div>}
          </Card>
          {visits.some(([, p]) => p.length > 1) && <Card title="Across the visits"><div className="flex flex-col gap-6">{visits.filter(([, p]) => p.length > 1).map(([name, p, unit]) => <TrendLine key={name} name={name} points={p} unit={unit} height={110} />)}</div></Card>}
          <Card title="What changed"><Trail rows={g.events} /></Card>
        </div>
      </div>
      {open && form(open) && <EntryDialog form={form(open)!} path={`/maternity/${g.id}/entries`} onClose={close} />}
      {open === "birth" && <BirthDialog id={g.id} form={form("DELIVERY")!} onClose={close} />}
      {open === "edit" && <BookPregnancy edit={g} onClose={close} />}
      {open === "end" && <EndDialog id={g.id} onClose={close} />}
      {baby && <FormDialog<{ id: number }> title="Register the baby as a patient" intro="The baby gets a patient number, with the mother as next of kin, for vaccines and visits." fields={[{ name: "fullName", label: "Baby's name", required: true, wide: true }]} initial={{ fullName: `Baby ${g.patient.fullName}` }} submit="Register" say="Baby registered" send={() => ({ path: `/maternity/babies/${baby.id}/register` })} onClose={() => setBaby(null)} onDone={(p) => go(`/hospital/clinical/patients/${p.id}`)} />}
    </>
  );
}

function EndDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const { today } = useHospitalTime();
  return <FormDialog title="The pregnancy ended without a birth" fields={[{ name: "kind", label: "What happened", type: "select", required: true, options: ENDS }, { name: "on", label: "On", type: "date", required: true, max: today }, { name: "note", label: "Note", type: "textarea", wide: true }]} initial={{ kind: "", on: today, note: "" }} submit="Close the record" say="Pregnancy closed" send={() => ({ path: `/maternity/${id}/end` })} onClose={onClose} />;
}

const BABY: F[] = [
  { name: "bornAt", label: "Born at", type: "datetime-local", required: true }, { name: "sex", label: "Sex", type: "select", required: true, options: Object.entries(SEX) }, { name: "outcome", label: "The baby was", type: "select", required: true, options: [["LIVE", "Born alive"], ["STILLBORN", "Stillborn"], ["DIED", "Born alive, then died"]] },
  { name: "weightG", label: "Weight (g)", type: "number", min: 100, max: 9000, step: 1 }, { name: "lengthCm", label: "Length (cm)", type: "number", min: 10, max: 80 }, { name: "headCm", label: "Round the head (cm)", type: "number", min: 10, max: 60 },
  { name: "apgar1", label: "Apgar at 1 minute", type: "number", min: 0, max: 10, step: 1 }, { name: "apgar5", label: "Apgar at 5 minutes", type: "number", min: 0, max: 10, step: 1 }, { name: "apgar10", label: "Apgar at 10 minutes", type: "number", min: 0, max: 10, step: 1 }, { name: "notes", label: "Note", type: "textarea", wide: true },
];

function BirthDialog({ id, form, onClose }: { id: number; form: RecordForm; onClose: () => void }) {
  const { local } = useHospitalTime();
  const el = useId();
  const fresh = (): Values => ({ ...valuesFrom(BABY, null), bornAt: local(new Date().toISOString()), outcome: "LIVE" });
  const [v, setV] = useState<Values>({});
  const [babies, setBabies] = useState<Values[]>(() => [fresh()]);
  const fields = fieldsOf(form);
  const save = useSave<void>(() => ({ path: `/maternity/${id}/birth`, body: { data: bodyFrom(fields, v), babies: babies.map((b) => ({ ...bodyFrom(BABY, b), bornAt: momentOf(String(b.bornAt), local) })) } }), { say: "Birth recorded", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title="Record the birth" size="lg" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form={el} loading={save.isPending}>Save the birth</Button></>}>
      <form id={el} className="flex flex-col gap-6" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {babies.map((b, i) => (
          <section key={i}><div className="mb-3 flex items-center justify-between"><h3 className="text-base font-bold">{babies.length > 1 ? `Baby ${i + 1}` : "The baby"}</h3>{babies.length > 1 && <Button type="button" size="sm" variant="ghost" onClick={() => setBabies(babies.filter((_, j) => j !== i))}><Trash2 className="size-4" aria-hidden />Remove</Button>}</div>
            <Fields plain fields={BABY} values={b} set={(n) => setBabies(babies.map((x, j) => (j === i ? n : x)))} /></section>
        ))}
        {babies.length < 9 && <Button type="button" variant="secondary" className="self-start" onClick={() => setBabies([...babies, fresh()])}><Plus className="size-4" aria-hidden />Another baby</Button>}
        <section className="border-t border-line pt-5"><h3 className="mb-3 text-base font-bold">The birth</h3><Fields plain fields={fields} values={v} set={setV} /></section>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

// ------------------------------------------------------------------ gynaecology

const GYNAE = ["GYNAE_HISTORY", "GYNAE_SCAN", "CERVICAL_SCREEN", "CONTRACEPTION", "GYNAE_PROCEDURE"];

function Gynaecology() {
  const go = useNavigate();
  const forms = useForms();
  const [days, setDays] = useState("30");
  const [who, setWho] = useState("");
  const q = useH<{ id: number; kind: string; data: Entry["data"]; nextOn: string; patientId: number; patientName: string; patientNo: string; phone: string | null; authorName: string }[]>(`/gynaecology/returning${query({ days })}`);
  const open = (id: number | string) => go(`/hospital/clinical/patients/${id}?tab=women`);
  return (
    <div className="flex flex-col gap-6">
      <Card title="Open a patient"><div className="max-w-lg"><PatientPicker value={who} onChange={(id) => { setWho(id); if (id) open(id); }} /></div></Card>
      <Card title="Due to come back" actions={<Pick label="Within" value={days} onChange={setDays} options={[["7", "7 days"], ["30", "30 days"], ["90", "3 months"], ["365", "A year"]]} />}>
        <List q={q} rows={q.data} empty="Nobody is due back in this time." onOpen={(r) => open(r.patientId)} cols={[{ head: "Patient", main: true, cell: (r) => <>{r.patientName}<span className="num block text-xs font-normal text-slate">{r.patientNo}</span></> }, { head: "For", cell: (r) => <>{forms?.find((f) => f.kind === r.kind)?.label}{(r.data.method ?? r.data.test ?? r.data.name) && <span className="block text-xs text-slate">{r.data.method ?? r.data.test ?? r.data.name}</span>}</> }, { head: "Due", cell: (r) => <NextOn on={r.nextOn} /> }, { head: "Phone", cell: (r) => r.phone ?? "None" }, { head: "Seen by", cell: (r) => r.authorName }]} />
      </Card>
    </div>
  );
}

/** On the patient's chart: her pregnancies, gynaecology and family planning. */
export function WomensCare({ id, name }: { id: number; name: string }) {
  const go = useNavigate();
  const forms = useForms();
  const q = useH<{ pregnancies: PregnancyRow[]; entries: Entry[] }>(`/gynaecology/patients/${id}`);
  const [open, setOpen] = useState<string | null>(null);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const now = q.data.pregnancies.some((g) => g.status === "EXPECTING" || g.status === "LABOUR");
  return (
    <div className="flex flex-col gap-6">
      <Card title="Pregnancies" actions={!now && <Button size="sm" onClick={() => setOpen("book")}>Book a pregnancy</Button>}>
        <List rows={q.data.pregnancies} empty={<p className="text-sm text-slate">None recorded here.</p>} onOpen={(g) => go(`/hospital/maternity/${g.id}`)} cols={[{ head: "Pregnancy", main: true, cell: (g) => g.pregnancyNo }, { head: "State", cell: (g) => <PregnancyState g={g} /> }, { head: "Weeks", cell: (g) => age(g) }, { head: "Due", cell: (g) => date(g.dueOn) }, { head: "Babies", right: true, cell: (g) => g.babies || "None yet" }]} />
      </Card>
      <Card title="Gynaecology and family planning" actions={<Pick label="Add an entry" value="" all="Add an entry" onChange={setOpen} options={(forms ?? []).filter((f) => GYNAE.includes(f.kind)).map((f) => [f.kind, f.label])} />}>
        <Entries rows={q.data.entries} forms={forms} voidPath="/maternity/entries" />
      </Card>
      {open === "book" && <BookPregnancy patient={{ id, fullName: name }} onClose={() => setOpen(null)} onDone={(g) => go(`/hospital/maternity/${g}`)} />}
      {open && GYNAE.includes(open) && <EntryDialog form={forms!.find((f) => f.kind === open)!} path={`/gynaecology/patients/${id}/entries`} onClose={() => setOpen(null)} />}
    </div>
  );
}

// ------------------------------------------------------------------ figures

function Figures() {
  const { today } = useHospitalTime();
  const [range, setRange] = useState([addDays(today, -364), today]);
  const q = useH<{ now: Record<string, number>; modes: { name: string; value: number }[] }>(`/maternity/figures${query({ from: range[0], to: range[1] })}`, { keep: true });
  const n = q.data?.now;
  return (
    <>
      {q.error && <Alert tone="error">{errorMessage(q.error)}</Alert>}
      {n && <Tiles><Tile label="Expecting now" value={n.expecting} /><Tile label="In labour" value={n.inLabour} /><Tile label="High risk" value={n.highRisk} /><Tile label="Due in 30 days" value={n.dueSoon} /><Tile label="Past the due date" value={n.pastDue} warn={n.pastDue > 0} /></Tiles>}
      <div className="mb-5"><DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => setRange([a, b])} /></div>
      {n && <div className="grid items-start gap-6 lg:grid-cols-2">
        <Card title="In these dates"><Facts items={[["Pregnancies booked", String(n.booked)], ["Babies born alive", String(n.bornAlive)], ["Stillborn", String(n.stillborn)], ["Died after birth", String(n.died)], ["Miscarriages", String(n.miscarriages)]]} /></Card>
        <Card title="How babies were born"><Bars rows={q.data!.modes} show={(v) => `${v} ${v === 1 ? "birth" : "births"}`} /></Card>
      </div>}
      {!n && !q.error && <Spinner />}
    </>
  );
}

