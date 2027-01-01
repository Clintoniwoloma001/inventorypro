import { ArrowLeft, Check, Plus } from "lucide-react";
import { useState, type ReactNode } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import clsx from "clsx";
import { addDays, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { EmergencyAccess } from "../clinical/access";
import { Bars, TrendLine } from "../clinical/charts";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { ageOf, type EventRow, PatientPicker, PersonPicker, Trail } from "../clinical/shared";
import { DateRange, type F, Facts, FormDialog, List, Pick, query, ReasonDialog, useH, useHospitalTime, valuesFrom, type Values } from "../kit";
import { BookPregnancy } from "./Maternity";
import { ClinicalOnly, Entries, type Entry, EntryDialog, NextOn, useDoctors, useForms } from "./shared";

export interface FileRow { id: number; fileNo: string; patientId: number; patientName: string; patientNo: string; partnerName: string | null; status: string; openedOn: string; consultantName: string | null; cycleId: number | null; cycleNo: number | null; cycleKind: string | null; stage: string | null; outcome: string | null; nextOn: string | null; frozen: number }
interface Spouse { id: number; patientNo: string; fullName: string; sex: string | null; dateOfBirth: string | null; phone: string | null; bloodGroup: string | null }
interface Cycle { id: number; cycleNo: number; kind: string; eggSource: string; spermSource: string; donorCode: string | null; plan: string | null; dayOne: string | null; consentOn: string | null; consentByName: string | null; stage: string; outcome: string | null; outcomeNote: string | null; closedOn: string | null; startedByName: string; createdAt: string; pregnancyId: number | null }
interface Embryo { id: number; cycleId: number; cycleNo: number; usedCycleId: number | null; label: string; formedOn: string; stage: string | null; grade: string | null; status: "GROWING" | "FROZEN" | "TRANSFERRED" | "DISCARDED" | "MOVED"; steps: { id: number; action: string; happenedAt: string; stage: string | null; grade: string | null; note: string | null; byName: string; witnessName: string | null }[] }
interface Frozen { id: number; fileId: number; fileNo?: string; kind: "EMBRYO" | "EGG" | "SPERM"; label: string; quantity: number; tank: string; canister: string; position: string; frozenOn: string; keepUntil: string | null; embryoId: number | null; status: string; endedOn: string | null; endedReason: string | null; ownerName: string; patientNo?: string; daysLeft?: number | null; witnessName: string }
interface FertilityFile { id: number; fileNo: string; patientId: number; partnerId: number | null; partnerName: string | null; consultantId: number | null; consultantName: string | null; kind: string; tryingMonths: number | null; causes: string | null; history: string | null; openedOn: string; status: string; closeReason: string | null; patient: Spouse; partner: Spouse | null; cycles: Cycle[]; entries: Entry[]; embryos: Embryo[]; frozen: Frozen[]; events: EventRow[] }

const KINDS: [string, string][] = [["IVF", "IVF"], ["ICSI", "ICSI"], ["IUI", "Insemination (IUI)"], ["FROZEN_TRANSFER", "Frozen embryo transfer"], ["OVULATION", "Helping ovulation"], ["EGG_FREEZING", "Egg freezing"]];
const STAGES: [string, string][] = [["PLANNED", "Planned"], ["MONITORING", "Scans"], ["TRIGGERED", "Trigger"], ["COLLECTED", "Eggs collected"], ["LABORATORY", "Laboratory"], ["TRANSFERRED", "Transfer"], ["TESTED", "Pregnancy test"]];
const OUTCOMES: [string, string][] = [["PREGNANT", "Pregnant"], ["NOT_PREGNANT", "Not pregnant"], ["EARLY_LOSS", "Early loss"], ["ECTOPIC", "Ectopic pregnancy"], ["ALL_FROZEN", "Everything frozen for later"], ["CANCELLED", "Cancelled"]];
const WHY: [string, string][] = [["PRIMARY", "Never been pregnant"], ["SECONDARY", "Been pregnant before"], ["OTHER", "Other reason"]];
const named = (list: [string, string][], k: string | null | undefined) => list.find(([x]) => x === k)?.[1] ?? "";
const EMBRYO: Record<Embryo["status"], ["green" | "navy" | "gold" | "slate", string]> = { GROWING: ["gold", "In the laboratory"], FROZEN: ["navy", "Frozen"], TRANSFERRED: ["green", "Transferred"], DISCARDED: ["slate", "Discarded"], MOVED: ["slate", "Sent elsewhere"] };
const STEP: Record<string, string> = { FORMED: "Formed", CHECKED: "Checked", BIOPSIED: "Biopsy taken", FROZEN: "Frozen", THAWED: "Thawed", TRANSFERRED: "Transferred", TRANSFER_VOID: "Transfer crossed out", DISCARDED: "Discarded", MOVED: "Sent elsewhere" };
/** The steps each kind of treatment goes through. */
const PATH: Record<string, string[]> = { IVF: STAGES.map(([k]) => k), ICSI: STAGES.map(([k]) => k), IUI: ["PLANNED", "MONITORING", "TRIGGERED", "TRANSFERRED", "TESTED"], OVULATION: ["PLANNED", "MONITORING", "TRIGGERED", "TRANSFERRED", "TESTED"], FROZEN_TRANSFER: ["PLANNED", "MONITORING", "TRANSFERRED", "TESTED"], EGG_FREEZING: ["PLANNED", "MONITORING", "TRIGGERED", "COLLECTED"] };
const ENTRIES: Record<string, string[]> = { IVF: ["FOLLICLE_SCAN", "TRIGGER", "EGG_COLLECTION", "FERTILISATION", "TRANSFER", "PREGNANCY_TEST", "EARLY_SCAN"], IUI: ["FOLLICLE_SCAN", "TRIGGER", "INSEMINATION", "PREGNANCY_TEST", "EARLY_SCAN"], FROZEN_TRANSFER: ["FOLLICLE_SCAN", "TRANSFER", "PREGNANCY_TEST", "EARLY_SCAN"], EGG_FREEZING: ["FOLLICLE_SCAN", "TRIGGER", "EGG_COLLECTION"] };
const entriesFor = (kind: string) => ENTRIES[kind === "ICSI" ? "IVF" : kind === "OVULATION" ? "IUI" : kind] ?? [];

export function Fertility() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const works = can("fertility.care", "fertility.lab");
  const tab = works ? params.get("tab") ?? "couples" : "figures";
  return (
    <>
      <PageHeader title="Fertility and IVF" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "couples", label: "Couples", hidden: !works }, { value: "store", label: "Frozen store", hidden: !works }, { value: "figures", label: "Figures" }]} />
      {!works && <ClinicalOnly what="Couples' files and the frozen store" who="Doctors, nurses, midwives, embryologists" />}
      {tab === "couples" ? <Couples /> : tab === "store" ? <Store /> : <Figures />}
    </>
  );
}

