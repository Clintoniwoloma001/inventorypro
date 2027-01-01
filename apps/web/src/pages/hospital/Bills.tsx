import { Banknote, Plus } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { SearchBox, Tabs, useCan, useDebounced } from "../../components/kit";
import { PdfButtons } from "../../components/PdfButtons";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { recordPdf } from "../../lib/pdf";
import type { Page } from "../../lib/types";
import { DateRange, Facts, FormDialog, List, Paged, Pick, query, sentence, useH, useHospitalTime, useSave, valuesFrom, type F } from "./kit";

export const METHODS: [string, string][] = [["CASH", "Cash"], ["CARD", "Card"], ["BANK_TRANSFER", "Bank transfer"], ["CHEQUE", "Cheque"]];
export const KINDS: [string, string][] = [["CONSULTATION", "Consultation"], ["LAB_TEST", "Laboratory test"], ["IMAGING", "Scan or X-ray"], ["PROCEDURE", "Procedure"], ["BED", "Bed and ward"], ["NURSING", "Nursing"], ["OTHER", "Other"]];
const named = (list: [string, string][], k: string) => list.find(([x]) => x === k)?.[1] ?? sentence(k);
const TONE: Record<string, "green" | "gold" | "red" | "slate"> = { PAID: "green", PART_PAID: "gold", OPEN: "red", CANCELLED: "slate" };
const STATE: Record<string, string> = { PAID: "Paid", PART_PAID: "Part paid", OPEN: "Not paid", CANCELLED: "Cancelled" };

interface Bill { id: number; billNo: string; patientId: number; patientNo: string; patientName: string; payer: string; payerName: string | null; total: number; paid: number; balance: number; status: string; billedOn: string; importedFrom: string | null; dueOn: string | null; createdByName: string }
interface FullBill extends Bill {
  subtotal: number; discount: number; discountReason: string | null; notes: string | null; authorisation: string | null; cancelledByName: string | null; cancelReason: string | null; createdAt: string;
  lines: { id: number; description: string; unitCode: string | null; quantity: number; unitPrice: number; listPrice: number; amount: number }[];
  payments: { id: number; receiptNo: string; method: string; amount: number; tendered: number | null; reference: string | null; status: string; receivedByName: string; reversedByName: string | null; reverseReason: string | null; createdAt: string; accountName: string }[];
}
export interface Unbilled { sourceType: string; sourceId: number; patientId: number; patientName: string; patientNo: string; at: string; description: string; unitCode: string | null; productId: number | null; serviceId: number | null; quantity: number; price: number | null; reference: string }
export interface Price { id: number; kind: string; name: string; price: number; labTestId: number | null; status: string }

export function Bills() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "bills";
  const view = params.get("view");
  return (
    <>
      <PageHeader title="Patient bills" description="A bill charges for what the patient received. It never takes anything out of stock: dispensing has done that."
        actions={can("patient_billing.create") && <Link to="/hospital/bills/new"><Button><Plus className="size-4" aria-hidden />New bill</Button></Link>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "bills", label: "Bills" }, { value: "waiting", label: "Not billed yet" }, { value: "money", label: "Money in and owed" }, { value: "prices", label: "Price list" }]} />
      {tab === "waiting" ? <Waiting /> : tab === "money" ? <MoneyIn /> : tab === "prices" ? <Prices /> : <BillList onOpen={(id) => { params.set("view", String(id)); setParams(params); }} />}
      {view && <BillView id={Number(view)} onClose={() => { params.delete("view"); setParams(params); }} />}
    </>
  );
}

