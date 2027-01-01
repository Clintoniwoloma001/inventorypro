import clsx from "clsx";
import { Download } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, NumInput, Tabs, useCan, useToast } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date, money } from "../../../lib/format";
import { Attachments, DateRange, departmentOptions, Facts, FormDialog, H, List, Pick, query, ReasonDialog, saveFile, sentence, Status, useDepartments, useH, useHospitalTime, useSave, useStockOptions } from "../kit";
import { Bars, Columns } from "./charts";
import { Tile, Tiles } from "./FrontDesk";
import { Chips, Fold, PersonPicker, Trail, useMyStores, type EventRow } from "./shared";
import { PURPOSES } from "./Usage";

interface Mine { reports: { warehouseId: number; storeName: string; reportDate: string; shiftId: number | null; attendanceStatus: string }[]; explanations: Explanation[]; exceptions: { id: number; stores: string; reconcileBy: string }[] }
interface Explanation { id: number; varianceId: number; varianceNo: string; employeeName: string; productName: string; unitCode: string; batchNo: string | null; quantity: number; value: number; storeName: string; reportDate: string; question: string; transactionRef: string | null; custodyFrom: string | null; custodyTo: string | null; dueAt: string; requestedByName: string; status: string; explanation: string | null; happened: string | null; happenedWhen: string | null; people: string | null; responseRef: string | null; facts: string | null; correctiveAction: string | null; preventiveAction: string | null; witnesses: string | null; exculpatory: string | null; submittedAt: string | null; reviewedByName: string | null; reviewNote: string | null }
interface Buckets { opening: number; receipts: number; transfersIn: number; returns: number; transfersOut: number; patientUse: number; departmentUse: number; wastage: number; corrections: number; expected: number }
interface Line extends Buckets { productId: number; productName: string; unitCode: string; batchNo: string | null; expiryDate: string | null; entries: number; unitCost: number; carried: number; counted?: number; variance?: number; varianceValue?: number; note?: string | null; varianceId?: number | null; varianceNo?: string | null; varianceStatus?: string | null }
interface Report { id: number; reportNo: string; warehouseId: number; storeName: string; departmentName: string | null; reportDate: string; shiftName: string | null; status: string; openingCheckedByName: string | null; openingCheckedAt: string | null; openingNote: string | null; issues: string | null; comments: string | null; submittedByName: string | null; submittedAt: string | null; reviewedByName: string | null; reviewNote: string | null; items: number; differences: number; varianceValue: number; lines?: Line[]; asOf?: number; history?: EventRow[] }
interface Variance extends Buckets { id: number; varianceNo: string; productName: string; unitCode: string; batchNo: string | null; quantity: number; value: number; status: string; storeName: string; departmentName: string | null; reportNo: string; reportId: number; reportDate: string; counted: number; countDifference: number; carried: number; unitCost: number; note: string | null; countedByName: string; submittedAt: string; openingCheckedByName: string | null; explanations: number; awaiting: number; determination: string | null; determinationNote: string | null; correctiveAction: string | null; determinedByName: string | null }
interface Entry { id: number; movementType: string; createdAt: string; quantity: number; balanceQuantity: number; sourceNumber: string | null; recordedBy: string | null; recordedByEmployeeId: number | null; initiatedBy: string | null; approvedBy: string | null; issuedBy: string | null; receivedBy: string | null; patientNo: string | null; purpose: string | null; notes: string | null }
interface Full extends Variance { entries: Entry[]; onDuty: { employeeId: number; fullName: string; jobTitle: string | null; clockInAt: string; clockOutAt: string | null }[]; custodian: { employeeId: number; fullName: string } | null; explanationList: Explanation[]; history: EventRow[]; earlier: { varianceNo: string; quantity: number; status: string; determination: string | null; reportDate: string; submittedByName: string }[] }

const MOVES: Record<string, string> = { PURCHASE_RECEIPT: "Received from a supplier", OPENING: "Opening stock", TRANSFER_IN: "Received from another store", TRANSFER_OUT: "Sent to another store", DISPENSE: "Dispensed to a patient", DISPENSE_RETURN: "Returned", PATIENT_USE: "Used for a patient", DEPARTMENT_USE: "Used by the department", DEPARTMENT_ISSUE: "Issued to a department", WASTAGE: "Wasted", DAMAGE: "Damaged or lost", ADJUSTMENT_IN: "Corrected up", ADJUSTMENT_OUT: "Corrected down", STOCKTAKE: "Stock count", PURCHASE_RETURN: "Returned to the supplier" };
const FINDINGS: Record<string, string> = { RECORDING_ERROR: "Recorded wrongly", COUNT_ERROR: "Counted wrongly", UNRECORDED_USE: "Used but not recorded", DAMAGE: "Damaged", LOSS: "Lost", THEFT: "Theft", UNEXPLAINED: "Could not be explained" };
const sign = (n: number) => `${Number(n) > 0 ? "+" : ""}${Number(n)}`;

export function Accountability() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const review = can("accountability.review"), see = review || can("hospital.reports.view");
  const tab = params.get("tab") ?? (params.get("variance") ? "differences" : review && !params.get("report") && !params.get("explain") ? "centre" : "mine");
  const go = (p: Record<string, string>) => setParams({ tab, ...p });
  const close = () => setParams({ tab });
  return (
    <>
      <PageHeader title={tab === "centre" ? "Departmental accountability command centre" : "End-of-day accountability"} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "centre", label: "Command centre", hidden: !review }, { value: "mine", label: "My reports" }, { value: "reports", label: "All reports", hidden: !see }, { value: "differences", label: "Differences", hidden: !review }, { value: "management", label: "Management report", hidden: !see }, { value: "rules", label: "Who must report", hidden: !can("accountability.settings") }]} />
      {tab === "centre" ? <Centre go={go} setTab={(t) => setParams({ tab: t })} /> : tab === "mine" ? <MyReports go={go} /> : tab === "reports" ? <Reports go={go} /> : tab === "differences" ? <Differences go={go} /> : tab === "management" ? <Management /> : <Rules />}
      {params.get("report") && <ReportDialog id={Number(params.get("report"))} go={go} onClose={close} />}
      {params.get("variance") && <VarianceDialog id={Number(params.get("variance"))} onClose={close} />}
      {params.get("explain") && <ExplainDialog id={Number(params.get("explain"))} onClose={close} />}
    </>
  );
}
type Go = (p: Record<string, string>) => void;

