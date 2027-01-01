import clsx from "clsx";
import { AlertTriangle, Trash2 } from "lucide-react";
import { useState } from "react";
import { NumInput, useDebounced } from "../../../components/kit";
import { Alert, Button, Dialog, Input } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { query, useH, useSave } from "../kit";
import { Chips, TapList } from "./shared";
import { date } from "../../../lib/format";

export interface Medicine { productId: number | null; choiceId?: number; name: string; form: string; unitCode?: string; genericName?: string | null; strength?: string | null; route?: string | null; available: number; expiredQuantity?: number; nextExpiry?: string | null; daysLeft?: number | null; typed?: boolean; formulary?: string; allowsFraction?: boolean }
export interface Dose { key: string; productId: number | null; name: string; form: string; unitCode: string; available: number | null; each: string; strength: string; unit: string; route: string; frequency: string; days: string; quantity: string; rate: string; instructions: string; override: string }
export interface SafetyAlert { kind: string; level: "INFO" | "REVIEW" | "HARD_STOP"; message: string; source: string }

export const FREQUENCIES = [["OD", "Once a day"], ["BD", "Twice"], ["TDS", "3 times"], ["QDS", "4 times"], ["NOCTE", "At night"], ["Q4H", "Every 4 h"], ["Q6H", "Every 6 h"], ["Q8H", "Every 8 h"], ["Q12H", "Every 12 h"], ["WEEKLY", "Once a week"], ["AS_NEEDED", "When needed"], ["STAT", "Once, now"]] as const;
const PER_DAY: Record<string, number> = { OD: 1, NOCTE: 1, BD: 2, Q12H: 2, TDS: 3, Q8H: 3, QDS: 4, Q6H: 4, Q4H: 6 };
const UNITS: Record<string, string> = { TABLET: "tablet", CAPSULE: "capsule", INJECTION: "vial", FLUID: "bag", SYRUP: "bottle", DROPS: "bottle", CREAM: "tube", INHALER: "inhaler", SUPPOSITORY: "suppository" };
const ROUTES: Record<string, string[]> = { TABLET: ["Oral", "Under the tongue"], CAPSULE: ["Oral"], SYRUP: ["Oral"], INJECTION: ["Intravenous", "Intramuscular", "Subcutaneous"], FLUID: ["Intravenous"], CREAM: ["Topical", "Vaginal"], DROPS: ["Eye", "Ear", "Nose", "Oral"], INHALER: ["Inhaled"], SUPPOSITORY: ["Rectal", "Vaginal"] };
const routesOf = (form: string) => ROUTES[form] ?? ["Oral", "Intravenous", "Intramuscular", "Topical"];
/** Counted in the thing handed over: a tablet, a vial, a bag. Others are measured and last many doses. */
const counted = (form: string) => ["TABLET", "CAPSULE", "INJECTION", "FLUID", "SUPPOSITORY", "OTHER"].includes(form);
export const packOf = (form: string, n = 1) => { const u = UNITS[form] ?? "unit"; return n === 1 ? u : u === "suppository" ? "suppositories" : `${u}s`; };

export function startDose(m: Medicine): Dose {
  const form = m.form || "OTHER";
  return {
    key: m.productId ? `p${m.productId}` : `t${m.name.toLowerCase()}`, productId: m.productId ?? null, name: m.name, form, unitCode: m.unitCode ?? "", available: m.productId ? Number(m.available) : null, each: "1", strength: form === "FLUID" ? "500" : form === "SYRUP" ? "5" : "", unit: form === "INJECTION" ? "mg" : form === "CREAM" ? "application" : form === "DROPS" ? "drops" : form === "INHALER" ? "puffs" : form === "SYRUP" || form === "FLUID" ? "ml" : packOf(form),
    route: m.route && routesOf(form).includes(m.route) ? m.route : routesOf(form)[0], frequency: "", days: "", quantity: "", rate: "", instructions: "", override: "",
  };
}