export function BillList({ patientId, onOpen }: { patientId?: number; onOpen: (id: number) => void }) {
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("");
  const [payer, setPayer] = useState("");
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useH<Page<Bill>>(`/bills${query({ q: term, status, payer, patientId, page })}`, { keep: true });
  const to = (f: (v: string) => void) => (v: string) => { f(v); setPage(0); };
  return (
    <Card title={patientId ? "Bills" : undefined}>
      {!patientId && <div className="mb-5 flex flex-wrap gap-2"><SearchBox value={q} onChange={to(setQ)} placeholder="Patient, ID or bill number" /><Pick label="Payment" value={status} onChange={to(setStatus)} all="Paid or not" options={[["OWING", "Money still owed"], ["PAID", "Paid"], ["CANCELLED", "Cancelled"], ["IMPORTED", "From the old system"]]} /><Pick label="Payer" value={payer} onChange={to(setPayer)} all="Any payer" options={[["PATIENT", "Patient"], ["HMO", "HMO"], ["COMPANY", "Company"]]} /></div>}
      <Paged q={list} page={page} onPage={setPage} onOpen={(b) => onOpen(b.id)} empty={term || status || payer ? "No bills match." : "No bills yet."} cols={[
        { head: "Patient", main: true, cell: (b) => <>{b.patientName}<span className="block text-xs font-normal text-slate">{b.patientNo}{b.payerName && ` · ${b.payerName}`}</span></> },
        { head: "Bill", cell: (b) => <>{b.billNo}<span className="block text-xs text-slate">{date(b.billedOn)}</span>{b.importedFrom && <span className="block text-xs text-slate">Imported from {b.importedFrom}</span>}</> },
        { head: "Total", right: true, cell: (b) => money(b.total) }, { head: "Left to pay", right: true, cell: (b) => (b.status === "CANCELLED" ? "—" : money(b.balance)) },
        { head: "Status", cell: (b) => <Badge tone={TONE[b.status]}>{STATE[b.status]}</Badge> }, { head: "Made by", cell: (b) => b.createdByName },
      ]} />
    </Card>
  );
}

