import clsx from "clsx";
import { AlertTriangle, Check, ChevronDown, Plus, Trash2, X } from "lucide-react";
import qr from "qrcode-generator";
import { useId, useMemo, useState, type ReactNode } from "react";
import { Link } from "react-router-dom";
import { ExpiryDate, NumInput, ShelfExpiry, useDebounced } from "../../../components/kit";
import { Badge, Button } from "../../../components/ui";
import { date } from "../../../lib/format";
import type { Page } from "../../../lib/types";
import { Chips } from "./Chips";
import { Combobox, ItemPicker, query, sentence, useH, useHospitalTime, type Stock } from "../kit";

// ------------------------------------------------------------------ what the API sends

export type Category = "INPATIENT" | "OUTPATIENT" | "EMERGENCY" | "IN_THEATRE" | "POST_THEATRE" | "NOT_HERE";
export type Triage = "RED" | "ORANGE" | "YELLOW" | "GREEN";

export interface Now {
  category: Category; referredFrom: string | null; cameAsEmergency: boolean; admissionId: number | null; admissionNo?: string | null; admittedAt: string | null; admissionReason?: string | null; wardName: string | null; bedLabel: string | null; procedureName: string | null; encounterId: number | null; stage?: string | null;
}
export interface Person { id: number; patientNo: string; fullName: string; sex: string | null; dateOfBirth: string | null; phone?: string | null }
export interface Allergy { id: number; substance: string; reaction: string | null; severity: string; status: string; notedOn?: string; recordedByName?: string }
export interface Vital { id?: number; code: string; label: string; value: number; unit: string | null; outOfRange: boolean; takenAt: string; recordedByName: string }
export interface Diagnosis { id: number; code: string | null; title: string; rank?: string; certainty: string; status: string; diagnosedOn?: string; clinicianName?: string }
export interface MedLine {
  suppliedExpiry?: string | null;
  id: number; orderId: number; productId: number | null; itemId?: number | null; medicineName: string; strength: string | null; form: string; dose: number; doseUnit: string; unitsPerDose: number; route: string; frequency: string; times: string | null; asNeeded?: boolean; rate: string | null; durationDays: number; quantity: number; unitCode: string;
  startDate: string; stopDate: string; instructions: string | null; status: string; refills?: number; dispensed?: number; directions?: string; statusNote?: string | null; orderNo?: string; clinicianName?: string; inpatient?: boolean;
}
export interface Result { key: string; label: string; value: string; unit: string | null; low: number | null; high: number | null; flag: "LOW" | "HIGH" | null }
export interface Note { id: number; kind: string; title: string; content: Record<string, string>; status: string; versionNo: number; authorName: string; signedAt: string; updatedAt: string }
export interface PastVisit {
  id: number; encounterNo: string; kind: string; arrival: string; referredFrom: string | null; complaint: string | null; status: string; stage: string; disposition: string | null; followUp: string | null; followUpOn: string | null; arrivedAt: string; completedAt: string | null; departmentName: string | null; clinicianName: string | null;
  notes: Note[]; vitals: Vital[]; diagnoses: Diagnosis[]; medicines: MedLine[];
  tests: { id: number; testName: string; status: string; results: Result[] | null; abnormal: boolean | null; comments: string | null; interpretation: string | null; verifiedByName: string | null; verifiedAt: string | null }[];
  orders: { id: number; orderNo: string; kind: string; title: string; status: string; findings: string | null; conclusion: string | null; reportedBy: string | null }[];
}
export interface Summary extends Person, Now {
  email: string | null; bloodGroup: string | null; allergies: string | null; status: string; allergyList: Allergy[]; history: { id: number; kind: string; details: string; since: string | null; status: string; recordedByName: string }[]; diagnoses: Diagnosis[]; taking: MedLine[];
  holding: { productId: number; productName: string; quantity: number; unitCode: string; dispensedOn: string; nextRefillDate: string; due: boolean }[]; vitals: Vital[]; escalations: { id: number; level: string; concern: string; raisedByName: string; createdAt: string }[];
  nextAppointment: { id: number; startsAt: string; status: string; doctorName: string } | null; alsoRecordedAs: { id: number; patientNo: string; fullName: string }[]; visits?: PastVisit[];
}
export interface QueueRow extends Omit<Person, "id" | "fullName"> {
  id: number; encounterNo: string; kind: string; arrival: string; referredFrom: string | null; referralReason: string | null; triage: Triage | null; complaint: string | null; status: string; stage: string; stageAt: string; arrivedAt: string; startedAt: string | null; clinicianId: number | null; clinicianName: string | null;
  departmentName: string | null; appointmentAt: string | null; patientId: number; patientName: string; vitalsTaken: number; testsWaiting: number;
}
/** The names of a ward's beds: those written, made up to the number asked for, or cut down to it without touching a bed with a patient in it. */
export function bedLabels(written: string, count: number | null, taken: string[] = []) {
  const out = [...new Set(written.split(",").map((x) => x.trim()).filter(Boolean))];
  if (count === null) return out;
  for (let i = 1; out.length < count; i++) if (!out.includes(`Bed ${i}`)) out.push(`Bed ${i}`);
  for (let i = out.length - 1; i >= 0 && out.length > count; i--) if (!taken.includes(out[i])) out.splice(i, 1);
  return out;
}
export interface Ward { id: number; name: string; kind: string; status: string; departmentId: number | null; departmentName: string | null; warehouseId: number | null; storeName: string | null; patients: number; beds: { id: number; label: string; status: string; admissionId: number | null }[]; staff: { id: number; employeeId: number; fullName: string; jobTitle: string | null; fromDate: string; toDate: string | null }[] }
export interface Store { id: number; name: string; departmentName: string | null; wardId: number | null; wardKind: string | null }
export interface Colleague { id: number; fullName: string; jobTitle: string | null; departmentName?: string | null }
export interface EventRow { action: string; fromStatus: string | null; toStatus: string | null; note: string | null; userName: string; createdAt: string }

