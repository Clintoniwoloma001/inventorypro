import { Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { Facts, FormDialog, List, Pick, query, ReasonDialog, sentence, useH, useHospitalTime, useSave, type F } from "../kit";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { PatientPicker, PersonPicker, Trail, who, type EventRow } from "../clinical/shared";

const GROUPS = ["A+", "A-", "B+", "B-", "AB+", "AB-", "O+", "O-"].map((g) => [g, g] as [string, string]);
const KINDS: [string, string][] = [["WHOLE", "Whole blood"], ["RED_CELLS", "Red cells"], ["PLASMA", "Plasma"], ["PLATELETS", "Platelets"], ["CRYO", "Cryoprecipitate"]];
const STATES: [string, string][] = [["QUARANTINE", "Waiting for tests"], ["AVAILABLE", "Ready"], ["RESERVED", "Kept for a patient"], ["ISSUED", "Given out"], ["TRANSFUSED", "Used"], ["DISCARDED", "Thrown away"], ["EXPIRED", "Expired"]];
const word = (l: [string, string][], v: string) => l.find(([k]) => k === v)?.[1] ?? sentence(v);
const TONE: Record<string, "green" | "gold" | "red" | "navy" | "slate"> = { QUARANTINE: "gold", AVAILABLE: "green", RESERVED: "navy", ISSUED: "navy" };
/** What the screening must cover is the hospital's own rule; these are the usual ones, ready to fill. */
const TESTS = ["HIV", "Hepatitis B", "Hepatitis C", "Syphilis"];

interface Unit { id: number; unitNo: string; bloodGroup: string; component: string; volumeMl: number | null; source: string; sourceName: string | null; donorRef: string | null; collectedOn: string; expiresOn: string; status: string; patientName: string | null; discardReason?: string | null; tests?: { name: string; result: string; clear: boolean }[] | null; history?: EventRow[] }
interface Issue { id: number; unitId: number; unitNo: string; bloodGroup: string; component: string; expiresOn: string; crossmatch: string; crossmatchedByName: string; groupNote: string | null; status: string; issuedAt: string | null; receivedByName: string | null; startedAt: string | null; givenByName: string | null; checkedByName: string | null; endedAt: string | null; reaction: string | null }
interface Request { id: number; requestNo: string; patientId: number; patientName: string; patientNo: string; sex: string | null; dateOfBirth: string | null; wardName: string | null; bedLabel: string | null; bloodGroup: string | null; component: string; units: number; urgency: string; reason: string; neededAt: string | null; status: string; requestedByName: string; createdAt: string; closeReason: string | null; issues: Issue[] }

export function Blood() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? (can("blood.manage") ? "stock" : "requests");
  const [asking, setAsking] = useState(false);
  return (
    <>
      <PageHeader title="Blood bank" actions={can("clinical.prescribe") && <Button onClick={() => setAsking(true)}><Plus className="size-4" aria-hidden />Request blood</Button>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "requests", label: "Requests" }, { value: "stock", label: "Blood in stock" }]} />
      {tab === "stock" ? <Stock /> : <Requests />}
      {asking && <BloodRequest onClose={() => setAsking(false)} />}
    </>
  );
}

export function BloodRequest({ patientId, name, onClose }: { patientId?: number; name?: string; onClose: () => void }) {
  const [patient, setPatient] = useState(patientId ? String(patientId) : "");
  const fields: F[] = [{ name: "component", label: "What is needed", type: "select", required: true, options: KINDS }, { name: "units", label: "Units", type: "number", min: 1, max: 50, step: 1, required: true }, { name: "bloodGroup", label: "Patient's group, if known", type: "select", options: GROUPS }, { name: "urgency", label: "How urgent", type: "select", required: true, options: [["ROUTINE", "Routine"], ["URGENT", "Urgent"], ["EMERGENCY", "Emergency"]] }, { name: "neededAt", label: "Needed by", type: "datetime-local" }, { name: "reason", label: "Why", type: "textarea", required: true, wide: true }];
  return <FormDialog title={name ? `Request blood for ${name}` : "Request blood"} fields={fields} initial={{ component: "RED_CELLS", units: "1", bloodGroup: "", urgency: "ROUTINE", neededAt: "", reason: "" }} submit="Send request" say="Request sent to the blood bank" send={(b) => ({ path: "/blood/requests", body: { ...b, patientId: Number(patient) } })} onClose={onClose}>{!patientId && <PatientPicker value={patient} onChange={setPatient} />}</FormDialog>;
}

