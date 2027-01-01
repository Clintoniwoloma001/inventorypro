import { Trash2 } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { NumInput, SearchBox, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date, money } from "../../../lib/format";
import { bodyFrom, departmentOptions, Fields, FormDialog, ItemPicker, List, query, sentence, Status, useDepartments, useH, useHospitalTime, useSave, useStockOptions, valuesFrom, type F } from "../kit";
import { bedLabels, PersonPicker, type Ward } from "./shared";
import type { Medicine } from "./prescribe";

const ON: F = { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "In use"], ["INACTIVE", "Not in use"]] };

export function ClinicalSettings() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const settings = can("clinical.settings");
  const tab = params.get("tab") ?? (settings ? "wards" : "access");
  return (
    <>
      <PageHeader title="Clinical settings" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "wards", label: "Wards and beds", hidden: !settings }, { value: "rules", label: "Rules", hidden: !settings }, { value: "medicines", label: "Medicines", hidden: !settings }, { value: "safety", label: "Safety rules", hidden: !settings }, { value: "vitals", label: "Vitals", hidden: !settings }, { value: "notes", label: "Note templates", hidden: !settings }, { value: "tests", label: "Laboratory tests", hidden: !settings }, { value: "operations", label: "Usual items", hidden: !settings }, { value: "access", label: "Emergency access", hidden: !can("clinical.access_review") }]} />
      {{ wards: <Wards />, rules: <Rules />, medicines: <Medicines />, safety: <Safety />, vitals: <Vitals />, notes: <Templates />, tests: <LabTests />, operations: <Usual />, access: <Access /> }[tab]}
    </>
  );
}