function Couples() {
  const go = useNavigate();
  const can = useCan();
  const [show, setShow] = useState("CYCLE");
  const [q, setQ] = useState("");
  const [adding, setAdding] = useState(false);
  const rows = useH<FileRow[]>(`/fertility${query({ show, q: useDebounced(q, 250) })}`, { keep: true });
  return (
    <Card title="Couples" actions={can("fertility.care") && <Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Open a file</Button>}>
      <div className="mb-5 flex flex-wrap gap-2"><Pick label="Show" value={show} onChange={setShow} options={[["CYCLE", "In treatment now"], ["OPEN", "All open files"], ["CLOSED", "Closed files"]]} /><input type="search" className="input w-full py-2 text-sm sm:w-64" aria-label="Search" placeholder="Name or number" value={q} onChange={(e) => setQ(e.target.value)} /></div>
      <FileList q={rows} rows={rows.data} empty={show === "CYCLE" ? "Nobody is in treatment now." : "No files here."} />
      {adding && <FileForm onClose={() => setAdding(false)} onDone={(id) => go(`/hospital/fertility/${id}`)} />}
    </Card>
  );
}

function FileList({ q, rows, empty }: { q?: { isLoading: boolean; error: unknown }; rows: FileRow[] | undefined; empty: ReactNode }) {
  const go = useNavigate();
  return <List q={q} rows={rows} empty={empty} onOpen={(f) => go(`/hospital/fertility/${f.id}`)} cols={[
    { head: "Couple", main: true, cell: (f) => <>{f.patientName}{f.partnerName && ` and ${f.partnerName}`}<span className="num block text-xs font-normal text-slate">{f.patientNo} · {f.fileNo}</span></> },
    { head: "Treatment", cell: (f) => (f.cycleKind ? `${named(KINDS, f.cycleKind)}, cycle ${f.cycleNo}` : "Not started") },
    { head: "Stage", cell: (f) => (f.stage === "CLOSED" ? <Badge tone={f.outcome === "PREGNANT" ? "green" : "slate"}>{named(OUTCOMES, f.outcome)}</Badge> : f.stage ? <Badge tone="gold">{named(STAGES, f.stage)}</Badge> : "") },
    { head: "Next visit", cell: (f) => <NextOn on={f.nextOn} /> }, { head: "Frozen", right: true, cell: (f) => f.frozen || "None" }, { head: "Doctor", cell: (f) => f.consultantName ?? "Nobody named" },
  ]} />;
}