function Requests() {
  const can = useCan();
  const { stamp, time } = useHospitalTime();
  const [status, setStatus] = useState("OPEN");
  const q = useH<Request[]>(`/blood/requests${query({ status })}`, { every: 30_000, keep: true });
  const [match, setMatch] = useState<Request | null>(null), [act, setAct] = useState<["out" | "back" | "start" | "end", Issue] | null>(null), [closing, setClosing] = useState<Request | null>(null);
  const [checker, setChecker] = useState("");
  const close = () => setAct(null), i = act?.[1], give = can("clinical.nursing", "clinical.consult");
  return (
    <Card>
      <div className="mb-4"><Pick label="Status" value={status} onChange={setStatus} options={[["OPEN", "Waiting"], ["FILLED", "Units found"], ["CLOSED", "Closed"]]} all="Every request" /></div>
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !q.data?.length ? <Empty title="No requests here" /> : (
        <ul className="divide-y divide-line">
          {q.data.map((r) => (
            <li key={r.id} className="py-4 first:pt-0">
              <div className="flex flex-wrap items-start gap-x-4 gap-y-2">
                <span className="min-w-56 flex-1"><b className="text-navy">{r.patientName}</b> {r.urgency !== "ROUTINE" && <Badge tone={r.urgency === "EMERGENCY" ? "red" : "gold"}>{sentence(r.urgency)}</Badge>}<span className="block text-sm text-slate">{[r.patientNo, who(r), r.wardName && `${r.wardName}${r.bedLabel ? `, bed ${r.bedLabel}` : ""}`].filter(Boolean).join(" · ")}</span><span className="block text-sm">{r.reason}</span></span>
                <span className="text-sm"><b className="block text-navy">{r.units} × {word(KINDS, r.component)}</b><span className="text-slate">Group {r.bloodGroup ?? "not known"}{r.neededAt && `, by ${stamp(r.neededAt)}`}</span><span className="block text-xs text-slate">{r.requestedByName}, {stamp(r.createdAt)}</span></span>
                {r.status !== "CLOSED" && <span className="flex gap-2">{can("blood.manage") && r.status === "OPEN" && <Button size="sm" onClick={() => setMatch(r)}>Match a unit</Button>}<Button size="sm" variant="ghost" onClick={() => setClosing(r)}>Close</Button></span>}
              </div>
              {r.issues.length > 0 && <ul className="mt-3 flex flex-col gap-2">{r.issues.map((x) => (
                <li key={x.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-xl bg-cloud px-3 py-2 text-sm">
                  <span className="min-w-52 flex-1"><b className="num text-navy">{x.unitNo}</b> {x.bloodGroup} {word(KINDS, x.component)}<span className="block text-xs text-slate">{x.crossmatch === "COMPATIBLE" ? "Crossmatched" : "Not compatible"} by {x.crossmatchedByName}{x.receivedByName && `, collected by ${x.receivedByName}`}{x.startedAt && `, started ${time(x.startedAt)} by ${x.givenByName}, checked by ${x.checkedByName}`}{x.endedAt && `, ended ${time(x.endedAt)}`}</span>{x.reaction && <span className="block font-semibold text-danger">Reaction: {x.reaction}</span>}{x.groupNote && <span className="block text-xs">{x.groupNote}</span>}</span>
                  {x.status === "RESERVED" && can("blood.manage") && <><Button size="sm" onClick={() => setAct(["out", x])}>Hand over</Button><Button size="sm" variant="ghost" onClick={() => setAct(["back", x])}>Release</Button></>}
                  {x.status === "ISSUED" && !x.startedAt && <>{give && <Button size="sm" onClick={() => { setChecker(""); setAct(["start", x]); }}>Start giving</Button>}{can("blood.manage") && <Button size="sm" variant="ghost" onClick={() => setAct(["back", x])}>Take back</Button>}</>}
                  {x.status === "ISSUED" && x.startedAt && give && <Button size="sm" onClick={() => setAct(["end", x])}>Finished</Button>}
                  {["TRANSFUSED", "RETURNED", "RELEASED", "REFUSED"].includes(x.status) && <Badge tone={x.status === "TRANSFUSED" ? "green" : "slate"}>{word([["RETURNED", "Returned"], ["REFUSED", "Not compatible"], ["RELEASED", "Released"], ...STATES], x.status)}</Badge>}
                </li>
              ))}</ul>}
              {r.closeReason && <p className="mt-2 text-sm text-slate">Closed: {r.closeReason}</p>}
            </li>
          ))}
        </ul>
      )}
      {match && <Match r={match} onClose={() => setMatch(null)} />}
      {closing && <ReasonDialog title="Close this request?" submit="Close request" path={`/blood/requests/${closing.id}/close`} say="Request closed" onClose={() => setClosing(null)} />}
      {act?.[0] === "out" && <FormDialog title={`Hand over unit ${i!.unitNo}`} fields={[{ name: "receivedBy", label: "Collected by", required: true, wide: true }]} submit="Hand over" say="Unit handed over" send={() => ({ path: `/blood/issues/${i!.id}/hand-over` })} onClose={close} />}
      {act?.[0] === "back" && <FormDialog title={`Take back unit ${i!.unitNo}`} fields={[{ name: "usable", label: "It was kept cold and can be used again", type: "check", wide: true }, { name: "reason", label: "Why it came back", required: true, wide: true }]} initial={{ usable: i!.status === "RESERVED", reason: "" }} submit="Take back" say="Unit taken back" send={() => ({ path: `/blood/issues/${i!.id}/take-back` })} onClose={close} />}
      {act?.[0] === "start" && <FormDialog title={`Start unit ${i!.unitNo}`} intro="Two people check the patient's name and number, the blood group and the unit number at the bedside." fields={[]} submit="Both checked, start" say="Transfusion started" send={() => ({ path: `/blood/issues/${i!.id}/start`, body: { checkedById: Number(checker) } })} onClose={close}><PersonPicker label="Second person" value={checker} onChange={setChecker} all="Who checked with you?" /></FormDialog>}
      {act?.[0] === "end" && <FormDialog title={`Unit ${i!.unitNo} finished`} fields={[{ name: "reaction", label: "Any reaction? Describe it", type: "textarea", wide: true, hint: "Leave it empty if there was none. The doctor is told if there was." }]} submit="Finish" say="Transfusion recorded" send={() => ({ path: `/blood/issues/${i!.id}/end` })} onClose={close} />}
    </Card>
  );
}

