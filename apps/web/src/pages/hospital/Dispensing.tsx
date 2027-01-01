import clsx from "clsx";
import { AlertTriangle, ArrowLeft, Lock, Phone, Pill, Plus, Trash2, UserRound } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useSearchParams } from "react-router-dom";
import { addDays, ScanButton, SearchBox, ShelfExpiry, Tabs, useCan, useDebounced, useFeature, useScanner, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { KINDS, PaymentFields, paymentBody, type Payment, type Price, type Unbilled } from "./Bills";
import { Chips } from "./clinical/Chips";
import { Combobox, DateRange, departmentOptions, Facts, ItemPicker, List, Paged, Pick, query, scannedItem, sentence, Status, useDepartments, useH, useHospitalTime, useSave, useStockOptions, type Col, type Stock } from "./kit";
import { PatientForm } from "./Patients";
import type { Cover, PriceLine } from "./care/Hmo";

interface Patient { id: number; patientNo: string; fullName: string; sex: string | null; dateOfBirth: string | null; phone: string | null; allergies: string | null; status: string; lastDispensedOn?: string | null; addressLine?: string | null; nextOfKin?: string | null; nextOfKinPhone?: string | null; current?: Supply[] }
export interface Supply { productId: number; productName: string; unitCode: string; quantity: number; nextRefillDate: string; dispenseNo: string; dispensedOn: string; givenByName: string; receivedByName: string; daysToRefill: number; due: boolean }
interface Given { id: number; dispenseNo: string; kind: string; originalId: number | null; originalNo: string | null; patientId: number | null; patientNo: string | null; patientName: string | null; departmentId: number | null; departmentName: string | null; warehouseName: string; prescriber: string | null; givenByName: string; receivedByName: string; receivedByRelation: string | null; receivedByPhone: string | null; notes: string | null; totalValue?: number; earlyRefill: boolean; createdAt: string; items?: string; nextRefillDate?: string | null }
/** What may be given: expired stock is held, never given. */
const inDate = (s: Stock) => Number(s.quantity) - Number(s.expiredQuantity ?? 0);
interface GivenLine { id: number; productName: string; unitCode: string; batchNo: string | null; expiryDate: string | null; quantity: number; directions: string | null; daysSupply: number | null; nextRefillDate: string | null; earlyRefill: boolean; previousRefillDate: string | null; earlyReason: string | null; returned: number }
interface Early { productId: number; name: string; nextRefillDate: string; lastDispensedOn: string; lastQuantity: number; unitCode: string; givenBy: string; receivedBy: string; dispenseNo: string }

const RELATIONS = ["Self", "Parent", "Spouse", "Child", "Relative", "Carer", "Ward nurse", "Other"];

export function Dispensing() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "records";
  const view = params.get("view");
  return (
    <>
      <PageHeader title="Dispensing" description="Every item given to a patient or a department. Records cannot be edited or deleted."
        actions={<>{can("hospital.stock.issue") && <Link to="/hospital/dispensing/department"><Button variant="secondary">Issue to a department</Button></Link>}{can("hospital.dispensing.create") && <Link to="/hospital/dispensing/new"><Button><Pill className="size-4" aria-hidden />Dispense to a patient</Button></Link>}</>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "records", label: "Records", hidden: !can("hospital.dispensing.view") }, { value: "refills", label: "Refills due", hidden: !can("hospital.dispensing.view") }]} />
      {!can("hospital.dispensing.view") ? null : tab === "refills" ? <Refills /> : <Records />}
      {view && <DispenseView id={Number(view)} onClose={() => { params.delete("view"); setParams(params); }} />}
    </>
  );
}

function recordCols(stamp: (v: unknown) => string): Col<Given>[] {
  return [
    { head: "Given to", main: true, cell: (r) => <>{r.patientName ?? r.departmentName}<span className="block text-xs font-normal text-slate">{r.patientNo ?? "Department"}</span></> },
    { head: "Items", cell: (r) => <span className="line-clamp-2">{r.items}</span> },
    { head: "Given by", cell: (r) => r.givenByName }, { head: "Taken by", cell: (r) => <>{r.receivedByName}{r.receivedByRelation && <span className="block text-xs text-slate">{r.receivedByRelation}</span>}</> },
    { head: "Time", cell: (r) => stamp(r.createdAt) }, { head: "Next refill", cell: (r) => (r.nextRefillDate ? date(r.nextRefillDate) : "—") },
    { head: "Record", cell: (r) => <span className="flex flex-wrap items-center gap-1.5">{r.dispenseNo}{r.kind.includes("RETURN") && <Status value="RETURN" />}{r.earlyRefill && <Badge tone="red">Early</Badge>}</span> },
  ];
}