function MyReports({ go }: { go: Go }) {
  const { today, stamp } = useHospitalTime();
  const can = useCan();
  const q = useH<Mine>("/accountability/mine");
  const stores = useMyStores(can("accountability.report"));
  const recent = useH<Report[]>(`/accountability/reports${query({ from: addDays(today, -14), to: today })}`);
  const open = useSave<{ warehouseId: number; date: string; shiftId: number | null }, Report>((b) => ({ path: "/accountability/reports", body: b }), { quiet: true, then: (r) => go({ report: String(r.id) }) });
  const m = q.data;
  if (q.isLoading) return <Spinner />;
  const others = (stores.data ?? []).filter((s) => !m?.reports.some((r) => r.warehouseId === s.id && r.reportDate === today));
  return (
    <div className="flex flex-col gap-6">
      {open.error && <Alert tone="error">{errorMessage(open.error)}</Alert>}
      {m?.explanations.map((x) => <Alert key={x.id} tone="warning" title={`Please explain ${x.varianceNo}: ${sign(x.quantity)} ${x.unitCode} ${x.productName}`}>{x.question} <span className="block">Answer by {stamp(x.dueAt)}.</span><Button size="sm" className="mt-2" onClick={() => go({ explain: String(x.id) })}>Answer</Button></Alert>)}
      <Card title="To submit">{!m?.reports.length ? <Empty title="You have no report outstanding" /> : <ul className="divide-y divide-line">{m.reports.map((r) => <li key={`${r.warehouseId}${r.reportDate}`} className="flex flex-wrap items-center gap-3 py-3 first:pt-0"><span className="min-w-40 flex-1"><b className="text-navy">{r.storeName}</b><span className="block text-sm text-slate">{date(r.reportDate)}</span></span>{r.reportDate < today && <Badge tone="red">Late</Badge>}<Button loading={open.isPending && open.variables?.warehouseId === r.warehouseId} onClick={() => open.mutate({ warehouseId: r.warehouseId, date: r.reportDate, shiftId: r.shiftId })}>Count and submit</Button></li>)}</ul>}
        {others.length > 0 && <div className="mt-4 flex flex-wrap items-center gap-2 border-t border-line pt-4"><span className="text-sm text-slate">Or report for today:</span>{others.map((s) => <Button key={s.id} size="sm" variant="secondary" onClick={() => open.mutate({ warehouseId: s.id, date: today, shiftId: null })}>{s.name}</Button>)}</div>}</Card>
      <Card title="Last two weeks"><ReportList q={recent} go={go} /></Card>
    </div>
  );
}

function ReportList({ q, go }: { q: { data?: Report[]; isLoading: boolean; error: unknown }; go: Go }) {
  return <List q={q} rows={q.data} onOpen={(r) => go({ report: String(r.id) })} empty="No reports" cols={[{ head: "Store", main: true, cell: (r) => <>{r.storeName}<span className="block text-xs font-normal text-slate">{r.reportNo}</span></> }, { head: "Day", cell: (r) => <>{date(r.reportDate)}{r.shiftName && `, ${r.shiftName}`}</> }, { head: "Counted by", cell: (r) => r.submittedByName ?? "—" }, { head: "Differences", right: true, cell: (r) => (Number(r.differences) ? <span className="font-bold text-danger">{r.differences}</span> : r.status === "DRAFT" ? "—" : "None") }, { head: "Value", right: true, cell: (r) => (r.status === "DRAFT" ? "—" : money(r.varianceValue)) }, { head: "Status", cell: (r) => <Badge tone={r.status === "APPROVED" ? "green" : r.status === "SUBMITTED" ? "navy" : "gold"}>{{ DRAFT: "Not submitted", SUBMITTED: "To approve", APPROVED: "Approved" }[r.status]}</Badge> }]} />;
}

function Reports({ go }: { go: Go }) {
  const { today } = useHospitalTime();
  const stores = useStockOptions();
  const [f, setF] = useState({ from: addDays(today, -13), to: today, warehouseId: "", status: "" });
  const q = useH<Report[]>(`/accountability/reports${query(f)}`, { keep: true });
  return <Card><div className="mb-5 flex flex-wrap gap-2"><DateRange from={f.from} to={f.to} max={today} onChange={(from, to) => setF({ ...f, from, to })} /><Pick label="Store" value={f.warehouseId} onChange={(warehouseId) => setF({ ...f, warehouseId })} all="All stores" options={(stores.data?.stores ?? []).map((s) => [s.id, s.name])} /><Pick label="Status" value={f.status} onChange={(status) => setF({ ...f, status })} all="Any status" options={[["DRAFT", "Not submitted"], ["SUBMITTED", "To approve"], ["APPROVED", "Approved"]]} /></div><ReportList q={q} go={go} /></Card>;
}

const key = (l: { productId: number; batchNo: string | null }) => `${l.productId}/${l.batchNo ?? ""}`;
/** The expected balance, written as a sum. */
function HowMany({ l, unit }: { l: Buckets; unit: string }) {
  const parts: [string, number][] = [["Opening", l.opening], ["received", l.receipts], ["from other stores", l.transfersIn], ["returned", l.returns], ["sent to other stores", -l.transfersOut], ["used for patients", -l.patientUse], ["used by the department", -l.departmentUse], ["wasted", -l.wastage], ["corrections", l.corrections]];
  return <p className="num text-sm">{parts.filter(([n, v], i) => i === 0 || (Number(v) !== 0 && n)).map(([n, v], i) => <span key={n}>{i > 0 && (Number(v) < 0 ? " − " : " + ")}<b className="text-navy">{i > 0 ? Math.abs(Number(v)) : Number(v)}</b> <span className="text-slate">{n}</span></span>)} = <b className="text-navy">{Number(l.expected)} {unit} expected</b></p>;
}