function Match({ r, onClose }: { r: Request; onClose: () => void }) {
  const q = useH<{ units: Unit[] }>("/blood/units?status=AVAILABLE");
  const units = (q.data?.units ?? []).filter((u) => u.component === r.component).sort((a, b) => a.expiresOn.localeCompare(b.expiresOn));
  const same = (u: Unit) => !r.bloodGroup || u.bloodGroup === r.bloodGroup;
  const fields: F[] = [{ name: "unitId", label: "Unit, first to expire on top", type: "select", required: true, wide: true, options: units.map((u) => [u.id, `${u.bloodGroup}, ${u.unitNo}, expires ${date(u.expiresOn)}${same(u) ? "" : " (different group)"}`]) }, { name: "compatible", label: "The crossmatch is compatible", type: "check", wide: true }, { name: "groupNote", label: "Why a different group is safe here", wide: true, show: (v) => units.some((u) => String(u.id) === v.unitId && (!same(u) || !r.bloodGroup)) }];
  return <FormDialog title={`Match a unit for ${r.patientName}`} intro={`Patient's group: ${r.bloodGroup ?? "not known"}. ${q.data && !units.length ? "No unit of this kind is ready." : ""}`} fields={fields} initial={{ unitId: "", compatible: false, groupNote: "" }} submit="Save result" say="Crossmatch saved" send={(b) => ({ path: `/blood/requests/${r.id}/match`, body: { groupNote: null, ...b } })} onClose={onClose} />;
}

