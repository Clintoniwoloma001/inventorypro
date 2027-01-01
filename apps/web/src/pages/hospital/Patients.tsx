import { ArrowLeft, FileText, Pill, Plus, Printer } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { BarcodeView, SearchBox, Tabs, useCan, useDebounced, useFeature } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Input, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { CoverForm, type Cover } from "./care/Hmo";
import { PaperList } from "./Papers";
import { CareTeam } from "./clinical/CareTeam";
import { CATEGORY_NAMES, Chips, QrView, Where, who, type Now } from "./clinical/shared";
import { BillList } from "./Bills";
import { DispenseView, Holding, Records, type Supply } from "./Dispensing";
import { Attachments, DateRange, departmentOptions, Facts, FormDialog, label, Paged, Pick, query, sentence, Status, useDepartments, useH, useHospitalTime, useSave, valuesFrom, type F, type Values } from "./kit";

export interface Patient extends Partial<Now> {
  id: number; patientNo: string; fullName: string; sex: string | null; dateOfBirth: string | null; phone: string | null; allergies: string | null; status: string; lastDispensedOn?: string | null; current?: Supply[]; email?: string | null; addressLine?: string | null; state?: string | null; country?: string | null; nextOfKin?: string | null; nextOfKinPhone?: string | null;
  nextOfKinRelationship?: string | null; emergencyName?: string | null; emergencyPhone?: string | null; emergencyRelationship?: string | null; bloodGroup?: string | null; insuranceProvider?: string | null; insuranceNo?: string | null; preferredContact?: string | null; registeredOn?: string | null; mergedIntoId?: number | null;
}