function ReportDialog({ id, go, onClose }: { id: number; go: Go; onClose: () => void }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const q = useH<Report>(`/accountability/reports/${id}`);
  const [count, setCount] = useState<Record<string, string>>({});
  const [notes, setNotes] = useState<Record<string, string>>({});
  const [extra, setExtra] = useState({ issues: "", comments: "", opening: "" });
  const [approve, setApprove] = useState(false);
  const r = q.data, lines = r?.lines ?? [], draft = r?.status === "DRAFT";
  const start = useSave<void, unknown>(() => ({ path: `/accountability/reports/${id}/opening`, body: { note: extra.opening || null } }), { quiet: true });
  const submit = useSave<void, unknown>(() => ({ path: `/accountability/reports/${id}/submit`, body: { asOf: r!.asOf, issues: extra.issues || null, comments: extra.comments || null, lines: lines.map((l) => ({ productId: l.productId, batchNo: l.batchNo, counted: Number(count[key(l)]), note: notes[key(l)] || null })) } }), { say: "End-of-day report submitted", quiet: true });
  const gap = (l: Line) => (count[key(l)] === undefined || count[key(l)] === "" ? null : Math.round((Number(count[key(l)]) - Number(l.expected)) * 1e4) / 1e4);
  const counted = lines.filter((l) => gap(l) !== null).length, missing = lines.filter((l) => { const g = gap(l); return g === null || (g !== Number(l.carried) && (notes[key(l)] ?? "").trim().length < 3); });
  const moved = submit.error instanceof ApiError && submit.error.code === "STOCK_MOVED";
  return (
    <Dialog open onClose={onClose} size="xl" title={r ? `${r.storeName}, ${date(r.reportDate)}` : "Report"} footer={!r ? undefined : draft && can("accountability.report") ? (r.openingCheckedAt ? <><span className="mr-auto self-center text-sm text-slate">{counted} of {lines.length} counted</span><Button variant="secondary" onClick={onClose}>Finish later</Button><Button disabled={missing.length > 0} loading={submit.isPending} onClick={() => submit.mutate()}>Submit report</Button></> : undefined) : r.status === "SUBMITTED" && can("accountability.review") ? <Button onClick={() => setApprove(true)}>Approve</Button> : undefined}>
      {q.isLoading ? <Spinner /> : !r ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          {draft && !r.openingCheckedAt ? (
            <>
              <p className="text-sm">This is what the store held when the last report closed. Confirm it before you count.</p>
              <List rows={lines.filter((l) => Number(l.opening) !== 0)} keyOf={key} empty="The store was empty" cols={[{ head: "Item", main: true, cell: (l) => <>{l.productName}{l.batchNo && <span className="block text-xs font-normal text-slate">batch {l.batchNo}</span>}</> }, { head: "Opening stock", right: true, cell: (l) => `${Number(l.opening)} ${l.unitCode}` }]} />
              <Input label="Note about the opening stock (optional)" value={extra.opening} onChange={(e) => setExtra({ ...extra, opening: e.target.value })} />
              {start.error && <Alert tone="error">{errorMessage(start.error)}</Alert>}
              <Button className="self-start" loading={start.isPending} onClick={() => start.mutate()}>Confirm opening stock</Button>
            </>
          ) : draft ? (
            <>
              <p className="text-sm">Count what is on the shelf and type it. Everything you recorded today is already worked out.</p>
              <ul className="flex flex-col gap-3">{lines.map((l) => { const g = gap(l), k = key(l), fresh = g !== null && g !== Number(l.carried); return (
                <li key={k} className={clsx("rounded-xl border p-3.5", g === null ? "border-line" : fresh ? "border-danger/40 bg-danger-50" : "border-emerald/40 bg-emerald-50")}>
                  <div className="flex flex-wrap items-center gap-3"><div className="min-w-52 flex-1"><b className="text-navy">{l.productName}</b>{l.batchNo && <span className="text-sm text-slate"> batch {l.batchNo}{l.expiryDate && `, expires ${date(l.expiryDate)}`}</span>}<HowMany l={l} unit={l.unitCode} />{Number(l.carried) !== 0 && <p className="text-xs text-slate">A difference of {sign(l.carried)} is already being looked into.</p>}</div>
                    <label className="flex items-center gap-2 text-sm"><NumInput label={`Counted ${l.productName}`} placeholder="Count" className="w-28 text-lg font-bold" value={count[k] ?? ""} onChange={(v) => setCount({ ...count, [k]: v })} />{l.unitCode}</label>{g !== null && <b className={clsx("num w-20 text-right", fresh ? "text-danger" : "text-emerald-600")}>{g === 0 ? "Agrees" : sign(g)}</b>}</div>
                  {fresh && <input className="input mt-2.5" aria-label={`What you know about ${l.productName}`} placeholder="What do you know about this difference?" value={notes[k] ?? ""} onChange={(e) => setNotes({ ...notes, [k]: e.target.value })} />}
                </li>); })}</ul>
              {!lines.length && <Empty title="This store holds nothing and nothing moved" />}
              <Field label="Problems today (optional)" htmlFor="iss"><textarea id="iss" rows={2} className="input" value={extra.issues} onChange={(e) => setExtra({ ...extra, issues: e.target.value })} /></Field>
              <Input label="Anything else (optional)" value={extra.comments} onChange={(e) => setExtra({ ...extra, comments: e.target.value })} />
              {submit.error && <Alert tone={moved ? "warning" : "error"}>{errorMessage(submit.error)}{moved && <> <button type="button" className="font-semibold underline" onClick={() => { submit.reset(); q.refetch(); }}>Show the new figures</button></>}</Alert>}
            </>
          ) : (
            <>
              <Facts items={[["Report", r.reportNo], ["Counted by", `${r.submittedByName}, ${stamp(r.submittedAt)}`], ["Opening confirmed by", r.openingCheckedByName && `${r.openingCheckedByName}, ${stamp(r.openingCheckedAt)}${r.openingNote ? `. ${r.openingNote}` : ""}`], ["Approved by", r.reviewedByName && `${r.reviewedByName}${r.reviewNote ? `. ${r.reviewNote}` : ""}`], ["Problems", r.issues], ["Comments", r.comments]]} />
              <ul className="flex flex-col divide-y divide-line">{lines.map((l) => <li key={key(l)} className="flex flex-wrap items-center gap-3 py-3"><div className="min-w-52 flex-1"><b className="text-navy">{l.productName}</b>{l.batchNo && <span className="text-sm text-slate"> batch {l.batchNo}</span>}<HowMany l={l} unit={l.unitCode} />{l.note && <p className="text-sm">{l.note}</p>}</div><span className="num text-sm">Counted <b className="text-navy">{Number(l.counted)}</b></span>{Number(l.variance) !== 0 ? <span className="text-right"><b className="num text-danger">{sign(l.variance!)}</b> <span className="num text-xs text-slate">{money(l.varianceValue!)}</span>{l.varianceId && can("accountability.review") && <Button size="sm" variant="secondary" className="ml-2" onClick={() => go({ tab: "differences", variance: String(l.varianceId) })}>{l.varianceNo}</Button>}</span> : <Badge tone="green">Agrees</Badge>}</li>)}</ul>
              <Attachments type="DAY_REPORT" id={r.id} canAdd={can("accountability.report")} />
              <Fold title="Every step"><Trail rows={r.history ?? []} /></Fold>
            </>
          )}
        </div>
      )}
      {approve && <ReasonDialog title="Approve this report?" submit="Approve" field="note" label="Note" required={false} path={`/accountability/reports/${id}/approve`} say="Report approved" onClose={() => setApprove(false)} />}
    </Dialog>
  );
}