function Stock() {
  const can = useCan();
  const { today } = useHospitalTime();
  const [status, setStatus] = useState("");
  const q = useH<{ units: Unit[]; groups: { bloodGroup: string; component: string; units: number; firstExpiry: string }[]; expiring: number }>(`/blood/units${query({ status })}`, { keep: true });
  const [adding, setAdding] = useState(false), [testing, setTesting] = useState<Unit | null>(null), [away, setAway] = useState<Unit | null>(null), [open, setOpen] = useState<number | null>(null);
  const d = q.data, ready = (g: string) => (d?.groups ?? []).filter((x) => x.bloodGroup === g).reduce((a, x) => a + Number(x.units), 0);
  const fields: F[] = [{ name: "unitNo", label: "Unit number", required: true }, { name: "bloodGroup", label: "Group", type: "select", required: true, options: GROUPS }, { name: "component", label: "Kind", type: "select", required: true, options: KINDS }, { name: "volumeMl", label: "Volume, ml", type: "number", min: 1 }, { name: "source", label: "From", type: "select", required: true, options: [["BLOOD_SERVICE", "Blood service"], ["DONOR", "A donor"], ["REPLACEMENT", "Family replacement"]] }, { name: "sourceName", label: "Name of the service or donor" }, { name: "donorRef", label: "Donor number" }, { name: "collectedOn", label: "Collected on", type: "date", required: true, max: today }, { name: "expiresOn", label: "Expires on", type: "date", required: true }];
  return (
    <>
      {d && <Tiles>{GROUPS.map(([g]) => <Tile key={g} label={g} value={ready(g)} warn={ready(g) === 0} note="ready" />)}</Tiles>}
      {!!d?.expiring && <div className="mb-4"><Alert tone="warning">{d.expiring} unit{d.expiring > 1 ? "s expire" : " expires"} within 7 days.</Alert></div>}
      <Card title="Units" actions={can("blood.manage") && <Button size="sm" onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Receive a unit</Button>}>
        <div className="mb-4"><Pick label="Status" value={status} onChange={setStatus} all="Every unit" options={STATES} /></div>
        <List q={q} rows={d?.units} empty="No units" onOpen={(u) => setOpen(u.id)} cols={[{ head: "Unit", main: true, cell: (u) => u.unitNo }, { head: "Group", cell: (u) => <b>{u.bloodGroup}</b> }, { head: "Kind", cell: (u) => word(KINDS, u.component) }, { head: "Expires", cell: (u) => <span className={u.expiresOn < today && !["TRANSFUSED", "DISCARDED"].includes(u.status) ? "font-semibold text-danger" : ""}>{date(u.expiresOn)}</span> }, { head: "Status", cell: (u) => <><Badge tone={TONE[u.status] ?? "slate"}>{word(STATES, u.status)}</Badge>{u.patientName && <span className="block text-xs text-slate">{u.patientName}</span>}</> }]}
          actions={(u) => can("blood.manage") && <span className="inline-flex gap-2">{u.status === "QUARANTINE" && <Button size="sm" onClick={() => setTesting(u)}>Enter tests</Button>}{["QUARANTINE", "AVAILABLE"].includes(u.status) && <Button size="sm" variant="ghost" onClick={() => setAway(u)}>Throw away</Button>}</span>} />
      </Card>
      {adding && <FormDialog size="lg" title="Receive a unit of blood" intro="It waits until its tests are entered. Nobody can use it before then." fields={fields} initial={{ unitNo: "", bloodGroup: "", component: "WHOLE", volumeMl: "", source: "BLOOD_SERVICE", sourceName: "", donorRef: "", collectedOn: today, expiresOn: "" }} submit="Receive" say="Unit received" send={() => ({ path: "/blood/units" })} onClose={() => setAdding(false)} />}
      {testing && <Screen u={testing} onClose={() => setTesting(null)} />}
      {away && <ReasonDialog title={`Throw away unit ${away.unitNo}?`} submit="Throw away" danger path={`/blood/units/${away.id}/discard`} say="Recorded" onClose={() => setAway(null)} />}
      {open && <UnitView id={open} onClose={() => setOpen(null)} />}
    </>
  );
}