// ------------------------------------------------------------------ who and where the patient is

const CATEGORIES: Record<Category, [string, "green" | "gold" | "red" | "navy" | "slate"]> = {
  INPATIENT: ["Inpatient", "navy"], OUTPATIENT: ["Outpatient", "green"], EMERGENCY: ["Emergency", "red"], IN_THEATRE: ["In theatre", "gold"], POST_THEATRE: ["Inpatient, after theatre", "navy"], NOT_HERE: ["Not here now", "slate"],
};
export const CATEGORY_NAMES = Object.entries(CATEGORIES).map(([k, [l]]) => [k, l] as [string, string]);

/** How the patient is here now, and how they came. */
export function Where({ p }: { p: Partial<Now> }) {
  const c = CATEGORIES[p.category ?? "NOT_HERE"];
  return (
    <span className="inline-flex flex-wrap items-center gap-1.5">
      <Badge tone={c[1]}>{c[0]}</Badge>
      {p.cameAsEmergency && p.category !== "EMERGENCY" && <Badge tone="red">Came as emergency</Badge>}
      {p.referredFrom && <Badge tone="gold">Referred</Badge>}
    </span>
  );
}

const TRIAGE: Record<Triage, [string, string]> = { RED: ["Red, now", "bg-danger"], ORANGE: ["Orange, very urgent", "bg-[#e07b16]"], YELLOW: ["Yellow, urgent", "bg-gold"], GREEN: ["Green, can wait", "bg-[#2f9e57]"] };
export const TRIAGE_CHOICES = Object.entries(TRIAGE).map(([k, [l]]) => [k, l] as [string, string]);
export function TriageDot({ value }: { value: Triage | null }) {
  return value ? <span className="inline-flex items-center gap-1.5 text-xs font-semibold text-navy"><i className={clsx("size-2.5 rounded-full", TRIAGE[value][1])} aria-hidden />{sentence(value)}</span> : null;
}

