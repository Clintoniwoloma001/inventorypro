import { useState } from "react";
import { Link } from "react-router-dom";
import { addDays, ExpiryDate, type Shelf, ShelfExpiry, Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, money } from "../../../lib/format";
import { DateRange, FormDialog, List, Pick, query, useH, useHospitalTime } from "../kit";
import { Bars, Columns } from "./charts";
import { Chips } from "./shared";

import { Tile, Tiles } from "./FrontDesk";

interface Data {
  brought: { visits: number; tests: number };
  patients: Record<"registered" | "newPatients" | "returningPatients" | "inpatients" | "admitted" | "discharged" | "averageStay" | "operations", number | null>; visits: Record<"total" | "completed" | "pending" | "emergency" | "referred" | "booked" | "walkIn" | "admitted" | "followUps" | "waitMinutes" | "visitMinutes", number | null>;
  trend: { day: string; visits: number; newPatients: number; admissions: number; prescriptions: number; tests: number }[]; doctors: { name: string; visits: number; completed: number; minutes: number | null }[]; bookings: { doctor: string; specialty: string; booked: number; attended: number; missed: number; cancelled: number; online: number; places: number }[];
  medicines: Record<"prescriptions" | "lines" | "waiting" | "part" | "dispensed" | "dosesDue" | "dosesGiven" | "dosesMissed" | "dosesUnrecorded" | "lostValue" | "returns", number>; prescribed: (Shelf & { name: string; times: number; quantity: number; unitCode: string })[]; expiry: Batch[]; early: { n: number; patients: number; staff: number }; conditions: { name: string; code: string | null; patients: number }[]; lab: Record<"ordered" | "released" | "waiting" | "hours" | "late", number | null>; tests: { name: string; times: number }[];
  stores: { name: string; stockValue: number; patientUse: number; departmentUse: number; wasted: number; sent: number; received: number }[];
}
const MEASURES = [["visits", "Visits"], ["newPatients", "New patients"], ["admissions", "Admissions"], ["prescriptions", "Prescriptions"], ["tests", "Results released"]] as const;
const plain = (v: number) => v.toLocaleString("en-NG");
const share = (a: number | null, b: number | null) => (Number(b) > 0 ? `${Math.round((Number(a) / Number(b)) * 100)}%` : "—");

