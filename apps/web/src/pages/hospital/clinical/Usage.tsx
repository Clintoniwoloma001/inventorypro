import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, Tabs, useCan } from "../../../components/kit";
import { Alert, Button, Card, Empty, Input, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, money } from "../../../lib/format";
import { DateRange, List, Pick, query, useH, useHospitalTime, useSave, useStockOptions } from "../kit";
import { Bars, Columns } from "./charts";
import { Tile, Tiles } from "./FrontDesk";
import { Chips, PatientPicker, usedBody, UsedItems, useMyStores, type Used } from "./shared";

export const PURPOSES: Record<string, string> = { PATIENT_CARE: "For a patient", DEPARTMENT: "For the department", WASTAGE: "Wasted", SPILLAGE: "Spilt", DAMAGED: "Damaged", EXPIRED: "Expired", PROCEDURE: "Operation", LAB_TEST: "Laboratory test", REPEAT_TEST: "Repeated test", FAILED_TEST: "Failed test", QUALITY_CONTROL: "Quality control" };
interface Row { id: number; usageNo: string; createdAt: string; purpose: string; notes: string | null; usedByName: string; storeName: string; patientNo: string | null; patientName: string | null; procedureName: string | null; testName: string | null; productName: string; unitCode: string; batchNo: string | null; quantity: number; expectedQuantity: number | null; value: number }
interface Sum { quantity: number; value: number; times: number }
interface Analysis {
  items: (Sum & { productId: number; productName: string; unitCode: string; patients: number; wasted: number | null })[]; places: (Sum & { warehouseId: number; storeName: string; kind: string; productId: number; productName: string; unitCode: string })[]; purposes: (Sum & { purpose: string })[]; people: (Sum & { usedByName: string })[]; days: (Sum & { day: string })[];
  expected: { name: string; productName: string; unitCode: string; times: number; expected: number; used: number; difference: number }[];
}

export function Usage() {
  const can = useCan();
  const use = can("hospital.stock.use");
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? (use && !can("clinical.analytics", "hospital.reports.view") ? "record" : "where");
  return (
    <>
      <PageHeader title="Items used" description="Gauze, gloves, reagents and everything else that leaves a ward, laboratory or theatre store." />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "record", label: "Record", hidden: !use }, { value: "where", label: "Where items go" }, { value: "list", label: "Every record" }]} />
      {tab === "record" ? <Record first={params.get("store") ?? ""} /> : tab === "where" ? <Where /> : <Every />}
    </>
  );
}

