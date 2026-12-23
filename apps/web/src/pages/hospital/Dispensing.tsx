import clsx from "clsx";
import { AlertTriangle, ArrowLeft, Lock, Phone, Pill, Plus, Trash2, UserRound } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { addDays, SearchBox, Tabs, useCan, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { Combobox, DateRange, departmentOptions, Facts, FormDialog, ItemPicker, List, Paged, Pick, query, sentence, Status, useDepartments, useH, useHospitalTime, useSave, useStockOptions, valuesFrom, type Col, type F, type Stock } from "./kit";

interface Patient { id: number; patientNo: string; fullName: string; sex: string | null; dateOfBirth: string | null; phone: string | null; allergies: string | null; status: string; lastDispensedOn?: string | null; addressLine?: string | null; nextOfKin?: string | null; nextOfKinPhone?: string | null; current?: Supply[] }
interface Supply { productId: number; productName: string; unitCode: string; quantity: number; nextRefillDate: string; dispenseNo: string; dispensedOn: string; givenByName: string; receivedByName: string; daysToRefill: number; due: boolean }
interface Given { id: number; dispenseNo: string; kind: string; originalId: number | null; originalNo: string | null; patientId: number | null; patientNo: string | null; patientName: string | null; departmentId: number | null; departmentName: string | null; warehouseName: string; prescriber: string | null; givenByName: string; receivedByName: string; receivedByRelation: string | null; receivedByPhone: string | null; notes: string | null; totalValue?: number; earlyRefill: boolean; createdAt: string; items?: string; nextRefillDate?: string | null }
interface GivenLine { id: number; productName: string; unitCode: string; batchNo: string | null; quantity: number; directions: string | null; daysSupply: number | null; nextRefillDate: string | null; earlyRefill: boolean; previousRefillDate: string | null; earlyReason: string | null; returned: number }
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

function Records({ patientId }: { patientId?: number }) {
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

function DispenseView({ id, onClose }: { id: number; onClose: () => void }) {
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
                <p className="mt-1 text-slate">{[l.directions, l.batchNo && `Batch ${l.batchNo}`, l.daysSupply && `${l.daysSupply} days`, l.nextRefillDate && `Next refill ${date(l.nextRefillDate)}`].filter(Boolean).join(" · ")}</p>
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

interface Line { item: Stock; quantity: string; days: string; refill: string; directions: string; batch: string; reason: string }

function useStore() {
  const o = useStockOptions();
  const [store, setStore] = useState("");
  const stores = o.data?.stores.filter((s) => s.status === "ACTIVE") ?? [];
  return { stores, store: store || String(stores.find((s) => s.defaultStore)?.id ?? stores[0]?.id ?? ""), setStore, loading: o.isLoading };
}

export function DispenseToPatient() {
  const [params, setParams] = useSearchParams();
  const nav = useNavigate();
  const can = useCan();
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const { stores, store, setStore } = useStore();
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
  const save = useSave<void>(() => ({ path: "/dispensing/patient", body: {
    patientId: Number(patientId), warehouseId: Number(store), prescriber: prescriber || null, receivedByName: taker, receivedByRelation: relation, receivedByPhone: phone || null,
    lines: lines.map((l) => ({ productId: l.item.id, quantity: Number(l.quantity), batchNo: l.batch || null, daysSupply: l.days ? Number(l.days) : null, nextRefillDate: l.refill || null, directions: l.directions || null, earlyReason: l.reason || null })),
  } }), { say: (r) => `Dispensed, ${r.number}`, quiet: true, then: (r) => nav(`/hospital/dispensing?view=${r.id}`) });
  // What the server says is not due wins over what this screen had loaded a moment ago.
  const refused = save.error instanceof ApiError && save.error.code === "EARLY_REFILL" ? (save.error.details.lines as Early[]) : [];
  const early = (l: Line): Early | null => {
    const r = refused.find((x) => x.productId === l.item.id);
    const c = p?.current?.find((x) => x.productId === l.item.id && !x.due);
    return r ?? (c ? { productId: c.productId, name: c.productName, nextRefillDate: c.nextRefillDate, lastDispensedOn: c.dispensedOn, lastQuantity: c.quantity, unitCode: c.unitCode, givenBy: c.givenByName, receivedBy: c.receivedByName, dispenseNo: c.dispenseNo } : null);
  };
  const change = (i: number, c: Partial<Line>) => setLines((ls) => ls.map((l, n) => (n === i ? { ...l, ...c } : l)));
  const blocked = lines.some((l) => early(l) && (l.reason.trim().length < 5 || !can("hospital.dispensing.early")));
  const ready = !!p && lines.length > 0 && lines.every((l) => Number(l.quantity) > 0 && (l.days || l.refill)) && !!taker.trim() && !blocked;
  const same = taker.trim().toLowerCase() === me!.user.name.toLowerCase();
  return (
    <>
      <Link to="/hospital/dispensing" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Dispensing</Link>
      <PageHeader title="Dispense to a patient" />
      <div className="grid items-start gap-6 lg:grid-cols-[1.7fr_1fr]">
        <div className="flex flex-col gap-6">
          <Card title="Patient" actions={can("hospital.patients.manage") && <Button size="sm" variant="secondary" onClick={() => setRegistering(true)}><Plus className="size-4" aria-hidden />New patient</Button>}>
            <Combobox wide label="Patient" all="Find by name, ID or phone" value={patientId} chosen={p ? `${p.fullName} (${p.patientNo})` : undefined} onSearch={setQ} loading={found.isFetching} options={(found.data?.items ?? []).filter((x) => x.status === "ACTIVE").map((x) => ({ id: x.id, label: x.fullName, note: [x.patientNo, x.phone].filter(Boolean).join(" · ") }))}
              onChange={(id) => { save.reset(); setLines([]); setParams(id ? { patient: id } : {}, { replace: true }); }} />
            {p && <div className="mt-4 flex flex-col gap-3 text-sm">
              <p className="flex items-center gap-2 text-slate"><UserRound className="size-4" aria-hidden />{[p.sex && sentence(p.sex), p.dateOfBirth && `born ${date(p.dateOfBirth)}`, p.phone].filter(Boolean).join(" · ") || "No other details"}</p>
              {p.allergies && <Alert tone="error" title="Allergies">{p.allergies}</Alert>}
            </div>}
          </Card>
          {p && <Card title="Items" actions={stores.length > 1 && <Pick label="Store" value={store} onChange={(v) => { setStore(v); setLines([]); }} options={stores.map((s) => [s.id, s.name])} />}>
            <ItemPicker store={store} inStockOnly exclude={lines.map((l) => l.item.id)} onPick={(item) => { save.reset(); setLines((ls) => [...ls, { item, quantity: "", days: "", refill: "", directions: "", batch: "", reason: "" }]); }} />
            <ul className="mt-4 flex flex-col gap-4">
              {lines.map((l, i) => {
                const e = early(l);
                return (
                  <li key={l.item.id} className={clsx("rounded-xl p-4 ring-1", e ? "bg-danger-50 ring-danger/30" : "ring-line")}>
                    <div className="mb-3 flex items-start justify-between gap-3"><div><p className="font-semibold text-navy">{l.item.name}</p><p className="num text-xs text-slate">{Number(l.item.quantity)} {l.item.unitCode} in this store</p></div><button className="rounded-lg p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.item.name}`} onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>
                    <div className="grid gap-3 sm:grid-cols-3">
                      <Input label={`Quantity (${l.item.unitCode})`} type="number" min={0} max={Number(l.item.quantity)} step={l.item.allowsFraction ? "any" : 1} value={l.quantity} onChange={(x) => change(i, { quantity: x.target.value })} />
                      <Input label="Days it lasts" type="number" min={1} max={730} value={l.days} onChange={(x) => change(i, { days: x.target.value, refill: Number(x.target.value) > 0 && Number(x.target.value) <= 730 ? addDays(today, Number(x.target.value)) : "" })} />
                      <Input label="Next refill date" type="date" min={addDays(today, 1)} value={l.refill} onChange={(x) => change(i, { refill: x.target.value, days: "" })} />
                      <div className="sm:col-span-2"><Input label="Directions (optional)" placeholder="One tablet twice a day after food" value={l.directions} onChange={(x) => change(i, { directions: x.target.value })} /></div>
                      {l.item.trackBatch && <Input label="Batch (optional)" placeholder="First to expire" value={l.batch} onChange={(x) => change(i, { batch: x.target.value })} />}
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
          {save.error && refused.length === 0 && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          {p && lines.length > 0 && <div className="flex flex-wrap items-center justify-end gap-3"><p className="text-sm text-slate">Recorded as given by {me!.user.name}</p><Button size="lg" loading={save.isPending} disabled={!ready || same} onClick={() => save.mutate()}>Dispense</Button></div>}
        </div>
        {p && <Card title="Has now"><Holding rows={p.current ?? []} /></Card>}
      </div>
      {registering && <PatientForm onClose={() => setRegistering(false)} onDone={(id) => setParams({ patient: String(id) })} />}
    </>
  );
}

function Holding({ rows }: { rows: Supply[] }) {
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
          {lines.map((l, i) => <div key={l.item.id} className="flex items-center gap-3 border-b border-line pb-3 text-sm"><span className="min-w-0 flex-1"><b className="text-navy">{l.item.name}</b><span className="num block text-xs text-slate">{Number(l.item.quantity)} {l.item.unitCode} in store</span></span>
            <input type="number" min={0} aria-label={`Quantity of ${l.item.name}`} className="input w-28 text-right" value={l.quantity} onChange={(e) => setLines(lines.map((x, n) => (n === i ? { ...x, quantity: e.target.value } : x)))} /><button className="p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.item.name}`} onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>)}
          <Input label="Notes (optional)" value={notes} onChange={(e) => setNotes(e.target.value)} />
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          <Button className="self-end" loading={save.isPending} disabled={!dep || !taker || !lines.length || lines.some((l) => !(Number(l.quantity) > 0))} onClick={() => save.mutate()}>Issue items</Button>
        </div>
      </Card>
    </>
  );
}

const PATIENT_FIELDS: F[] = [
  { name: "fullName", label: "Full name", required: true }, { name: "patientNo", label: "Patient ID", hint: "Given automatically if empty." }, { name: "phone", label: "Phone", type: "tel" }, { name: "dateOfBirth", label: "Date of birth", type: "date" },
  { name: "sex", label: "Sex", type: "select", options: [["FEMALE", "Female"], ["MALE", "Male"], ["OTHER", "Other"]] }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Active"], ["INACTIVE", "Not active"]] },
  { name: "allergies", label: "Allergies", type: "textarea", wide: true }, { name: "addressLine", label: "Address", wide: true }, { name: "nextOfKin", label: "Next of kin" }, { name: "nextOfKinPhone", label: "Their phone", type: "tel" },
];

function PatientForm({ patient, onClose, onDone }: { patient?: Patient; onClose: () => void; onDone?: (id: number) => void }) {
  const [sure, setSure] = useState(false);
  return (
    <FormDialog title={patient ? `Edit ${patient.fullName}` : "Register a patient"} fields={PATIENT_FIELDS} initial={valuesFrom(PATIENT_FIELDS, patient, { status: "ACTIVE" })} say={patient ? "Patient saved" : "Patient registered"} onClose={onClose} onDone={(r) => onDone?.(r.id)}
      send={(b) => ({ method: patient ? "PUT" : "POST", path: patient ? `/patients/${patient.id}` : "/patients", body: { ...b, confirmNew: sure } })}>
      {!patient && <label className="flex items-start gap-2.5 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={sure} onChange={(e) => setSure(e.target.checked)} /><span>If somebody with the same name or phone is found, this is a different person.</span></label>}
    </FormDialog>
  );
}

export function Patients() {
  const can = useCan();
  const nav = useNavigate();
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const [adding, setAdding] = useState(false);
  const term = useDebounced(q, 250);
  const list = useH<Page<Patient>>(`/patients${query({ q: term, page })}`, { keep: true });
  return (
    <>
      <PageHeader title="Patients" actions={can("hospital.patients.manage") && <Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Register patient</Button>} />
      <Card>
        <div className="mb-5"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, patient ID or phone" /></div>
        <Paged q={list} page={page} onPage={setPage} onOpen={(p) => nav(`/hospital/patients/${p.id}`)} empty={term ? "No patient matches." : "No patients yet."} cols={[
          { head: "Patient", main: true, cell: (p) => <>{p.fullName}<span className="block text-xs font-normal text-slate">{p.patientNo}</span></> }, { head: "Phone", cell: (p) => p.phone ?? "—" }, { head: "Born", cell: (p) => (p.dateOfBirth ? date(p.dateOfBirth) : "—") },
          { head: "Allergies", cell: (p) => (p.allergies ? <span className="font-medium text-danger">{p.allergies}</span> : "—") }, { head: "Last given items", cell: (p) => (p.lastDispensedOn ? date(p.lastDispensedOn) : "Never") },
        ]} />
      </Card>
      {adding && <PatientForm onClose={() => setAdding(false)} onDone={(id) => nav(`/hospital/patients/${id}`)} />}
    </>
  );
}

export function PatientDetail() {
  const { id } = useParams();
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const [edit, setEdit] = useState(false);
  const q = useH<Patient>(`/patients/${id}`);
  const p = q.data;
  if (q.isLoading) return <Spinner />;
  if (!p) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return (
    <>
      <Link to="/hospital/patients" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Patients</Link>
      <PageHeader title={p.fullName} description={<span className="flex items-center gap-2">{p.patientNo}{p.status !== "ACTIVE" && <Status value={p.status} />}</span>} actions={<>{can("hospital.patients.manage") && <Button variant="secondary" onClick={() => setEdit(true)}>Edit</Button>}{can("hospital.dispensing.create") && p.status === "ACTIVE" && <Link to={`/hospital/dispensing/new?patient=${p.id}`}><Button><Pill className="size-4" aria-hidden />Dispense</Button></Link>}</>} />
      <div className="flex flex-col gap-6">
        {p.allergies && <Alert tone="error" title="Allergies">{p.allergies}</Alert>}
        <div className="grid items-start gap-6 lg:grid-cols-2">
          <Card title="Details"><Facts items={[["Sex", p.sex && sentence(p.sex)], ["Date of birth", p.dateOfBirth && date(p.dateOfBirth)], ["Phone", p.phone], ["Address", p.addressLine], ["Next of kin", [p.nextOfKin, p.nextOfKinPhone].filter(Boolean).join(", ")]]} /></Card>
          <Card title="Has now"><Holding rows={p.current ?? []} /></Card>
        </div>
        {can("hospital.dispensing.view") && <Records patientId={p.id} />}
      </div>
      {edit && <PatientForm patient={p} onClose={() => setEdit(false)} />}
      {params.get("view") && <DispenseView id={Number(params.get("view"))} onClose={() => setParams({})} />}
    </>
  );
}