function Screen({ u, onClose }: { u: Unit; onClose: () => void }) {
  const [rows, setRows] = useState(TESTS.map((name) => ({ name, result: "" }))), [group, setGroup] = useState(false), [extra, setExtra] = useState("");
  const save = useSave<void>(() => ({ path: `/blood/units/${u.id}/tests`, body: { groupConfirmed: group, tests: rows.filter((r) => r.result).map((r) => ({ ...r, clear: r.result === "Negative" })) } }), { say: "Tests saved", quiet: true, then: onClose });
  const bad = rows.some((r) => r.result === "Positive");
  return (
    <Dialog open onClose={onClose} title={`Tests of unit ${u.unitNo}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={rows.some((r) => !r.result)} loading={save.isPending} variant={bad ? "danger" : "primary"} onClick={() => save.mutate()}>{bad ? "Save, unit cannot be used" : "Save"}</Button></>}>
      <div className="flex flex-col gap-3">
        {rows.map((r, i) => <div key={r.name} className="flex flex-wrap items-center justify-between gap-2"><b className="text-navy">{r.name}</b><span className="flex gap-2">{["Negative", "Positive"].map((x) => <Button key={x} size="sm" variant={r.result === x ? (x === "Positive" ? "danger" : "navy") : "secondary"} onClick={() => setRows(rows.map((y, n) => (n === i ? { ...y, result: x } : y)))}>{x}</Button>)}</span></div>)}
        <div className="flex gap-2"><input className="input flex-1" aria-label="Another test" placeholder="Another test" value={extra} onChange={(e) => setExtra(e.target.value)} /><Button variant="secondary" disabled={!extra.trim()} onClick={() => { setRows([...rows, { name: extra.trim(), result: "" }]); setExtra(""); }}>Add</Button></div>
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={group} onChange={(e) => setGroup(e.target.checked)} />We tested the group again and it is {u.bloodGroup}</label>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function UnitView({ id, onClose }: { id: number; onClose: () => void }) {
  const q = useH<Unit>(`/blood/units/${id}`), u = q.data;
  return <Dialog open onClose={onClose} size="lg" title={`Unit ${u?.unitNo ?? ""}`}>{!u ? <Spinner /> : <div className="flex flex-col gap-5"><Facts items={[["Group", u.bloodGroup], ["Kind", word(KINDS, u.component)], ["Status", word(STATES, u.status)], ["Volume", u.volumeMl && `${u.volumeMl} ml`], ["From", [sentence(u.source), u.sourceName, u.donorRef].filter(Boolean).join(", ")], ["Collected", date(u.collectedOn)], ["Expires", date(u.expiresOn)], ["Tests", u.tests?.map((t) => `${t.name}: ${t.result}`).join(", ")], ["Thrown away because", u.discardReason]]} /><Trail rows={u.history ?? []} /></div>}</Dialog>;
}