export function Analytics() {
  const { today } = useHospitalTime();
  const [tab, setTab] = useState("care");
  const [f, setF] = useState({ from: addDays(today, -29), to: today, step: "day" });
  const [m, setM] = useState<(typeof MEASURES)[number][0]>("visits");
  const q = useH<Data>(tab === "quality" ? null : `/clinical/analytics${query(f)}`, { keep: true });
  const d = q.data;
  const quick: [string, string, string][] = [["7 days", addDays(today, -6), "day"], ["30 days", addDays(today, -29), "day"], ["3 months", addDays(today, -89), "week"], ["12 months", addDays(today, -364), "month"]];
  const name = (day: string) => (f.step === "month" || f.step === "quarter" ? new Intl.DateTimeFormat("en-NG", { month: "short", year: "2-digit" }).format(new Date(`${day}T12:00:00`)) : date(day).replace(/ \d{4}$/, ""));
  return (
    <>
      <PageHeader title="Hospital figures" description="Counted from what staff record. Nothing here is estimated." />
      <Tabs value={tab} onChange={setTab} tabs={[{ value: "care", label: "Patients and care" }, { value: "medicines", label: "Medicines and tests" }, { value: "stock", label: "Stock by place" }, { value: "quality", label: "Can we trust the figures?" }]} />
      {tab === "quality" ? <Quality /> : <>
        <div className="mb-5 flex flex-wrap items-center gap-2">{quick.map(([l, from, step]) => <Button key={l} size="sm" variant={f.from === from && f.to === today ? "navy" : "secondary"} onClick={() => setF({ from, to: today, step })}>{l}</Button>)}<DateRange from={f.from} to={f.to} max={today} onChange={(from, to) => setF({ ...f, from, to })} /><Pick label="Group by" value={f.step} onChange={(step) => setF({ ...f, step })} options={[["day", "By day"], ["week", "By week"], ["month", "By month"], ["quarter", "By quarter"]]} /></div>
        {q.isLoading ? <Spinner /> : !d ? <Alert tone="error">{errorMessage(q.error)}</Alert> : tab === "care" ? (
          <div className="flex flex-col gap-6">
            <Tiles><Tile label="Visits" value={plain(Number(d.visits.total) + Number(d.brought.visits))} note={Number(d.brought.visits) > 0 ? `${plain(Number(d.brought.visits))} from the old system` : `${d.visits.completed} finished`} /><Tile label="New patients" value={plain(Number(d.patients.newPatients))} note={`${d.patients.returningPatients} came back`} /><Tile label="Wait for a doctor" value={d.visits.waitMinutes === null ? "—" : `${d.visits.waitMinutes} min`} note="on average" /><Tile label="Inpatients now" value={Number(d.patients.inpatients)} note={`${d.patients.admitted} admitted, ${d.patients.discharged} left`} /><Tile label="Average stay" value={d.patients.averageStay === null ? "—" : `${d.patients.averageStay} days`} /><Tile label="Operations" value={Number(d.patients.operations)} /></Tiles>
            <Card><div className="mb-3"><Pick label="Show" value={m} onChange={(v) => setM(v as "visits")} options={MEASURES.map(([k, l]) => [k, l])} /></div><Columns name={MEASURES.find(([k]) => k === m)![1]} show={plain} rows={d.trend.map((t) => ({ label: name(t.day), value: Number(t[m]) }))} /></Card>
            <div className="grid items-start gap-6 lg:grid-cols-2">
              <Card title="How patients came"><Bars show={plain} rows={([["Walked in", d.visits.walkIn], ["Booked", d.visits.booked], ["Referred by another clinic", d.visits.referred], ["Emergency", d.visits.emergency]] as const).map(([n, v]) => ({ name: n, value: Number(v) }))} /></Card>
              <Card title="Conditions treated" description="Shown only when three or more patients had them."><Bars show={(v) => `${v} patients`} rows={d.conditions.map((c) => ({ name: c.name, value: Number(c.patients) }))} /></Card>
            </div>
            <Card title="Doctors"><List rows={d.doctors} keyOf={(r) => r.name} empty="No visits" cols={[{ head: "Doctor", main: true, cell: (r) => r.name }, { head: "Visits", right: true, cell: (r) => r.visits }, { head: "Finished", right: true, cell: (r) => r.completed }, { head: "Minutes each", right: true, cell: (r) => r.minutes ?? "—" }]} /></Card>
            <Card title="Appointments"><List rows={d.bookings} keyOf={(r) => r.doctor} empty="No appointments" cols={[{ head: "Doctor", main: true, cell: (r) => <>{r.doctor}<span className="block text-xs font-normal text-slate">{r.specialty}</span></> }, { head: "Booked", right: true, cell: (r) => r.booked }, { head: "Online", right: true, cell: (r) => r.online }, { head: "Came", right: true, cell: (r) => r.attended }, { head: "Did not come", right: true, cell: (r) => r.missed }, { head: "Cancelled", right: true, cell: (r) => r.cancelled }, { head: "Places filled", right: true, cell: (r) => share(r.booked, r.places) }]} /></Card>
          </div>
        ) : tab === "medicines" ? (
          <div className="flex flex-col gap-6">
            <Tiles><Tile label="Prescriptions" value={plain(Number(d.medicines.prescriptions))} note={`${d.medicines.lines} medicines`} /><Tile label="Not dispensed yet" value={d.medicines.waiting} note={`${d.medicines.part} partly`} /><Tile label="Ward doses given" value={share(d.medicines.dosesGiven, d.medicines.dosesDue)} note={`${d.medicines.dosesGiven} of ${d.medicines.dosesDue} due`} /><Tile label="Doses not recorded" value={d.medicines.dosesUnrecorded} warn={Number(d.medicines.dosesUnrecorded) > 0} note={`${d.medicines.dosesMissed} missed`} /><Tile label="Given before the date" value={d.early.n} warn={Number(d.early.n) > 0} note={`${d.early.patients} patients`} /><Tile label="Medicine lost" value={money(d.medicines.lostValue)} note={`${d.medicines.returns} returns`} /></Tiles>
            <div className="grid items-start gap-6 lg:grid-cols-2"><Card title="Most prescribed"><Bars show={(v) => `${v} times`} rows={d.prescribed.map((p) => ({ name: p.name, value: Number(p.times), note: <>{Number(p.quantity)} {p.unitCode} in all<ShelfExpiry item={p} unit={p.unitCode} blank={<span className="block text-xs">No expiry date recorded</span>} /></> }))} /></Card><Card title="Laboratory tests"><Bars show={(v) => `${v} times`} rows={d.tests.map((t) => ({ name: t.name, value: Number(t.times) }))} /><p className="mt-4 border-t border-line pt-3 text-sm text-slate">{d.lab.released} released in {d.lab.hours ?? "—"} hours on average, {d.lab.late} later than promised, {d.lab.waiting} waiting now.{Number(d.brought.tests) > 0 && ` ${plain(Number(d.brought.tests))} more were done in the old system.`}</p></Card></div>
            <MedicineExpiry rows={d.expiry ?? []} />
          </div>
        ) : (
          <Card title="Stock by place"><List rows={d.stores} keyOf={(r) => r.name} empty="No stores" cols={[{ head: "Store", main: true, cell: (r) => r.name }, { head: "Stock now", right: true, cell: (r) => money(r.stockValue) }, { head: "Received", right: true, cell: (r) => money(r.received) }, { head: "Sent out", right: true, cell: (r) => money(r.sent) }, { head: "For patients", right: true, cell: (r) => money(r.patientUse) }, { head: "For the department", right: true, cell: (r) => money(r.departmentUse) }, { head: "Wasted", right: true, cell: (r) => <span className={Number(r.wasted) > 0 ? "font-bold text-danger" : ""}>{money(r.wasted)}</span> }]} /><p className="mt-4 text-sm"><Link to="/hospital/usage" className="font-semibold text-emerald-600 hover:underline">See item by item where gauze, gloves and reagents go</Link></p></Card>
        )}
      </>}
    </>
  );
}