const STAGES: Record<string, string> = { FRONT_DESK: "Front desk", VITALS: "Waiting for vitals", DOCTOR: "Waiting for doctor", WITH_DOCTOR: "With doctor", TESTS: "Waiting for results", DONE: "Finished" };
export const stageName = (s: string | null | undefined) => STAGES[s ?? ""] ?? sentence(s ?? "");
const ARRIVALS: Record<string, string> = { WALK_IN: "Walked in", APPOINTMENT: "Booked", REFERRED: "Referred", EMERGENCY: "Emergency", INPATIENT: "From the ward" };
export const arrivalName = (a: string) => ARRIVALS[a] ?? sentence(a);

export function ageOf(born: string | null | undefined) {
  if (!born) return null;
  const b = new Date(`${born.slice(0, 10)}T12:00:00`), n = new Date();
  const months = (n.getFullYear() - b.getFullYear()) * 12 + n.getMonth() - b.getMonth() - (n.getDate() < b.getDate() ? 1 : 0);
  return months < 24 ? `${Math.max(0, months)} mo` : `${Math.floor(months / 12)} y`;
}
export const who = (p: { sex: string | null; dateOfBirth: string | null }) => [p.sex && sentence(p.sex), ageOf(p.dateOfBirth)].filter(Boolean).join(", ");

export function waited(since: string, now = Date.now()) {
  const m = Math.max(0, Math.floor((now - new Date(since).getTime()) / 60_000));
  return m < 60 ? `${m} min` : m < 1440 ? `${Math.floor(m / 60)} h ${m % 60} min` : `${Math.floor(m / 1440)} d`;
}

/** Name, number and allergies stay in view on every page about one patient. */
export function PatientBar({ p, children, link = true }: { p: Summary | (Person & Partial<Now> & { allergies?: string | null; allergyList?: { substance: string; reaction: string | null; severity: string; status?: string }[]; bloodGroup?: string | null }); children?: ReactNode; link?: boolean }) {
  const active = (p.allergyList ?? []).filter((a) => !a.status || a.status === "ACTIVE");
  const text = active.length ? active.map((a) => a.substance + (a.reaction ? ` (${a.reaction.toLowerCase()})` : "")).join(", ") : p.allergies?.trim();
  const none = !!text && /^(none|no|nil|nkda|no known.*)\.?$/i.test(text);
  return (
    <div className="card sticky top-[57px] z-10 mb-5 overflow-hidden">
      <div className="flex flex-wrap items-center gap-x-5 gap-y-2 px-5 py-3.5">
        <div className="min-w-0 mr-auto">
          <p className="flex flex-wrap items-center gap-x-2.5 gap-y-1"><span className="font-display text-lg font-extrabold text-navy">{link ? <Link to={`/hospital/clinical/patients/${p.id}`} className="hover:underline">{p.fullName}</Link> : p.fullName}</span><Where p={p} /></p>
          <p className="num mt-0.5 text-sm text-slate">{[p.patientNo, who(p), p.bloodGroup && `Blood ${p.bloodGroup}`, p.wardName && `${p.wardName}${p.bedLabel ? `, bed ${p.bedLabel}` : ""}`, p.referredFrom && `from ${p.referredFrom}`].filter(Boolean).join(" · ")}</p>
        </div>
        {children && <div className="flex flex-wrap gap-2">{children}</div>}
      </div>
      <p className={clsx("flex items-center gap-2 border-t px-5 py-2 text-sm font-semibold", !text ? "border-gold/40 bg-gold-50 text-[#8a5f00]" : none ? "border-line bg-cloud text-slate" : "border-danger/30 bg-danger-50 text-danger")}>
        {!none && <AlertTriangle className="size-4 shrink-0" aria-hidden />}{!text ? "Allergies not asked yet" : none ? "No known allergies" : `Allergic to ${text}`}
      </p>
    </div>
  );
}

// ------------------------------------------------------------------ choosing by tapping

export { Chips };

/** Two big answers to one question. */
export function YesNo({ question, value, onChange, yes = "Yes", no = "No" }: { question: string; value: boolean | null; onChange: (v: boolean) => void; yes?: string; no?: string }) {
  return (
    <div>
      <p className="mb-3 text-lg font-bold text-navy">{question}</p>
      <div className="grid grid-cols-2 gap-3 sm:max-w-md">
        {([[true, yes], [false, no]] as const).map(([v, l]) => (
          <button key={l} type="button" aria-pressed={value === v} onClick={() => onChange(v)} className={clsx("rounded-xl border-2 px-4 py-3.5 text-base font-bold transition", value === v ? "border-emerald bg-emerald-50 text-emerald-600" : "border-line bg-white text-navy hover:border-slate/40")}>{l}</button>
        ))}
      </div>
    </div>
  );
}