function doses(d: Dose) {
  const days = Number(d.days) || 0;
  return d.frequency === "STAT" || d.frequency === "AS_NEEDED" ? 1 : d.frequency === "WEEKLY" ? Math.max(1, Math.ceil(days / 7)) : (PER_DAY[d.frequency] ?? 0) * days;
}
/** What the pharmacy is asked to hand over, unless the doctor sets it. */
export function total(d: Dose) {
  if (d.quantity) return Number(d.quantity);
  if (!counted(d.form)) return 1;
  return Math.ceil(Number(d.each || 0) * doses(d));
}
export function doseReady(d: Dose) {
  const days = d.frequency === "STAT" ? true : Number(d.days) >= 1;
  const amount = counted(d.form) ? Number(d.each) > 0 && (!["INJECTION", "FLUID"].includes(d.form) || Number(d.strength) > 0) : Number(d.strength) > 0;
  return !!d.frequency && days && amount && total(d) > 0 && (d.frequency !== "AS_NEEDED" || !!d.quantity || !counted(d.form));
}
export function lineOf(d: Dose) {
  const measured = !counted(d.form), q = total(d), n = Math.max(1, doses(d));
  const strong = ["INJECTION", "FLUID"].includes(d.form);
  return {
    productId: d.productId, name: d.productId ? null : d.name, form: d.form, dose: measured || strong ? Number(d.strength) : Number(d.each), doseUnit: measured || strong ? d.unit : packOf(d.form, Number(d.each)), unitsPerDose: measured ? Math.max(0.001, Math.round((q / n) * 1000) / 1000) : Number(d.each), route: d.route, frequency: d.frequency,
    rate: d.rate.trim() || null, durationDays: d.frequency === "STAT" ? 1 : Number(d.days), quantity: q, instructions: d.instructions.trim() || null, overrideReason: d.override.trim() || null,
  };
}
export function inWords(d: Dose) {
  const l = lineOf(d);
  return [`${l.dose} ${l.doseUnit}${["INJECTION", "FLUID"].includes(d.form) && Number(d.each) !== 1 ? ` (${d.each} ${packOf(d.form, 2)})` : ""}`, d.route.toLowerCase(), FREQUENCIES.find(([k]) => k === d.frequency)?.[1].toLowerCase(), d.rate, d.frequency !== "STAT" && `for ${d.days} day${d.days === "1" ? "" : "s"}`].filter(Boolean).join(", ");
}

export function PickMedicines({ chosen, onChange }: { chosen: Dose[]; onChange: (d: Dose[]) => void }) {
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const list = useH<Medicine[]>(`/clinical/medicines${query({ q: term })}`, { keep: true });
  const keyOf = (m: Medicine) => startDose(m).key;
  const toggle = (m: Medicine) => { const k = keyOf(m); onChange(chosen.some((c) => c.key === k) ? chosen.filter((c) => c.key !== k) : [...chosen, startDose(m)]); };
  return (
    <div className="flex flex-col gap-3">
      {chosen.length > 0 && <ul className="flex flex-wrap gap-2">{chosen.map((c) => <li key={c.key} className="inline-flex items-center gap-1 rounded-xl bg-emerald-50 py-1.5 pl-3 pr-1.5 text-sm font-semibold text-emerald-600">{c.name}<button type="button" className="rounded p-1 hover:text-danger" aria-label={`Remove ${c.name}`} onClick={() => onChange(chosen.filter((x) => x.key !== c.key))}><Trash2 className="size-3.5" /></button></li>)}</ul>}
      <TapList label="Medicines" placeholder="Search medicines" loading={list.isFetching && !list.data} onSearch={setQ} chosen={chosen.map((c) => c.key)} typeWord="medicine" onType={(name) => { const m = { productId: null, name, form: "OTHER", available: 0 }; if (!chosen.some((c) => c.key === keyOf(m))) onChange([...chosen, startDose(m)]); }}
        options={(list.data ?? []).map((m) => ({ key: keyOf(m), name: m.name, warn: !m.typed && Number(m.available) <= 0, note: m.typed ? "Typed before, not in the store" : Number(m.available) > 0 ? `${[m.genericName !== m.name && m.genericName, m.strength].filter(Boolean).join(" ")}${m.genericName || m.strength ? " · " : ""}${Number(m.available)} ${m.unitCode} in the pharmacy${m.nextExpiry ? `, expires ${date(m.nextExpiry)}, ${m.daysLeft} days left` : ""}` : Number(m.expiredQuantity) > 0 ? "Only expired stock left" : "Out of stock" }))}
        onToggle={(o) => { const m = list.data?.find((x) => keyOf(x) === o.key); if (m) toggle(m); }} />
    </div>
  );
}

const DAYS = [["1", "1 day"], ["3", "3"], ["5", "5"], ["7", "7"], ["10", "10"], ["14", "14"], ["30", "30"]] as const;
const FORMS = [["TABLET", "Tablet"], ["CAPSULE", "Capsule"], ["SYRUP", "Syrup"], ["INJECTION", "Injection"], ["FLUID", "Drip"], ["CREAM", "Cream"], ["DROPS", "Drops"], ["OTHER", "Other"]] as const;