export function Records({ patientId }: { patientId?: number }) {
  const [params, setParams] = useSearchParams();
  const { stamp, today } = useHospitalTime();
  const [q, setQ] = useState("");
  const [kind, setKind] = useState("");
  const [early, setEarly] = useState(false);
  const [from, setFrom] = useState(addDays(today, -29));
  const [to, setTo] = useState(today);
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useH<Page<Given>>(`/dispensing${query({ q: term, kind, early, patientId, from: patientId ? "" : from, to: patientId ? "" : to, page })}`, { keep: true });
  return (
    <Card title={patientId ? "Everything given" : undefined}>
      {!patientId && (
        <div className="mb-5 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Patient, ID, item, giver or receiver" />
          <DateRange from={from} to={to} max={today} onChange={(a, b) => { setFrom(a); setTo(b); setPage(0); }} />
          <Pick label="Kind" value={kind} onChange={(v) => { setKind(v); setPage(0); }} all="Patients and departments" options={[["PATIENT", "Patients"], ["DEPARTMENT", "Departments"]]} />
          <label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={early} onChange={(e) => { setEarly(e.target.checked); setPage(0); }} />Early refills only</label>
        </div>
      )}
      <Paged q={list} page={page} onPage={setPage} onOpen={(r) => { params.set("view", String(r.id)); setParams(params); }} empty="Nothing was given in this period." cols={recordCols(stamp)} />
    </Card>
  );
}

function Refills() {
  const { today } = useHospitalTime();
  const [days, setDays] = useState("7");
  const q = useH<{ patientId: number; patientNo: string; patientName: string; phone: string | null; productId: number; productName: string; nextRefillDate: string; dispensedOn: string }[]>(`/refills?days=${days}`);
  return (
    <Card title="Refills due" description="Including those missed in the last 14 days." actions={<Pick label="How far ahead" value={days} onChange={setDays} options={[["0", "Up to today"], ["7", "Next 7 days"], ["30", "Next 30 days"], ["90", "Next 90 days"]]} />}>
      <List q={q} rows={q.data} empty="No refills are due." keyOf={(r) => `${r.patientId}-${r.productId}`} cols={[
        { head: "Patient", main: true, cell: (r) => <Link className="hover:underline" to={`/hospital/patients/${r.patientId}`}>{r.patientName}<span className="block text-xs font-normal text-slate">{r.patientNo}</span></Link> }, { head: "Item", cell: (r) => r.productName },
        { head: "Refill date", cell: (r) => <span className={clsx("num font-semibold", r.nextRefillDate < today ? "text-danger" : "text-navy")}>{date(r.nextRefillDate)}{r.nextRefillDate < today && " · missed"}</span> }, { head: "Last given", cell: (r) => date(r.dispensedOn) },
        { head: "Phone", cell: (r) => (r.phone ? <a className="inline-flex items-center gap-1.5 hover:underline" href={`tel:${r.phone}`}><Phone className="size-3.5" aria-hidden />{r.phone}</a> : "—") },
      ]} />
    </Card>
  );
}