function BillView({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [open, setOpen] = useState<"pay" | "cancel" | { reverse: number; no: string } | null>(null);
  const q = useH<FullBill>(`/bills/${id}`);
  const b = q.data;
  if (open === "pay" && b) return <TakePayment b={b} onClose={() => setOpen(null)} />;
  if (open && b) return <FormDialog title={open === "cancel" ? `Cancel ${b.billNo}` : `Reverse ${(open as { no: string }).no}`} intro={open === "cancel" ? "The bill stays on record as cancelled. What it charged for can be billed again." : "The payment stays on record as reversed and the amount is owed again."} fields={[{ name: "reason", label: "Reason", required: true, wide: true }]} submit={open === "cancel" ? "Cancel the bill" : "Reverse the payment"} say={open === "cancel" ? "Bill cancelled" : "Payment reversed"} onClose={() => setOpen(null)}
    send={() => ({ path: open === "cancel" ? `/bills/${b.id}/cancel` : `/bills/payments/${(open as { reverse: number }).reverse}/reverse` })} />;
  const live = b && b.status !== "CANCELLED", paid = b?.payments.some((p) => p.status === "POSTED");
  return (
    <Dialog open onClose={onClose} size="xl" title={b ? `${b.billNo}, ${b.patientName}` : "Bill"} footer={b && <div className="flex flex-wrap justify-end gap-2">
      {live && !paid && can("patient_billing.adjust") && <Button variant="ghost" onClick={() => setOpen("cancel")}>Cancel bill</Button>}
      <PdfButtons source={() => recordPdf(`/api/hospital/bills/${b.id}/invoice.pdf`, `invoice-${b.billNo}.pdf`)} printLabel="Invoice" />
      <PdfButtons source={() => recordPdf(`/api/hospital/bills/${b.id}/receipt.pdf`, `receipt-${b.billNo}.pdf`)} printLabel={paid ? "Receipt" : "Counter bill"} variant={paid ? "navy" : "secondary"} />
      {live && Number(b.balance) > 0 && can("patient_billing.payments") && <Button onClick={() => setOpen("pay")}><Banknote className="size-4" aria-hidden />Receive payment</Button>}</div>}>
      {!b ? q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner /> : (
        <div className="flex flex-col gap-6">
          {b.status === "CANCELLED" && <Alert tone="warning" title={`Cancelled by ${b.cancelledByName}`}>{b.cancelReason}</Alert>}
          <Facts items={[["Patient", <Link key="p" className="hover:underline" to={`/hospital/patients/${b.patientId}`}>{b.patientName} ({b.patientNo})</Link>], ["Date", b.importedFrom ? date(b.billedOn) : stamp(b.createdAt)], ["Made by", b.createdByName], ["Payer", b.payerName ?? "Patient"], ["Authorisation", b.authorisation], ["Pay by", b.dueOn && date(b.dueOn)], ["Notes", b.notes]]} />
          <div className="overflow-x-auto"><table className="w-full text-sm"><thead><tr className="border-b border-line text-left text-xs text-slate"><th className="py-2 font-semibold">Item</th><th className="py-2 text-right font-semibold">Quantity</th><th className="py-2 text-right font-semibold">Price</th><th className="py-2 text-right font-semibold">Amount</th></tr></thead>
            <tbody>{b.lines.map((l) => <tr key={l.id} className="border-b border-line"><td className="py-2.5 pr-3 font-medium text-navy">{l.description}{Number(l.listPrice) !== Number(l.unitPrice) && <span className="block text-xs font-normal text-slate">Usual price {money(l.listPrice)}</span>}</td><td className="num py-2.5 text-right">{Number(l.quantity)} {l.unitCode}</td><td className="num py-2.5 text-right">{money(l.unitPrice)}</td><td className="num py-2.5 text-right">{money(l.amount)}</td></tr>)}</tbody></table></div>
          <dl className="num ml-auto grid w-full max-w-xs grid-cols-2 gap-y-1.5 text-sm [&>dd]:text-right">
            {Number(b.discount) > 0 && <><dt className="text-slate">Subtotal</dt><dd>{money(b.subtotal)}</dd><dt className="text-slate">Discount, {b.discountReason}</dt><dd>−{money(b.discount)}</dd></>}
            <dt className="text-base font-bold text-navy">Total</dt><dd className="text-base font-bold text-navy">{money(b.total)}</dd><dt className="text-slate">Paid</dt><dd>{money(b.paid)}</dd>{live && <><dt className="font-semibold">Left to pay</dt><dd className="font-semibold">{money(b.balance)}</dd></>}
          </dl>
          {b.payments.length > 0 && <section><h3 className="mb-2 text-sm font-bold">Payments</h3><ul className="divide-y divide-line text-sm">{b.payments.map((p) => <li key={p.id} className="flex flex-wrap items-center justify-between gap-2 py-2.5"><span><b className="text-navy">{p.receiptNo}</b>, {named(METHODS, p.method).toLowerCase()} into {p.accountName}, {stamp(p.createdAt)} by {p.receivedByName}{p.reference && `, ${p.reference}`}{p.status === "REVERSED" && <span className="block text-danger">Reversed by {p.reversedByName}: {p.reverseReason}</span>}</span>
            <span className="flex items-center gap-3"><b className="num">{money(p.amount)}</b>{p.status === "POSTED" && can("patient_billing.adjust") && <Button size="sm" variant="ghost" onClick={() => setOpen({ reverse: p.id, no: p.receiptNo })}>Reverse</Button>}</span></li>)}</ul></section>}
        </div>
      )}
    </Dialog>
  );
}

function TakePayment({ b, onClose }: { b: FullBill; onClose: () => void }) {
  const [v, setV] = useState<Payment>({ method: "CASH", amount: String(Number(b.balance)), tendered: "", reference: "" });
  const save = useSave<void>(() => ({ path: `/bills/${b.id}/payments`, body: paymentBody(v, Number(b.balance)) }), { say: (r) => `Payment received, ${r.number}`, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={`Receive payment, ${b.billNo}`} size="md" footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button loading={save.isPending} disabled={!(Number(v.amount) > 0)} onClick={() => save.mutate()}>Receive {money(Number(v.amount) || 0)}</Button></>}>
      <div className="flex flex-col gap-4"><p className="text-sm">{b.patientName} has {money(b.balance)} left to pay.</p><PaymentFields v={v} set={setV} due={Number(b.balance)} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

export interface Payment { method: string; amount: string; tendered: string; reference: string }
export const paymentBody = (v: Payment, due: number) => ({ method: v.method, amount: v.amount === "" ? due : Number(v.amount), tendered: v.method === "CASH" && v.tendered ? Number(v.tendered) : null, reference: v.reference || null });

export function PaymentFields({ v, set, due }: { v: Payment; set: (v: Payment) => void; due: number }) {
  const amount = v.amount === "" ? due : Number(v.amount), change = Number(v.tendered) - amount;
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      <Select label="Paid by" value={v.method} onChange={(e) => set({ ...v, method: e.target.value })}>{METHODS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select>
      <Input label="Amount paid (₦)" type="number" min={0} step="any" placeholder={String(due)} value={v.amount} onChange={(e) => set({ ...v, amount: e.target.value })} />
      {v.method === "CASH" ? <Input label="Cash given (optional)" type="number" min={0} step="any" value={v.tendered} onChange={(e) => set({ ...v, tendered: e.target.value })} /> : <Input label="Reference (optional)" value={v.reference} onChange={(e) => set({ ...v, reference: e.target.value })} />}
      {v.method === "CASH" && v.tendered && <p className="num self-end pb-2.5 text-sm font-semibold text-navy">{change >= 0 ? `Change ${money(change)}` : `${money(-change)} short`}</p>}
    </div>
  );
}

/** Care that was given and that nobody has charged for. */
function Waiting() {
  const can = useCan();
  const q = useH<Unbilled[]>("/bills/unbilled");
  const people = [...(q.data ?? []).reduce((m, u) => { const g = m.get(u.patientId) ?? { ...u, items: [] as Unbilled[] }; g.items.push(u); return m.set(u.patientId, g); }, new Map<number, Unbilled & { items: Unbilled[] }>()).values()];
  return (
    <Card title="Not billed yet" description="Medicines and items handed over, tests, scans and operations that are on no bill.">
      <List q={q} rows={people} empty="Everything done for patients has been billed." keyOf={(p) => p.patientId} cols={[
        { head: "Patient", main: true, cell: (p) => <>{p.patientName}<span className="block text-xs font-normal text-slate">{p.patientNo}</span></> },
        { head: "What", cell: (p) => <span className="line-clamp-2">{p.items.map((i) => `${i.description}${i.productId ? ` × ${Number(i.quantity)}` : ""}`).join(", ")}</span> }, { head: "Since", cell: (p) => date(p.items[p.items.length - 1].at) },
        { head: "At the usual price", right: true, cell: (p) => <>{money(p.items.reduce((s, i) => s + Number(i.price ?? 0) * Number(i.quantity), 0))}{p.items.some((i) => i.price == null) && <span className="block text-xs text-slate">some have no price</span>}</> },
        { head: "", right: true, hidden: !can("patient_billing.create"), cell: (p) => <Link to={`/hospital/bills/new?patient=${p.patientId}`}><Button size="sm" variant="secondary">Bill</Button></Link> },
      ]} />
    </Card>
  );
}

interface Summary { billed: number; discounts: number; received: number; owed: number; owedImported: number; billedImported: number; unbilledCount: number; unbilledValue: number; takings: { name: string; method: string; payments: number; amount: number }[]; sources: { kind: string; amount: number }[]; owing: { payer: string; name: string; bills: number; amount: number; oldest: string }[] }

function MoneyIn() {
  const { today } = useHospitalTime();
  const [range, setRange] = useState<[string, string]>([today, today]);
  const q = useH<Summary>(`/bills/summary${query({ from: range[0], to: range[1] })}`, { keep: true });
  const s = q.data;
  const top = Math.max(1, ...(s?.sources.map((x) => Number(x.amount)) ?? []));
  return (
    <div className="flex flex-col gap-6">
      <DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => setRange([a, b])} />
      {!s ? q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner /> : <>
        <dl className="grid grid-cols-2 gap-4 lg:grid-cols-4">{([["Billed", s.billed, [Number(s.discounts) > 0 && `after ${money(s.discounts)} in discounts`, Number(s.billedImported) > 0 && `${money(s.billedImported)} imported from the old system`].filter(Boolean).join(", ")], ["Received", s.received, ""], ["Owed to the hospital", s.owed, Number(s.owedImported) > 0 ? `${money(s.owedImported)} of it imported from the old system` : "on every bill, up to today"], ["Not billed yet", s.unbilledValue, `${s.unbilledCount} item${s.unbilledCount === 1 ? "" : "s"} in this period`]] as [string, number, string][]).map(([l, v, n]) => <div key={l} className="rounded-2xl bg-white p-5 ring-1 ring-line"><dt className="text-sm text-slate">{l}</dt><dd className="num mt-1 text-xl font-bold text-navy">{money(v)}</dd>{n && <dd className="text-xs text-slate">{n}</dd>}</div>)}</dl>
        <div className="grid items-start gap-6 lg:grid-cols-2">
          <Card title="Money received, by person" description="For counting the cash at the end of a shift."><List rows={s.takings} empty="No payments in this period." keyOf={(t) => t.name + t.method} cols={[{ head: "Received by", main: true, cell: (t) => t.name }, { head: "Method", cell: (t) => named(METHODS, t.method) }, { head: "Payments", right: true, cell: (t) => t.payments }, { head: "Amount", right: true, cell: (t) => money(t.amount) }]} /></Card>
          <Card title="Where the income came from">{s.sources.length ? <ul className="flex flex-col gap-3 text-sm">{s.sources.map((x) => <li key={x.kind}><div className="mb-1 flex justify-between gap-3"><span>{x.kind === "MEDICINES" ? "Medicines and items" : named(KINDS, x.kind)}</span><b className="num text-navy">{money(x.amount)}</b></div><div className="h-2 rounded-r bg-emerald" style={{ width: `${Math.max(1, (Number(x.amount) / top) * 100)}%` }} /></li>)}</ul> : <p className="text-sm text-slate">Nothing was billed in this period.</p>}</Card>
        </div>
        <Card title="Who owes the hospital"><List rows={s.owing} empty="Nothing is owed." keyOf={(o) => o.payer + o.name} cols={[{ head: "Payer", main: true, cell: (o) => o.name }, { head: "Bills", right: true, cell: (o) => o.bills }, { head: "Oldest", cell: (o) => date(o.oldest) }, { head: "Owed", right: true, cell: (o) => money(o.amount) }]} /></Card>
      </>}
    </div>
  );
}

function Prices() {
  const can = useCan();
  const manage = can("patient_billing.prices");
  const q = useH<Price[]>(`/bills/prices?all=${manage}`);
  const tests = useH<{ id: number; name: string }[]>(manage && can("clinical.settings") ? "/lab/tests" : null);
  const [edit, setEdit] = useState<Price | "new" | null>(null);
  const item = edit === "new" ? null : edit;
  const fields: F[] = [{ name: "name", label: "Name", required: true, wide: true, placeholder: "Consultation with a doctor", hint: "For a test, scan or operation, use the name staff order it by, so that the price is found by itself." }, { name: "kind", label: "Kind", type: "select", required: true, options: KINDS }, { name: "price", label: "Price (₦)", type: "number", min: 0, required: true },
    ...(tests.data ? [{ name: "labTestId", label: "Laboratory test", type: "select", options: tests.data.map((t) => [t.id, t.name]) } satisfies F] : []), { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Offered"], ["INACTIVE", "No longer offered"]] }];
  return (
    <Card title="Price list" description="For services. Medicines and items are priced in Inventory." actions={manage && <Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add a price</Button>}>
      <List q={q} rows={q.data} empty="No prices yet." onOpen={manage ? setEdit : undefined} cols={[{ head: "Service", main: true, cell: (p) => p.name }, { head: "Kind", cell: (p) => named(KINDS, p.kind) }, { head: "Price", right: true, cell: (p) => money(p.price) }, { head: "Status", hidden: !manage, cell: (p) => <Badge tone={p.status === "ACTIVE" ? "green" : "slate"}>{p.status === "ACTIVE" ? "Offered" : "Not offered"}</Badge> }]} />
      {edit && <FormDialog title={item ? `Edit ${item.name}` : "Add a price"} fields={fields} initial={valuesFrom(fields, item, { status: "ACTIVE" })} say="Price saved" onClose={() => setEdit(null)} send={() => (item ? { method: "PUT", path: `/bills/prices/${item.id}` } : { path: "/bills/prices" })} />}
    </Card>
  );
}