function FileForm({ patient, edit, onClose, onDone }: { patient?: { id: number; fullName: string }; edit?: FertilityFile; onClose: () => void; onDone?: (id: number) => void }) {
  const doctors = useDoctors();
  const [her, setHer] = useState(patient ? String(patient.id) : "");
  const [him, setHim] = useState(edit?.partnerId ? String(edit.partnerId) : "");
  const fields: F[] = [{ name: "kind", label: "Pregnancy before", type: "select", required: true, options: WHY }, { name: "tryingMonths", label: "Months trying", type: "number", min: 0, max: 600, step: 1 }, { name: "consultantId", label: "Doctor", type: "select", options: doctors }, ...(him ? [] : [{ name: "partnerName", label: "Partner's name, if not registered" } as F]), { name: "causes", label: "Causes found", wide: true }, { name: "history", label: "History", type: "textarea", wide: true }];
  return (
    <FormDialog<{ id: number }> title={edit ? "Change the file" : "Open a fertility file"} fields={fields} initial={valuesFrom(fields, edit, { kind: "PRIMARY", partnerName: "" })} submit={edit ? "Save" : "Open the file"} say={edit ? "Saved" : "Fertility file opened"} onClose={onClose} onDone={(r) => onDone?.(r.id)}
      intro={<div className="flex flex-col gap-4 text-charcoal">{!patient && !edit && <div><p className="label">The woman</p><PatientPicker value={her} onChange={setHer} /></div>}<div><p className="label">Her partner, if registered here</p><PatientPicker value={him} name={edit?.partner && him === String(edit.partnerId) ? edit.partner.fullName : undefined} onChange={setHim} /></div></div>}
      send={(b) => ({ method: edit ? "PUT" : "POST", path: edit ? `/fertility/${edit.id}` : "/fertility", body: { ...b, patientId: edit ? edit.patientId : Number(her) || null, partnerId: Number(him) || null } })} />
  );
}

// ------------------------------------------------------------------ one couple

type Act = { what: "entry"; kind: string } | { what: "test"; kind: string; partner?: boolean } | { what: "cycle" | "consent" | "close" | "edit" | "closeFile" | "embryos" | "freeze" } | { what: "embryo"; e: Embryo; action: string } | { what: "out"; i: Frozen } | { what: "book"; cycleId: number };