function Differences({ go }: { go: Go }) {
  const [status, setStatus] = useState("OPEN");
  const q = useH<Variance[]>(`/accountability/variances${query({ status })}`, { keep: true });
  return <Card><div className="mb-5"><Chips label="Status" options={[["OPEN", "Open"], ["ESCALATED", "Escalated"], ["RESOLVED", "Settled"], ["", "All"]]} value={status} onChange={setStatus} /></div><List q={q} rows={q.data} onOpen={(r) => go({ variance: String(r.id) })} empty="No differences" cols={[{ head: "Item", main: true, cell: (r) => <>{r.productName}<span className="block text-xs font-normal text-slate">{r.varianceNo}</span></> }, { head: "Store", cell: (r) => <>{r.storeName}<span className="block text-xs text-slate">{date(r.reportDate)}</span></> }, { head: "Expected", right: true, cell: (r) => Number(r.expected) }, { head: "Counted", right: true, cell: (r) => Number(r.counted) }, { head: "Difference", right: true, cell: (r) => <b className={Number(r.quantity) < 0 ? "text-danger" : "text-navy"}>{sign(r.quantity)} {r.unitCode}</b> }, { head: "Value", right: true, cell: (r) => money(r.value) }, { head: "Status", cell: (r) => <><Status value={r.status} />{r.determination && <span className="block text-xs text-slate">{FINDINGS[r.determination]}</span>}</> }]} /></Card>;
}

/** What happened to the item, entry by entry. Being named shows who handled it, not who is at fault. */
function VarianceDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const { stamp, time } = useHospitalTime();
  const q = useH<Full>(`/accountability/variances/${id}`);
  const [act, setAct] = useState<"ask" | "UNDER_INVESTIGATION" | "ESCALATED" | "settle" | null>(null);
  const [who, setWho] = useState("");
  const [about, setAbout] = useState("");
  const [answer, setAnswer] = useState<Explanation | null>(null);
  const v = q.data, open = v && v.status !== "RESOLVED", less = v && Number(v.quantity) < 0;
  const people = v ? [...new Set(v.entries.flatMap((e) => [e.recordedBy, e.initiatedBy, e.approvedBy, e.issuedBy, e.receivedBy]).filter(Boolean) as string[])] : [];
  return (
    <Dialog open onClose={onClose} size="xl" title={v ? `${v.varianceNo}, ${v.productName}` : "Difference"} footer={open ? <><Button variant="secondary" onClick={() => setAct("UNDER_INVESTIGATION")}>Add a finding</Button><Button variant="secondary" onClick={() => setAct("ESCALATED")}>Escalate</Button><Button variant="secondary" onClick={() => setAct("ask")}>Ask for an explanation</Button><Button onClick={() => setAct("settle")}>Settle</Button></> : undefined}>
      {q.isLoading ? <Spinner /> : !v ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-6">
          <div className="flex flex-wrap items-center gap-x-8 gap-y-3 rounded-xl bg-cloud p-4"><div><p className="text-sm text-slate">{less ? "Missing" : "More than expected"}</p><p className={clsx("num font-display text-2xl font-extrabold", less ? "text-danger" : "text-navy")}>{Math.abs(Number(v.quantity))} {v.unitCode}</p></div><div><p className="text-sm text-slate">Value</p><p className="num text-lg font-bold text-navy">{money(Math.abs(Number(v.value)))}</p></div><div><p className="text-sm text-slate">Counted</p><p className="num text-lg font-bold text-navy">{Number(v.counted)} of {Number(v.expected)}</p></div><Status value={v.status} /></div>
          <section><h3 className="mb-1 text-sm font-bold">How the expected balance was reached</h3><HowMany l={v} unit={v.unitCode} />{v.note && <p className="mt-2 text-sm"><b className="text-navy">{v.countedByName}:</b> {v.note}</p>}</section>
          <section><h3 className="mb-2 text-sm font-bold">Every entry of that period</h3>{v.entries.length ? <ul className="divide-y divide-line text-sm">{v.entries.map((e) => <li key={e.id} className="flex flex-wrap items-start gap-x-4 gap-y-1 py-2.5"><span className={clsx("num w-20 font-bold", Number(e.quantity) < 0 ? "text-danger" : "text-emerald-600")}>{sign(e.quantity)}</span><div className="min-w-52 flex-1"><p className="font-semibold text-navy">{MOVES[e.movementType] ?? sentence(e.movementType)}{e.purpose && ` (${PURPOSES[e.purpose]?.toLowerCase()})`}</p><p className="text-slate">{([["asked by", e.initiatedBy], ["approved by", e.approvedBy], ["given out by", e.issuedBy], ["received by", e.receivedBy], ["recorded by", e.recordedBy]] as const).filter(([, n]) => n).map(([l, n]) => `${l} ${n}`).join(", ")}{e.patientNo && `, patient ${e.patientNo}`}</p></div><span className="text-right text-xs text-slate"><span className="num block">{stamp(e.createdAt)}</span>{e.sourceNumber}, left {Number(e.balanceQuantity)}</span></li>)}</ul> : <p className="text-sm text-slate">Nothing was recorded for this item in the period.</p>}</section>
          <div className="grid gap-6 md:grid-cols-2"><section><h3 className="mb-2 text-sm font-bold">Who handled it or was on duty</h3><p className="mb-2 text-xs text-slate">This shows who was present or named on an entry. It does not say anybody is at fault.</p><ul className="text-sm">{people.length > 0 && <li><span className="text-slate">On the entries:</span> {people.join(", ")}</li>}{v.onDuty.map((d) => <li key={d.employeeId}>{d.fullName} <span className="text-slate">{[d.jobTitle, `${time(d.clockInAt)} to ${d.clockOutAt ? time(d.clockOutAt) : "now"}`].filter(Boolean).join(", ")}</span></li>)}{v.custodian && <li><span className="text-slate">Head of department:</span> {v.custodian.fullName}</li>}</ul></section>
            <section><h3 className="mb-2 text-sm font-bold">Same item before</h3>{v.earlier.length ? <ul className="text-sm">{v.earlier.map((e) => <li key={e.varianceNo}><span className="num font-semibold">{sign(e.quantity)}</span> on {date(e.reportDate)}, {e.determination ? FINDINGS[e.determination].toLowerCase() : "still open"}</li>)}</ul> : <p className="text-sm text-slate">First time in this store.</p>}</section></div>
          <section><h3 className="mb-2 text-sm font-bold">Explanations</h3>{v.explanationList.length ? <ul className="flex flex-col gap-3">{v.explanationList.map((x) => <li key={x.id} className="rounded-xl border border-line p-3.5 text-sm"><p className="flex flex-wrap items-center gap-2"><b className="text-navy">{x.employeeName}</b><Status value={x.status} />{x.status === "REQUESTED" && <span className="text-slate">due {stamp(x.dueAt)}</span>}</p><p className="text-slate">{x.question}</p><Answer x={x} />{["AWAITING_REVIEW", "SUBMITTED", "UNDER_INVESTIGATION", "ESCALATED"].includes(x.status) && <Button size="sm" className="mt-2" onClick={() => setAnswer(x)}>Review</Button>}</li>)}</ul> : <p className="text-sm text-slate">Nobody has been asked yet.</p>}</section>
          {v.determination && <Alert tone="info" title={`Settled: ${FINDINGS[v.determination]}`}>{v.determinationNote}{v.correctiveAction && ` Next: ${v.correctiveAction}`} <span className="block">{v.determinedByName}</span></Alert>}
          <Fold title="Every step"><Trail rows={v.history} /></Fold>
        </div>
      )}
      {v && act === "ask" && <AskDialog v={v} who={who} setWho={setWho} about={about} setAbout={setAbout} onClose={() => setAct(null)} />}
      {(act === "UNDER_INVESTIGATION" || act === "ESCALATED") && <ReasonDialog title={act === "ESCALATED" ? "Escalate this difference" : "Add a finding"} field="note" label="Note" submit="Save" path={`/accountability/variances/${id}/progress`} extra={{ status: act }} say="Saved" onClose={() => setAct(null)} />}
      {v && act === "settle" && <Settle v={v} onClose={() => setAct(null)} />}
      {answer && <FormDialog title={`Review ${answer.employeeName}'s explanation`} fields={[{ name: "decision", label: "Decision", type: "select", required: true, options: [["ACCEPTED", "Accept"], ["PARTIALLY_ACCEPTED", "Accept in part"], ["REJECTED", "Do not accept"], ["UNDER_INVESTIGATION", "Look further"], ["ESCALATED", "Escalate"], ["CLOSED", "Close"]] }, { name: "note", label: "Reason", type: "textarea", required: true, wide: true }]} say="Decision saved" onClose={() => setAnswer(null)} send={() => ({ path: `/accountability/explanations/${answer.id}/review` })} />}
    </Dialog>
  );
}

