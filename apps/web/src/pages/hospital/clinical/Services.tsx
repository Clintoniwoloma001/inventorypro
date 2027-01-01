import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { Attachments, FormDialog, List, query, ReasonDialog, sentence, Status, useH, useHospitalTime, useSave } from "../kit";
import { AdmitDialog } from "./Chart";
import { Chips, PatientPicker, PersonPicker, usedBody, UsedItems, useMyStores, waited, who, type Used, type Ward } from "./shared";

interface Order { id: number; orderNo: string; kind: string; title: string; priority: string; status: string; indication: string | null; instructions: string | null; orderedAt: string; clinicianName: string; inpatient: boolean; patientId: number; patientNo: string; patientName: string; sex: string | null; dateOfBirth: string | null; findings: string | null; conclusion: string | null; reportedBy: string | null; versionNo: number | null }

/** Scans, procedures and referrals, waiting for whoever carries them out. */
export function Services() {
  const { stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const view = params.get("view") ?? "WAITING";
  const q = useH<Order[]>(`/clinical/services?view=${view}`, { every: 30_000, keep: true });
  const [cancel, setCancel] = useState<Order | null>(null);
  const start = useSave<number, unknown>((id) => ({ path: `/clinical/orders/${id}/act`, body: { action: "START" } }), { say: "Started" });
  const open = q.data?.find((o) => String(o.id) === params.get("open"));
  return (
    <>
      <PageHeader title="Scans and services" />
      <Tabs value={view} onChange={(v) => setParams({ view: v })} tabs={[{ value: "WAITING", label: "Waiting" }, { value: "DONE", label: "Finished" }]} />
      <Card><List q={q} rows={q.data} cols={[{ head: "Request", main: true, cell: (r) => <>{r.title}<span className="block text-xs font-normal text-slate">{r.orderNo}, {sentence(r.kind).toLowerCase()}</span></> }, { head: "Patient", cell: (r) => <>{r.patientName}<span className="block text-xs text-slate">{[r.patientNo, who(r)].filter(Boolean).join(" · ")}</span></> }, { head: "Asked by", cell: (r) => <>{r.clinicianName}<span className="block text-xs text-slate">{stamp(r.orderedAt)}</span></> }, { head: "Why", cell: (r) => r.indication ?? "—" }, { head: "Status", cell: (r) => <span className="flex flex-wrap gap-1"><Status value={r.status} />{r.priority !== "ROUTINE" && <Badge tone="red">{r.priority === "STAT" ? "Now" : "Urgent"}</Badge>}</span> }]} empty="No requests"
        actions={(r) => <>{["PENDING", "ACCEPTED"].includes(r.status) && <Button size="sm" variant="secondary" onClick={() => start.mutate(r.id)}>Start</Button>}<Button size="sm" onClick={() => setParams({ view, open: String(r.id) })}>{r.findings ? "Open report" : "Write report"}</Button>{["PENDING", "ACCEPTED"].includes(r.status) && <Button size="sm" variant="ghost" onClick={() => setCancel(r)}>Cannot do</Button>}</>} /></Card>
      {open && <ReportDialog o={open} onClose={() => setParams({ view })} />}
      {cancel && <ReasonDialog title={`Cannot do ${cancel.title}?`} field="note" submit="Tell the doctor" path={`/clinical/orders/${cancel.id}/act`} extra={{ action: "REJECT" }} say="The doctor has been told" onClose={() => setCancel(null)} />}
    </>
  );
}

function ReportDialog({ o, onClose }: { o: Order; onClose: () => void }) {
  const [f, setF] = useState({ findings: o.findings ?? "", conclusion: o.conclusion ?? "", reason: "" });
  const save = useSave<void, unknown>(() => ({ path: `/clinical/orders/${o.id}/report`, body: { findings: f.findings, conclusion: f.conclusion || null, reason: f.reason || null } }), { say: "Report signed and sent", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title={`${o.title}, ${o.patientName}`} footer={<><Button variant="secondary" onClick={onClose}>Close</Button><Button disabled={!f.findings.trim() || (!!o.findings && f.reason.trim().length < 5)} loading={save.isPending} onClick={() => save.mutate()}>{o.findings ? "Sign the correction" : "Sign and send"}</Button></>}>
      <div className="flex flex-col gap-4">{o.instructions && <p className="text-sm">{o.instructions}</p>}<Field label="Findings" htmlFor="rf"><textarea id="rf" rows={6} className="input" value={f.findings} onChange={(e) => setF({ ...f, findings: e.target.value })} /></Field><Field label="Conclusion (optional)" htmlFor="rc"><textarea id="rc" rows={2} className="input" value={f.conclusion} onChange={(e) => setF({ ...f, conclusion: e.target.value })} /></Field>{o.findings && <Input label="Why is it being corrected?" value={f.reason} hint={`Signed by ${o.reportedBy}. The earlier report stays on the record.`} onChange={(e) => setF({ ...f, reason: e.target.value })} />}<Attachments type="ORDER" id={o.id} canAdd title="Images and documents" />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

// ------------------------------------------------------------------ theatre

interface Operation { id: number; procedureNo: string; name: string; status: string; patientId: number; patientNo: string; patientName: string; sex: string | null; dateOfBirth: string | null; allergies: string | null; surgeonName: string | null; theatreName: string | null; theatreStoreId: number | null; anaesthesia: string | null; team: string | null; encounterId: number | null; admissionId: number | null; admissionStatus: string | null; wardName: string | null; scheduledAt: string | null; startedAt: string | null; endedAt: string | null; findings: string | null; postOpPlan: string | null; complications: string | null; itemsValue: number; itemsRecorded: number }

export function Theatre() {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [view, setView] = useState("OPEN");
  const q = useH<Operation[]>(`/clinical/procedures?view=${view}`, { every: 30_000, keep: true });
  const [adding, setAdding] = useState(false);
  const [items, setItems] = useState<Operation | null>(null);
  const [finish, setFinish] = useState<Operation | null>(null);
  const [cancel, setCancel] = useState<Operation | null>(null);
  const [admit, setAdmit] = useState<Operation | null>(null);
  const step = useSave<{ id: number; step: string }, unknown>((v) => ({ path: `/clinical/procedures/${v.id}/step`, body: { step: v.step } }), { say: "Recorded" });
  return (
    <>
      <PageHeader title="Theatre" actions={can("clinical.theatre") && <Button onClick={() => setAdding(true)}>Book an operation</Button>} />
      <Tabs value={view} onChange={setView} tabs={[{ value: "OPEN", label: "Today and next" }, { value: "DONE", label: "Finished" }]} />
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !q.data?.length ? <Card><Empty title="No operations" /></Card> : (
        <div className="flex flex-col gap-4">{q.data.map((o) => (
          <section key={o.id} className="card p-5" aria-label={o.name}>
            <div className="flex flex-wrap items-start gap-x-6 gap-y-3">
              <div className="min-w-64 flex-1"><p className="flex flex-wrap items-center gap-2"><b className="font-display text-lg text-navy">{o.name}</b><Status value={o.status} /></p><p className="text-sm"><Link to={`/hospital/clinical/patients/${o.patientId}`} className="font-semibold text-navy hover:underline">{o.patientName}</Link> <span className="text-slate">{[o.patientNo, who(o)].filter(Boolean).join(" · ")}</span></p>{o.allergies && !/^(none|no|nil)/i.test(o.allergies) && <p className="text-sm font-semibold text-danger">Allergies: {o.allergies}</p>}<p className="mt-1 text-sm text-slate">{[o.theatreName, o.surgeonName, o.anaesthesia, o.scheduledAt && stamp(o.scheduledAt), o.status === "IN_THEATRE" && o.startedAt && `in theatre ${waited(o.startedAt)}`].filter(Boolean).join(" · ")}</p>{o.findings && <p className="mt-1 whitespace-pre-wrap text-sm">{o.findings}</p>}</div>
              <div className="text-sm"><p className="text-slate">Items used</p><p className={Number(o.itemsRecorded) ? "font-semibold text-navy" : "font-semibold text-danger"}>{Number(o.itemsRecorded) ? `${o.itemsRecorded} record${Number(o.itemsRecorded) > 1 ? "s" : ""}` : "Not recorded"}</p>{["RECOVERY", "COMPLETED"].includes(o.status) && <p className="mt-1">{o.admissionStatus === "ADMITTED" ? <>Inpatient, {o.wardName}</> : "Not on a ward"}</p>}</div>
              <div className="flex flex-wrap gap-2">
                {o.status === "SCHEDULED" && <><Button size="sm" loading={step.isPending} onClick={() => step.mutate({ id: o.id, step: "START" })}>Enter theatre</Button><Button size="sm" variant="ghost" onClick={() => setCancel(o)}>Cancel</Button></>}
                {o.status === "IN_THEATRE" && <Button size="sm" loading={step.isPending} onClick={() => step.mutate({ id: o.id, step: "RECOVERY" })}>To recovery</Button>}
                {["IN_THEATRE", "RECOVERY"].includes(o.status) && <Button size="sm" variant="secondary" onClick={() => setFinish(o)}>Write the note and finish</Button>}
                {["IN_THEATRE", "RECOVERY", "COMPLETED"].includes(o.status) && can("hospital.stock.use") && <Button size="sm" variant={Number(o.itemsRecorded) ? "secondary" : "primary"} onClick={() => setItems(o)}>Record items used</Button>}
                {["RECOVERY", "COMPLETED"].includes(o.status) && o.admissionStatus !== "ADMITTED" && can("clinical.queue", "clinical.consult") && <Button size="sm" variant="secondary" onClick={() => setAdmit(o)}>Admit to a ward</Button>}
              </div>
            </div>
          </section>
        ))}</div>
      )}
      {adding && <BookOperation onClose={() => setAdding(false)} />}
      {items && <OperationItems o={items} onClose={() => setItems(null)} />}
      {finish && <FormDialog title={`Finish ${finish.name}`} size="lg" fields={[{ name: "findings", label: "What was found and done", type: "textarea", required: true, wide: true }, { name: "postOpPlan", label: "Plan after the operation", type: "textarea", wide: true }, { name: "complications", label: "Complications", type: "textarea", wide: true }]} initial={{ findings: finish.findings ?? "", postOpPlan: finish.postOpPlan ?? "", complications: finish.complications ?? "" }} submit="Sign and finish" say="Operation finished" onClose={() => setFinish(null)} send={(b) => ({ path: `/clinical/procedures/${finish.id}/step`, body: { step: "COMPLETE", ...b } })} />}
      {cancel && <ReasonDialog title={`Cancel ${cancel.name}?`} danger submit="Cancel the operation" path={`/clinical/procedures/${cancel.id}/step`} extra={{ step: "CANCEL" }} say="Operation cancelled" onClose={() => setCancel(null)} />}
      {admit && <AdmitDialog patientId={admit.patientId} name={admit.patientName} encounterId={admit.encounterId} source="THEATRE" onClose={() => setAdmit(null)} />}
    </>
  );
}

function BookOperation({ onClose }: { onClose: () => void }) {
  const wards = useH<Ward[]>("/clinical/wards");
  const names = useH<{ id: number; label: string }[]>("/clinical/choices?kind=PROCEDURE");
  const [f, setF] = useState({ patient: "", name: "", theatre: "", surgeon: "", anaesthesia: "", anaesthetist: "", team: "", at: "" });
  const rooms = (wards.data ?? []).filter((w) => w.kind === "THEATRE" && w.status === "ACTIVE"), theatre = f.theatre || (rooms.length === 1 ? String(rooms[0].id) : "");
  const save = useSave<void>(() => ({ path: "/clinical/procedures", body: { patientId: Number(f.patient), name: f.name, theatreId: theatre ? Number(theatre) : null, surgeonId: f.surgeon ? Number(f.surgeon) : null, anaesthetist: f.anaesthetist || null, team: f.team || null, anaesthesia: f.anaesthesia || null, scheduledAt: f.at ? new Date(f.at).toISOString() : null } }), { say: "Operation booked", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title="Book an operation" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!f.patient || !f.name.trim()} loading={save.isPending} onClick={() => save.mutate()}>Book</Button></>}>
      <div className="flex flex-col gap-5">
        <div><p className="label">Patient</p><PatientPicker value={f.patient} onChange={(patient) => setF({ ...f, patient })} /></div>
        <div><Input label="Operation" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} />{!!names.data?.length && <div className="mt-2"><Chips label="Operations" options={names.data.slice(0, 8).map((n) => [n.label, n.label] as const)} value={f.name} onChange={(name) => setF({ ...f, name })} /></div>}</div>
        {rooms.length > 1 && <div><p className="label">Theatre</p><Chips label="Theatre" options={rooms.map((r) => [String(r.id), r.name] as const)} value={theatre} onChange={(t) => setF({ ...f, theatre: t })} /></div>}
        <div className="grid gap-4 sm:grid-cols-2"><div><p className="label">Surgeon</p><PersonPicker can="clinical.consult" label="Surgeon" value={f.surgeon} onChange={(surgeon) => setF({ ...f, surgeon })} /></div><Input label="When (optional)" type="datetime-local" value={f.at} onChange={(e) => setF({ ...f, at: e.target.value })} /><Input label="Anaesthetist (optional)" value={f.anaesthetist} onChange={(e) => setF({ ...f, anaesthetist: e.target.value })} /><Input label="Team (optional)" value={f.team} onChange={(e) => setF({ ...f, team: e.target.value })} /></div>
        <Chips label="Anaesthesia" options={[["General", "General"], ["Spinal", "Spinal"], ["Local", "Local"], ["Sedation", "Sedation"]]} value={f.anaesthesia} onChange={(anaesthesia) => setF({ ...f, anaesthesia })} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function OperationItems({ o, onClose }: { o: Operation; onClose: () => void }) {
  const stores = useMyStores();
  const expected = useH<{ productId: number; quantity: number; productName: string; unitCode: string }[]>(Number(o.itemsRecorded) ? null : `/clinical/usage/expected${query({ procedureName: o.name })}`);
  const mine = stores.data ?? [];
  const [pick, setPick] = useState("");
  const store = pick || String((mine.find((s) => s.id === o.theatreStoreId) ?? mine[0])?.id ?? "");
  const [rows, setRows] = useState<Used[] | null>(null);
  const used = rows ?? (expected.data ?? []).map((e) => ({ item: { id: e.productId, name: e.productName, unitCode: e.unitCode }, quantity: "", batchNo: "", expected: Number(e.quantity) }));
  const save = useSave<void>(() => ({ path: "/clinical/usage", body: { warehouseId: Number(store), purpose: "PROCEDURE", procedureId: o.id, lines: usedBody(used) } }), { say: "Items recorded and taken from stock", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title={`Items used in ${o.name}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!store || !usedBody(used).length} loading={save.isPending} onClick={() => save.mutate()}>Record</Button></>}>
      {stores.isLoading || expected.isLoading ? <Spinner /> : !store ? <Alert tone="warning">You do not belong to a department with a store.</Alert> : <div className="flex flex-col gap-4 pb-32">{mine.length > 1 && <Chips label="From" options={mine.map((s) => [String(s.id), s.name] as const)} value={store} onChange={setPick} />}<p className="text-sm text-slate">Count what was really used. It leaves the store when you record it.</p><UsedItems store={store} rows={used} onChange={setRows} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>}
    </Dialog>
  );
}