const KINDS: Record<string, string> = { WARD: "Ward", ICU: "Intensive care", MATERNITY: "Maternity", EMERGENCY: "Emergency", THEATRE: "Theatre" };
export function Wards() {
  const q = useH<Ward[]>("/clinical/wards");
  const departments = useDepartments(), stores = useStockOptions();
  const [edit, setEdit] = useState<Ward | "new" | null>(null);
  const [staff, setStaff] = useState<Ward | null>(null);
  const e = edit === "new" ? null : edit;
  const fields: F[] = [{ name: "name", label: "Name", required: true }, { name: "kind", label: "Kind", type: "select", required: true, options: Object.entries(KINDS) }, { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data), hint: "Its nurses see this ward's patients." }, { name: "warehouseId", label: "Ward store", type: "select", options: (stores.data?.stores ?? []).map((s) => [s.id, s.name]), hint: "Gauze, gloves and ward medicines. The ward belongs to this store's branch." }, { name: "count", label: "Number of beds", type: "number", min: 0, max: 200 }, { name: "beds", label: "Bed names (optional)", wide: true, hint: "Leave empty to have them named Bed 1, Bed 2 and so on. Or write your own with commas between, for example A1, A2, A3." }, ON];
  const labels = (e?.beds ?? []).filter((b) => b.status === "ACTIVE").map((b) => b.label), taken = (e?.beds ?? []).filter((b) => b.admissionId).map((b) => b.label);
  const total = (q.data ?? []).filter((w) => w.status === "ACTIVE").reduce((n, w) => n + w.beds.filter((b) => b.status === "ACTIVE").length, 0);
  return (
    <Card title="Wards and beds" description={q.data && `${total} ${total === 1 ? "bed" : "beds"} in the hospital. Theatre is set up here too.`} actions={<Button size="sm" onClick={() => setEdit("new")}>Add a ward</Button>}>
      <List q={q} rows={q.data} empty="No wards yet" cols={[{ head: "Name", main: true, cell: (r) => r.name }, { head: "Kind", cell: (r) => KINDS[r.kind] }, { head: "Store", cell: (r) => r.storeName ?? <span className="text-danger">None</span> }, { head: "Beds", right: true, cell: (r) => r.beds.filter((b) => b.status === "ACTIVE").length }, { head: "Extra staff", right: true, cell: (r) => r.staff.length }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} actions={(r) => <><Button size="sm" variant="secondary" onClick={() => setEdit(r)}>Change</Button><Button size="sm" variant="ghost" onClick={() => setStaff(r)}>Staff</Button></>} />
      {edit && <FormDialog title={e ? e.name : "Add a ward"} fields={fields} initial={{ ...valuesFrom(fields, e, { kind: "WARD", status: "ACTIVE" }), count: e ? String(labels.length) : "", beds: labels.join(", ") }} say="Saved" onClose={() => setEdit(null)} send={(b) => ({ method: e ? "PUT" : "POST", path: `/clinical/wards${e ? `/${e.id}` : ""}`, body: { ...b, count: undefined, beds: bedLabels(String(b.beds ?? ""), b.count === null || b.count === undefined || b.count === "" || Number(b.count) === (e ? labels.length : -1) ? null : Number(b.count), taken) } })} />}
      {staff && <WardStaff ward={(q.data ?? []).find((w) => w.id === staff.id) ?? staff} onClose={() => setStaff(null)} />}
    </Card>
  );
}
function WardStaff({ ward, onClose }: { ward: Ward; onClose: () => void }) {
  const { today } = useHospitalTime();
  const [f, setF] = useState({ who: "", from: today, to: "" });
  const add = useSave<void, unknown>(() => ({ path: `/clinical/wards/${ward.id}/staff`, body: { employeeId: Number(f.who), fromDate: f.from, toDate: f.to || null } }), { say: "Assigned", quiet: true, then: () => setF({ ...f, who: "" }) });
  const end = useSave<number, unknown>((id) => ({ path: `/clinical/ward-staff/${id}/end` }), { say: "Ended" });
  return <Dialog open onClose={onClose} size="lg" title={`Staff on ${ward.name}`}><div className="flex flex-col gap-4 pb-40"><p className="text-sm text-slate">Everybody in {ward.departmentName ?? "the ward's department"} works here already. Add anybody else, for a time or until you end it.</p><ul className="text-sm">{ward.staff.map((s) => <li key={s.id} className="flex items-center gap-2 py-1.5"><span className="flex-1"><b className="text-navy">{s.fullName}</b> from {date(s.fromDate)}{s.toDate && ` to ${date(s.toDate)}`}</span><Button size="sm" variant="ghost" onClick={() => end.mutate(s.id)}>End</Button></li>)}</ul><PersonPicker label="Person" value={f.who} onChange={(who) => setF({ ...f, who })} /><div className="grid gap-4 sm:grid-cols-2"><Input label="From" type="date" value={f.from} onChange={(e) => setF({ ...f, from: e.target.value })} /><Input label="Until (optional)" type="date" value={f.to} onChange={(e) => setF({ ...f, to: e.target.value })} /></div>{add.error && <Alert tone="error">{errorMessage(add.error)}</Alert>}<Button className="self-start" disabled={!f.who} loading={add.isPending} onClick={() => add.mutate()}>Assign</Button></div></Dialog>;
}

const RULES: F[] = [
  { name: "restrictCharts", label: "Staff open only the records of patients in their care", type: "check", hint: "Others can open one in an emergency, with a reason that is reviewed.", wide: true }, { name: "administrationChecks", label: "Checks before giving a medicine", required: true, wide: true, hint: "Separate with commas." },
  { name: "overdueDoseMinutes", label: "Minutes before a dose counts as late", type: "number", min: 5, max: 720, required: true }, { name: "missedDoseMinutes", label: "Minutes before a dose counts as missed", type: "number", min: 30, max: 1440, required: true }, { name: "highVarianceValue", label: "A difference is high from, in naira", type: "number", min: 0, required: true },
  { name: "bookingWindowDays", label: "Days ahead patients can book", type: "number", min: 1, max: 365, required: true }, { name: "bookingNoticeMinutes", label: "Shortest notice for online booking, in minutes", type: "number", min: 0, max: 10080, required: true }, { name: "waitlistEnabled", label: "Offer a waiting list when a day is full", type: "check" },
];
function Rules() {
  const q = useH<Record<string, unknown>>("/clinical/rules");
  return q.isLoading ? <Spinner /> : !q.data ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <RulesForm key={JSON.stringify(q.data)} row={q.data} />;
}
function RulesForm({ row }: { row: object }) {
  const [v, setV] = useState(() => valuesFrom(RULES, row));
  const save = useSave<void, unknown>(() => ({ method: "PUT", path: "/clinical/rules", body: bodyFrom(RULES, v) }), { say: "Rules saved", quiet: true });
  return <Card title="Clinical and booking rules"><form className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}><Fields fields={RULES} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}<Button type="submit" className="self-start" loading={save.isPending}>Save</Button></form></Card>;
}