function Record({ first }: { first: string }) {
  const patients = useCan()("hospital.patients.view");
  const stores = useMyStores();
  const [pick, setPick] = useState(first);
  const store = (stores.data ?? []).find((s) => String(s.id) === pick) ?? stores.data?.[0];
  const [why, setWhy] = useState(patients ? "PATIENT_CARE" : "DEPARTMENT");
  const [patient, setPatient] = useState(""), [notes, setNotes] = useState(""), [rows, setRows] = useState<Used[]>([]);
  const waste = ["WASTAGE", "SPILLAGE", "DAMAGED", "EXPIRED"].includes(why);
  const save = useSave<void>(() => ({ path: "/clinical/usage", body: { warehouseId: store!.id, purpose: why, patientId: patient ? Number(patient) : null, notes: notes || null, lines: usedBody(rows) } }), { say: (r) => `Recorded, ${r.number}`, quiet: true, then: () => { setRows([]); setNotes(""); } });
  if (stores.isLoading) return <Spinner />;
  if (!store) return <Card><Empty title="Your department has no store">Ask an administrator to link one to your ward or department.</Empty></Card>;
  return (
    <Card>
      <div className="flex max-w-3xl flex-col gap-5">
        {stores.data!.length > 1 && <div><p className="label">From</p><Chips label="Store" options={stores.data!.map((s) => [String(s.id), s.name] as const)} value={String(store.id)} onChange={(v) => { setPick(v); setRows([]); }} /></div>}
        <div><p className="label">What for?</p><Chips label="What for" options={["PATIENT_CARE", "DEPARTMENT", "WASTAGE", "SPILLAGE", "DAMAGED", "EXPIRED"].filter((p) => patients || p !== "PATIENT_CARE").map((p) => [p, PURPOSES[p]] as const)} value={why} onChange={setWhy} /></div>
        {why === "PATIENT_CARE" && <div><p className="label">Patient</p><PatientPicker value={patient} onChange={setPatient} /></div>}
        <div><p className="label">Items from {store.name}</p><UsedItems key={store.id} store={String(store.id)} rows={rows} onChange={setRows} /></div>
        <Input label={waste ? "What happened?" : "Note (optional)"} value={notes} onChange={(e) => setNotes(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <Button className="self-start" size="lg" disabled={!usedBody(rows).length || (why === "PATIENT_CARE" && !patient) || (waste && notes.trim().length < 3)} loading={save.isPending} onClick={() => save.mutate()}>Record and take from stock</Button>
      </div>
    </Card>
  );
}

function useSpan() {
  const { today } = useHospitalTime();
  const [f, setF] = useState({ from: addDays(today, -29), to: today, warehouseId: "", productId: "" });
  return { f, set: (p: Partial<typeof f>) => setF({ ...f, ...p }), today };
}
function Filters({ s, stores }: { s: ReturnType<typeof useSpan>; stores: [number, string][] }) {
  return <div className="mb-5 flex flex-wrap items-center gap-2"><DateRange from={s.f.from} to={s.f.to} max={s.today} onChange={(from, to) => s.set({ from, to })} /><Pick label="Store" value={s.f.warehouseId} onChange={(warehouseId) => s.set({ warehouseId })} all="All places" options={stores} /></div>;
}

function Where() {
  const s = useSpan();
  const stores = useStockOptions();
  const q = useH<Analysis>(`/clinical/usage/analysis${query(s.f)}`, { keep: true });
  const a = q.data, total = (a?.purposes ?? []).reduce((n, p) => n + Number(p.value), 0), waste = (a?.purposes ?? []).filter((p) => ["WASTAGE", "SPILLAGE", "DAMAGED", "EXPIRED"].includes(p.purpose)).reduce((n, p) => n + Number(p.value), 0);
  const item = a?.items.find((i) => String(i.productId) === s.f.productId);
  const places = Object.values((a?.places ?? []).reduce<Record<string, { name: string; value: number; quantity: number; unit: string }>>((m, p) => { const x = (m[p.storeName] ??= { name: p.storeName, value: 0, quantity: 0, unit: p.unitCode }); x.value += Number(p.value); x.quantity += Number(p.quantity); return m; }, {})).sort((x, y) => (item ? y.quantity - x.quantity : y.value - x.value));
  return (
    <>
      <div className="flex flex-wrap items-start gap-2"><Filters s={s} stores={(stores.data?.stores ?? []).map((w) => [w.id, w.name])} /><Pick label="Item" value={s.f.productId} onChange={(productId) => s.set({ productId })} all="Every item" options={(a?.items ?? []).map((i) => [i.productId, i.productName])} /></div>
      {q.isLoading ? <Spinner /> : !a ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !a.items.length ? <Card><Empty title="Nothing was recorded in this period" /></Card> : (
        <div className="flex flex-col gap-6">
          <Tiles><Tile label="Value used" value={money(total)} /><Tile label="Wasted, spilt or expired" value={money(waste)} note={total > 0 ? `${Math.round((waste / total) * 100)}% of the value` : undefined} warn={waste > 0} />{item && <Tile label={item.productName} value={`${Number(item.quantity)} ${item.unitCode}`} note={`${item.patients} patients`} />}<Tile label="Records" value={a.purposes.reduce((n, p) => n + Number(p.times), 0)} /></Tiles>
          <div className="grid items-start gap-6 lg:grid-cols-2">
            <Card title={item ? `Where ${item.productName} goes` : "Where it goes"}><Bars rows={places.map((p) => ({ name: p.name, value: item ? p.quantity : p.value }))} show={(v) => (item ? `${v} ${item.unitCode}` : money(v))} /></Card>
            <Card title="What it was for"><Bars rows={a.purposes.map((p) => ({ name: PURPOSES[p.purpose] ?? p.purpose, value: Number(p.value) }))} show={money} /></Card>
            <Card title="Day by day"><Columns name="Value used" show={money} rows={a.days.map((d) => ({ label: date(d.day).replace(/ \d{4}$/, ""), value: Number(d.value) }))} /></Card>
            <Card title="Who recorded it"><Bars rows={a.people.slice(0, 10).map((p) => ({ name: p.usedByName, value: Number(p.value), note: `${p.times} records` }))} show={money} /></Card>
          </div>
          <Card title="By item"><List rows={a.items} keyOf={(r) => r.productId} onOpen={(r) => s.set({ productId: String(r.productId) })} empty="None" cols={[{ head: "Item", main: true, cell: (r) => r.productName }, { head: "Used", right: true, cell: (r) => `${Number(r.quantity)} ${r.unitCode}` }, { head: "Wasted", right: true, cell: (r) => (Number(r.wasted) > 0 ? <span className="text-danger">{Number(r.wasted)}</span> : "0") }, { head: "Patients", right: true, cell: (r) => r.patients }, { head: "Value", right: true, cell: (r) => money(r.value) }]} /></Card>
          <Card title="Used against expected" description="Tests and operations whose usual items have been set."><List rows={a.expected.map((x, id) => ({ ...x, id }))} empty="No usual quantities are set yet" cols={[{ head: "Test or operation", main: true, cell: (r) => r.name }, { head: "Item", cell: (r) => r.productName }, { head: "Times", right: true, cell: (r) => r.times }, { head: "Expected", right: true, cell: (r) => Number(r.expected) }, { head: "Used", right: true, cell: (r) => Number(r.used) }, { head: "Difference", right: true, cell: (r) => <span className={Number(r.difference) > 0 ? "font-bold text-danger" : ""}>{Number(r.difference) > 0 ? "+" : ""}{Number(r.difference)} {r.unitCode}</span> }]} /></Card>
        </div>
      )}
    </>
  );
}

function Every() {
  const s = useSpan();
  const { stamp } = useHospitalTime();
  const stores = useStockOptions();
  const q = useH<Row[]>(`/clinical/usage${query(s.f)}`, { keep: true });
  return <Card><Filters s={s} stores={(stores.data?.stores ?? []).map((w) => [w.id, w.name])} /><List q={q} rows={q.data} empty="Nothing was recorded in this period" cols={[{ head: "Item", main: true, cell: (r) => <>{Number(r.quantity)} {r.unitCode} {r.productName}<span className="block text-xs font-normal text-slate">{[r.usageNo, r.batchNo && `batch ${r.batchNo}`].filter(Boolean).join(" · ")}</span></> }, { head: "For", cell: (r) => <>{r.procedureName ?? r.testName ?? PURPOSES[r.purpose]}{r.patientName && <span className="block text-xs text-slate">{r.patientName}, {r.patientNo}</span>}{r.notes && <span className="block text-xs text-slate">{r.notes}</span>}</> }, { head: "Store", cell: (r) => r.storeName }, { head: "By", cell: (r) => <>{r.usedByName}<span className="block text-xs text-slate">{stamp(r.createdAt)}</span></> }, { head: "Value", right: true, cell: (r) => money(r.value) }]} /></Card>;
}