/** One medicine, asked the way its form needs: tablets by number, injections by strength and route, drips by volume and time. */
export function DoseForm({ d, onChange, alerts }: { d: Dose; onChange: (d: Dose) => void; alerts?: SafetyAlert[] }) {
  const set = (p: Partial<Dose>) => onChange({ ...d, ...p });
  const q = doseReady(d) ? total(d) : null;
  const short = d.available !== null && q !== null && q > d.available;
  const ask = (label: string, body: React.ReactNode) => <div><p className="label">{label}</p>{body}</div>;
  const number = (label: string, key: "each" | "strength" | "days" | "quantity", quick: readonly (readonly [string, string])[], after?: string) => <div className="flex flex-wrap items-center gap-2"><Chips label={label} options={quick} value={d[key]} onChange={(v) => set({ [key]: v })} /><NumInput label={label} className="w-20 !py-2" value={d[key]} onChange={(v) => set({ [key]: v })} />{after && <span className="text-sm text-slate">{after}</span>}</div>;
  const stop = alerts?.some((a) => a.level === "HARD_STOP");
  return (
    <section className={clsx("rounded-2xl border p-4 sm:p-5", stop ? "border-danger/50" : "border-line")} aria-label={d.name}>
      <h3 className="mb-4 flex flex-wrap items-baseline justify-between gap-2 text-base font-bold">{d.name}{q !== null && <span className={clsx("num text-sm font-semibold", short ? "text-danger" : "text-emerald-600")}>{q} {packOf(d.form, q)} in all{short && `, only ${d.available} in the pharmacy`}</span>}</h3>
      <div className="flex flex-col gap-4">
        {!d.productId && ask("What kind of medicine is it?", <Chips label="Form" options={FORMS} value={d.form as "TABLET"} onChange={(f) => onChange({ ...startDose({ productId: null, name: d.name, form: f, available: 0 }), frequency: d.frequency, days: d.days, instructions: d.instructions })} />)}
        {["TABLET", "CAPSULE", "SUPPOSITORY", "OTHER"].includes(d.form) && ask(`How many ${packOf(d.form, 2)} each time?`, number("Each time", "each", [["1", "1"], ["2", "2"], ["3", "3"]]))}
        {d.form === "INJECTION" && <>{ask("Strength each time", <div className="flex flex-wrap items-center gap-2"><NumInput label="Strength each time" className="w-28 !py-2" value={d.strength} onChange={(v) => set({ strength: v })} /><Chips label="Unit" options={[["mg", "mg"], ["g", "g"], ["ml", "ml"], ["IU", "IU"], ["mcg", "mcg"]]} value={d.unit} onChange={(unit) => set({ unit })} /></div>)}{ask("Vials or ampoules each time", number("Vials each time", "each", [["1", "1"], ["2", "2"]]))}</>}
        {d.form === "FLUID" && <>{ask("Volume each time", number("Volume", "strength", [["100", "100"], ["250", "250"], ["500", "500"], ["1000", "1000"]], "ml"))}{ask("Packs each time", number("Packs each time", "each", [["1", "1"], ["2", "2"]]))}{ask("Run it over", <div className="flex flex-wrap items-center gap-2"><Chips label="Run over" options={[["over 1 hour", "1 h"], ["over 4 hours", "4 h"], ["over 6 hours", "6 h"], ["over 8 hours", "8 h"], ["over 12 hours", "12 h"]]} value={d.rate} onChange={(rate) => set({ rate })} /><input className="input w-40 py-2" aria-label="Rate" placeholder="or type a rate" value={d.rate} onChange={(e) => set({ rate: e.target.value })} /></div>)}</>}
        {!counted(d.form) && ask(d.form === "SYRUP" ? "How many ml each time?" : `How many ${d.unit}${d.unit === "application" ? "s" : ""} each time?`, number("Each time", "strength", d.form === "SYRUP" ? [["2.5", "2.5"], ["5", "5"], ["10", "10"], ["15", "15"]] : [["1", "1"], ["2", "2"], ["3", "3"]]))}
        {routesOf(d.form).length > 1 && ask("How is it given?", <Chips label="Route" options={routesOf(d.form).map((r) => [r, r] as const)} value={d.route} onChange={(route) => set({ route })} />)}
        {ask("How often?", <Chips label="How often" options={FREQUENCIES} value={d.frequency as "OD"} onChange={(frequency) => set({ frequency, days: frequency === "STAT" ? "1" : d.days })} />)}
        {d.frequency !== "STAT" && ask("For how many days?", number("Days", "days", DAYS))}
        {(d.frequency === "AS_NEEDED" || !counted(d.form)) && ask(`How many ${packOf(d.form, 2)} to give?`, number("Quantity", "quantity", [["1", "1"], ["2", "2"], ["10", "10"]]))}
        <div><p className="label">Instructions (optional)</p><div className="flex flex-col gap-2"><Chips label="Instructions" options={[["After food", "After food"], ["Before food", "Before food"], ["At bedtime", "At bedtime"], ["Finish the course", "Finish the course"]]} value={d.instructions.split(". ")} onChange={(v) => { const has = d.instructions.split(". ").filter(Boolean); set({ instructions: (has.includes(v) ? has.filter((x) => x !== v) : [...has, v]).join(". ") }); }} /><input className="input py-2" aria-label="Other instructions" placeholder="Anything else" maxLength={500} value={d.instructions} onChange={(e) => set({ instructions: e.target.value })} /></div></div>
        {alerts?.map((a, i) => <p key={i} className={clsx("flex items-start gap-2 rounded-xl px-3.5 py-2.5 text-sm", a.level === "HARD_STOP" ? "bg-danger-50 font-semibold text-danger" : a.level === "REVIEW" ? "bg-gold-50 text-[#8a5f00]" : "bg-cloud text-slate")}><AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden /><span>{a.message}<span className="block text-xs font-normal opacity-80">{a.source}</span></span></p>)}
        {stop && <Input label="Why prescribe it anyway?" value={d.override} hint="Kept on the record with your name." onChange={(e) => set({ override: e.target.value })} />}
      </div>
    </section>
  );
}