export function FertilityPage() {
  const { id } = useParams();
  const go = useNavigate();
  const can = useCan();
  const { stamp, today } = useHospitalTime();
  const forms = useForms();
  const q = useH<FertilityFile>(`/fertility/${id}`);
  const [act, setAct] = useState<Act | null>(null);
  const [picked, setPicked] = useState<number[]>([]);
  const [past, setPast] = useState<number | null>(null);
  if (q.isLoading) return <Spinner />;
  const f = q.data;
  if (!f) return q.error instanceof ApiError && q.error.status === 403 ? <EmergencyAccess error={q.error} /> : <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const care = can("fertility.care"), lab = can("fertility.lab"), chart = can("clinical.chart"), open = f.status === "OPEN", close = () => { setAct(null); setPicked([]); };
  const now = f.cycles.find((c) => c.stage !== "CLOSED"), cycle = f.cycles.find((c) => c.id === past) ?? now ?? f.cycles[0];
  const form = (k: string) => forms?.find((x) => x.kind === k);
  const may = (k: string) => { const x = form(k); return !!x && (can(x.does) || (lab && ["EGG_COLLECTION", "TRANSFER", "INSEMINATION"].includes(k))); };
  const entries = f.entries.filter((e) => e.cycleId === cycle?.id), tests = f.entries.filter((e) => !e.cycleId);
  const lining = entries.filter((e) => e.kind === "FOLLICLE_SCAN" && !e.voidReason && e.data.endometrium !== undefined).reverse().map((e) => ({ x: e.happenedAt, label: stamp(e.happenedAt), y: Number(e.data.endometrium) }));
  const growing = f.embryos.filter((e) => e.status === "GROWING");
  const spouse = (p: Spouse) => (chart ? <Link className="font-bold text-navy hover:underline" to={`/hospital/clinical/patients/${p.id}`}>{p.fullName}</Link> : <b className="text-navy">{p.fullName}</b>);
  const line = (p: Spouse) => [p.patientNo, ageOf(p.dateOfBirth), p.bloodGroup && `Blood ${p.bloodGroup}`, p.phone].filter(Boolean).join(" · ");
  return (
    <>
      <Link to="/hospital/fertility" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Fertility</Link>
      <PageHeader title={`${f.patient.fullName}${f.partner ? ` and ${f.partner.fullName}` : f.partnerName ? ` and ${f.partnerName}` : ""}`} description={`${f.fileNo}, opened ${date(f.openedOn)}${f.status === "CLOSED" ? `. Closed: ${f.closeReason}` : ""}`} actions={open && care && !now && <Button onClick={() => setAct({ what: "cycle" })}>Start a cycle</Button>} />
      <div className="grid items-start gap-6 lg:grid-cols-[2fr_1fr]">
        <div className="flex min-w-0 flex-col gap-6">
          {cycle && (
            <Card title={`Cycle ${cycle.cycleNo}: ${named(KINDS, cycle.kind)}`} actions={f.cycles.length > 1 && <Pick label="Cycle" value={String(cycle.id)} onChange={(v) => setPast(Number(v))} options={f.cycles.map((c) => [c.id, `Cycle ${c.cycleNo}`])} />}>
              {cycle.stage === "CLOSED" ? <p className="mb-4 flex flex-wrap items-center gap-2 text-sm"><Badge tone={cycle.outcome === "PREGNANT" ? "green" : "slate"}>{named(OUTCOMES, cycle.outcome)}</Badge>Closed {date(cycle.closedOn)}.{cycle.outcomeNote && ` ${cycle.outcomeNote}`}{cycle.pregnancyId && can("maternity.care") ? <Link className="font-semibold text-emerald-600 hover:underline" to={`/hospital/maternity/${cycle.pregnancyId}`}>Open the pregnancy</Link> : cycle.outcome === "PREGNANT" && !cycle.pregnancyId && can("maternity.care") && <Button size="sm" onClick={() => setAct({ what: "book", cycleId: cycle.id })}>Book the pregnancy</Button>}</p> : <Steps cycle={cycle} />}
              {!cycle.consentOn && cycle.stage !== "CLOSED" && <div className="mb-4"><Alert tone="warning" title="No signed consent recorded">Egg collection, insemination, fertilisation and transfer wait for it.{care && <> <button type="button" className="font-semibold underline" onClick={() => setAct({ what: "consent" })}>Record the consent</button></>}</Alert></div>}
              <Facts items={[["First day", cycle.dayOne && date(cycle.dayOne)], ["Consent signed", cycle.consentOn && `${date(cycle.consentOn)}, recorded by ${cycle.consentByName}`], ["Eggs", cycle.eggSource === "DONOR" ? "Donor" : "Her own"], ["Sperm", cycle.spermSource === "DONOR" ? "Donor" : cycle.spermSource === "PARTNER" ? "Partner" : null], ["Donor code", cycle.donorCode], ["Plan", cycle.plan]]} />
              {open && cycle.stage !== "CLOSED" && <div className="mt-5 flex flex-wrap gap-2 border-t border-line pt-4">{entriesFor(cycle.kind).filter(may).map((k) => <Button key={k} size="sm" variant="secondary" onClick={() => setAct({ what: "entry", kind: k })}>{form(k)!.label}</Button>)}{care && <Button size="sm" variant="ghost" onClick={() => setAct({ what: "close" })}>Close this cycle</Button>}</div>}
            </Card>
          )}
          {!cycle && <Card><p className="text-sm text-slate">No treatment cycle started yet.</p></Card>}
          {(f.embryos.length > 0 || (lab && now && ["LABORATORY"].includes(now.stage))) && (
            <Card title="Embryos" actions={lab && now && <Button size="sm" variant="secondary" onClick={() => setAct({ what: "embryos" })}>List new embryos</Button>}>
              {f.embryos.length === 0 && <p className="text-sm text-slate">None listed yet.</p>}
              <ul className="flex flex-col divide-y divide-line">{f.embryos.map((e) => (
                <li key={e.id} className="py-3.5 first:pt-0 last:pb-0">
                  <div className="flex flex-wrap items-center gap-2.5"><b className="num text-navy">{e.label}</b><Badge tone={EMBRYO[e.status][0]}>{EMBRYO[e.status][1]}</Badge><span className="text-sm">{[e.stage, e.grade && `grade ${e.grade}`].filter(Boolean).join(", ") || <span className="text-slate">Not graded</span>}</span>
                    {lab && open && ["GROWING", "FROZEN"].includes(e.status) && <span className="ml-auto"><Pick label={`Record for embryo ${e.label}`} value="" all="Record" onChange={(a) => a && setAct({ what: "embryo", e, action: a })} options={e.status === "FROZEN" ? [["THAWED", "Thaw"], ["DISCARDED", "Discard"]] : [["CHECKED", "Check and grade"], ["BIOPSIED", "Take a biopsy"], ["FROZEN", "Freeze"], ["DISCARDED", "Discard"]]} /></span>}</div>
                  <details className="mt-1 text-sm"><summary className="cursor-pointer text-slate">{e.steps.length} {e.steps.length === 1 ? "step" : "steps"}</summary><ol className="mt-2 flex flex-col gap-1.5 border-l-2 border-line pl-4">{e.steps.map((s) => <li key={s.id}><b className="text-navy">{STEP[s.action] ?? s.action}</b> <span className="text-slate">{stamp(s.happenedAt)}, {s.byName}{s.witnessName && `, witnessed by ${s.witnessName}`}</span>{(s.stage || s.grade || s.note) && <span className="block">{[s.stage, s.grade, s.note].filter(Boolean).join(". ")}</span>}</li>)}</ol></details>
                </li>))}</ul>
            </Card>
          )}
          {cycle && <Card title="Treatment record">{lining.length > 1 && <div className="mb-6"><TrendLine name="Lining of the womb" points={lining} unit="mm" height={110} /></div>}<Entries rows={entries} forms={forms} voidPath="/fertility/entries" empty="Nothing recorded in this cycle yet." /></Card>}
          <Card title="Tests" actions={open && <Pick label="Add a test" value="" all="Add a test" onChange={(v) => v && setAct(v === "HIS" ? { what: "test", kind: "FERTILITY_TEST", partner: true } : { what: "test", kind: v })} options={[...(may("SEMEN") ? [["SEMEN", "Semen analysis"] as [string, string]] : []), ...(may("FERTILITY_TEST") ? [["FERTILITY_TEST", "Her test"] as [string, string], ...(f.partner ? [["HIS", "His test"] as [string, string]] : [])] : [])]} />}>
            <Entries rows={tests} forms={forms} voidPath="/fertility/entries" name={(e) => (e.patientId === f.partnerId ? f.partner!.fullName : e.kind === "SEMEN" ? f.partnerName : f.patient.fullName)} />
          </Card>
        </div>
        <div className="flex flex-col gap-6">
          <Card title="The couple" actions={open && care && <Button size="sm" variant="secondary" onClick={() => setAct({ what: "edit" })}>Change</Button>}>
            <div className="mb-4 flex flex-col gap-3 text-sm"><p>{spouse(f.patient)}<span className="num block text-slate">{line(f.patient)}</span></p>{f.partner ? <p>{spouse(f.partner)}<span className="num block text-slate">{line(f.partner)}</span></p> : f.partnerName ? <p><b className="text-navy">{f.partnerName}</b><span className="block text-slate">Not registered as a patient</span></p> : <p className="text-slate">No partner recorded.</p>}</div>
            <Facts items={[["Pregnancy before", named(WHY, f.kind)], ["Trying for", f.tryingMonths !== null && `${f.tryingMonths} months`], ["Doctor", f.consultantName], ["Causes found", f.causes]]} />
            {f.history && <div className="mt-4 text-sm"><p className="text-slate">History</p><p className="whitespace-pre-wrap">{f.history}</p></div>}
            {open && care && !now && <Button className="mt-4" size="sm" variant="ghost" onClick={() => setAct({ what: "closeFile" })}>Close this file</Button>}
          </Card>
          <Card title="Frozen" actions={lab && open && <Button size="sm" variant="secondary" onClick={() => setAct({ what: "freeze" })}>Freeze eggs or sperm</Button>}>
            {f.frozen.length ? <ul className="flex flex-col gap-3 text-sm">{f.frozen.map((i) => <li key={i.id} className={clsx(i.status !== "STORED" && "text-slate")}><b className={clsx(i.status === "STORED" && "text-navy")}>{kindName(i)} {i.label}</b>{i.status === "STORED" ? <><span className="num block">{place(i)}</span><span className="block text-slate">Frozen {date(i.frozenOn)}{i.keepUntil && `, consent until ${date(i.keepUntil)}`}</span>{lab && <button type="button" className="text-xs font-semibold text-emerald-600 hover:underline" onClick={() => setAct({ what: "out", i })}>{i.embryoId ? "Send to another clinic" : "Take out"}</button>}</> : <span className="block">{i.status === "THAWED" ? "Thawed" : i.status === "MOVED" ? "Sent elsewhere" : "Discarded"} {date(i.endedOn)}. {i.endedReason}</span>}</li>)}</ul> : <p className="text-sm text-slate">Nothing in the store.</p>}
          </Card>
          <Card title="What changed"><Trail rows={f.events} /></Card>
        </div>
      </div>

      {act?.what === "entry" && act.kind !== "TRANSFER" && <EntryDialog form={form(act.kind)!} path={`/fertility/cycles/${now!.id}/entries`} onClose={close} />}
      {act?.what === "entry" && act.kind === "TRANSFER" && <EntryDialog form={form("TRANSFER")!} path={`/fertility/cycles/${now!.id}/transfer`} ready={picked.length > 0} wrap={(entry) => ({ entry, embryoIds: picked })} onClose={close}>
        <fieldset><legend className="label">Embryos transferred (required)</legend>{growing.length ? <div className="flex flex-wrap gap-2">{growing.map((e) => <label key={e.id} className={clsx("flex cursor-pointer items-center gap-2 rounded-xl border px-3.5 py-2 text-sm", picked.includes(e.id) ? "border-emerald bg-emerald-50" : "border-line")}><input type="checkbox" className="accent-[var(--color-emerald)]" checked={picked.includes(e.id)} onChange={(x) => setPicked(x.target.checked ? [...picked, e.id] : picked.filter((p) => p !== e.id))} /><b className="text-navy">{e.label}</b>{[e.stage, e.grade].filter(Boolean).join(", ")}</label>)}</div> : <p className="text-sm text-slate">No embryo is ready. The laboratory must list or thaw one first.</p>}</fieldset>
      </EntryDialog>}
      {act?.what === "test" && <EntryDialog form={form(act.kind)!} title={act.partner ? `Test for ${f.partner!.fullName}` : undefined} path={`/fertility/${f.id}/tests${act.partner ? "?partner=true" : ""}`} onClose={close} />}
      {act?.what === "cycle" && <FormDialog title="Start a cycle" fields={CYCLE} initial={valuesFrom(CYCLE, null, { kind: "IVF", eggSource: "OWN", spermSource: "PARTNER" })} submit="Start" say="Cycle started" send={() => ({ path: `/fertility/${f.id}/cycles` })} onClose={close} onDone={() => setPast(null)} />}
      {act?.what === "consent" && <FormDialog title="Record the signed consent" intro="Keep the signed paper in the patient's documents." fields={[{ name: "on", label: "Signed on", type: "date", required: true, max: today }, { name: "note", label: "What it covers", type: "textarea", wide: true }]} initial={{ on: today, note: "" }} submit="Save" say="Consent recorded" send={() => ({ path: `/fertility/cycles/${now!.id}/consent` })} onClose={close} />}
      {act?.what === "close" && <FormDialog title="Close this cycle" fields={[{ name: "outcome", label: "How it ended", type: "select", required: true, options: OUTCOMES }, { name: "note", label: "Note", type: "textarea", wide: true, hint: "Say why, if it was cancelled." }]} initial={{ outcome: "", note: "" }} submit="Close the cycle" say="Cycle closed" send={() => ({ path: `/fertility/cycles/${now!.id}/close` })} onClose={close} />}
      {act?.what === "edit" && <FileForm edit={f} onClose={close} />}
      {act?.what === "closeFile" && <ReasonDialog title="Close this fertility file?" submit="Close the file" path={`/fertility/${f.id}/close`} say="File closed" onClose={close} />}
      {act?.what === "embryos" && <FormDialog title="List new embryos" intro="Each gets its own label and history." fields={[{ name: "count", label: "How many", type: "number", min: 1, max: 60, step: 1, required: true }, { name: "formedOn", label: "Fertilised on", type: "date", required: true, max: today }]} initial={{ count: "", formedOn: today }} submit="List them" say="Embryos listed" send={() => ({ path: `/fertility/cycles/${now!.id}/embryos` })} onClose={close} />}
      {act?.what === "embryo" && <EmbryoStep e={act.e} action={act.action} onClose={close} />}
      {act?.what === "freeze" && <Freeze f={f} onClose={close} />}
      {act?.what === "out" && <TakeOut i={act.i} onClose={close} />}
      {act?.what === "book" && <BookPregnancy patient={f.patient} cycleId={act.cycleId} onClose={close} onDone={(g) => go(`/hospital/maternity/${g}`)} />}
    </>
  );
}