interface Batch { productId: number; productName: string; batchNo: string; warehouseId: number; warehouseName: string; quantity: number; unitCode: string; expiryDate: string | null; daysLeft: number | null }
function MedicineExpiry({ rows }: { rows: Batch[] }) {
  const gone = rows.filter((r) => r.daysLeft !== null && r.daysLeft < 0), soon = rows.filter((r) => r.daysLeft !== null && r.daysLeft >= 0 && r.daysLeft <= 90), blank = rows.filter((r) => r.daysLeft === null);
  const [show, setShow] = useState<"ALL" | "GONE" | "SOON" | "BLANK">("ALL");
  const shown = { ALL: rows, GONE: gone, SOON: soon, BLANK: blank }[show];
  return (
    <Card title="Expiry of medicines in stock" description="Every batch, the first to expire first. Expired medicines cannot be dispensed.">
      <div className="mb-4"><Chips label="Show" options={[["ALL", `All batches, ${rows.length}`], ["GONE", `Expired, ${gone.length}`], ["SOON", `Within 90 days, ${soon.length}`], ["BLANK", `No expiry date, ${blank.length}`]]} value={show} onChange={setShow} /></div>
      <List rows={shown} keyOf={(b) => `${b.productId}-${b.warehouseId}-${b.batchNo}`} empty="No batches here" cols={[{ head: "Medicine", main: true, cell: (b) => b.productName }, { head: "Batch", cell: (b) => b.batchNo }, { head: "Store", cell: (b) => b.warehouseName }, { head: "In stock", right: true, cell: (b) => `${Number(b.quantity)} ${b.unitCode}` }, { head: "Expires", cell: (b) => <ExpiryDate on={b.expiryDate} days={b.daysLeft} prefix="" /> }]} />
    </Card>
  );
}