export function DispenseView({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [back, setBack] = useState(false);
  const q = useH<Given & { lines: GivenLine[]; returns: { id: number; dispenseNo: string; givenByName: string; receivedByName: string; notes: string; createdAt: string }[] }>(`/dispensing/${id}`);
  const d = q.data;
  const left = d?.lines.filter((l) => Number(l.quantity) > Number(l.returned)) ?? [];
  if (back && d) return <GiveBack d={d} lines={left} onClose={() => setBack(false)} />;
  return (
    <Dialog open onClose={onClose} title={d ? `${d.dispenseNo}` : "Dispensing record"} size="xl" footer={d && !d.originalId && left.length > 0 && can("hospital.dispensing.create", "hospital.stock.issue") && <Button variant="secondary" onClick={() => setBack(true)}>Take items back</Button>}>
      {!d ? q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner /> : (
        <div className="flex flex-col gap-6">
          <Facts items={[[d.patientId ? "Patient" : "Department", d.patientId ? <Link key="p" className="hover:underline" to={`/hospital/patients/${d.patientId}`}>{d.patientName} ({d.patientNo})</Link> : d.departmentName], ["Time", stamp(d.createdAt)], ["Given by", d.givenByName],
            ["Taken by", [d.receivedByName, d.receivedByRelation, d.receivedByPhone].filter(Boolean).join(", ")], ["Store", d.warehouseName], ["Prescribed by", d.prescriber], ["Original record", d.originalNo], ["Value", d.totalValue !== undefined && money(d.totalValue)], ["Notes", d.notes]]} />
          {d.departmentId && !d.originalId && <Link className="text-sm font-semibold text-emerald-600 hover:underline" to={`/hospital/receipts?open=DEPARTMENT-${d.id}`}>See whether the department has confirmed it</Link>}
          <ul className="flex flex-col gap-3">
            {d.lines.map((l) => (
              <li key={l.id} className="rounded-xl bg-cloud p-4 text-sm">
                <div className="flex flex-wrap justify-between gap-2"><p className="font-semibold text-navy">{l.productName}</p><p className="num font-semibold text-navy">{Number(l.quantity)} {l.unitCode}{Number(l.returned) > 0 && <span className="font-normal text-slate"> ({Number(l.returned)} returned)</span>}</p></div>
                <p className="mt-1 text-slate">{[l.directions, l.batchNo && `Batch ${l.batchNo}`, l.expiryDate && `Expires ${date(l.expiryDate)}`, l.daysSupply && `${l.daysSupply} days`, l.nextRefillDate && `Next refill ${date(l.nextRefillDate)}`].filter(Boolean).join(" · ")}</p>
                {l.earlyRefill && <p className="mt-2 flex gap-2 text-danger"><AlertTriangle className="size-4 shrink-0" aria-hidden /><span>Given before the refill date of {date(l.previousRefillDate)}. Reason: {l.earlyReason}</span></p>}
              </li>
            ))}
          </ul>
          {d.returns.length > 0 && <section><h3 className="mb-2 text-sm font-bold">Returns</h3><ul className="flex flex-col gap-2 text-sm">{d.returns.map((r) => <li key={r.id}><b>{r.dispenseNo}</b>, {stamp(r.createdAt)}. Brought back by {r.receivedByName}, taken in by {r.givenByName}. {r.notes}</li>)}</ul></section>}
          <p className="flex items-center gap-2 text-xs text-slate"><Lock className="size-3.5" aria-hidden />This record is permanent. A mistake is put right with a return, which is recorded too.</p>
        </div>
      )}
    </Dialog>
  );
}

function GiveBack({ d, lines, onClose }: { d: Given; lines: GivenLine[]; onClose: () => void }) {
  const [qty, setQty] = useState<Record<number, string>>({});
  const [who, setWho] = useState(d.patientName ?? "");
  const [why, setWhy] = useState("");
  const chosen = lines.filter((l) => Number(qty[l.id]) > 0);
  const save = useSave<void>(() => ({ path: `/dispensing/${d.id}/returns`, body: { lines: chosen.map((l) => ({ lineId: l.id, quantity: Number(qty[l.id]) })), returnedByName: who, reason: why } }), { say: "Items returned to stock", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={`Take items back, ${d.dispenseNo}`} size="lg" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!chosen.length || !who.trim() || why.trim().length < 5} onClick={() => save.mutate()}>Return to stock</Button></>}>
      <div className="flex flex-col gap-4">
        {lines.map((l) => <Input key={l.id} label={`${l.productName} (up to ${Number(l.quantity) - Number(l.returned)} ${l.unitCode})`} type="number" min={0} max={Number(l.quantity) - Number(l.returned)} value={qty[l.id] ?? ""} onChange={(e) => setQty({ ...qty, [l.id]: e.target.value })} />)}
        <Input label="Brought back by" value={who} onChange={(e) => setWho(e.target.value)} /><Input label="Reason" value={why} onChange={(e) => setWhy(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

interface Line { item: Stock; quantity: string; days: string; refill: string; directions: string; batch: string; reason: string; price: string }

/** Medicines run out on a date; gauze and the like do not. */
const runsOut = (i: Stock) => !i.supplyType || i.supplyType === "PHARMACEUTICALS";
const usual = (i: Stock) => Number(i.sellingPrice ?? 0);
const cents = (n: number) => Math.round((n + Number.EPSILON) * 100) / 100;

/** Starts at the store of the person's own department (a pharmacist's is the pharmacy), or the main store. */
function useStore(own = false) {
  const o = useStockOptions();
  const department = useUserSession().me?.employee?.departmentId;
  const [store, setStore] = useState("");
  const stores = o.data?.stores.filter((s) => s.status === "ACTIVE") ?? [];
  return { stores, store: store || String(((own && department && stores.find((s) => s.departmentId === department)) || stores.find((s) => s.defaultStore) || stores[0])?.id ?? ""), setStore, loading: o.isLoading };
}

/** The counter: scan or pick items, and charge for them with a receipt or an invoice, in one go. As a bill, it starts from what the patient has not been charged for. */
export function DispenseToPatient({ bill }: { bill?: boolean }) {
  const toast = useToast();
  const [params, setParams] = useSearchParams();
  const nav = useNavigate();
  const can = useCan();
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const { stores, store, setStore } = useStore(true);
  const patientId = params.get("patient") ?? "";
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const found = useH<Page<Patient>>(`/patients${query({ q: term, size: 20 })}`, { keep: true });
  const patient = useH<Patient>(patientId ? `/patients/${patientId}` : null);
  const [lines, setLines] = useState<Line[]>([]);
  const [relation, setRelation] = useState("Self");
  const [receiver, setReceiver] = useState("");
  const [phone, setPhone] = useState("");
  const [prescriber, setPrescriber] = useState("");
  const [registering, setRegistering] = useState(false);
  const p = patient.data;
  const taker = relation === "Self" ? p?.fullName ?? "" : receiver;
  const giving = can("hospital.dispensing.create");
  const charging = useFeature("HOSPITAL_BILLING") && can("patient_billing.create");
  const reprice = can("patient_billing.adjust");
  const [charge, setCharge] = useState<"PAY" | "LATER" | "NONE">(can("patient_billing.payments") ? "PAY" : "LATER");
  const waiting = useH<Unbilled[]>(charging && patientId ? `/bills/unbilled?patientId=${patientId}` : null);
  const priced = useH<Price[]>(charging ? "/bills/prices" : null);
  const [left, setLeft] = useState<Record<string, { on: boolean; price: string; service?: string }>>({});
  const [services, setServices] = useState<{ s: Price; quantity: string }[]>([]);
  const [discount, setDiscount] = useState({ amount: "", why: "" });
  const [payer, setPayer] = useState({ kind: "PATIENT", name: "", code: "", hmo: "" });
  const covers = useH<Cover[]>(charging && can("hmo.view") && patientId ? `/hmo/covers?patientId=${patientId}` : null);
  const inForce = (covers.data ?? []).filter((c) => c.inForce);
  const tariff = useH<{ lines: PriceLine[] }>(payer.hmo ? `/hmo/${payer.hmo}/prices` : null);
  /** The price agreed with the chosen HMO. The server applies the same one, whatever this screen shows. */
  const agreed = (x: { productId?: number | null; serviceId?: number | null }) => (payer.hmo ? tariff.data?.lines.find((l) => (x.productId ? l.productId === x.productId : !!x.serviceId && l.serviceId === x.serviceId)) : undefined);
  const deal = (x: { productId?: number | null; serviceId?: number | null }, normal: number) => { const a = agreed(x); return a?.price != null ? Number(a.price) : normal; };
  const [pay, setPay] = useState<Payment>({ method: "CASH", amount: "", tendered: "", reference: "" });
  const keyOf = (u: Unbilled) => `${u.sourceType}${u.sourceId}`;
  /** A consultation or a bed with more than one price on the list: the person billing says which. */
  const kinds = (u: Unbilled) => (u.price == null && (u.sourceType === "VISIT" || u.sourceType === "STAY") ? (priced.data ?? []).filter((x) => x.status === "ACTIVE" && x.kind === (u.sourceType === "VISIT" ? "CONSULTATION" : "BED")) : []);
  const older = (waiting.data ?? []).map((w) => { const own = left[keyOf(w)], s = kinds(w).find((x) => String(x.id) === own?.service); return { u: s ? { ...w, serviceId: s.id, price: Number(s.price) } : w, from: w, entered: w.price == null && !s, listed: !!s, on: own?.on ?? !!bill, price: own?.price ?? "" }; });
  const duePrice = (o: (typeof older)[number]) => (o.u.price == null && o.price !== "" ? Number(o.price) : deal(o.u, Number(o.u.price ?? 0)));
  const priceOf = (l: Line) => (l.price !== "" ? Number(l.price) : deal({ productId: l.item.id }, usual(l.item)));
  const charged = charging && charge !== "NONE";
  const subtotal = cents(lines.reduce((t, l) => t + cents(priceOf(l) * (Number(l.quantity) || 0)), 0) + older.filter((o) => o.on).reduce((t, o) => t + cents(duePrice(o) * Number(o.u.quantity)), 0) + services.reduce((t, x) => t + cents(deal({ serviceId: x.s.id }, Number(x.s.price)) * (Number(x.quantity) || 0)), 0));
  const total = cents(subtotal - (Number(discount.amount) || 0));
  const unpriced = charged && (lines.some((l) => l.price === "" && !usual(l.item)) || older.some((o) => o.on && o.u.price == null && o.price === ""));
  const chosen = [...lines.map((l) => ({ productId: l.item.id, serviceId: null as number | null, name: l.item.name })), ...older.filter((o) => o.on).map((o) => ({ productId: o.u.productId, serviceId: o.u.serviceId, name: o.u.description })), ...services.map((x) => ({ productId: null, serviceId: x.s.id, name: x.s.name }))];
  const notCovered = chosen.filter((x) => agreed(x)?.covered === false).map((x) => x.name), needCode = chosen.filter((x) => agreed(x)?.needsAuthorisation).map((x) => x.name);
  const extras = older.filter((o) => o.on).length + services.length;
  const addItem = (item: Stock, quantity = "") => { save.reset(); setLines((ls) => (ls.some((l) => l.item.id === item.id) ? ls.map((l) => (l.item.id === item.id ? { ...l, quantity: String((Number(l.quantity) || 0) + 1) } : l)) : [...ls, { item, quantity, days: "", refill: "", directions: "", batch: "", reason: "", price: "" }])); };
  const onScan = async (code: string) => {
    if (!p || !giving) return toast({ tone: "error", title: "Choose the patient first" });
    try {
      const item = await scannedItem(code, store);
      if (!item) toast({ tone: "error", title: `No item has the code ${code}` });
      else if (Number(item.quantity) <= 0) toast({ tone: "error", title: `${item.name} is out of stock in this store` });
      else addItem(item, "1");
    } catch (e) { toast({ tone: "error", title: errorMessage(e) }); }
  };
  useScanner((c) => void onScan(c), !registering);
  const save = useSave<void>(() => {
    const dispense = { patientId: Number(patientId), warehouseId: Number(store), prescriber: prescriber || null, receivedByName: taker, receivedByRelation: relation, receivedByPhone: phone || null,
    lines: lines.map((l) => ({ productId: l.item.id, quantity: Number(l.quantity), batchNo: l.batch || null, daysSupply: l.days ? Number(l.days) : null, nextRefillDate: l.refill || null, directions: l.directions || null, earlyReason: l.reason || null })) };
    if (!charged) return { path: "/dispensing/patient", body: dispense };
    const others = [...older.filter((o) => o.on).map((o) => ({ productId: o.u.productId, serviceId: o.u.serviceId, sourceType: o.u.sourceType, sourceId: o.u.sourceId, quantity: Number(o.u.quantity), unitPrice: o.entered ? Number(o.price) : o.listed && o.u.sourceType === "STAY" ? Number(o.u.price) : null })), ...services.map((x) => ({ serviceId: x.s.id, quantity: Number(x.quantity) }))];
    const money = { discount: Number(discount.amount) || null, discountReason: discount.why || null, payer: payer.kind, hmoId: payer.hmo ? Number(payer.hmo) : null, payerName: payer.kind === "PATIENT" ? null : payer.name, authorisation: payer.kind === "PATIENT" ? null : payer.code || null, payment: charge === "PAY" && total > 0 ? paymentBody(pay, total) : null };
    return lines.length ? { path: "/bills/checkout", body: { dispense, prices: Object.fromEntries(lines.filter((l) => l.price !== "").map((l) => [l.item.id, Number(l.price)])), services: others, ...money } } : { path: "/bills", body: { patientId: Number(patientId), lines: others, ...money } };
  }, { say: (r) => (charged ? `Bill ${r.number} saved` : `Dispensed, ${r.number}`), quiet: true, then: (r) => nav(charged ? `/hospital/bills?view=${r.id}` : `/hospital/dispensing?view=${r.id}`) });
  // What the server says is not due wins over what this screen had loaded a moment ago.
  const refused = save.error instanceof ApiError && save.error.code === "EARLY_REFILL" ? (save.error.details.lines as Early[]) : [];
  const early = (l: Line): Early | null => {
    const r = refused.find((x) => x.productId === l.item.id);
    const c = p?.current?.find((x) => x.productId === l.item.id && !x.due);
    return r ?? (c ? { productId: c.productId, name: c.productName, nextRefillDate: c.nextRefillDate, lastDispensedOn: c.dispensedOn, lastQuantity: c.quantity, unitCode: c.unitCode, givenBy: c.givenByName, receivedBy: c.receivedByName, dispenseNo: c.dispenseNo } : null);
  };
  const change = (i: number, c: Partial<Line>) => setLines((ls) => ls.map((l, n) => (n === i ? { ...l, ...c } : l)));
  const blocked = lines.some((l) => early(l) && (l.reason.trim().length < 5 || !can("hospital.dispensing.early")));
  const ready = !!p && (lines.length > 0 || (charged && extras > 0)) && lines.every((l) => Number(l.quantity) > 0 && (l.days || l.refill || !runsOut(l.item))) && services.every((x) => Number(x.quantity) > 0) && (!lines.length || !!taker.trim()) && !blocked
    && (!charged || (!unpriced && total >= 0 && (!Number(discount.amount) || discount.why.trim().length >= 3) && (payer.kind === "PATIENT" || !!payer.name.trim()) && (!payer.hmo || (!!tariff.data && !notCovered.length && (!needCode.length || !!payer.code.trim())))));
  const same = taker.trim().toLowerCase() === me!.user.name.toLowerCase();
  return (
    <>
      <Link to={bill ? "/hospital/bills" : "/hospital/dispensing"} className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />{bill ? "Patient bills" : "Dispensing"}</Link>
      <PageHeader title={bill ? "New bill" : "Dispense to a patient"} description={giving && charging ? "Scan items to hand over and charge for them together." : undefined} />
      <div className="grid items-start gap-6 lg:grid-cols-[1.7fr_1fr]">
        <div className="flex flex-col gap-6">
          <Card title="Patient" actions={can("hospital.patients.manage") && <Button size="sm" variant="secondary" onClick={() => setRegistering(true)}><Plus className="size-4" aria-hidden />New patient</Button>}>
            <Combobox wide label="Patient" all="Find by name, ID or phone" value={patientId} chosen={p ? `${p.fullName} (${p.patientNo})` : undefined} onSearch={setQ} loading={found.isFetching} options={(found.data?.items ?? []).filter((x) => x.status === "ACTIVE").map((x) => ({ id: x.id, label: x.fullName, note: [x.patientNo, x.phone].filter(Boolean).join(" · ") }))}
              onChange={(id) => { save.reset(); setLines([]); setLeft({}); setServices([]); setPayer({ kind: "PATIENT", name: "", code: "", hmo: "" }); setParams(id ? { patient: id } : {}, { replace: true }); }} />
            {p && <div className="mt-4 flex flex-col gap-3 text-sm">
              <p className="flex items-center gap-2 text-slate"><UserRound className="size-4" aria-hidden />{[p.sex && sentence(p.sex), p.dateOfBirth && `born ${date(p.dateOfBirth)}`, p.phone].filter(Boolean).join(" · ") || "No other details"}</p>
              {p.allergies && <Alert tone="error" title="Allergies">{p.allergies}</Alert>}
            </div>}
          </Card>
          {p && giving && <Card title={bill ? "Items to hand over now" : "Items"} actions={stores.length > 1 && <Pick label="Store" value={store} onChange={(v) => { setStore(v); setLines([]); }} options={stores.map((s) => [s.id, s.name])} />}>
            <div className="flex gap-2"><div className="min-w-0 flex-1"><ItemPicker store={store} inStockOnly exclude={lines.map((l) => l.item.id)} placeholder="Scan a label, or type a name or code" onCode={(c) => void onScan(c)} onPick={(item) => addItem(item)} /></div><ScanButton onScan={(c) => void onScan(c)} /></div>
            <ul className="mt-4 flex flex-col gap-4">
              {lines.map((l, i) => {
                const e = early(l);
                return (
                  <li key={l.item.id} className={clsx("rounded-xl p-4 ring-1", e ? "bg-danger-50 ring-danger/30" : "ring-line")}>
                    <div className="mb-3 flex items-start justify-between gap-3"><div><p className="font-semibold text-navy">{l.item.name}</p><p className="num text-xs text-slate">{Number(l.item.quantity)} {l.item.unitCode} in this store{charged && usual(l.item) > 0 && ` · ${money(usual(l.item))} each`}</p><ShelfExpiry item={l.item} unit={l.item.unitCode} /></div><div className="flex items-start gap-2">{charged && <b className="num pt-0.5 text-navy">{money(cents(priceOf(l) * (Number(l.quantity) || 0)))}</b>}<button className="rounded-lg p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.item.name}`} onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div></div>
                    <div className="grid gap-3 sm:grid-cols-3">
                      <Input label={`Quantity (${l.item.unitCode})`} type="number" min={0} max={inDate(l.item)} step={l.item.allowsFraction ? "any" : 1} value={l.quantity} onChange={(x) => change(i, { quantity: x.target.value })} />
                      <Input label={runsOut(l.item) ? "Days it lasts" : "Days it lasts (optional)"} type="number" min={1} max={730} value={l.days} onChange={(x) => change(i, { days: x.target.value, refill: Number(x.target.value) > 0 && Number(x.target.value) <= 730 ? addDays(today, Number(x.target.value)) : "" })} />
                      <Input label={runsOut(l.item) ? "Next refill date" : "Next refill date (optional)"} type="date" min={addDays(today, 1)} value={l.refill} onChange={(x) => change(i, { refill: x.target.value, days: "" })} />
                      <div className="sm:col-span-2"><Input label="Directions (optional)" placeholder="One tablet twice a day after food" value={l.directions} onChange={(x) => change(i, { directions: x.target.value })} /></div>
                      {l.item.trackBatch && <Input label="Batch (optional)" placeholder="First to expire" value={l.batch} onChange={(x) => change(i, { batch: x.target.value })} />}
                      {charged && (reprice || !usual(l.item)) && <Input label="Price of one (₦)" type="number" min={0} step="any" placeholder={usual(l.item) ? String(usual(l.item)) : "No price set"} value={l.price} onChange={(x) => change(i, { price: x.target.value })} />}
                    </div>
                    {e && <div className="mt-4 border-t border-danger/20 pt-4">
                      <p className="flex gap-2 text-sm font-semibold text-danger"><AlertTriangle className="size-5 shrink-0" aria-hidden />Not due until {date(e.nextRefillDate)}</p>
                      <p className="mt-1 text-sm">{Number(e.lastQuantity)} {e.unitCode} were given on {date(e.lastDispensedOn)} by {e.givenBy} and taken by {e.receivedBy} ({e.dispenseNo}).</p>
                      {can("hospital.dispensing.early") ? <div className="mt-3"><Field label="Why is it being given early?" htmlFor={`why-${i}`} hint="The reason, your name and the time are kept, and managers are told."><textarea id={`why-${i}`} rows={2} className="input" value={l.reason} onChange={(x) => change(i, { reason: x.target.value })} /></Field></div>
                        : <p className="mt-2 text-sm font-medium">Your role cannot dispense before the refill date. Ask a pharmacist who can.</p>}
                    </div>}
                  </li>
                );
              })}
            </ul>
          </Card>}
          {p && lines.length > 0 && <Card title="Who is taking them">
            <div className="grid gap-4 sm:grid-cols-2">
              <Select label="Relationship to the patient" value={relation} onChange={(x) => setRelation(x.target.value)}>{RELATIONS.map((r) => <option key={r}>{r}</option>)}</Select>
              {relation === "Self" ? <Field label="Name"><p className="py-2.5 font-medium">{p.fullName}</p></Field> : <Input label="Their full name" value={receiver} onChange={(x) => setReceiver(x.target.value)} />}
              <Input label="Phone (optional)" type="tel" value={phone} onChange={(x) => setPhone(x.target.value)} /><Input label="Prescribed by (optional)" value={prescriber} onChange={(x) => setPrescriber(x.target.value)} />
            </div>
            {same && <div className="mt-4"><Alert tone="error">You cannot give items out and collect them yourself.</Alert></div>}
          </Card>}
          {p && charging && <Card title="Charge" actions={giving && lines.length > 0 && <Chips label="Charge" value={charge} onChange={setCharge} options={[...(can("patient_billing.payments") ? [["PAY", "Paid now"] as const] : []), ["LATER", "Invoice to pay later"] as const, ["NONE", "Do not charge now"] as const]} />}>
            {!charged ? <p className="text-sm text-slate">These items will wait under Patient bills, Not billed yet.</p> : <div className="flex flex-col gap-5">
              {!(giving && lines.length > 0) && can("patient_billing.payments") && <Chips label="Payment" value={charge} onChange={setCharge} options={[["PAY", "Paid now"], ["LATER", "Invoice to pay later"]]} />}
              {older.length > 0 && <fieldset><legend className="mb-2 text-sm font-semibold">Already received and not billed</legend><ul className="divide-y divide-line rounded-xl ring-1 ring-line">{older.map((o) => <li key={keyOf(o.u)} className="flex flex-wrap items-center justify-between gap-3 px-4 py-2.5 text-sm">
                <label className="flex min-w-0 items-start gap-2.5"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={o.on} onChange={(x) => setLeft({ ...left, [keyOf(o.u)]: { ...left[keyOf(o.u)], on: x.target.checked, price: o.price } })} /><span><b className="text-navy">{o.u.description}</b><span className="num block text-xs text-slate">{o.u.productId ? `${Number(o.u.quantity)} ${o.u.unitCode} · ` : o.u.sourceType === "STAY" ? `${Number(o.u.quantity)} ${Number(o.u.quantity) === 1 ? "day" : "days"} · ` : ""}{date(o.u.at)} · {o.u.reference}</span></span></label>
                {kinds(o.from).length > 0 ? <label className="w-full sm:w-64"><span className="sr-only">Price for {o.u.description}</span><select className="input" value={left[keyOf(o.u)]?.service ?? ""} onChange={(x) => setLeft({ ...left, [keyOf(o.u)]: { on: true, price: "", service: x.target.value } })}><option value="">Choose the price</option>{kinds(o.from).map((k) => <option key={k.id} value={k.id}>{k.name}, {money(k.price)}</option>)}</select></label> : o.u.price == null ? <span className="w-32"><Input label="Price (₦)" type="number" min={0} step="any" value={o.price} onChange={(x) => setLeft({ ...left, [keyOf(o.u)]: { on: true, price: x.target.value } })} /></span> : <span className="num">{money(cents(duePrice(o) * Number(o.u.quantity)))}</span>}</li>)}</ul></fieldset>}
              <div><Combobox wide label="Add a service" all="Add a consultation, test or other service" value="" options={(priced.data ?? []).filter((s) => !services.some((x) => x.s.id === s.id)).map((s) => ({ id: s.id, label: s.name, note: `${KINDS.find(([k]) => k === s.kind)?.[1]} · ${money(s.price)}` }))} onChange={(id) => { const s = priced.data?.find((x) => String(x.id) === id); if (s) setServices([...services, { s, quantity: "1" }]); }} />
                {services.length > 0 && <ul className="mt-3 flex flex-col gap-2">{services.map((x, i) => <li key={x.s.id} className="flex items-center gap-3 text-sm"><span className="min-w-0 flex-1 font-medium text-navy">{x.s.name}</span><input type="number" min={1} aria-label={`Number of ${x.s.name}`} className="input num w-20 px-2.5 py-1.5 text-right" value={x.quantity} onChange={(e) => setServices(services.map((y, n) => (n === i ? { ...y, quantity: e.target.value } : y)))} /><span className="num w-28 text-right">{money(cents(deal({ serviceId: x.s.id }, Number(x.s.price)) * (Number(x.quantity) || 0)))}</span><button type="button" aria-label={`Remove ${x.s.name}`} className="p-1 text-slate hover:text-danger" onClick={() => setServices(services.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></li>)}</ul>}</div>
              <div className="grid gap-4 sm:grid-cols-3"><Select label="Who pays" value={payer.hmo ? `H${payer.hmo}` : payer.kind} onChange={(x) => { const v = x.target.value, c = inForce.find((y) => `H${y.hmoId}` === v); setPayer({ kind: c ? "HMO" : v, name: c?.hmoName ?? "", code: "", hmo: c ? String(c.hmoId) : "" }); }}><option value="PATIENT">The patient</option>{inForce.map((c) => <option key={c.id} value={`H${c.hmoId}`}>{c.hmoName}, member {c.memberNo}</option>)}<option value="HMO">{inForce.length ? "Another HMO" : "An HMO"}</option><option value="COMPANY">A company</option></Select>
                {payer.kind !== "PATIENT" && <>{!payer.hmo && <Input label="Its name" value={payer.name} onChange={(x) => setPayer({ ...payer, name: x.target.value })} />}<Input label={needCode.length ? "Authorisation code" : "Authorisation code (optional)"} value={payer.code} onChange={(x) => setPayer({ ...payer, code: x.target.value })} /></>}
                {reprice && payer.kind === "PATIENT" && <><Input label="Discount (₦)" type="number" min={0} step="any" value={discount.amount} onChange={(x) => setDiscount({ ...discount, amount: x.target.value })} />{Number(discount.amount) > 0 && <Input label="Why" value={discount.why} onChange={(x) => setDiscount({ ...discount, why: x.target.value })} />}</>}</div>
              <p className="flex items-baseline justify-between border-t border-line pt-4"><span className="font-semibold">Total to pay</span><b className="num text-2xl text-navy" aria-live="polite">{money(total)}</b></p>
              {payer.hmo && tariff.data && <p className="text-sm text-slate">Prices agreed with {payer.name} are used.</p>}
              {notCovered.length > 0 && <Alert tone="error" title={`${payer.name} does not pay for ${notCovered.join(", ")}`}>Put it on a separate bill for the patient.</Alert>}
              {needCode.length > 0 && !payer.code.trim() && <Alert tone="warning">{payer.name} must approve {needCode.join(", ")} first. Enter its code.</Alert>}
              {unpriced && <Alert tone="warning">Something has no price. Enter it above, or set it once in Inventory or the price list.</Alert>}
              {charge === "PAY" && total > 0 && <PaymentFields v={pay} set={setPay} due={total} />}
            </div>}
          </Card>}
          {save.error && refused.length === 0 && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          {p && (lines.length > 0 || extras > 0) && <div className="flex flex-wrap items-center justify-end gap-3"><p className="text-sm text-slate">Recorded as {lines.length ? "given" : "billed"} by {me!.user.name}</p><Button size="lg" loading={save.isPending} disabled={!ready || (same && lines.length > 0)} onClick={() => save.mutate()}>{!charged ? "Dispense" : `${lines.length ? "Dispense and " : ""}${charge === "PAY" ? "take payment" : "make invoice"}`.replace(/^./, (c) => c.toUpperCase())}</Button></div>}
        </div>
        {p && giving && <Card title="Has now"><Holding rows={p.current ?? []} /></Card>}
      </div>
      {registering && <PatientForm onClose={() => setRegistering(false)} onDone={(id) => setParams({ patient: String(id) })} />}
    </>
  );
}

export function Holding({ rows }: { rows: Supply[] }) {
  if (!rows.length) return <p className="text-sm text-slate">Nothing with a refill date.</p>;
  return <ul className="divide-y divide-line text-sm">{rows.map((c) => (
    <li key={c.productId} className="py-3 first:pt-0"><div className="flex justify-between gap-3"><b className="text-navy">{c.productName}</b><Badge tone={c.due ? "green" : "red"}>{c.due ? "Refill due" : `${c.daysToRefill} day${c.daysToRefill === 1 ? "" : "s"} to go`}</Badge></div>
      <p className="mt-1 text-slate">{Number(c.quantity)} {c.unitCode} on {date(c.dispensedOn)}, refill {date(c.nextRefillDate)}</p><p className="text-xs text-slate">Given by {c.givenByName}, taken by {c.receivedByName}</p></li>
  ))}</ul>;
}

export function IssueToDepartment() {
  const nav = useNavigate();
  const { stores, store, setStore } = useStore();
  const departments = useDepartments();
  const [dep, setDep] = useState("");
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const people = useH<Page<{ id: number; fullName: string; employeeNo: string }>>(`/staff${query({ q: term, status: "ACTIVE", size: 20 })}`, { keep: true });
  const [taker, setTaker] = useState("");
  const [name, setName] = useState("");
  const [notes, setNotes] = useState("");
  const [lines, setLines] = useState<{ item: Stock; quantity: string }[]>([]);
  const save = useSave<void>(() => ({ path: "/dispensing/department", body: { departmentId: Number(dep), warehouseId: Number(store), receivedByEmployeeId: Number(taker), notes: notes || null, lines: lines.map((l) => ({ productId: l.item.id, quantity: Number(l.quantity) })) } }), { say: (r) => `Issued, ${r.number}`, quiet: true, then: (r) => nav(`/hospital/dispensing?view=${r.id}`) });
  return (
    <>
      <Link to="/hospital/dispensing" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Dispensing</Link>
      <PageHeader title="Issue to a department" />
      <Card>
        <div className="flex flex-col gap-5">
          <div className="grid gap-4 sm:grid-cols-3">
            <Select label="From store" value={store} onChange={(e) => { setStore(e.target.value); setLines([]); }}>{stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select>
            <Select label="Department" value={dep} onChange={(e) => setDep(e.target.value)}><option value="">Choose…</option>{departmentOptions(departments.data).map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select>
            <Field label="Collected by"><Combobox wide label="Collected by" all="Find a member of staff" value={taker} chosen={name} onSearch={setQ} loading={people.isFetching} onChange={(id) => { setTaker(id); setName(people.data?.items.find((p) => String(p.id) === id)?.fullName ?? ""); }} options={(people.data?.items ?? []).map((p) => ({ id: p.id, label: p.fullName, note: p.employeeNo }))} /></Field>
          </div>
          <ItemPicker store={store} inStockOnly exclude={lines.map((l) => l.item.id)} onPick={(item) => setLines([...lines, { item, quantity: "" }])} />
          {lines.map((l, i) => <div key={l.item.id} className="flex items-center gap-3 border-b border-line pb-3 text-sm"><span className="min-w-0 flex-1"><b className="text-navy">{l.item.name}</b><span className="num block text-xs text-slate">{Number(l.item.quantity)} {l.item.unitCode} in store</span><ShelfExpiry item={l.item} unit={l.item.unitCode} /></span>
            <input type="number" min={0} aria-label={`Quantity of ${l.item.name}`} className="input w-28 text-right" value={l.quantity} onChange={(e) => setLines(lines.map((x, n) => (n === i ? { ...x, quantity: e.target.value } : x)))} /><button className="p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.item.name}`} onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>)}
          <Input label="Notes (optional)" value={notes} onChange={(e) => setNotes(e.target.value)} />
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          <Button className="self-end" loading={save.isPending} disabled={!dep || !taker || !lines.length || lines.some((l) => !(Number(l.quantity) > 0))} onClick={() => save.mutate()}>Issue items</Button>
        </div>
      </Card>
    </>
  );
}