const kindName = (i: Pick<Frozen, "kind" | "quantity">) => (i.kind === "EMBRYO" ? "Embryo" : i.kind === "EGG" ? (i.quantity === 1 ? "1 egg" : `${i.quantity} eggs`) : `Sperm, ${i.quantity} ${i.quantity === 1 ? "vial" : "vials"},`);
const place = (i: Pick<Frozen, "tank" | "canister" | "position">) => `Tank ${i.tank}, canister ${i.canister}, position ${i.position}`;

function Steps({ cycle }: { cycle: Cycle }) {
  const path = PATH[cycle.kind] ?? [], order = STAGES.map(([k]) => k), at = order.indexOf(cycle.stage);
  return (
    <ol className="mb-5 flex flex-wrap gap-x-1.5 gap-y-2 text-sm" aria-label="Stage">
      {path.map((k) => { const done = order.indexOf(k) < at, here = k === cycle.stage; return <li key={k} aria-current={here ? "step" : undefined} className={clsx("inline-flex items-center gap-1 rounded-full px-3 py-1 font-semibold", here ? "bg-navy text-white" : done ? "bg-emerald-50 text-emerald-600" : "bg-cloud text-slate")}>{done && <Check className="size-3.5" aria-hidden />}{named(STAGES, k)}</li>; })}
    </ol>
  );
}