/** Warnings come from the patient's record and the hospital's own rules; none are invented here. */
export function useSafety(patientId: number, list: Dose[], on: boolean) {
  const ready = list.filter(doseReady);
  const send = useSave<void, SafetyAlert[][]>(() => ({ path: "/clinical/prescriptions/check", body: { patientId, lines: ready.map((d) => ({ ...lineOf(d), overrideReason: null })) } }), { quiet: true });
  const sign = JSON.stringify(ready.map((d) => [d.key, lineOf({ ...d, override: "" })]));
  const [seen, setSeen] = useState<{ sign: string; keys: string[]; rows: SafetyAlert[][] } | null>(null);
  const check = () => on && ready.length > 0 && !send.isPending ? send.mutateAsync().then((rows) => setSeen({ sign, keys: ready.map((d) => d.key), rows })) : Promise.resolve();
  const of = (k: string) => { const i = seen?.keys.indexOf(k) ?? -1; return i >= 0 ? seen!.rows[i] : undefined; };
  return { check, of, fresh: seen?.sign === sign, pending: send.isPending, error: send.error, blocked: list.some((d) => of(d.key)?.some((a) => a.level === "HARD_STOP") && d.override.trim().length < 5) };
}

/** For a patient already on the ward, outside a consultation. */
export function PrescribeDialog({ patientId, name, encounterId, onClose }: { patientId: number; name: string; encounterId?: number | null; onClose: () => void }) {
  const [list, setList] = useState<Dose[]>([]);
  const [step, setStep] = useState(0);
  const [priority, setPriority] = useState("ROUTINE");
  const safety = useSafety(patientId, list, true);
  const save = useSave<void>(() => ({ path: "/clinical/prescriptions", body: { patientId, encounterId: encounterId ?? null, priority, lines: list.map(lineOf) } }), { say: (r) => `Sent to the pharmacy, ${r.number}`, quiet: true, then: onClose });
  const all = list.length > 0 && list.every(doseReady);
  return (
    <Dialog open onClose={onClose} size="xl" title={`Prescribe for ${name}`} footer={step === 0 ? <><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!list.length} onClick={() => setStep(1)}>Next, doses</Button></>
      : <><Button variant="secondary" onClick={() => setStep(0)}>Back</Button>{safety.fresh ? <Button disabled={!all || safety.blocked} loading={save.isPending} onClick={() => save.mutate()}>Sign and send</Button> : <Button disabled={!all} loading={safety.pending} onClick={() => safety.check()}>Check safety</Button>}</>}>
      {step === 0 ? <PickMedicines chosen={list} onChange={setList} /> : <div className="flex flex-col gap-4"><Chips label="Priority" options={[["ROUTINE", "Routine"], ["URGENT", "Urgent"], ["STAT", "Now"]]} value={priority} onChange={setPriority} />{list.map((d) => <DoseForm key={d.key} d={d} alerts={safety.of(d.key)} onChange={(n) => setList(list.map((x) => (x.key === d.key ? n : x)))} />)}
        {safety.fresh && !list.some((d) => safety.of(d.key)?.length) && <Alert tone="success">No warning in the patient's record or the hospital's rules.</Alert>}{(safety.error || save.error) && <Alert tone="error">{errorMessage(save.error ?? safety.error)}</Alert>}</div>}
    </Dialog>
  );
}