const FORMS: [string, string][] = ["TABLET", "CAPSULE", "SYRUP", "INJECTION", "FLUID", "CREAM", "DROPS", "INHALER", "SUPPOSITORY", "OTHER"].map((f) => [f, f === "FLUID" ? "Drip" : sentence(f)]);
const DETAILS: F[] = [{ name: "genericName", label: "Generic name", required: true }, { name: "strength", label: "Strength" }, { name: "form", label: "Form", type: "select", options: FORMS }, { name: "route", label: "Usual route", type: "select", options: ["Oral", "Intravenous", "Intramuscular", "Subcutaneous", "Topical", "Inhaled", "Rectal", "Vaginal", "Eye", "Ear", "Nose"].map((r) => [r, r]) }, { name: "activeIngredients", label: "Active ingredients", hint: "Used by the safety rules. Separate with commas." }, { name: "drugClass", label: "Class" }, { name: "brandName", label: "Brand" }, { name: "manufacturer", label: "Manufacturer" }, { name: "registrationNo", label: "NAFDAC number" }, { name: "packSize", label: "Pack size" }, { name: "controlledClass", label: "Controlled class" }, { name: "storage", label: "Storage" }, { name: "synonyms", label: "Other names to search by", wide: true }, { name: "formulary", label: "Formulary", type: "select", required: true, options: [["FORMULARY", "On the list"], ["RESTRICTED", "Restricted"], ["NON_FORMULARY", "Not on the list"]] }];
function Medicines() {
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const list = useH<Medicine[]>(`/clinical/medicines${query({ q: term, limit: 100 })}`, { keep: true });
  const [edit, setEdit] = useState<Medicine | null>(null);
  return <Card title="Medicine details" description="What doctors see when they prescribe."><div className="mb-4"><SearchBox value={q} onChange={setQ} placeholder="Medicine" /></div><List q={list} rows={list.data?.filter((m) => m.productId)} keyOf={(m) => m.productId!} onOpen={setEdit} empty="No medicines in stock items yet" cols={[{ head: "Item", main: true, cell: (m) => m.name }, { head: "Generic name", cell: (m) => m.genericName ?? <span className="text-danger">Not set</span> }, { head: "Strength", cell: (m) => m.strength ?? "—" }, { head: "Form", cell: (m) => sentence(m.form ?? "") }, { head: "In stock", right: true, cell: (m) => `${Number(m.available)} ${m.unitCode}` }]} />{edit && <FormDialog title={edit.name} fields={DETAILS} initial={valuesFrom(DETAILS, edit, { formulary: "FORMULARY", genericName: edit.name })} say="Details saved" onClose={() => setEdit(null)} send={() => ({ method: "PUT", path: `/clinical/medicines/${edit.productId}` })} />}</Card>;
}