interface Gap { key: string; title: string; why: string; todo: string; count: number; checked: boolean }
function Quality() {
  const q = useH<Gap[]>("/clinical/quality");
  const [open, setOpen] = useState<Gap | null>(null);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const bad = q.data.filter((c) => Number(c.count) > 0), good = q.data.filter((c) => !Number(c.count) && c.checked), none = q.data.filter((c) => !Number(c.count) && !c.checked);
  return (
    <div className="flex flex-col gap-6">
      <Alert tone="info" title="What this is for">Every figure here comes from what staff record. This page lists what is missing or left open right now, whatever dates are chosen on the other tabs. Work each number down to 0. Once a week is enough for most, but ward doses and observations need looking at every shift.</Alert>
      <Card title="To put right">{bad.length ? <ul className="divide-y divide-line">{bad.map((c) => <li key={c.key} className="flex flex-wrap items-start gap-4 py-4 first:pt-0"><b className="num w-14 font-display text-2xl text-danger">{plain(Number(c.count))}</b><div className="min-w-56 flex-1"><p className="font-bold text-navy">{c.title}</p><p className="text-sm text-slate">{c.why}</p><p className="mt-1 text-sm text-navy">{c.todo}</p></div><Button size="sm" variant="secondary" aria-label={`Show: ${c.title}`} onClick={() => setOpen(c)}>Show {Number(c.count) === 1 ? "it" : "them"}</Button></li>)}</ul> : <Empty title="No gaps found" />}</Card>
      {good.length > 0 && <Card title="Checked, nothing missing"><ul className="flex flex-wrap gap-2">{good.map((c) => <li key={c.key}><Badge tone="green">{c.title}</Badge></li>)}</ul></Card>}
      {none.length > 0 && <Card title="Nothing recorded to check yet" description="These start counting once staff use that part of Hospital OS."><ul className="flex flex-wrap gap-2">{none.map((c) => <li key={c.key}><Badge tone="slate">{c.title}</Badge></li>)}</ul></Card>}
      {open && <GapRecords gap={open} onClose={() => setOpen(null)} />}
    </div>
  );
}

interface GapRecord { name: string; detail: string | null; toPath: string; productId?: number; batchNo?: string }
/** The records behind one gap. A missing cost or expiry date is filled in here; anything else opens where it is kept. */
function GapRecords({ gap, onClose }: { gap: Gap; onClose: () => void }) {
  const can = useCan();
  const q = useH<GapRecord[]>(`/clinical/quality/${gap.key}`);
  const [fix, setFix] = useState<GapRecord | null>(null);
  const cost = gap.key === "NO_COST" && can("products.manage"), expiry = gap.key === "NO_EXPIRY" && can("hospital.stock.manage");
  const rows = q.data ?? [];
  if (fix) return cost
    ? <FormDialog title={`Cost of ${fix.name}`} fields={[{ name: "unitCost", label: "Cost of one (₦)", type: "number", min: 0, required: true, hint: "What you paid for one. The stock you hold is valued at this from now on; what was used before stays as it was." }]} initial={{ unitCost: "" }} say="Cost saved" onClose={() => setFix(null)} send={(b) => ({ path: `/stock/items/${fix.productId}/cost`, body: b })} />
    : <FormDialog title={`Expiry of ${fix.name}, batch ${fix.batchNo}`} fields={[{ name: "expiryDate", label: "Expiry date on the pack", type: "date", required: true, hint: "Check it first: it cannot be changed here afterwards. If it has passed, the batch can no longer be given out." }]} initial={{ expiryDate: "" }} say="Expiry date saved" onClose={() => setFix(null)} send={(b) => ({ path: "/stock/batches/expiry", body: { productId: fix.productId, batchNo: fix.batchNo, expiryDate: b.expiryDate } })} />;
  return (
    <Dialog open onClose={onClose} size="lg" title={gap.title}>
      <p className="mb-4 text-sm text-slate">{gap.todo}{rows.length < Number(gap.count) && rows.length > 0 && ` The first ${plain(rows.length)} are listed.`}</p>
      <List q={q} rows={q.data} empty="All put right." keyOf={(r) => `${r.name}${r.detail}${r.toPath}${r.batchNo}`} cols={[{ head: "Record", main: true, cell: (r) => r.name }, { head: "", cell: (r) => r.detail ?? "" }]}
        actions={(r) => (cost || expiry ? <Button size="sm" variant="secondary" onClick={() => setFix(r)}>{cost ? "Enter the cost" : "Enter the date"}</Button> : <Link to={r.toPath}><Button size="sm" variant="secondary">Open</Button></Link>)} />
    </Dialog>
  );
}