const CYCLE: F[] = [
  { name: "kind", label: "Treatment", type: "select", required: true, options: KINDS }, { name: "dayOne", label: "First day of the cycle", type: "date" }, { name: "eggSource", label: "Eggs", type: "select", required: true, options: [["OWN", "Her own"], ["DONOR", "Donor"]] },
  { name: "spermSource", label: "Sperm", type: "select", required: true, options: [["PARTNER", "Partner"], ["DONOR", "Donor"]], show: (v) => v.kind !== "EGG_FREEZING" },
  { name: "donorCode", label: "Donor's code", required: true, hint: "Never write the donor's name here.", show: (v) => v.eggSource === "DONOR" || v.spermSource === "DONOR" }, { name: "plan", label: "Plan", type: "textarea", wide: true },
];
const PLACE: F[] = [{ name: "tank", label: "Tank", required: true }, { name: "canister", label: "Canister", required: true }, { name: "position", label: "Position", required: true }, { name: "keepUntil", label: "Storage consent ends", type: "date" }];
const placeOf = (v: Values) => ({ tank: v.tank, canister: v.canister, position: v.position });

function Witness({ value, onChange }: { value: string; onChange: (v: string) => void }) {
  return <div><p className="label">Witnessed by</p><PersonPicker label="Witnessed by" value={value} onChange={onChange} /></div>;
}