export interface Option { key: string; name: string; note?: ReactNode; warn?: boolean }

/** Search a list, tap one or several. What is not in the list can be typed, and joins it for next time. */
export function TapList({ label, placeholder, options, loading, chosen, onToggle, onSearch, onType, typeWord }: { label: string; placeholder: string; options: Option[]; loading?: boolean; chosen: string[]; onToggle: (o: Option) => void; onSearch?: (q: string) => void; onType?: (name: string) => void; typeWord?: string }) {
  const [q, setQ] = useState("");
  const t = q.trim();
  const shown = onSearch ? options : options.filter((o) => o.name.toLowerCase().includes(t.toLowerCase()));
  const exact = shown.some((o) => o.name.toLowerCase() === t.toLowerCase());
  const search = (v: string) => { setQ(v); onSearch?.(v); };
  return (
    <div>
      <div className="relative">
        <input className="input pr-10" aria-label={label} placeholder={placeholder} value={q} onChange={(e) => search(e.target.value)} onKeyDown={(e) => {
          if (e.key !== "Enter") return;
          e.preventDefault();
          const first = shown.find((o) => !chosen.includes(o.key));
          if (t && first && (exact || !onType)) onToggle(first);
          else if (t && onType && !exact) onType(t);
          else return;
          search("");
        }} />
        {q && <button type="button" onClick={() => search("")} className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-1.5 text-slate hover:text-navy" aria-label="Clear"><X className="size-4" /></button>}
      </div>
      <ul className="mt-3 grid max-h-80 gap-2 overflow-y-auto sm:grid-cols-2" aria-label={label}>
        {onType && t.length > 1 && !exact && (
          <li className="sm:col-span-2"><button type="button" onClick={() => { onType(t); search(""); }} className="flex w-full items-center gap-2 rounded-xl border border-dashed border-emerald px-3.5 py-2.5 text-left text-sm font-semibold text-emerald-600 hover:bg-emerald-50"><Plus className="size-4" aria-hidden />Add “{t}”{typeWord && ` as a new ${typeWord}`}</button></li>
        )}
        {shown.map((o) => {
          const on = chosen.includes(o.key);
          return (
            <li key={o.key}><button type="button" aria-pressed={on} onClick={() => onToggle(o)} className={clsx("flex h-full w-full items-start gap-2.5 rounded-xl border px-3.5 py-2.5 text-left text-sm transition", on ? "border-emerald bg-emerald-50" : "border-line bg-white hover:bg-cloud")}>
              <span className={clsx("mt-0.5 flex size-5 shrink-0 items-center justify-center rounded-md", on ? "bg-emerald text-white" : "ring-2 ring-inset ring-line")}>{on && <Check className="size-3.5" aria-hidden />}</span>
              <span className="min-w-0"><b className="block text-navy">{o.name}</b>{o.note && <span className={clsx("block text-xs", o.warn ? "font-semibold text-danger" : "text-slate")}>{o.note}</span>}</span>
            </button></li>
          );
        })}
      </ul>
      {loading ? <p className="mt-2 text-sm text-slate">Searching…</p> : shown.length === 0 && t.length < 2 && <p className="mt-2 text-sm text-slate">Nothing in the list yet.{onType && " Type a name to add it."}</p>}
    </div>
  );
}

// ------------------------------------------------------------------ choosing people

export function PatientPicker({ value, name, onChange, onCreate }: { value: string; name?: string; onChange: (id: string, p?: Person) => void; onCreate?: () => void }) {
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const found = useH<Page<Person>>(`/patients${query({ q: term, size: 15, status: "ACTIVE" })}`, { keep: true });
  const rows = found.data?.items ?? [];
  const picked = rows.find((r) => String(r.id) === value);
  return (
    <div className="flex gap-2">
      <Combobox wide label="Patient" value={value} chosen={name ?? (picked ? `${picked.fullName} · ${picked.patientNo}` : undefined)} all="Search by name, number or phone" loading={found.isFetching} onSearch={setQ} options={rows.map((r) => ({ id: r.id, label: r.fullName, note: [r.patientNo, who(r), r.phone].filter(Boolean).join(" · ") }))} onChange={(id) => onChange(id, rows.find((r) => String(r.id) === id))} />
      {onCreate && <Button variant="secondary" className="shrink-0" onClick={onCreate}><Plus className="size-4" aria-hidden />New</Button>}
    </div>
  );
}

/** Staff by what their role lets them do, for example "clinical.consult" for doctors. */
export const usePeople = (can?: string) => useH<Colleague[]>(`/clinical/people${query({ can })}`);
export function PersonPicker({ can, label, value, onChange, all = "Choose a person" }: { can?: string; label: string; value: string; onChange: (id: string) => void; all?: string }) {
  const q = usePeople(can);
  return <Combobox wide label={label} value={value} onChange={onChange} all={all} loading={q.isLoading} options={(q.data ?? []).map((p) => ({ id: p.id, label: p.fullName, note: [p.jobTitle, p.departmentName].filter(Boolean).join(", ") }))} />;
}

// ------------------------------------------------------------------ items used

export const useMyStores = (on = true) => useH<Store[]>(on ? "/accountability/stores" : null);

export interface Used { item: Pick<Stock, "id" | "name" | "unitCode" | "nextExpiry" | "daysLeft" | "expiredOn" | "expiredQuantity" | "undated"> & { trackBatch?: boolean }; quantity: string; batchNo: string; expected?: number }
export const usedBody = (rows: Used[]) => rows.filter((u) => Number(u.quantity) > 0).map((u) => ({ productId: u.item.id, quantity: Number(u.quantity), batchNo: u.batchNo.trim() || null, expectedQuantity: u.expected ?? null }));

/** Quantities really used, taken from one store. What was expected is shown beside it, never recorded on its own. */
export function UsedItems({ store, rows, onChange }: { store: string; rows: Used[]; onChange: (r: Used[]) => void }) {
  const set = (i: number, patch: Partial<Used>) => onChange(rows.map((r, n) => (n === i ? { ...r, ...patch } : r)));
  return (
    <div className="flex flex-col gap-2.5">
      {rows.map((r, i) => (
        <div key={r.item.id} className="flex flex-wrap items-center gap-2 rounded-xl bg-cloud px-3 py-2">
          <span className="min-w-36 flex-1 text-sm"><b className="text-navy">{r.item.name}</b>{r.expected !== undefined && <span className="block text-xs text-slate">Usually {r.expected} {r.item.unitCode}</span>}<ShelfExpiry item={r.item} unit={r.item.unitCode} /></span>
          <NumInput label={`Quantity of ${r.item.name}`} className="w-24" value={r.quantity} placeholder="0" onChange={(v) => set(i, { quantity: v })} /><span className="w-10 text-sm text-slate">{r.item.unitCode}</span>
          {r.item.trackBatch && <input className="input w-32 px-2.5 py-1.5 text-sm" aria-label={`Batch of ${r.item.name}`} placeholder="Batch" value={r.batchNo} onChange={(e) => set(i, { batchNo: e.target.value })} />}
          <button type="button" className="rounded-lg p-1.5 text-slate hover:bg-white hover:text-danger" aria-label={`Remove ${r.item.name}`} onClick={() => onChange(rows.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button>
        </div>
      ))}
      <ItemPicker store={store} inStockOnly exclude={rows.map((r) => r.item.id)} onPick={(s) => onChange([...rows, { item: s, quantity: "1", batchNo: "" }])} />
    </div>
  );
}

// ------------------------------------------------------------------ small pieces

export function Fold({ title, note, open: first = false, children }: { title: ReactNode; note?: ReactNode; open?: boolean; children: ReactNode }) {
  const [open, setOpen] = useState(first);
  const id = useId();
  return (
    <div className="border-b border-line last:border-0">
      <button type="button" aria-expanded={open} aria-controls={id} onClick={() => setOpen(!open)} className="flex w-full items-center gap-3 py-3 text-left">
        <span className="min-w-0 flex-1"><span className="block text-sm font-bold text-navy">{title}</span>{note && <span className="block text-xs text-slate">{note}</span>}</span><ChevronDown className={clsx("size-4 shrink-0 text-slate transition", open && "rotate-180")} aria-hidden />
      </button>
      {open && <div id={id} className="pb-4">{children}</div>}
    </div>
  );
}

export function VitalsLine({ rows }: { rows: Vital[] }) {
  const sys = rows.find((v) => v.code === "SYSTOLIC"), dia = rows.find((v) => v.code === "DIASTOLIC");
  const rest = rows.filter((v) => !(sys && dia) || (v !== sys && v !== dia));
  if (!rows.length) return <p className="text-sm text-slate">Not taken yet.</p>;
  return (
    <ul className="flex flex-wrap gap-2">
      {sys && dia && <Reading label="Blood pressure" value={`${Number(sys.value)}/${Number(dia.value)}`} unit={sys.unit} out={sys.outOfRange || dia.outOfRange} />}
      {rest.map((v) => <Reading key={v.code} label={v.label} value={String(Number(v.value))} unit={v.unit} out={v.outOfRange} />)}
    </ul>
  );
}
function Reading({ label, value, unit, out }: { label: string; value: string; unit: string | null; out: boolean }) {
  return <li className={clsx("rounded-xl px-3 py-2", out ? "bg-danger-50" : "bg-cloud")}><span className="block text-xs text-slate">{label}</span><span className={clsx("num font-bold", out ? "text-danger" : "text-navy")}>{value}{unit && <span className="ml-1 text-xs font-medium">{unit}</span>}{out && <span className="ml-1 text-xs font-semibold">check</span>}</span></li>;
}

export function Results({ rows }: { rows: Result[] }) {
  return (
    <table className="w-full text-sm"><tbody>
      {rows.map((r) => <tr key={r.key} className="border-b border-line/70 last:border-0"><td className="py-1.5 pr-3 text-slate">{r.label}</td><td className={clsx("num py-1.5 pr-3 font-semibold", r.flag ? "text-danger" : "text-navy")}>{r.value} {r.unit}{r.flag && ` · ${r.flag === "HIGH" ? "high" : "low"}`}</td><td className="num py-1.5 text-right text-xs text-slate">{(r.low !== null || r.high !== null) && `${r.low ?? "…"} to ${r.high ?? "…"}`}</td></tr>)}
    </tbody></table>
  );
}

export const NOTE_LABELS: Record<string, string> = { complaint: "Complaint", history: "History", examination: "Findings", assessment: "Assessment", plan: "Plan", subjective: "Subjective", objective: "Objective" };
export function NoteText({ content, labels }: { content: Record<string, string>; labels?: Record<string, string> }) {
  return <dl className="flex flex-col gap-2 text-sm">{Object.entries(content).map(([k, v]) => <div key={k}><dt className="text-xs font-semibold text-slate">{labels?.[k] ?? NOTE_LABELS[k] ?? sentence(k)}</dt><dd className="whitespace-pre-wrap text-charcoal">{v}</dd></div>)}</dl>;
}

/** One past visit, complete: nothing to open to see what was found, given and planned. */
export function VisitRecord({ v, onNote }: { v: PastVisit; onNote?: (n: Note) => void }) {
  const { stamp } = useHospitalTime();
  const block = (title: string, body: ReactNode) => <section><h4 className="mb-1 text-xs font-bold uppercase tracking-wide text-slate">{title}</h4>{body}</section>;
  return (
    <div className="flex flex-col gap-4">
      {v.complaint && block("Came with", <p className="text-sm font-medium text-navy">{v.complaint}</p>)}
      {v.vitals.length > 0 && block("Vitals", <VitalsLine rows={v.vitals} />)}
      {v.notes.map((n) => <section key={n.id}><h4 className="mb-1 text-xs font-bold uppercase tracking-wide text-slate">{n.title}</h4><NoteText content={n.content} /><p className="mt-1.5 text-xs text-slate">{n.authorName}, {stamp(n.signedAt)}{n.versionNo > 1 && `, corrected (version ${n.versionNo})`}{onNote && <> · <button type="button" className="font-semibold text-emerald-600 hover:underline" onClick={() => onNote(n)}>Versions and corrections</button></>}</p></section>)}
      {v.diagnoses.length > 0 && block("Diagnosis", <ul className="text-sm">{v.diagnoses.map((d) => <li key={d.id}><b className="text-navy">{d.title}</b> <span className="text-slate">{[d.code, sentence(d.certainty).toLowerCase()].filter(Boolean).join(", ")}</span></li>)}</ul>)}
      {v.tests.length > 0 && block("Tests", <ul className="flex flex-col gap-2 text-sm">{v.tests.map((t) => <li key={t.id}><p className="font-semibold text-navy">{t.testName} {t.status !== "RELEASED" && <span className="font-normal text-slate">({sentence(t.status).toLowerCase()})</span>}</p>{t.results && <Results rows={t.results} />}{(t.interpretation || t.comments) && <p className="mt-1 text-slate">{[t.interpretation, t.comments].filter(Boolean).join(". ")}</p>}</li>)}</ul>)}
      {v.medicines.length > 0 && block("Medicines", <ul className="flex flex-col gap-1 text-sm">{v.medicines.map((m) => <li key={m.id}><b className="text-navy">{m.medicineName}</b> <span className="text-slate">{m.directions}</span><span className="block text-xs text-slate">{Number(m.dispensed ?? 0)} of {Number(m.quantity)} {m.unitCode} dispensed{m.status === "STOPPED" ? ", stopped" : ""}{m.suppliedExpiry && <>, <ExpiryDate on={m.suppliedExpiry} prefix="expires" /></>}</span></li>)}</ul>)}
      {v.orders.length > 0 && block("Other requests", <ul className="flex flex-col gap-1.5 text-sm">{v.orders.map((o) => <li key={o.id}><b className="text-navy">{o.title}</b> <span className="text-slate">{sentence(o.status).toLowerCase()}</span>{o.findings && <p className="whitespace-pre-wrap">{o.findings}{o.conclusion && ` ${o.conclusion}`}</p>}</li>)}</ul>)}
      {(v.followUp || v.followUpOn) && block("Plan", <p className="text-sm">{[v.followUp, v.followUpOn && `Next visit ${date(v.followUpOn)}`].filter(Boolean).join(". ")}</p>)}
    </div>
  );
}

export function visitTitle(v: PastVisit) {
  return [date(v.arrivedAt), v.diagnoses[0]?.title ?? v.complaint ?? sentence(v.kind)].join(" · ");
}

export function QrView({ text, className }: { text: string; className?: string }) {
  const cells = useMemo(() => { const q = qr(0, "M"); q.addData(text); q.make(); const n = q.getModuleCount(); return { n, on: Array.from({ length: n * n }, (_, i) => i).filter((i) => q.isDark(Math.floor(i / n), i % n)) }; }, [text]);
  return (
    <svg viewBox={`-2 -2 ${cells.n + 4} ${cells.n + 4}`} className={clsx("block", className)} role="img" aria-label={`QR code ${text}`} shapeRendering="crispEdges">
      <rect x={-2} y={-2} width={cells.n + 4} height={cells.n + 4} fill="#fff" />{cells.on.map((i) => <rect key={i} x={i % cells.n} y={Math.floor(i / cells.n)} width={1} height={1} fill="#000" />)}
    </svg>
  );
}

export function Trail({ rows }: { rows: EventRow[] }) {
  const { stamp } = useHospitalTime();
  if (!rows.length) return <p className="text-sm text-slate">Nothing recorded yet.</p>;
  return <ol className="flex flex-col gap-2.5 border-l-2 border-line pl-4 text-sm">{rows.map((e, i) => <li key={i}><b className="text-navy">{sentence(e.action)}</b> <span className="text-slate">by {e.userName}, {stamp(e.createdAt)}</span>{e.note && <p>{e.note}</p>}</li>)}</ol>;
}
