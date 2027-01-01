import clsx from "clsx";
import { AlertTriangle, CheckCircle2, ScanLine } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { NumInput, SearchBox, type Shelf, ShelfExpiry, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { ItemPicker, List, query, ReasonDialog, Status, useH, useHospitalTime, useSave } from "../kit";
import { Chips, PatientBar, PersonPicker, waited, who, type EventRow, type MedLine, type Now, type Person } from "./shared";
import { TraceDialog } from "./trace";

interface Order { id: number; orderNo: string; patientId: number; patientNo: string; patientName: string; sex: string | null; dateOfBirth: string | null; clinicianName: string; departmentName: string | null; priority: string; orderedAt: string; status: string; inpatient: boolean; warehouseId: number | null; warehouseName: string | null; wardName: string | null; bedLabel: string | null; lines: Line[] }
interface Line extends MedLine, Shelf { itemId: number | null; itemName: string | null; dispensed: number; refills: number; alerts?: { kind: string; level: string; message: string; source: string; overrideReason: string | null; overrideByName: string | null }[]; history?: EventRow[]; batches?: { batchNo: string | null; expiryDate: string | null; daysLeft: number | null; quantity: number }[]; available?: number; controlledClass: string | null; storage: string | null }
interface Full extends Order { patient: Person & Partial<Now> & { allergies: string | null }; allergies: { substance: string; reaction: string | null; severity: string }[]; holding: { productId: number; productName: string; quantity: number; unitCode: string; dispensedOn: string; nextRefillDate: string; due: boolean }[]; dispensings: { id: number; dispenseNo: string; kind: string; givenByName: string; receivedByName: string | null; createdAt: string }[] }
const left = (l: Line) => Math.max(0, Number(l.quantity) * (1 + Number(l.refills ?? 0)) - Number(l.dispensed));
const closed = ["STOPPED", "CANCELLED", "REJECTED", "CLOSED_SHORT", "DISPENSED"];

export function Pharmacy() {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const view = params.get("view") ?? "WAITING";
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const list = useH<Order[]>(view === "RETURNS" ? null : `/clinical/pharmacy${query({ view, q: term })}`, { every: 20_000, keep: true });
  const open = Number(params.get("open"));
  return (
    <>
      <PageHeader title="Pharmacy" />
      <Tabs value={view} onChange={(v) => setParams({ view: v })} tabs={[{ value: "WAITING", label: "Prescriptions waiting" }, { value: "PARTIAL", label: "Partly given" }, { value: "DONE", label: "Finished" }, { value: "RETURNS", label: "Returns to inspect", hidden: !can("clinical.returns") }]} />
      {view === "RETURNS" ? <Returns /> : (
        <Card>
          <div className="mb-5"><SearchBox value={q} onChange={setQ} placeholder="Patient, number or medicine" /></div>
          {list.isLoading ? <Spinner /> : list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : !list.data?.length ? <Empty title={view === "WAITING" ? "No prescription is waiting" : "Nothing here"} /> : (
            <ul className="divide-y divide-line">
              {list.data.map((o) => (
                <li key={o.id} className="flex flex-wrap items-center gap-x-5 gap-y-2 py-4 first:pt-0">
                  <div className="min-w-52 flex-1"><p className="flex flex-wrap items-center gap-2"><b className="text-navy">{o.patientName}</b>{o.priority !== "ROUTINE" && <Badge tone="red">{o.priority === "STAT" ? "Now" : "Urgent"}</Badge>}<Badge tone={o.inpatient ? "navy" : "green"}>{o.inpatient ? [o.wardName, o.bedLabel && `bed ${o.bedLabel}`].filter(Boolean).join(", ") : "Outpatient"}</Badge></p><p className="text-sm text-slate">{[o.patientNo, who(o), o.clinicianName].filter(Boolean).join(" · ")}</p></div>
                  <ul className="min-w-56 flex-1 text-sm">{o.lines.map((l) => <li key={l.id}><span className="font-medium text-navy">{l.medicineName}</span> <span className="num text-slate">{Number(l.dispensed) > 0 ? `${Number(l.dispensed)} of ` : ""}{Number(l.quantity)} {l.unitCode}</span>{["CLARIFICATION", "UNAVAILABLE"].includes(l.status) && <span className="ml-1.5"><Status value={l.status} /></span>}</li>)}</ul>
                  <div className="flex items-center gap-3"><span className="text-xs text-slate" title={stamp(o.orderedAt)}>{["WAITING", "PARTIAL"].includes(view) ? waited(o.orderedAt) : stamp(o.orderedAt)}</span><Button size="sm" variant={view === "DONE" ? "secondary" : "primary"} onClick={() => setParams({ view, open: String(o.id) })}>{view === "DONE" ? "Open" : "Check and dispense"}</Button></div>
                </li>
              ))}
            </ul>
          )}
        </Card>
      )}
      {open > 0 && <Dispense id={open} onClose={() => setParams({ view })} />}
    </>
  );
}

function Dispense({ id, onClose }: { id: number; onClose: () => void }) {
  const { stamp } = useHospitalTime();
  const q = useH<Full>(`/clinical/pharmacy/${id}`);
  const [take, setTake] = useState<Record<number, { quantity: string; batchNo: string; early: string }>>({});
  const [sure, setSure] = useState(false);
  const [to, setTo] = useState(""), [nurse, setNurse] = useState(""), [by, setBy] = useState("PATIENT"), [code, setCode] = useState("");
  const [act, setAct] = useState<{ line: Line; action: string } | null>(null);
  const [match, setMatch] = useState<Line | null>(null);
  const [trace, setTrace] = useState<number | null>(null);
  const [early, setEarly] = useState<string | null>(null);
  const o = q.data;
  const of = (l: Line) => take[l.id] ?? { quantity: l.itemId && !closed.includes(l.status) && l.status !== "CLARIFICATION" ? String(Math.min(left(l), Number(l.quantity), Number(l.available ?? 0))) : "0", batchNo: "", early: "" };
  const giving = (o?.lines ?? []).filter((l) => Number(of(l).quantity) > 0);
  const save = useSave<void>(() => ({ path: `/clinical/pharmacy/${id}/dispense`, body: { warehouseId: o!.warehouseId, identityChecked: sure, receivedByName: o!.inpatient ? null : by === "PATIENT" ? o!.patientName : to, receivedByRelation: o!.inpatient ? null : by === "PATIENT" ? "Patient" : "Relative", receivedByEmployeeId: o!.inpatient ? Number(nurse) : null, lines: giving.map((l) => ({ lineId: l.id, quantity: Number(of(l).quantity), batchNo: of(l).batchNo || null, earlyReason: of(l).early || null })) } }), { say: (r) => `Dispensed, ${r.number}`, quiet: true, then: onClose });
  const accept = useSave<number>((line) => ({ path: `/clinical/prescription-lines/${line}/act`, body: { action: "ACCEPT" } }));
  const pair = useSave<number>((productId) => ({ path: `/clinical/prescription-lines/${match!.id}/match`, body: { productId } }), { say: "Stock item chosen", then: () => setMatch(null) });
  const set = (l: Line, p: Partial<{ quantity: string; batchNo: string; early: string }>) => setTake({ ...take, [l.id]: { ...of(l), ...p } });
  const refused = save.error instanceof ApiError ? save.error : null;
  const tooEarly = refused && /EARLY|REFILL/.test(refused.code);
  const due = (l: Line) => o?.holding.find((h) => h.productId === l.itemId && !h.due);
  const ready = giving.length > 0 && sure && (o?.inpatient ? !!nurse : by === "PATIENT" || to.trim().length > 1) && giving.every((l) => !due(l) || of(l).early.trim().length >= 5);
  return (
    <Dialog open onClose={onClose} size="xl" title={o ? `Prescription ${o.orderNo}` : "Prescription"} footer={o && o.lines.some((l) => !closed.includes(l.status)) ? <><Button variant="secondary" onClick={onClose}>Close</Button><Button disabled={!ready} loading={save.isPending} onClick={() => save.mutate()}>Dispense {giving.length > 0 && `${giving.length} medicine${giving.length > 1 ? "s" : ""}`}</Button></> : undefined}>
      {q.isLoading ? <Spinner /> : !o ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          <PatientBar p={{ ...o.patient, allergyList: o.allergies }} link={false} />
          <p className="-mt-3 text-sm text-slate">{o.clinicianName}, {stamp(o.orderedAt)} · from {o.warehouseName ?? "no pharmacy chosen"}</p>
          {o.holding.length > 0 && <Alert tone="info" title="The patient still has">{o.holding.map((h) => `${Number(h.quantity)} ${h.unitCode} ${h.productName}, next due ${date(h.nextRefillDate)}`).join("; ")}</Alert>}
          {o.lines.map((l) => {
            const t = of(l), wait = due(l), done = closed.includes(l.status), n = Number(t.quantity), short = n < left(l);
            return (
              <section key={l.id} className="rounded-2xl border border-line p-4" aria-label={l.medicineName}>
                <div className="flex flex-wrap items-start gap-3">
                  <div className="min-w-52 flex-1"><h3 className="flex flex-wrap items-center gap-2 font-bold">{l.medicineName}<Status value={l.status} />{l.controlledClass && <Badge tone="red">Controlled</Badge>}</h3><p className="text-sm text-slate">{Number(l.dose)} {l.doseUnit}, {l.route.toLowerCase()}, {l.frequency}, {l.durationDays} days{l.instructions && `. ${l.instructions}`}</p>
                    <p className="num mt-1 text-sm"><b className="text-navy">{Number(l.quantity)} {l.unitCode}</b> prescribed, {Number(l.dispensed)} dispensed, <span className={clsx(Number(l.available) < left(l) && "font-semibold text-danger")}>{Number(l.available ?? 0)} on the shelf</span></p>{l.itemId && <ShelfExpiry item={l} unit={l.unitCode} blank={Number(l.available) > 0 && <span className="text-xs text-slate">No expiry date recorded</span>} />}
                    {l.itemName && l.itemName !== l.medicineName && <p className="text-sm">Stock item: {l.itemName}</p>}{l.storage && <p className="text-xs text-slate">Storage: {l.storage}</p>}</div>
                  {!done && l.itemId && <div className="flex items-end gap-2"><label className="text-sm"><span className="label">Give now</span><span className="flex items-center gap-1.5"><NumInput label={`Give ${l.medicineName}`} className="w-24 text-lg font-bold" value={t.quantity} onChange={(v) => set(l, { quantity: v })} /><span className="text-slate">{l.unitCode}</span></span></label></div>}
                </div>
                {l.alerts?.map((a, i) => <p key={i} className={clsx("mt-2 flex items-start gap-2 rounded-lg px-3 py-2 text-sm", a.level === "HARD_STOP" ? "bg-danger-50 text-danger" : "bg-gold-50 text-[#8a5f00]")}><AlertTriangle className="mt-0.5 size-4 shrink-0" aria-hidden /><span>{a.message}{a.overrideReason && <span className="block text-xs">{a.overrideByName}: {a.overrideReason}</span>}</span></p>)}
                {!done && !l.itemId && <div className="mt-3"><Alert tone="warning">The doctor typed this name. Choose the item on your shelf. <button type="button" className="font-semibold underline" onClick={() => setMatch(l)}>Choose the item</button></Alert></div>}
                {!done && n > 0 && l.batches && l.batches.length > 1 && <div className="mt-3"><p className="label">Batch</p><Chips label="Batch" options={[["", "Earliest expiry"], ...l.batches.filter((b) => b.batchNo && (b.daysLeft ?? 0) >= 0).map((b) => [b.batchNo!, `${b.batchNo}, ${Number(b.quantity)} in stock${b.expiryDate ? `, expires ${date(b.expiryDate)} (${b.daysLeft} days)` : ""}`] as [string, string])]} value={t.batchNo} onChange={(batchNo) => set(l, { batchNo })} /></div>}
                {!done && n > 0 && wait && <div className="mt-3 rounded-xl bg-danger-50 p-3"><p className="mb-2 text-sm font-semibold text-danger">Not due until {date(wait.nextRefillDate)}. The patient received {Number(wait.quantity)} {wait.unitCode} on {date(wait.dispensedOn)}.</p><Input label="Why give it early?" value={t.early} hint="Kept permanently with your name, the time and the patient." onChange={(e) => set(l, { early: e.target.value })} /></div>}
                <div className="mt-3 flex flex-wrap gap-1.5">
                  {!done && l.status === "PENDING" && <Button size="sm" variant="secondary" loading={accept.isPending} onClick={() => accept.mutate(l.id)}>Accept</Button>}
                  {!done && <><Button size="sm" variant="ghost" onClick={() => setAct({ line: l, action: "CLARIFY" })}>Ask the doctor</Button><Button size="sm" variant="ghost" onClick={() => setAct({ line: l, action: "UNAVAILABLE" })}>Not available</Button><Button size="sm" variant="ghost" onClick={() => setAct({ line: l, action: Number(l.dispensed) > 0 ? "CLOSE_SHORT" : "REJECT" })}>{Number(l.dispensed) > 0 ? "Close the rest" : "Reject"}</Button></>}
                  <Button size="sm" variant="ghost" onClick={() => setTrace(l.id)}>Full story</Button>
                </div>
                {!done && l.itemId && n > 0 && short && <p className="mt-2 text-xs text-slate">{left(l) - n} {l.unitCode} will stay waiting.</p>}
              </section>
            );
          })}
          {o.dispensings.length > 0 && <div className="text-sm"><p className="label">Already dispensed</p><ul>{o.dispensings.map((d) => <li key={d.id}>{d.dispenseNo}, {stamp(d.createdAt)}, by {d.givenByName}{d.receivedByName && ` to ${d.receivedByName}`}</li>)}</ul></div>}
          {giving.length > 0 && (
            <section className="flex flex-col gap-4 rounded-2xl bg-cloud p-4">
              {o.inpatient ? <div><p className="label">Nurse collecting for the ward</p><PersonPicker can="clinical.nursing" label="Nurse collecting" value={nurse} onChange={setNurse} /></div> : <div className="flex flex-col gap-3"><p className="label !mb-0">Who is collecting?</p><Chips label="Who is collecting" options={[["PATIENT", "The patient"], ["OTHER", "Somebody else"]]} value={by} onChange={setBy} />{by === "OTHER" && <Input label="Their name" value={to} onChange={(e) => setTo(e.target.value)} />}</div>}
              <Field label="Check the patient" htmlFor="idc"><div className="flex flex-wrap items-center gap-3"><span className="relative"><ScanLine className="pointer-events-none absolute left-3 top-3 size-4 text-slate" aria-hidden /><input id="idc" className="input w-56 pl-9" placeholder="Scan or type patient ID" value={code} onChange={(e) => { setCode(e.target.value); if (e.target.value.trim().toUpperCase() === o.patient.patientNo.toUpperCase()) setSure(true); }} /></span><label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={sure} onChange={(e) => setSure(e.target.checked)} />Name and number checked</label>{sure && <CheckCircle2 className="size-5 text-emerald" aria-label="Checked" />}</div></Field>
              {code.trim().length >= o.patient.patientNo.length && code.trim().toUpperCase() !== o.patient.patientNo.toUpperCase() && <p className="text-sm font-semibold text-danger">This is not the patient on the prescription.</p>}
            </section>
          )}
          {refused && <Alert tone="error" title={tooEarly ? "Too early" : undefined}>{refused.message}{tooEarly && giving.length > 0 && !giving.some(due) && <span className="mt-2 block"><Input label="Why give it early?" value={early ?? ""} onChange={(e) => { setEarly(e.target.value); setTake(Object.fromEntries(giving.map((l) => [l.id, { ...of(l), early: e.target.value }]))); }} /></span>}</Alert>}
          {save.error && !refused && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        </div>
      )}
      {act && <ReasonDialog title={{ CLARIFY: "Ask the doctor about", UNAVAILABLE: "Not available:", REJECT: "Reject", CLOSE_SHORT: "Give no more of" }[act.action] + ` ${act.line.medicineName}`} field="note" label="Note for the doctor" submit="Send" path={`/clinical/prescription-lines/${act.line.id}/act`} extra={{ action: act.action }} say="The doctor has been told" onClose={() => setAct(null)} />}
      {match && <Dialog open onClose={() => setMatch(null)} title={`Which item is “${match.medicineName}”?`}><ItemPicker exclude={[]} store={o?.warehouseId ? String(o.warehouseId) : undefined} onPick={(s) => pair.mutate(s.id)} /><p className="mt-3 pb-40 text-sm text-slate">The doctor's words stay on the prescription.</p></Dialog>}
      {trace && <TraceDialog lineId={trace} onClose={() => setTrace(null)} />}
    </Dialog>
  );
}

interface Loss { id: number; lossNo: string; kind: string; productName: string; unitCode: string; batchNo: string | null; quantity: number; opened: boolean; reason: string; status: string; reportedByName: string; patientName: string; patientNo: string; departmentName: string | null; createdAt: string; decidedByName: string | null; decisionNote: string | null }
function Returns() {
  const { stamp } = useHospitalTime();
  const [all, setAll] = useState("AWAITING_INSPECTION");
  const q = useH<Loss[]>(`/clinical/losses${query({ status: all })}`);
  const [open, setOpen] = useState<[Loss, boolean] | null>(null);
  return (
    <Card>
      <div className="mb-4"><Chips label="Which" options={[["AWAITING_INSPECTION", "To inspect"], ["", "All returns and losses"]]} value={all} onChange={setAll} /></div>
      <List q={q} rows={q.data} cols={[{ head: "Medicine", main: true, cell: (r) => <>{Number(r.quantity)} {r.unitCode} {r.productName}<span className="block text-xs font-normal text-slate">{[r.lossNo, r.batchNo && `batch ${r.batchNo}`].filter(Boolean).join(" · ")}</span></> }, { head: "Patient", cell: (r) => `${r.patientName}, ${r.patientNo}` }, { head: "Why", cell: (r) => <>{r.reason}{r.opened && <span className="ml-1.5"><Badge tone="gold">Opened</Badge></span>}</> }, { head: "Reported by", cell: (r) => <>{r.reportedByName}<span className="block text-xs text-slate">{stamp(r.createdAt)}</span></> }, { head: "Status", cell: (r) => <><Status value={r.status} />{r.decidedByName && <span className="block text-xs text-slate">{r.decidedByName}: {r.decisionNote}</span>}</> }]}
        empty="Nothing to inspect" actions={(r) => r.status === "AWAITING_INSPECTION" && <>{!r.opened && <Button size="sm" onClick={() => setOpen([r, true])}>Back in stock</Button>}<Button size="sm" variant="secondary" onClick={() => setOpen([r, false])}>Destroy</Button></>} />
      {open && <ReasonDialog title={`${open[1] ? "Put back in stock" : "Destroy"}: ${Number(open[0].quantity)} ${open[0].unitCode} ${open[0].productName}`} field="note" label="What did you find?" submit={open[1] ? "Put back" : "Destroy"} danger={!open[1]} path={`/clinical/losses/${open[0].id}/inspect`} extra={{ restock: open[1] }} say="Recorded" onClose={() => setOpen(null)} />}
    </Card>
  );
}