function Answer({ x }: { x: Explanation }) {
  const rows = ([["Explanation", x.explanation], ["What happened", x.happened], ["When", x.happenedWhen], ["Who was there", x.people], ["Document", x.responseRef], ["Facts", x.facts], ["Put right by", x.correctiveAction], ["To prevent it", x.preventiveAction], ["Witnesses", x.witnesses], ["ALIBI / EXCULPATORY EVIDENCE", x.exculpatory], ["Decision", x.reviewNote && `${x.reviewedByName}: ${x.reviewNote}`]] as const).filter(([, v]) => v);
  return rows.length ? <dl className="mt-2 flex flex-col gap-1.5">{rows.map(([k, v]) => <div key={k}><dt className="text-xs font-semibold text-slate">{k}</dt><dd className="whitespace-pre-wrap">{v}</dd></div>)}</dl> : null;
}

function AskDialog({ v, who, setWho, about, setAbout, onClose }: { v: Full; who: string; setWho: (w: string) => void; about: string; setAbout: (w: string) => void; onClose: () => void }) {
  const [q, setQ] = useState(`${Math.abs(Number(v.quantity))} ${v.unitCode} of ${v.productName} ${Number(v.quantity) < 0 ? "could not be found" : "more than recorded were found"} in ${v.storeName} on ${date(v.reportDate)}. Please say what you know.`);
  const [hours, setHours] = useState("24");
  const duty = v.onDuty.find((d) => String(d.employeeId) === who);
  const save = useSave<void, unknown>(() => ({ path: `/accountability/variances/${v.id}/ask`, body: { employeeId: Number(who), question: q, hours: Number(hours), transactionRef: about || null, custodyFrom: duty?.clockInAt ?? null, custodyTo: duty?.clockOutAt ?? null } }), { say: "Asked", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title="Ask for an explanation" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!who || q.trim().length < 5} loading={save.isPending} onClick={() => save.mutate()}>Ask</Button></>}>
      <div className="flex flex-col gap-4"><p className="text-sm text-slate">Asking is not an accusation. The person can answer and give evidence that clears them.</p>{v.onDuty.length > 0 && <Chips label="On duty" options={v.onDuty.map((d) => [String(d.employeeId), d.fullName] as const)} value={who} onChange={setWho} />}<div><p className="label">Or anybody else</p><PersonPicker label="Person" value={who} onChange={setWho} /></div>{v.entries.some((e) => e.sourceNumber) && <Pick label="About" value={about} onChange={setAbout} all="About the whole period" options={[...new Set(v.entries.map((e) => e.sourceNumber).filter(Boolean) as string[])].map((n) => [n, `About ${n}`])} />}<Field label="Question" htmlFor="qq"><textarea id="qq" rows={3} className="input" value={q} onChange={(e) => setQ(e.target.value)} /></Field><div><p className="label">Time to answer</p><Chips label="Hours" options={[["12", "12 hours"], ["24", "1 day"], ["48", "2 days"], ["72", "3 days"]]} value={hours} onChange={setHours} /></div>{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

function Settle({ v, onClose }: { v: Full; onClose: () => void }) {
  const less = Number(v.quantity) < 0;
  const [d, setD] = useState(""), [note, setNote] = useState(""), [next, setNext] = useState(""), [fix, setFix] = useState(true);
  const adjust = d === "COUNT_ERROR" ? false : d === "RECORDING_ERROR" ? fix : true;
  const save = useSave<void, unknown>(() => ({ path: `/accountability/variances/${v.id}/settle`, body: { determination: d, note, correctiveAction: next || null, adjust } }), { say: "Difference settled", quiet: true, then: onClose });
  const choices = Object.entries(FINDINGS).filter(([k]) => less || !["UNRECORDED_USE", "DAMAGE", "LOSS", "THEFT"].includes(k));
  return (
    <Dialog open onClose={onClose} size="lg" title={`Settle ${v.varianceNo}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!d || note.trim().length < 10} loading={save.isPending} onClick={() => save.mutate()}>Settle</Button></>}>
      <div className="flex flex-col gap-4"><div><p className="label">What did you find?</p><Chips label="Finding" options={choices} value={d} onChange={setD} /></div><Field label="How do you know?" htmlFor="sn"><textarea id="sn" rows={3} className="input" value={note} onChange={(e) => setNote(e.target.value)} /></Field><Input label="What changes because of this? (optional)" value={next} onChange={(e) => setNext(e.target.value)} />{d === "RECORDING_ERROR" && <label className="flex items-center gap-2.5 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={fix} onChange={(e) => setFix(e.target.checked)} />The stock record still has to be corrected</label>}{d && <Alert tone={adjust ? "warning" : "info"}>{adjust ? `The record changes by ${sign(v.quantity)} ${v.unitCode}, once, with a numbered correction.` : "The stock record stays as it is."}</Alert>}{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

function ExplainDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const { stamp } = useHospitalTime();
  const q = useH<Explanation>(`/accountability/explanations/${id}`);
  const [f, setF] = useState<Record<string, string>>({});
  const save = useSave<void, unknown>(() => ({ path: `/accountability/explanations/${id}`, body: f }), { say: "Your explanation was sent", quiet: true });
  const x = q.data, todo = x?.status === "REQUESTED";
  const area = (k: string, label: string, rows = 2, hint?: string) => <Field label={label} htmlFor={`x-${k}`} hint={hint}><textarea id={`x-${k}`} rows={rows} className="input" value={f[k] ?? ""} onChange={(e) => setF({ ...f, [k]: e.target.value })} /></Field>;
  const line = (k: string, label: string) => <Input label={label} value={f[k] ?? ""} onChange={(e) => setF({ ...f, [k]: e.target.value })} />;
  return (
    <Dialog open onClose={onClose} size="lg" title="Written explanation" footer={todo ? <><Button variant="secondary" onClick={onClose}>Later</Button><Button disabled={(f.explanation ?? "").trim().length < 10} loading={save.isPending} onClick={() => save.mutate()}>Send my explanation</Button></> : undefined}>
      {q.isLoading ? <Spinner /> : !x ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          <Facts items={[["Item", x.productName], ["Difference", `${sign(x.quantity)} ${x.unitCode}, ${money(Math.abs(Number(x.value)))}`], ["Store", `${x.storeName}, ${date(x.reportDate)}`], ["Batch", x.batchNo], ["About", x.transactionRef], ["Time you were on duty", x.custodyFrom && `${stamp(x.custodyFrom)} to ${stamp(x.custodyTo)}`], ["Asked by", x.requestedByName], ["Answer by", stamp(x.dueAt)]]} />
          <p className="font-semibold text-navy">{x.question}</p>
          {todo ? <>
            {area("explanation", "Your explanation", 4)}{area("happened", "What happened? (optional)")}
            <div className="grid gap-4 sm:grid-cols-2">{line("happenedWhen", "When? (optional)")}{line("people", "Who was there? (optional)")}{line("responseRef", "Document or transaction number (optional)")}{line("witnesses", "Witnesses (optional)")}</div>
            {area("facts", "Facts that support this (optional)")}
            <section className="rounded-xl border-2 border-navy/15 p-4"><h3 className="text-sm font-extrabold">ALIBI / EXCULPATORY EVIDENCE</h3><p className="mb-3 text-sm text-slate">Anything that shows you were not responsible: where you were, who had the item, records or messages.</p><textarea aria-label="Alibi or exculpatory evidence" rows={3} className="input" value={f.exculpatory ?? ""} onChange={(e) => setF({ ...f, exculpatory: e.target.value })} /></section>
            <div className="grid gap-4 sm:grid-cols-2">{line("correctiveAction", "What puts it right? (optional)")}{line("preventiveAction", "What would prevent it? (optional)")}</div>
            <Attachments type="EXPLANATION" id={x.id} canAdd title="Evidence" />
            <p className="text-sm text-slate">You can send this once. It cannot be changed afterwards.</p>
            {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          </> : <><Status value={x.status} /><Answer x={x} /><Attachments type="EXPLANATION" id={x.id} canAdd={false} title="Evidence" /></>}
        </div>
      )}
    </Dialog>
  );
}

// ------------------------------------------------------------------ command centre

interface CentreData {
  date: string; owed: { warehouseId: number; storeName: string; employeeId: number; employeeName: string; reportDate: string; attendanceStatus: string; clockOutAt: string | null; exceptionKind: string | null; exceptionReason: string | null }[]; today: { required: number; submitted: number }; open: { n: number; shortValue: number; overValue: number; escalated: number }; explanations: { waiting: number; late: number; toReview: number };
  exceptions: { id: number; employeeName: string; kind: string; reason: string; stores: string; reconcileBy: string; approverName: string | null; approvedAt: string | null; status: string; createdAt: string }[]; departments: { warehouseId: number; storeName: string; departmentName: string | null; lastReport: string | null; stockValue: number; usedValue: number; wastedValue: number; openDifferences: number; shortValue: number }[]; trend: { day: string; shortValue: number; overValue: number; differences: number }[]; items: { productName: string; unitCode: string; times: number; quantity: number; value: number }[];
}
function Centre({ go, setTab }: { go: Go; setTab: (t: string) => void }) {
  const can = useCan();
  const { today, stamp } = useHospitalTime();
  const [day, setDay] = useState(today);
  const q = useH<CentreData>(`/accountability/centre?date=${day}`, { every: 60_000, keep: true });
  const wait = useH<Report[]>(`/accountability/reports${query({ from: addDays(day, -29), to: day, status: "SUBMITTED" })}`);
  const open = useH<Variance[]>("/accountability/variances?status=OPEN");
  const [excuse, setExcuse] = useState<{ id: number; name: string } | null>(null);
  const [check, setCheck] = useState<CentreData["exceptions"][number] | null>(null);
  const c = q.data;
  if (q.isLoading) return <Spinner />;
  if (!c) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const left = Number(c.today.required) - Number(c.today.submitted);
  return (
    <div className="flex flex-col gap-6">
      <div className="flex items-center gap-2"><input type="date" aria-label="Day" className="input w-auto" max={today} value={day} onChange={(e) => e.target.value && setDay(e.target.value)} /></div>
      <Tiles><Tile label="Yet to submit" value={left} warn={left > 0} note={`of ${c.today.required} due on ${date(c.date)}`} /><Tile label="Submitted" value={c.today.submitted} /><Tile label="To approve" value={wait.data?.length ?? "…"} /><Tile label="Open differences" value={c.open.n} warn={Number(c.open.n) > 0} note={Number(c.open.escalated) > 0 ? `${c.open.escalated} escalated` : undefined} /><Tile label="Value missing" value={money(c.open.shortValue)} warn={Number(c.open.shortValue) > 0} /><Tile label="Explanations waiting" value={c.explanations.waiting} note={[Number(c.explanations.late) > 0 && `${c.explanations.late} late`, Number(c.explanations.toReview) > 0 && `${c.explanations.toReview} to review`].filter(Boolean).join(", ") || undefined} warn={Number(c.explanations.late) > 0} /></Tiles>
      <div className="grid items-start gap-6 lg:grid-cols-2">
        <Card title="Departments yet to submit">{c.owed.length ? <ul className="divide-y divide-line text-sm">{c.owed.map((o) => <li key={`${o.warehouseId}${o.employeeId}${o.reportDate}`} className="flex flex-wrap items-center gap-2 py-2.5 first:pt-0"><span className="min-w-40 flex-1"><b className="text-navy">{o.storeName}</b><span className="block text-slate">{o.employeeName}, {date(o.reportDate)}{o.clockOutAt && ", already left"}</span>{o.exceptionReason && <span className="block text-xs">{o.exceptionKind === "EMERGENCY" ? "Emergency" : "Excused"}: {o.exceptionReason}</span>}</span>{!o.exceptionKind && o.attendanceStatus === "OPEN" && can("accountability.override") && <Button size="sm" variant="secondary" onClick={() => setExcuse({ id: o.employeeId, name: o.employeeName })}>Let them leave</Button>}</li>)}</ul> : <Empty title="Every report is in" />}</Card>
        <Card title="To approve">{wait.data?.length ? <ul className="divide-y divide-line text-sm">{wait.data.slice(0, 8).map((r) => <li key={r.id} className="flex items-center gap-2 py-2.5 first:pt-0"><span className="min-w-0 flex-1"><b className="text-navy">{r.storeName}</b><span className="block text-slate">{date(r.reportDate)}, {r.submittedByName}</span></span>{Number(r.differences) > 0 && <Badge tone="red">{r.differences} differences</Badge>}<Button size="sm" variant="secondary" onClick={() => go({ report: String(r.id) })}>Open</Button></li>)}</ul> : <Empty title="Nothing to approve" />}</Card>
        <Card title="Largest open differences" actions={<button type="button" className="text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setTab("differences")}>All differences</button>}>{open.data?.length ? <ul className="divide-y divide-line text-sm">{open.data.slice(0, 8).map((v) => <li key={v.id}><button type="button" className="flex w-full items-center gap-3 py-2.5 text-left hover:bg-cloud" onClick={() => go({ variance: String(v.id) })}><span className="min-w-0 flex-1"><b className="text-navy">{v.productName}</b><span className="block text-slate">{v.storeName}, {date(v.reportDate)}</span></span><span className="num text-right"><b className={Number(v.quantity) < 0 ? "text-danger" : "text-navy"}>{sign(v.quantity)} {v.unitCode}</b><span className="block text-xs text-slate">{money(Math.abs(Number(v.value)))}</span></span><Status value={v.status} /></button></li>)}</ul> : <Empty title="No open differences" />}</Card>
        <Card title="Missing again and again" description="Items short in the last 30 days."><Bars rows={c.items.map((i) => ({ name: i.productName, value: Math.abs(Number(i.value)), note: `${Math.abs(Number(i.quantity))} ${i.unitCode}, ${i.times} time${Number(i.times) === 1 ? "" : "s"}` }))} show={money} /></Card>
      </div>
      <Card><Columns name="Value missing, by report day" show={money} rows={c.trend.map((t) => ({ label: date(t.day).replace(/ \d{4}$/, ""), value: Number(t.shortValue) }))} /></Card>
      <Card title="Every store, last 30 days"><List rows={c.departments} keyOf={(r) => r.warehouseId} empty="No stores" cols={[{ head: "Store", main: true, cell: (r) => <>{r.storeName}{r.departmentName && <span className="block text-xs font-normal text-slate">{r.departmentName}</span>}</> }, { head: "Last report", cell: (r) => (r.lastReport ? date(r.lastReport) : "Never") }, { head: "Stock now", right: true, cell: (r) => money(r.stockValue) }, { head: "Used", right: true, cell: (r) => money(r.usedValue) }, { head: "Wasted", right: true, cell: (r) => money(r.wastedValue) }, { head: "Open", right: true, cell: (r) => r.openDifferences }, { head: "Missing", right: true, cell: (r) => <span className={Number(r.shortValue) > 0 ? "font-bold text-danger" : ""}>{money(r.shortValue)}</span> }]} /></Card>
      {c.exceptions.length > 0 && <Card title="Left without a report"><ul className="divide-y divide-line text-sm">{c.exceptions.map((x) => <li key={x.id} className="flex flex-wrap items-center gap-3 py-2.5 first:pt-0"><span className="min-w-52 flex-1"><b className="text-navy">{x.employeeName}</b> <span className="text-slate">{x.stores}, {stamp(x.createdAt)}</span><span className="block">{x.reason}</span><span className="block text-xs text-slate">{x.status === "OPEN" ? `To be completed by ${date(x.reconcileBy)}` : "Completed since"}{x.approverName && `, allowed by ${x.approverName}`}</span></span><Badge tone={x.kind === "EMERGENCY" ? "red" : "gold"}>{x.kind === "EMERGENCY" ? "Emergency" : "Excused"}</Badge>{!x.approvedAt && can("accountability.override", "accountability.review") && <Button size="sm" variant="secondary" onClick={() => setCheck(x)}>Review</Button>}</li>)}</ul></Card>}
      {excuse && <ReasonDialog title={`Let ${excuse.name} leave without the report?`} intro="The report is still owed by tomorrow. Your name and reason are kept." submit="Let them leave" path="/accountability/permits" extra={{ employeeId: excuse.id }} say={`${excuse.name} can clock out`} onClose={() => setExcuse(null)} />}
      {check && <ReasonDialog title={`Review ${check.employeeName}'s emergency exit`} field="note" label="Note" required={false} submit="Accept" path={`/accountability/exceptions/${check.id}/review`} say="Reviewed" onClose={() => setCheck(null)} />}
    </div>
  );
}

// ------------------------------------------------------------------ management report

interface Built { from: string; to: string; scope: string; sections: { title: string; columns: string[]; rows: unknown[][] }[] }
function Management() {
  const { today } = useHospitalTime();
  const toast = useToast();
  const departments = useDepartments(), stores = useStockOptions();
  const [f, setF] = useState({ from: today, to: today, departmentId: "", warehouseId: "" });
  const [busy, setBusy] = useState("");
  const q = useH<Built>(`/accountability/management${query(f)}`, { keep: true });
  const file = (format: string) => { setBusy(format); saveFile(`${H}/accountability/management/file${query({ ...f, format })}`, `accountability-${f.from}.${format}`).catch((e) => toast({ tone: "error", title: "Not downloaded", body: errorMessage(e) })).finally(() => setBusy("")); };
  return (
    <>
      <div className="mb-5 flex flex-wrap items-center gap-2"><DateRange from={f.from} to={f.to} max={today} onChange={(from, to) => setF({ ...f, from, to })} /><Pick label="Department" value={f.departmentId} onChange={(departmentId) => setF({ ...f, departmentId, warehouseId: "" })} all="All departments" options={departmentOptions(departments.data)} /><Pick label="Store" value={f.warehouseId} onChange={(warehouseId) => setF({ ...f, warehouseId })} all="All stores" options={(stores.data?.stores ?? []).map((s) => [s.id, s.name])} /><Button variant="secondary" loading={busy === "pdf"} onClick={() => file("pdf")}><Download className="size-4" aria-hidden />PDF</Button><Button variant="secondary" loading={busy === "xlsx"} onClick={() => file("xlsx")}><Download className="size-4" aria-hidden />Excel</Button></div>
      {q.isLoading ? <Spinner /> : !q.data ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <div className="card px-5 sm:px-6">{q.data.sections.map((s, i) => <Fold key={s.title} open={i < 2} title={s.title} note={s.rows.length ? `${s.rows.length} line${s.rows.length === 1 ? "" : "s"}` : "Nothing"}>{s.rows.length > 0 && <div className="overflow-x-auto"><table className="w-full text-sm"><thead><tr>{s.columns.map((c) => <th key={c} className="table-head whitespace-nowrap">{c}</th>)}</tr></thead><tbody>{s.rows.map((r, n) => <tr key={n} className="border-t border-line">{r.map((v, k) => <td key={k} className={clsx("px-3 py-2 align-top", typeof v === "number" && "num text-right")}>{typeof v === "number" ? v.toLocaleString("en-NG", { maximumFractionDigits: 2 }) : v === null || v === undefined || v === "" ? "—" : String(v)}</td>)}</tr>)}</tbody></table></div>}</Fold>)}</div>}
    </>
  );
}

interface Rule { id: number; warehouseId: number; storeName: string; departmentId: number | null; departmentName: string | null; roleId: number | null; roleName: string | null; jobTitle: string | null; shiftId: number | null; shiftName: string | null; employeeId: number | null; employeeName: string | null; status: string }
function Rules() {
  const q = useH<Rule[]>("/accountability/rules");
  const stores = useStockOptions(), departments = useDepartments(), shifts = useH<{ id: number; name: string }[]>("/shifts");
  const [edit, setEdit] = useState<Rule | "new" | null>(null);
  const list = Array.isArray(shifts.data) ? shifts.data : [];
  const who = (r: Rule) => [r.departmentName && `everybody in ${r.departmentName}`, r.roleName, r.jobTitle, r.shiftName && `${r.shiftName} shift`, r.employeeName].filter(Boolean).join(", ");
  const e = edit === "new" ? null : edit;
  return (
    <Card title="Who must report before clocking out" actions={<Button size="sm" onClick={() => setEdit("new")}>Add</Button>}>
      <List q={q} rows={q.data} onOpen={setEdit} empty="Nobody has to report yet" cols={[{ head: "Store", main: true, cell: (r) => r.storeName }, { head: "Who", cell: who }, { head: "Status", cell: (r) => <Status value={r.status} /> }]} />
      {edit && <FormDialog title="Who must report" intro="Fill in one or more. A person must match all of them." fields={[{ name: "warehouseId", label: "Store to count", type: "select", required: true, options: (stores.data?.stores ?? []).map((s) => [s.id, s.name]) }, { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) }, { name: "jobTitle", label: "Job title" }, { name: "shiftId", label: "Shift", type: "select", options: list.map((s) => [s.id, s.name]) }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "On"], ["INACTIVE", "Off"]] }]} initial={{ warehouseId: String(e?.warehouseId ?? ""), departmentId: String(e?.departmentId ?? ""), jobTitle: e?.jobTitle ?? "", shiftId: String(e?.shiftId ?? ""), status: e?.status ?? "ACTIVE" }} say="Saved" onClose={() => setEdit(null)} send={(b) => ({ method: e ? "PUT" : "POST", path: `/accountability/rules${e ? `/${e.id}` : ""}`, body: { roleId: e?.roleId ?? null, employeeId: e?.employeeId ?? null, ...b } })} />}
    </Card>
  );
}