const KIN: [string, string][] = ["Spouse", "Parent", "Child", "Brother or sister", "Relative", "Friend", "Guardian"].map((x) => [x, x]);
const BLOOD: [string, string][] = ["O+", "O-", "A+", "A-", "B+", "B-", "AB+", "AB-"].map((x) => [x, x]);
const MAIN: F[] = [
  { name: "fullName", label: "Full name", required: true }, { name: "phone", label: "Phone", type: "tel" }, { name: "dateOfBirth", label: "Date of birth", type: "date" }, { name: "sex", label: "Sex", type: "select", options: [["FEMALE", "Female"], ["MALE", "Male"], ["OTHER", "Other"]] },
  { name: "allergies", label: "Allergies", wide: true, hint: "Write None if the patient has none." },
];
const MORE: F[] = [
  { name: "patientNo", label: "Patient ID", hint: "Given automatically if empty." }, { name: "email", label: "Email", type: "email" }, { name: "bloodGroup", label: "Blood group", type: "select", options: BLOOD }, { name: "preferredContact", label: "Best way to reach them", type: "select", options: [["PHONE", "Phone call"], ["SMS", "SMS"], ["WHATSAPP", "WhatsApp"], ["EMAIL", "Email"]] },
  { name: "addressLine", label: "Address", wide: true }, { name: "state", label: "State" }, { name: "country", label: "Country" },
  { name: "nextOfKin", label: "Next of kin" }, { name: "nextOfKinPhone", label: "Their phone", type: "tel" }, { name: "nextOfKinRelationship", label: "Relationship", type: "select", options: KIN },
  { name: "emergencyName", label: "Emergency contact" }, { name: "emergencyPhone", label: "Emergency phone", type: "tel" }, { name: "emergencyRelationship", label: "Emergency relationship", type: "select", options: KIN },
  { name: "insuranceProvider", label: "Insurance or HMO" }, { name: "insuranceNo", label: "Insurance number" },
];
const STATUS: F = { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Active"], ["INACTIVE", "Not active"], ["DECEASED", "Deceased"]] };

/** Five questions to register somebody; the rest when there is time. */
export function PatientForm({ patient, start, onClose, onDone }: { patient?: Patient; start?: Values; onClose: () => void; onDone?: (id: number, name: string) => void }) {
  const [sure, setSure] = useState(false);
  const [all, setAll] = useState(!!patient);
  const [name, setName] = useState("");
  const fields = patient ? [...MAIN, ...MORE, STATUS] : all ? [...MAIN, ...MORE] : MAIN;
  return (
    <FormDialog key={patient?.id ?? "new"} title={patient ? `Edit ${patient.fullName}` : "Register a patient"} fields={fields} initial={{ ...valuesFrom([...MAIN, ...MORE, STATUS], patient, { status: "ACTIVE" }), ...start }} say={patient ? "Patient saved" : "Patient registered"} onClose={onClose} onDone={(r) => onDone?.(r.id, name)} submit={patient ? "Save" : "Register"}
      send={(b) => { setName(String(b.fullName)); return { method: patient ? "PUT" : "POST", path: patient ? `/patients/${patient.id}` : "/patients", body: { status: "ACTIVE", ...b, confirmNew: sure } }; }}>
      {!patient && <div className="flex flex-col gap-3"><button type="button" className="self-start text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setAll(!all)}>{all ? "Fewer details" : "Add address, next of kin and insurance"}</button>
        <label className="flex items-start gap-2.5 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={sure} onChange={(e) => setSure(e.target.checked)} /><span>If somebody with the same name or phone is found, this is a different person.</span></label></div>}
    </FormDialog>
  );
}

export function Patients() {
  const can = useCan();
  const nav = useNavigate();
  const clinical = useFeature("HOSPITAL_CLINICAL") && can("clinical.chart");
  const departments = useDepartments();
  const { today } = useHospitalTime();
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const [adding, setAdding] = useState(false);
  const [more, setMore] = useState(false);
  const { me } = useUserSession();
  const both = !!me?.employee && can("clinical.consult", "clinical.nursing") && can("clinical.assign", "management.view");
  const [f, setF] = useState({ category: "", departmentId: "", status: "", appointment: "", from: "", to: "", mine: both });
  const set = (p: Partial<typeof f>) => { setF({ ...f, ...p }); setPage(0); };
  const term = useDebounced(q, 250);
  const list = useH<Page<Patient>>(`/patients${query({ q: term, page, ...f })}`, { keep: true });
  return (
    <>
      <PageHeader title="Patients" actions={<>{can("patients.import") && <Link to="/hospital/patients/import"><Button variant="secondary">Bring in patients</Button></Link>}{can("hospital.patients.manage") && <Link to="/hospital/patients/duplicates"><Button variant="secondary">Find duplicates</Button></Link>}{can("hospital.patients.manage") && <Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Register patient</Button>}</>} />
      {both && <Tabs value={f.mine ? "mine" : "all"} onChange={(v) => set({ mine: v === "mine" })} tabs={[{ value: "mine", label: "My patients" }, { value: "all", label: "Everybody" }]} />}
      <Card>
        <div className="mb-5 flex flex-col gap-3">
          <div className="flex flex-wrap gap-2"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, patient ID or phone" /><Button variant="secondary" onClick={() => setMore(!more)}>{more ? "Fewer filters" : "More filters"}</Button></div>
          <Chips wrap={false} label="Where the patient is" options={[["", "Everybody"], ["HERE", "Here now"], ...CATEGORY_NAMES.filter(([k]) => k !== "NOT_HERE"), ["REFERRED", "Referred to us"]]} value={f.category} onChange={(category) => set({ category })} />
          {more && <div className="flex flex-wrap items-center gap-2">
            <Pick label="Department" value={f.departmentId} onChange={(departmentId) => set({ departmentId })} all="All departments" options={departmentOptions(departments.data)} />
            <Pick label="Record" value={f.status} onChange={(status) => set({ status })} all="Any record" options={[["ACTIVE", "Active"], ["INACTIVE", "Not active"], ["DECEASED", "Deceased"], ["DUPLICATE", "Duplicate"]]} />
            <Pick label="Appointment" value={f.appointment} onChange={(appointment) => set({ appointment })} all="Any appointment" options={["CONFIRMED", "ARRIVED", "COMPLETED", "NO_SHOW", "CANCELLED", "NEEDS_NEW_TIME"].map((s) => [s, label(s)] as [string, string])} />
            <span className="text-sm text-slate">Registered</span>{f.from ? <><DateRange from={f.from} to={f.to} max={today} onChange={(from, to) => set({ from, to })} /><Button size="sm" variant="ghost" onClick={() => set({ from: "", to: "" })}>Any date</Button></> : <Button size="sm" variant="secondary" onClick={() => set({ from: `${today.slice(0, 7)}-01`, to: today })}>Choose dates</Button>}
          </div>}
        </div>
        <Paged q={list} page={page} onPage={setPage} onOpen={(p) => nav(clinical ? `/hospital/clinical/patients/${p.id}` : `/hospital/patients/${p.id}`)} empty={term || Object.values(f).some(Boolean) ? (f.mine && !term ? "No patients of your own. Look under everybody." : "No patient matches.") : "No patients yet."} cols={[
          { head: "Patient", main: true, cell: (p) => <>{p.fullName}<span className="num block text-xs font-normal text-slate">{[p.patientNo, who(p)].filter(Boolean).join(" · ")}</span></> }, { head: "Now", cell: (p) => <><Where p={p} />{p.wardName && <span className="mt-1 block text-xs text-slate">{p.wardName}{p.bedLabel && `, bed ${p.bedLabel}`}</span>}</> }, { head: "Phone", cell: (p) => p.phone ?? "—" },
          { head: "Allergies", cell: (p) => (p.allergies ? <span className="font-medium text-danger">{p.allergies}</span> : "—") }, { head: "Record", cell: (p) => (p.status === "ACTIVE" ? "Active" : <Status value={p.status} />) },
        ]} />
      </Card>
      {adding && <PatientForm onClose={() => setAdding(false)} onDone={(id) => nav(`/hospital/patients/${id}`)} />}
    </>
  );
}

interface Identity extends Patient { identifiers: { id: number; kind: string; value: string }[]; consents: { id: number; kind: string; given: boolean; givenByName: string; relationship: string | null; recordedByName: string; createdAt: string }[]; duplicates: { id: number; reasons: string; status: string; otherId: number; patientNo: string; fullName: string }[] }
const IDS: [string, string][] = [["NIN", "NIN"], ["NHIA", "NHIA number"], ["HOSPITAL_NO", "Old hospital number"], ["PASSPORT", "Passport"], ["OTHER", "Other"]];
const CONSENTS: [string, string][] = [["TREATMENT", "Treatment"], ["DATA_PROCESSING", "Keeping their records"], ["PROCEDURE", "A procedure"], ["PHOTOGRAPH", "Photographs"], ["INFORMATION_SHARING", "Sharing with other carers"], ["MESSAGES", "Messages and reminders"]];

export function PatientDetail() {
  const { id } = useParams();
  const can = useCan();
  const nav = useNavigate();
  const billing = useFeature("HOSPITAL_BILLING") && can("patient_billing.view");
  const clinical = useFeature("HOSPITAL_CLINICAL");
  const { stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const [open, setOpen] = useState<"edit" | "id" | "consent" | "band" | null>(null);
  const q = useH<Patient>(`/patients/${id}`);
  const more = useH<Identity>(clinical ? `/clinical/patients/${id}/identity` : null);
  const p = q.data, m = more.data, manage = can("hospital.patients.manage");
  if (q.isLoading) return <Spinner />;
  if (!p) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const close = () => setOpen(null);
  return (
    <>
      <Link to="/hospital/patients" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Patients</Link>
      <PageHeader title={p.fullName} description={<span className="flex flex-wrap items-center gap-2">{p.patientNo}{p.category && <Where p={p} />}{p.status !== "ACTIVE" && <Status value={p.status} />}</span>}
        actions={<><Button variant="secondary" onClick={() => setOpen("band")}><Printer className="size-4" aria-hidden />Wristband</Button>{manage && p.status !== "DUPLICATE" && <Button variant="secondary" onClick={() => setOpen("edit")}>Edit</Button>}{clinical && can("clinical.chart") && <Link to={`/hospital/clinical/patients/${p.id}`}><Button variant="secondary"><FileText className="size-4" aria-hidden />Medical record</Button></Link>}{can("hospital.dispensing.create") && p.status === "ACTIVE" && <Link to={`/hospital/dispensing/new?patient=${p.id}`}><Button><Pill className="size-4" aria-hidden />Dispense</Button></Link>}</>} />
      <div className="flex flex-col gap-6">
        {p.status === "DUPLICATE" && p.mergedIntoId && <Alert tone="warning" title="This record is a duplicate"><Link className="font-semibold underline" to={`/hospital/patients/${p.mergedIntoId}`}>Open the record in use</Link></Alert>}
        {m?.duplicates.some((d) => d.status === "OPEN") && <Alert tone="warning" title="This may be the same person as another record">{m.duplicates.filter((d) => d.status === "OPEN").map((d) => `${d.fullName}, ${d.patientNo} (${d.reasons.toLowerCase()})`).join("; ")}. <Link className="font-semibold underline" to="/hospital/patients/duplicates">Compare them</Link></Alert>}
        {p.allergies && <Alert tone="error" title="Allergies">{p.allergies}</Alert>}
        <div className="grid items-start gap-6 lg:grid-cols-2">
          {clinical && can("clinical.assign", "clinical.chart", "hospital.patients.manage") && <CareTeam patientId={p.id} name={p.fullName} />}
          <Card title="Details"><Facts items={[["Sex", p.sex && sentence(p.sex)], ["Date of birth", p.dateOfBirth && date(p.dateOfBirth)], ["Phone", p.phone], ["Email", p.email], ["Blood group", p.bloodGroup], ["Address", [p.addressLine, p.state, p.country].filter(Boolean).join(", ")], ["Next of kin", [p.nextOfKin, p.nextOfKinRelationship, p.nextOfKinPhone].filter(Boolean).join(", ")], ["In an emergency", [p.emergencyName, p.emergencyRelationship, p.emergencyPhone].filter(Boolean).join(", ")], ["Insurance", [p.insuranceProvider, p.insuranceNo].filter(Boolean).join(", ")], ["Best way to reach them", p.preferredContact && sentence(p.preferredContact)], ["Registered", p.registeredOn && date(p.registeredOn)]]} /></Card>
          {billing && can("hmo.view") && <CoverCard patient={p} />}
          {can("hospital.dispensing.view") || !m ? <Card title="Has now"><Holding rows={p.current ?? []} /></Card> : null}
          {m && <Card title="Identity numbers" actions={manage && <Button size="sm" variant="secondary" onClick={() => setOpen("id")}>Add</Button>}>{m.identifiers.length ? <Facts items={m.identifiers.map((i) => [IDS.find(([k]) => k === i.kind)?.[1] ?? i.kind, i.value])} /> : <p className="text-sm text-slate">None recorded. They are never required.</p>}</Card>}
          {m && <Card title="Consent" actions={can("hospital.patients.manage", "clinical.consult") && <Button size="sm" variant="secondary" onClick={() => setOpen("consent")}>Record</Button>}>{m.consents.length ? <ul className="flex flex-col gap-2 text-sm">{m.consents.map((c) => <li key={c.id} className="flex items-start gap-3"><Badge tone={c.given ? "green" : "red"}>{c.given ? "Agreed" : "Refused"}</Badge><span><b className="text-navy">{CONSENTS.find(([k]) => k === c.kind)?.[1]}</b><span className="block text-xs text-slate">{[c.givenByName, c.relationship].filter(Boolean).join(", ")} · {stamp(c.createdAt)}, recorded by {c.recordedByName}</span></span></li>)}</ul> : <p className="text-sm text-slate">Nothing recorded.</p>}</Card>}
          {m && <Card><Attachments type="PATIENT" id={p.id} canAdd={can("hospital.patients.manage", "clinical.consult", "clinical.nursing")} /></Card>}
        </div>
        {can("hospital.dispensing.view") && <Records patientId={p.id} />}
        {can("patients.send") && <PaperList patientId={p.id} />}
        {billing && <BillList patientId={p.id} onOpen={(b) => nav(`/hospital/bills?view=${b}`)} />}
      </div>
      {open === "edit" && <PatientForm patient={p} onClose={close} />}
      {open === "band" && <Wristband p={p} onClose={close} />}
      {open === "id" && <FormDialog title="Add an identity number" fields={[{ name: "kind", label: "Kind", type: "select", required: true, options: IDS }, { name: "value", label: "Number", required: true }]} say="Number added" onClose={close} send={() => ({ path: `/clinical/patients/${p.id}/identifiers` })} />}
      {open === "consent" && <FormDialog title="Record consent" fields={[{ name: "kind", label: "For what", type: "select", required: true, options: CONSENTS }, { name: "given", label: "They agreed", type: "check" }, { name: "givenByName", label: "Given by", required: true }, { name: "relationship", label: "Relationship to the patient" }, { name: "notes", label: "Notes", type: "textarea", wide: true }]} initial={{ kind: "", given: true, givenByName: p.fullName, relationship: "", notes: "" }} say="Consent recorded" onClose={close} send={() => ({ path: `/clinical/patients/${p.id}/consents` })} />}
      {params.get("view") && <DispenseView id={Number(params.get("view"))} onClose={() => setParams({})} />}
    </>
  );
}

function CoverCard({ patient }: { patient: Patient }) {
  const can = useCan();
  const q = useH<Cover[]>(`/hmo/covers?patientId=${patient.id}`);
  const [edit, setEdit] = useState<Cover | "new" | null>(null);
  return (
    <Card title="HMO cover" actions={can("hmo.manage", "hospital.patients.manage") && <Button size="sm" variant="secondary" onClick={() => setEdit("new")}>Add</Button>}>
      {q.isLoading ? <Spinner /> : !q.data?.length ? <p className="text-sm text-slate">None. The patient pays.</p> : <ul className="flex flex-col gap-2 text-sm">{q.data.map((c) => <li key={c.id} className="flex items-center justify-between gap-3"><span><b className="text-navy">{c.hmoName}</b><span className="block text-slate">{[c.memberNo, c.planName, c.validUntil && `until ${date(c.validUntil)}`].filter(Boolean).join(" · ")}</span></span><span className="flex items-center gap-2"><Badge tone={c.inForce ? "green" : "red"}>{c.inForce ? "In force" : "Not in force"}</Badge>{can("hmo.manage", "hospital.patients.manage") && <Button size="sm" variant="ghost" onClick={() => setEdit(c)}>Edit</Button>}</span></li>)}</ul>}
      {edit && <CoverForm cover={edit === "new" ? undefined : edit} patient={patient} onClose={() => setEdit(null)} />}
    </Card>
  );
}

/** Name, number, birthday and codes only: no diagnosis is ever printed on a wristband. */
function Wristband({ p, onClose }: { p: Patient; onClose: () => void }) {
  const { me } = useUserSession();
  return (
    <Dialog open onClose={onClose} size="lg" title="Patient wristband" footer={<><Button variant="secondary" onClick={onClose}>Close</Button><Button onClick={() => window.print()}><Printer className="size-4" aria-hidden />Print</Button></>}>
      <style>{"@media print { body * { visibility: hidden; } .wristband, .wristband * { visibility: visible; } .wristband { position: fixed; inset: 0 auto auto 0; width: 170mm; } }"}</style>
      <div className="wristband flex items-center gap-4 rounded-xl border-2 border-dashed border-line bg-white p-4 text-black">
        <QrView text={p.patientNo} className="size-24 shrink-0" />
        <div className="min-w-0 flex-1"><p className="truncate text-lg font-extrabold">{p.fullName}</p><p className="num text-sm">{[p.patientNo, p.dateOfBirth && `Born ${date(p.dateOfBirth)}`, p.sex && sentence(p.sex)].filter(Boolean).join(" · ")}</p>{p.allergies && !/^(none|nil|no)/i.test(p.allergies) && <p className="text-sm font-bold">ALLERGY: {p.allergies}</p>}<BarcodeView code={p.patientNo} className="mt-1.5 !h-9 max-w-64" /><p className="mt-1 text-[10px]">{me?.organisation?.name}</p></div>
      </div>
    </Dialog>
  );
}

interface Pair { id: number; reasons: string; patientId: number; patientNo: string; fullName: string; phone: string | null; dateOfBirth: string | null; otherId: number; otherNo: string; otherName: string; otherPhone: string | null; otherDateOfBirth: string | null }

/** Nothing is joined by the computer: a person compares the two and says how they know. */
export function Duplicates() {
  const find = useSave<void, Pair[]>(() => ({ path: "/clinical/duplicates/find" }), { quiet: true });
  const [pair, setPair] = useState<Pair | null>(null);
  const [keep, setKeep] = useState<string>("");
  const [note, setNote] = useState("");
  const decide = useSave<void>(() => ({ path: `/clinical/duplicates/${pair!.id}`, body: { keepId: keep === "DIFFERENT" ? null : Number(keep), note } }), { say: "Decision saved", quiet: true, then: () => { setPair(null); setKeep(""); setNote(""); find.mutate(); } });
  const card = (n: string, no: string, ph: string | null, b: string | null) => <div className="min-w-44 flex-1 rounded-xl bg-cloud p-3 text-sm"><b className="text-navy">{n}</b><span className="num block text-slate">{[no, ph, b && date(b)].filter(Boolean).join(" · ")}</span></div>;
  return (
    <>
      <Link to="/hospital/patients" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Patients</Link>
      <PageHeader title="Possible duplicates" description="Records with the same phone, or the same name and birthday." actions={<Button loading={find.isPending} onClick={() => find.mutate()}>{find.data ? "Look again" : "Look for duplicates"}</Button>} />
      <Card>
        {find.error ? <Alert tone="error">{errorMessage(find.error)}</Alert> : !find.data ? <Empty title="Not checked yet">Nothing is changed by looking.</Empty> : !find.data.length ? <Empty title="No possible duplicates" /> : (
          <ul className="divide-y divide-line">{find.data.map((d) => <li key={d.id} className="flex flex-wrap items-center gap-3 py-4 first:pt-0">{card(d.fullName, d.patientNo, d.phone, d.dateOfBirth)}{card(d.otherName, d.otherNo, d.otherPhone, d.otherDateOfBirth)}<div className="flex flex-col items-start gap-2"><Badge tone="gold">{d.reasons}</Badge><Button size="sm" onClick={() => setPair(d)}>Decide</Button></div></li>)}</ul>
        )}
      </Card>
      {pair && (
        <Dialog open onClose={() => setPair(null)} size="lg" title="Are these the same person?" footer={<><Button variant="secondary" onClick={() => setPair(null)}>Not now</Button><Button disabled={!keep || note.trim().length < 5} loading={decide.isPending} onClick={() => decide.mutate()}>Save</Button></>}>
          <div className="flex flex-col gap-5">
            <Chips label="Decision" options={[["DIFFERENT", "Different people"], [String(pair.patientId), `Same person, go on using ${pair.patientNo}`], [String(pair.otherId), `Same person, go on using ${pair.otherNo}`]]} value={keep} onChange={setKeep} />
            <p className="text-sm text-slate">Both records keep everything written in them. The one not used is closed and points to the other, and the patient's full history shows together.</p>
            <Input label="How do you know?" value={note} onChange={(e) => setNote(e.target.value)} />
            {decide.error && <Alert tone="error">{errorMessage(decide.error)}</Alert>}
          </div>
        </Dialog>
      )}
    </>
  );
}