function EmbryoStep({ e, action, onClose }: { e: Embryo; action: string; onClose: () => void }) {
  const [witness, setWitness] = useState("");
  const grade: F[] = [{ name: "stage", label: "Stage", placeholder: "Blastocyst" }, { name: "grade", label: "Grade", placeholder: "4AA" }];
  const note: F = { name: "note", label: action === "DISCARDED" ? "Why it is discarded" : "Note", type: "textarea", wide: true, required: action === "DISCARDED" };
  const fields = action === "FROZEN" ? [...grade, ...PLACE, note] : action === "DISCARDED" || action === "THAWED" ? [note] : [...grade, note];
  const title = { CHECKED: "Check and grade", BIOPSIED: "Take a biopsy of", FROZEN: "Freeze", THAWED: "Thaw", DISCARDED: "Discard" }[action];
  return <FormDialog title={`${title} embryo ${e.label}`} fields={fields} initial={valuesFrom(fields, e, { note: "" })} submit="Save" say="Recorded" onClose={onClose} send={(b, v) => ({ path: `/fertility/embryos/${e.id}`, body: { action, stage: b.stage ?? null, grade: b.grade ?? null, note: b.note, keepUntil: b.keepUntil ?? null, place: action === "FROZEN" ? placeOf(v) : null, witnessId: Number(witness) || null } })}>{action !== "CHECKED" && <Witness value={witness} onChange={setWitness} />}</FormDialog>;
}

function Freeze({ f, onClose }: { f: FertilityFile; onClose: () => void }) {
  const [witness, setWitness] = useState("");
  const fields: F[] = [{ name: "what", label: "What", type: "select", required: true, options: [["EGG", `Eggs of ${f.patient.fullName}`], ["SPERM", f.partner ? `Sperm of ${f.partner.fullName}` : "Donor sperm"]] }, { name: "label", label: "Label on the vial", required: true }, { name: "quantity", label: "How many eggs or vials", type: "number", min: 1, max: 200, step: 1, required: true }, ...PLACE];
  return <FormDialog title="Freeze eggs or sperm" fields={fields} initial={valuesFrom(fields, null, { what: "EGG", quantity: "1" })} submit="Save" say="Frozen and stored" onClose={onClose} send={(b, v) => ({ path: `/fertility/${f.id}/frozen`, body: { kind: b.what, partner: b.what === "SPERM" && !!f.partner, label: b.label, quantity: b.quantity, keepUntil: b.keepUntil, place: placeOf(v), witnessId: Number(witness) || null } })}><Witness value={witness} onChange={setWitness} /></FormDialog>;
}

function TakeOut({ i, onClose }: { i: Frozen; onClose: () => void }) {
  const [witness, setWitness] = useState("");
  const fields: F[] = [{ name: "action", label: "What is done", type: "select", required: true, options: i.embryoId ? [["MOVED", "Sent to another clinic"]] : [["THAWED", "Thawed for treatment"], ["MOVED", "Sent to another clinic"], ["DISCARDED", "Discarded"]] }, { name: "reason", label: "Details", type: "textarea", required: true, wide: true }];
  return <FormDialog title={`Take out ${i.label}`} intro={place(i)} fields={fields} initial={{ action: i.embryoId ? "MOVED" : "", reason: "" }} submit="Save" say="Recorded" onClose={onClose} send={(b) => ({ path: `/fertility/frozen/${i.id}/out`, body: { ...b, witnessId: Number(witness) || null } })}><Witness value={witness} onChange={setWitness} /></FormDialog>;
}

