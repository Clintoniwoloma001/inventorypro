import clsx from "clsx";
import { useId, useState, type ReactNode } from "react";
import { Alert, Badge, Button, Dialog, Field, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { PersonPicker, usePeople } from "../clinical/shared";
import { bodyFrom, type F, Fields, ReasonDialog, useH, useHospitalTime, useSave, type Values } from "../kit";

export interface RecordField { key: string; label: string; type: "NUMBER" | "TEXT" | "LONG" | "CHOICE" | "YESNO" | "DATE"; unit: string | null; min: number | null; max: number | null; choices: string[] | null; required: boolean }
export interface RecordForm { kind: string; label: string; of: "PREGNANCY" | "PATIENT" | "FILE" | "CYCLE"; does: string; witness: boolean; fields: RecordField[] }
export interface Entry { id: number; kind: string; patientId: number; cycleId: number | null; happenedAt: string; data: Record<string, string | number | boolean>; nextOn: string | null; authorName: string; witnessName: string | null; voidReason: string | null; voidedByName: string | null; mine: boolean }

/** The forms come from the server, which checks every entry against the same list. */
export const useForms = () => useH<RecordForm[]>("/specialty/forms").data;
export const useDoctors = () => (usePeople("clinical.consult").data ?? []).map((p) => [p.id, p.fullName] as [number, string]);

export const fieldsOf = (form: RecordForm): F[] => form.fields.map((f) => ({
  name: f.key, label: f.unit ? `${f.label} (${f.unit})` : f.label, required: f.required, wide: f.type === "LONG", min: f.min ?? undefined, max: f.max ?? undefined,
  type: f.type === "NUMBER" ? "number" : f.type === "LONG" ? "textarea" : f.type === "DATE" ? "date" : f.type === "CHOICE" || f.type === "YESNO" ? "select" : "text",
  options: f.type === "YESNO" ? [["true", "Yes"], ["false", "No"]] : f.choices?.map((c) => [c, c]),
}));

/** What was typed, as the moment it means on the hospital's clock rather than the phone's. */
export function momentOf(typed: string, local: (v: unknown) => string): string {
  const guess = new Date(`${typed}:00Z`).getTime();
  const shown = new Date(`${local(new Date(guess).toISOString())}:00Z`).getTime();
  return new Date(guess - (shown - guess)).toISOString();
}

/** Entries after which the patient is normally asked to come back. */
const RETURNS = ["ANTENATAL", "OBSTETRIC_SCAN", "POSTNATAL_MOTHER", "POSTNATAL_BABY", "GYNAE_HISTORY", "GYNAE_SCAN", "CERVICAL_SCREEN", "CONTRACEPTION", "GYNAE_PROCEDURE", "FERTILITY_TEST", "FOLLICLE_SCAN", "TRIGGER", "TRANSFER", "INSEMINATION", "PREGNANCY_TEST", "EARLY_SCAN"];

/** One entry. {@code wrap} puts it inside a larger request, such as a transfer with its embryos. */
export function EntryDialog({ form, title, path, wrap, ready = true, children, onClose }: { form: RecordForm; title?: string; path: string; wrap?: (entry: object) => unknown; ready?: boolean; children?: ReactNode; onClose: () => void }) {
  const { local } = useHospitalTime();
  const id = useId();
  const [now] = useState(() => local(new Date().toISOString()));
  const [v, setV] = useState<Values>({});
  const [at, setAt] = useState(now);
  const [next, setNext] = useState("");
  const [witness, setWitness] = useState("");
  const fields = fieldsOf(form);
  const save = useSave<void>(() => {
    const entry = { kind: form.kind, at: at === now ? null : momentOf(at, local), data: bodyFrom(fields, v), nextOn: next || null, witnessId: witness ? Number(witness) : null };
    return { path, body: wrap ? wrap(entry) : entry };
  }, { say: `${form.label} recorded`, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={title ?? form.label} size="lg" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form={id} loading={save.isPending} disabled={!ready || (form.witness && !witness)}>Save</Button></>}>
      <form id={id} className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {children}
        <Fields plain fields={fields} values={v} set={setV} />
        <div className="grid gap-4 border-t border-line pt-4 sm:grid-cols-2">
          <Field label="When" htmlFor={`${id}-at`}><input id={`${id}-at`} type="datetime-local" required className="input" max={now} value={at} onChange={(e) => setAt(e.target.value)} /></Field>
          {RETURNS.includes(form.kind) && <Field label="Next visit" htmlFor={`${id}-next`}><input id={`${id}-next`} type="date" className="input" min={at.slice(0, 10)} value={next} onChange={(e) => setNext(e.target.value)} /></Field>}
          {form.witness && <div><p className="label">Witnessed by (required)</p><PersonPicker label="Witnessed by" value={witness} onChange={setWitness} /></div>}
        </div>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

export function entryValue(f: RecordField, v: string | number | boolean) {
  return f.type === "YESNO" ? (v ? "Yes" : "No") : f.type === "DATE" ? date(v) : `${v}${f.unit ? (f.unit.startsWith("/") || f.unit === "%" ? f.unit : ` ${f.unit}`) : ""}`;
}

/** Blood pressure reads as one value, the way it is said. */
export function entryFacts(form: RecordForm | undefined, data: Entry["data"]): [string, string, boolean][] {
  const fields = form?.fields ?? [], both = data.systolic !== undefined && data.diastolic !== undefined;
  return fields.filter((f) => data[f.key] !== undefined && !(both && f.key === "diastolic")).map((f) => (both && f.key === "systolic" ? ["Blood pressure", `${data.systolic}/${data.diastolic} mmHg`, false] : [f.label, entryValue(f, data[f.key]), f.type === "LONG"]));
}

/** Signed entries, newest first. One that was wrong stays, crossed out, with the reason. */
export function Entries({ rows, forms, voidPath, empty = "Nothing recorded yet.", name }: { rows: Entry[]; forms: RecordForm[] | undefined; voidPath: string; empty?: string; name?: (e: Entry) => string | null }) {
  const { stamp } = useHospitalTime();
  const [strike, setStrike] = useState<Entry | null>(null);
  if (!forms) return <Spinner />;
  if (!rows.length) return <p className="text-sm text-slate">{empty}</p>;
  const of = (e: Entry) => forms.find((f) => f.kind === e.kind);
  return (
    <>
      <ol className="flex flex-col divide-y divide-line">
        {rows.map((e) => {
          const facts = entryFacts(of(e), e.data);
          return (
            <li key={e.id} className="py-4 first:pt-0 last:pb-0">
              <div className="flex flex-wrap items-baseline gap-x-3 gap-y-1">
                <h3 className={clsx("text-base font-bold", e.voidReason && "text-slate line-through")}>{of(e)?.label ?? e.kind}{name?.(e) && <span className="font-normal text-slate">, {name(e)}</span>}</h3>
                <span className="text-xs text-slate"><span className="num">{stamp(e.happenedAt)}</span>, {e.authorName}{e.witnessName && `. Witnessed by ${e.witnessName}`}</span>
                {e.mine && !e.voidReason && <button type="button" className="ml-auto text-xs font-semibold text-slate hover:text-danger hover:underline" onClick={() => setStrike(e)}>Cross out</button>}
              </div>
              {e.voidReason && <p className="mt-1 text-sm text-danger">Crossed out by {e.voidedByName}: {e.voidReason}</p>}
              <dl className={clsx("mt-2 flex flex-wrap gap-x-6 gap-y-2 text-sm", e.voidReason && "opacity-60")}>
                {facts.filter((x) => !x[2]).map(([k, v]) => <div key={k}><dt className="text-xs text-slate">{k}</dt><dd className="font-medium text-navy">{v}</dd></div>)}
                {facts.filter((x) => x[2]).map(([k, v]) => <div key={k} className="w-full max-w-prose"><dt className="text-xs text-slate">{k}</dt><dd className="whitespace-pre-wrap">{v}</dd></div>)}
              </dl>
              {e.nextOn && !e.voidReason && <p className="mt-2 text-sm">Next visit <b className="text-navy">{date(e.nextOn)}</b></p>}
            </li>
          );
        })}
      </ol>
      {strike && <ReasonDialog title={`Cross out this ${of(strike)?.label.toLowerCase() ?? "entry"}?`} intro="It stays on the record with a line through it and your reason." submit="Cross it out" danger path={`${voidPath}/${strike.id}/void`} say="Crossed out" onClose={() => setStrike(null)} />}
    </>
  );
}

export const age = (g: { weeks: number; days: number }) => `${g.weeks} weeks${g.days ? ` ${g.days} ${g.days === 1 ? "day" : "days"}` : ""}`;

/** A return date that has gone by stands out. */
export function NextOn({ on }: { on: string | null }) {
  const { today } = useHospitalTime();
  if (!on) return <span className="text-slate">None set</span>;
  return on.slice(0, 10) < today ? <Badge tone="red">{date(on)}, passed</Badge> : on.slice(0, 10) === today ? <Badge tone="gold">Today</Badge> : <>{date(on)}</>;
}

/** Why an administrator sees totals and nothing else here, and who can change it. */
export function ClinicalOnly({ what, who, children }: { what: string; who: string; children?: ReactNode }) {
  return <div className="mb-6"><Alert title={`${what} are open to clinical staff only`}>Your account sees the totals. {who} and the hospital's owner can open and add the records. If you need them too, ask the owner to give you one of those roles under Users and roles.{children}</Alert></div>;
}