interface Rule { id: number; kind: string; ingredient: string; otherIngredient: string | null; maxDailyDose: number | null; doseUnit: string | null; level: string; message: string; source: string; status: string }
const LEVELS: Record<string, [string, "slate" | "gold" | "red"]> = { INFO: ["For information", "slate"], REVIEW: ["Look again", "gold"], HARD_STOP: ["Stops until a reason is given", "red"] };
const RULE: F[] = [{ name: "kind", label: "Kind", type: "select", required: true, options: [["INTERACTION", "Two medicines together"], ["DOSE", "Highest daily dose"], ["PRECAUTION", "Precaution"]] }, { name: "level", label: "What it does", type: "select", required: true, options: Object.entries(LEVELS).map(([k, [l]]) => [k, l]) }, { name: "ingredient", label: "Ingredient", required: true }, { name: "otherIngredient", label: "Other ingredient", show: (v) => v.kind === "INTERACTION", required: true }, { name: "maxDailyDose", label: "Highest daily dose", type: "number", show: (v) => v.kind === "DOSE", required: true }, { name: "doseUnit", label: "Unit", show: (v) => v.kind === "DOSE", required: true }, { name: "message", label: "What the doctor reads", required: true, wide: true }, { name: "source", label: "Source", required: true, wide: true, hint: "The guideline or reference and its edition. Doctors see it with the warning." }, ON];
function Safety() {
  const q = useH<Rule[]>("/clinical/medicine-rules");
  const [edit, setEdit] = useState<Rule | "new" | null>(null);
  const e = edit === "new" ? null : edit;
  return <Card title="Safety rules" description="The hospital's own rules, each with its source. Allergy and same-medicine warnings work without them." actions={<Button size="sm" onClick={() => setEdit("new")}>Add a rule</Button>}><List q={q} rows={q.data} onOpen={setEdit} empty="No rules yet. Your pharmacist adds them from your approved reference." cols={[{ head: "About", main: true, cell: (r) => [r.ingredient, r.otherIngredient].filter(Boolean).join(" with ") + (r.maxDailyDose ? `, up to ${Number(r.maxDailyDose)} ${r.doseUnit} a day` : "") }, { head: "Warning", cell: (r) => r.message }, { head: "Level", cell: (r) => <Badge tone={LEVELS[r.level][1]}>{LEVELS[r.level][0]}</Badge> }, { head: "Source", cell: (r) => r.source }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} />{edit && <FormDialog title="Safety rule" fields={RULE} initial={valuesFrom(RULE, e, { kind: "INTERACTION", level: "REVIEW", status: "ACTIVE" })} say="Rule saved" onClose={() => setEdit(null)} send={() => ({ method: e ? "PUT" : "POST", path: `/clinical/medicine-rules${e ? `/${e.id}` : ""}` })} />}</Card>;
}

interface Obs { id: number; code: string; label: string; unit: string | null; minValue: number | null; maxValue: number | null; refLow: number | null; refHigh: number | null; refSource: string | null; status: string }
const OBS: F[] = [{ name: "code", label: "Code", required: true, hint: "Capitals, for example SPO2." }, { name: "label", label: "Name", required: true }, { name: "unit", label: "Unit" }, ON, { name: "minValue", label: "Lowest possible", type: "number", hint: "Below this is a typing mistake." }, { name: "maxValue", label: "Highest possible", type: "number" }, { name: "refLow", label: "Normal from", type: "number" }, { name: "refHigh", label: "Normal to", type: "number" }, { name: "refSource", label: "Source of the normal range", wide: true }];
function Vitals() {
  const q = useH<Obs[]>("/clinical/observation-types");
  const [edit, setEdit] = useState<Obs | "new" | null>(null);
  return <Card title="Vitals" actions={<Button size="sm" onClick={() => setEdit("new")}>Add</Button>}><List q={q} rows={q.data} keyOf={(r) => r.code} onOpen={setEdit} empty="None" cols={[{ head: "Name", main: true, cell: (r) => r.label }, { head: "Unit", cell: (r) => r.unit ?? "—" }, { head: "Normal", cell: (r) => (r.refLow !== null || r.refHigh !== null ? `${r.refLow ?? "…"} to ${r.refHigh ?? "…"}` : "Not set") }, { head: "Source", cell: (r) => r.refSource ?? "—" }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} />{edit && <FormDialog title="Vital sign" fields={OBS} initial={valuesFrom(OBS, edit === "new" ? null : edit, { status: "ACTIVE" })} say="Saved" onClose={() => setEdit(null)} send={() => ({ method: "PUT", path: "/clinical/observation-types" })} />}</Card>;
}

interface Template { id: number; name: string; kind: string; sections: { key: string; label: string }[]; status: string }
const NOTE_KINDS: [string, string][] = [["CONSULTATION", "Consultation"], ["PROGRESS", "Progress note"], ["NURSING", "Nursing note"], ["DISCHARGE", "Discharge summary"], ["THEATRE", "Theatre note"]];
function Templates() {
  const q = useH<Template[]>("/clinical/templates");
  const [edit, setEdit] = useState<Template | "new" | null>(null);
  const e = edit === "new" ? null : edit;
  const fields: F[] = [{ name: "name", label: "Name", required: true }, { name: "kind", label: "For", type: "select", required: true, options: NOTE_KINDS }, { name: "sections", label: "Headings", type: "textarea", required: true, wide: true, hint: "One on each line, in the order doctors fill them." }, ON];
  const keyOf = (label: string) => e?.sections.find((s) => s.label === label)?.key ?? (label.toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^[^a-z]+|_$/g, "").slice(0, 40) || "section");
  return <Card title="Note templates" actions={<Button size="sm" onClick={() => setEdit("new")}>Add</Button>}><List q={q} rows={q.data} onOpen={setEdit} empty="None" cols={[{ head: "Name", main: true, cell: (r) => r.name }, { head: "For", cell: (r) => NOTE_KINDS.find(([k]) => k === r.kind)?.[1] }, { head: "Headings", cell: (r) => r.sections.map((s) => s.label).join(", ") }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} />{edit && <FormDialog title="Note template" fields={fields} initial={{ name: e?.name ?? "", kind: e?.kind ?? "CONSULTATION", sections: (e?.sections ?? []).map((s) => s.label).join("\n"), status: e?.status ?? "ACTIVE" }} say="Template saved" onClose={() => setEdit(null)} send={(b) => ({ method: e ? "PUT" : "POST", path: `/clinical/templates${e ? `/${e.id}` : ""}`, body: { ...b, sections: String(b.sections ?? "").split("\n").map((x) => x.trim()).filter(Boolean).map((label) => ({ key: keyOf(label), label })) } })} />}</Card>;
}

interface Param { key: string; label: string; type: "NUMBER" | "TEXT" | "CHOICE"; unit: string | null; low: number | null; high: number | null; choices: string[] | null }
interface Test { id: number; code: string; name: string; category: string; specimen: string; container: string | null; instructions: string | null; departmentId: number | null; turnaroundHours: number | null; price: number | null; parameters: Param[]; needsSetup: boolean; status: string }
const CATS: [string, string][] = ["HAEMATOLOGY", "CHEMISTRY", "MICROBIOLOGY", "SEROLOGY", "PARASITOLOGY", "URINALYSIS", "ENDOCRINOLOGY", "HISTOPATHOLOGY", "OTHER"].map((c) => [c, sentence(c)]);
export function LabTests() {
  const q = useH<Test[]>("/lab/tests?all=true");
  const [edit, setEdit] = useState<Test | "new" | null>(null);
  return <Card title="Laboratory tests" actions={<Button size="sm" onClick={() => setEdit("new")}>Add a test</Button>}><List q={q} rows={q.data} onOpen={setEdit} empty="No tests yet" cols={[{ head: "Test", main: true, cell: (r) => <>{r.name} {r.needsSetup && <Badge tone="gold">To complete</Badge>}</> }, { head: "Code", cell: (r) => r.code }, { head: "Kind", cell: (r) => sentence(r.category) }, { head: "Specimen", cell: (r) => r.specimen }, { head: "Results", right: true, cell: (r) => r.parameters.length }, { head: "Price", right: true, cell: (r) => (r.price === null ? "—" : money(r.price)) }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} />{edit && <TestDialog t={edit === "new" ? undefined : edit} onClose={() => setEdit(null)} />}</Card>;
}
function TestDialog({ t, onClose }: { t?: Test; onClose: () => void }) {
  const fields: F[] = [{ name: "name", label: "Name", required: true }, { name: "code", label: "Code", required: true, hint: "Capitals and numbers." }, { name: "category", label: "Kind", type: "select", required: true, options: CATS }, { name: "specimen", label: "Specimen", required: true }, { name: "container", label: "Container" }, { name: "turnaroundHours", label: "Ready within, in hours", type: "number", min: 1 }, { name: "price", label: "Price", type: "number", min: 0 }, ON, { name: "instructions", label: "How to collect it", wide: true }];
  const [v, setV] = useState(() => valuesFrom(fields, t, { status: "ACTIVE", category: "OTHER" }));
  const [ps, setPs] = useState<(Omit<Param, "low" | "high" | "choices"> & { low: string; high: string; choices: string })[]>(() => (t?.parameters ?? [{ key: "result", label: "Result", type: "TEXT", unit: null, low: null, high: null, choices: null }]).map((p) => ({ ...p, unit: p.unit ?? "", low: p.low === null ? "" : String(p.low), high: p.high === null ? "" : String(p.high), choices: (p.choices ?? []).join(", ") })));
  const set = (i: number, x: Partial<(typeof ps)[number]>) => setPs(ps.map((p, n) => (n === i ? { ...p, ...x } : p)));
  const save = useSave<void, unknown>(() => ({ method: t ? "PUT" : "POST", path: `/lab/tests${t ? `/${t.id}` : ""}`, body: { ...bodyFrom(fields, v), departmentId: t?.departmentId ?? null, parameters: ps.map((p, i) => ({ key: p.key || p.label.toLowerCase().replace(/[^a-z0-9]+/g, "_").replace(/^[^a-z]+|_$/g, "").slice(0, 28) || `r${i}`, label: p.label, type: p.type, unit: p.unit || null, low: p.type === "NUMBER" && p.low !== "" ? Number(p.low) : null, high: p.type === "NUMBER" && p.high !== "" ? Number(p.high) : null, choices: p.type === "CHOICE" ? p.choices.split(",").map((c) => c.trim()).filter(Boolean) : null })) } }), { say: "Test saved", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="xl" title={t?.name ?? "Add a test"} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!ps.length || ps.some((p) => !p.label.trim())} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="flex flex-col gap-5"><Fields fields={fields} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />
        <div><p className="label">Results to enter</p><p className="mb-2 text-sm text-slate">Use the ranges of your own analyser and reference. None are filled in for you.</p><ul className="flex flex-col gap-2">{ps.map((p, i) => <li key={i} className="flex flex-wrap items-center gap-2 rounded-xl bg-cloud p-2.5"><input className="input w-44 py-2" aria-label="Result name" placeholder="Name" value={p.label} onChange={(e) => set(i, { label: e.target.value })} /><select className="input w-auto py-2" aria-label="Kind of answer" value={p.type} onChange={(e) => set(i, { type: e.target.value as "TEXT" })}><option value="NUMBER">Number</option><option value="CHOICE">Choice</option><option value="TEXT">Words</option></select>{p.type === "NUMBER" && <><input className="input w-24 py-2" aria-label="Unit" placeholder="Unit" value={p.unit ?? ""} onChange={(e) => set(i, { unit: e.target.value })} /><NumInput label="Normal from" placeholder="From" className="w-24" value={p.low} onChange={(low) => set(i, { low })} /><NumInput label="Normal to" placeholder="To" className="w-24" value={p.high} onChange={(high) => set(i, { high })} /></>}{p.type === "CHOICE" && <input className="input min-w-52 flex-1 py-2" aria-label="Choices" placeholder="Positive, Negative" value={p.choices} onChange={(e) => set(i, { choices: e.target.value })} />}<button type="button" className="ml-auto p-1.5 text-slate hover:text-danger" aria-label={`Remove ${p.label}`} onClick={() => setPs(ps.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></li>)}</ul><Button size="sm" variant="secondary" className="mt-2" onClick={() => setPs([...ps, { key: "", label: "", type: "NUMBER", unit: "", low: "", high: "", choices: "" }])}>Add a result</Button></div>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

interface Profile { id: number; labTestId: number | null; procedureName: string | null; testName: string | null; productId: number; productName: string; unitCode: string; quantity: number }
function Usual() {
  const q = useH<Profile[]>("/clinical/usage/expected");
  const tests = useH<Test[]>("/lab/tests");
  const [edit, setEdit] = useState<{ test: string; name: string; rows: { productId: number; name: string; unit: string; quantity: string }[] } | null>(null);
  const groups = Object.values((q.data ?? []).reduce<Record<string, { id: string; name: string; test: number | null; rows: Profile[] }>>((m, p) => { const k = p.labTestId ? `t${p.labTestId}` : p.procedureName!; (m[k] ??= { id: k, name: p.testName ?? p.procedureName!, test: p.labTestId, rows: [] }).rows.push(p); return m; }, {}));
  const save = useSave<void, unknown>(() => ({ method: "PUT", path: "/clinical/usage/expected", body: { labTestId: edit!.test ? Number(edit!.test) : null, procedureName: edit!.test ? null : edit!.name, lines: edit!.rows.filter((r) => Number(r.quantity) > 0).map((r) => ({ productId: r.productId, quantity: Number(r.quantity) })) } }), { say: "Saved", quiet: true, then: () => setEdit(null) });
  return (
    <Card title="What a test or operation usually uses" description="Shown beside what staff really used, so waste and loss stand out. It never takes stock by itself." actions={<Button size="sm" onClick={() => setEdit({ test: "", name: "", rows: [] })}>Add</Button>}>
      <List q={q} rows={groups} keyOf={(r) => r.id} onOpen={(g) => setEdit({ test: g.test ? String(g.test) : "", name: g.test ? "" : g.name, rows: g.rows.map((r) => ({ productId: r.productId, name: r.productName, unit: r.unitCode, quantity: String(Number(r.quantity)) })) })} empty="Nothing set yet" cols={[{ head: "Test or operation", main: true, cell: (g) => g.name }, { head: "Usual items", cell: (g) => g.rows.map((r) => `${Number(r.quantity)} ${r.unitCode} ${r.productName}`).join(", ") }]} />
      {edit && <Dialog open onClose={() => setEdit(null)} size="lg" title="Usual items" footer={<><Button variant="secondary" onClick={() => setEdit(null)}>Cancel</Button><Button disabled={!edit.test && !edit.name.trim()} loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}><div className="flex flex-col gap-4 pb-40"><div className="grid gap-4 sm:grid-cols-2"><Field label="Laboratory test" htmlFor="ut"><select id="ut" className="input" value={edit.test} onChange={(e) => setEdit({ ...edit, test: e.target.value })}><option value="">An operation</option>{tests.data?.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></Field>{!edit.test && <Input label="Operation" value={edit.name} onChange={(e) => setEdit({ ...edit, name: e.target.value })} />}</div>{edit.rows.map((r, i) => <div key={r.productId} className="flex items-center gap-2"><span className="flex-1 text-sm font-semibold text-navy">{r.name}</span><NumInput label={`Quantity of ${r.name}`} className="w-24" value={r.quantity} onChange={(quantity) => setEdit({ ...edit, rows: edit.rows.map((x, n) => (n === i ? { ...x, quantity } : x)) })} /><span className="w-10 text-sm text-slate">{r.unit}</span><button type="button" aria-label={`Remove ${r.name}`} className="p-1.5 text-slate hover:text-danger" onClick={() => setEdit({ ...edit, rows: edit.rows.filter((_, n) => n !== i) })}><Trash2 className="size-4" /></button></div>)}<ItemPicker exclude={edit.rows.map((r) => r.productId)} onPick={(s) => setEdit({ ...edit, rows: [...edit.rows, { productId: s.id, name: s.name, unit: s.unitCode, quantity: "1" }] })} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div></Dialog>}
    </Card>
  );
}

interface Grant { id: number; patientId: number; patientNo: string; userName: string; reason: string; expiresAt: string; createdAt: string; opened: number; review: string; reviewedByName: string | null; reviewNote: string | null }
export function Access() {
  const { stamp } = useHospitalTime();
  const q = useH<Grant[]>("/clinical/access");
  const [open, setOpen] = useState<Grant | null>(null);
  return <Card title="Records opened in an emergency"><List q={q} rows={q.data} empty="Nobody has used emergency access" cols={[{ head: "Who", main: true, cell: (r) => <>{r.userName}<span className="block text-xs font-normal text-slate">{stamp(r.createdAt)}</span></> }, { head: "Patient", cell: (r) => r.patientNo }, { head: "Reason", cell: (r) => r.reason }, { head: "Times opened", right: true, cell: (r) => r.opened }, { head: "Review", cell: (r) => <><Badge tone={r.review === "JUSTIFIED" ? "green" : r.review === "PENDING" ? "gold" : "red"}>{{ PENDING: "To review", JUSTIFIED: "Justified", NOT_JUSTIFIED: "Not justified" }[r.review]}</Badge>{r.reviewedByName && <span className="block text-xs text-slate">{r.reviewedByName}{r.reviewNote && `: ${r.reviewNote}`}</span>}</> }]} actions={(r) => r.review === "PENDING" && <Button size="sm" onClick={() => setOpen(r)}>Review</Button>} />{open && <FormDialog title={`${open.userName}, patient ${open.patientNo}`} intro={open.reason} fields={[{ name: "justified", label: "This was a real emergency", type: "check" }, { name: "note", label: "Note", wide: true }]} initial={{ justified: true, note: "" }} say="Review saved" onClose={() => setOpen(null)} send={() => ({ path: `/clinical/access/${open.id}/review` })} />}</Card>;
}