// ------------------------------------------------------------------ the store, the figures, and the patient's chart

function Store() {
  const go = useNavigate();
  const [q, setQ] = useState("");
  const store = useH<Frozen[]>("/fertility/store");
  const t = q.trim().toLowerCase(), rows = store.data?.filter((i) => !t || `${i.ownerName} ${i.fileNo} ${i.label} ${i.tank} ${i.canister} ${i.position}`.toLowerCase().includes(t));
  const ending = (store.data ?? []).filter((i) => i.daysLeft != null && i.daysLeft <= 60).length;
  return (
    <Card title="Frozen store" description="Storage consents that end soonest come first.">
      {ending > 0 && <div className="mb-4"><Alert tone="warning">{ending === 1 ? "1 storage consent has ended or ends" : `${ending} storage consents have ended or end`} within 60 days. Ask the couple what they want.</Alert></div>}
      <div className="mb-5"><input type="search" className="input py-2 text-sm sm:w-72" aria-label="Search the store" placeholder="Name, file, label or tank" value={q} onChange={(e) => setQ(e.target.value)} /></div>
      <List q={store} rows={rows} empty="Nothing in the store." onOpen={(i) => go(`/hospital/fertility/${i.fileId}`)} cols={[
        { head: "What", main: true, cell: (i) => <>{kindName(i)} {i.label}<span className="block text-xs font-normal text-slate">{i.ownerName}, {i.fileNo}</span></> }, { head: "Where", cell: (i) => place(i) }, { head: "Frozen", cell: (i) => date(i.frozenOn) },
        { head: "Consent ends", cell: (i) => (i.keepUntil ? <>{date(i.keepUntil)} {i.daysLeft! < 0 ? <Badge tone="red">Ended</Badge> : i.daysLeft! <= 60 && <Badge tone="gold">{i.daysLeft} days left</Badge>}</> : "No date set") },
      ]} />
    </Card>
  );
}

function Figures() {
  const { today } = useHospitalTime();
  const [range, setRange] = useState([addDays(today, -364), today]);
  const q = useH<{ now: Record<string, number>; kinds: { name: string; value: number }[]; outcomes: { name: string; value: number }[] }>(`/fertility/figures${query({ from: range[0], to: range[1] })}`, { keep: true });
  const n = q.data?.now, cycles = (v: number) => `${v} ${v === 1 ? "cycle" : "cycles"}`;
  return (
    <>
      {q.error && <Alert tone="error">{errorMessage(q.error)}</Alert>}
      {n && <Tiles><Tile label="Open files" value={n.couples} /><Tile label="In treatment" value={n.inTreatment} /><Tile label="Frozen embryos" value={n.frozenEmbryos} /><Tile label="Storage consents ending" value={n.consentEnding} warn={n.consentEnding > 0} note="Within 60 days" /></Tiles>}
      <div className="mb-5"><DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => setRange([a, b])} /></div>
      {n && <div className="grid items-start gap-6 lg:grid-cols-3">
        <Card title="In these dates"><Facts items={[["Egg collections", String(n.collections)], ["Embryo transfers", String(n.transfers)], ["Pregnant after a transfer", n.transfersKnown ? `${n.transfersPregnant} of ${n.transfersKnown} with a known result` : "No results yet"]]} /></Card>
        <Card title="Cycles started"><Bars rows={q.data!.kinds.map((k) => ({ ...k, name: named(KINDS, k.name) }))} show={cycles} /></Card>
        <Card title="How cycles ended"><Bars rows={q.data!.outcomes.map((k) => ({ ...k, name: named(OUTCOMES, k.name) }))} show={cycles} /></Card>
      </div>}
      {!n && !q.error && <Spinner />}
    </>
  );
}

export function FertilityCard({ id, name, male }: { id: number; name: string; male: boolean }) {
  const go = useNavigate();
  const q = useH<FileRow[]>(`/fertility/patients/${id}`);
  const [adding, setAdding] = useState(false);
  return (
    <Card title="Fertility" actions={!male && q.data && !q.data.some((f) => f.status === "OPEN" && f.patientId === id) && <Button size="sm" onClick={() => setAdding(true)}>Open a file</Button>}>
      <FileList q={q} rows={q.data} empty={<p className="text-sm text-slate">No fertility file.</p>} />
      {adding && <FileForm patient={{ id, fullName: name }} onClose={() => setAdding(false)} onDone={(f) => go(`/hospital/fertility/${f}`)} />}
    </Card>
  );
}
