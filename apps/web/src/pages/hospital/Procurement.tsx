import clsx from "clsx";
import { ArrowLeft, Plus, Trash2 } from "lucide-react";
import { useState } from "react";
import { Link, useLocation, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { SearchBox, Table, Tabs, Th, useCan, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { errorMessage, get } from "../../lib/api";
import { date, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { ApprovalPanel, type ApprovalView } from "./ApprovalPages";
import { Attachments, departmentOptions, Facts, FormDialog, ItemPicker, nameOf, Paged, Pick, PROCUREMENT_CATEGORIES, query, ReasonDialog, Status, useDepartments, useH, useHospitalTime, useSave, useStockOptions, type Stock } from "./kit";

interface Req { id: number; requisitionNo: string; title: string; category: string; status: string; neededBy: string | null; estimatedTotal: number; createdAt: string; departmentName: string | null; requesterName: string; supplierName: string | null; amount: number | null; stageName: string | null; quotations: number }
interface ReqLine { id: number; productId: number; productName: string; sku: string; unitCode: string; quantity: number; estimatedPrice: number | null; notes: string | null; inStock: number }
interface Quote { id: number; supplierId: number; supplierName: string; reference: string | null; quotedOn: string; validUntil: string | null; deliveryDays: number | null; paymentTerms: string | null; total: number; notes: string | null; lines: { requisitionLineId: number; unitPrice: number }[] }
interface Full extends Omit<Req, "quotations"> { reason: string; departmentId: number; warehouseId: number; warehouseName: string; quotationId: number | null; quotationReason: string | null; lines: ReqLine[]; quotations: Quote[]; orders: { id: number; orderNo: string; status: string; total: number; expectedDate: string | null }[]; own: boolean; approval?: ApprovalView }

export function Procurement() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "requisitions";
  return (
    <>
      <PageHeader title="Procurement" actions={can("requisitions.create") && <Link to="/hospital/procurement/new"><Button><Plus className="size-4" aria-hidden />New requisition</Button></Link>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "requisitions", label: "Requisitions" }, { value: "orders", label: "Purchase orders", hidden: !can("purchases.view") }]} />
      {tab === "orders" ? <Orders /> : <Requisitions />}
    </>
  );
}

function Requisitions() {
  const nav = useNavigate();
  const can = useCan();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("");
  const [category, setCategory] = useState("");
  const [mine, setMine] = useState(false);
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useH<Page<Req>>(`/requisitions${query({ q: term, status, category, mine, page })}`, { keep: true });
  const to = (f: (v: string) => void) => (v: string) => { f(v); setPage(0); };
  return (
    <Card>
      <div className="mb-5 flex flex-wrap items-center gap-2"><SearchBox value={q} onChange={to(setQ)} placeholder="Number or title" /><Pick label="Status" value={status} onChange={to(setStatus)} all="Any status" options={[["DRAFT", "Draft"], ["SUBMITTED", "In approval"], ["RETURNED", "Returned"], ["APPROVED", "Approved"], ["ORDERED", "Ordered"], ["REJECTED", "Refused"], ["CANCELLED", "Cancelled"]]} /><Pick label="Category" value={category} onChange={to(setCategory)} all="All categories" options={PROCUREMENT_CATEGORIES} />
        {can("hospital.procurement.view_all") && <label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={mine} onChange={(e) => { setMine(e.target.checked); setPage(0); }} />Mine only</label>}</div>
      <Paged q={list} page={page} onPage={setPage} onOpen={(r) => nav(`/hospital/procurement/${r.id}`)} empty="No requisitions here." cols={[
        { head: "Requisition", main: true, cell: (r) => <>{r.title}<span className="block text-xs font-normal text-slate">{r.requisitionNo} · {nameOf(PROCUREMENT_CATEGORIES, r.category)}</span></> }, { head: "Asked by", cell: (r) => <>{r.requesterName}<span className="block text-xs text-slate">{r.departmentName}</span></> }, { head: "Needed by", cell: (r) => (r.neededBy ? date(r.neededBy) : "—") },
        { head: "Amount", right: true, cell: (r) => money(r.amount ?? r.estimatedTotal) }, { head: "Quotations", right: true, cell: (r) => r.quotations }, { head: "Status", cell: (r) => <><Status value={r.status} />{r.stageName && <span className="block text-xs text-slate">at {r.stageName}</span>}</> },
      ]} />
    </Card>
  );
}

function Orders() {
  const nav = useNavigate();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useQuery({ queryKey: ["hospital", "orders", term, status, page], queryFn: () => get<Page<{ id: number; orderNo: string; supplierName: string; orderDate: string; expectedDate: string | null; late: boolean | number; total: number; status: string; warehouseName: string }>>(`/api/purchases/orders${query({ q: term, status, page, size: 30 })}`) });
  return (
    <Card>
      <div className="mb-5 flex flex-wrap gap-2"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Order number or supplier" /><Pick label="Status" value={status} onChange={(v) => { setStatus(v); setPage(0); }} all="Any status" options={[["APPROVED", "To receive"], ["PARTIALLY_RECEIVED", "Partly received"], ["RECEIVED", "Received"], ["CLOSED", "Closed"], ["CANCELLED", "Cancelled"]]} /></div>
      <Paged q={list} page={page} onPage={setPage} onOpen={(o) => nav(`/hospital/procurement/orders/${o.id}`)} empty="No purchase orders yet. One is made when a requisition is approved." cols={[{ head: "Order", main: true, cell: (o) => <>{o.orderNo}<span className="block text-xs font-normal text-slate">{o.warehouseName}</span></> }, { head: "Supplier", cell: (o) => o.supplierName }, { head: "Ordered", cell: (o) => date(o.orderDate) },
        { head: "Expected", cell: (o) => <span className={clsx(o.late && "font-semibold text-danger")}>{o.expectedDate ? date(o.expectedDate) : "—"}{o.late ? ", late" : ""}</span> }, { head: "Total", right: true, cell: (o) => money(o.total) }, { head: "Status", cell: (o) => <Status value={o.status} /> }]} />
    </Card>
  );
}

interface EditLine { item: { id: number; name: string; unitCode: string; quantity: number }; quantity: string; price: string }

export function RequisitionForm() {
  const { id } = useParams();
  const q = useH<Full>(id ? `/requisitions/${id}` : null);
  if (id && q.isLoading) return <Spinner />;
  if (id && !q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return <Editor key={id ?? "new"} r={q.data} />;
}

function Editor({ r }: { r?: Full }) {
  const nav = useNavigate();
  const wanted = useLocation().state as { lines?: EditLine[] } | null;
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const o = useStockOptions();
  const departments = useDepartments();
  const [f, setF] = useState({ title: r?.title ?? "", category: r?.category ?? "MEDICAL_SUPPLIES", departmentId: String(r?.departmentId ?? me!.employee?.departmentId ?? ""), warehouseId: String(r?.warehouseId ?? ""), neededBy: r?.neededBy ?? "", reason: r?.reason ?? "" });
  const [lines, setLines] = useState<EditLine[]>(r ? r.lines.map((l) => ({ item: { id: l.productId, name: l.productName, unitCode: l.unitCode, quantity: l.inStock }, quantity: String(Number(l.quantity)), price: l.estimatedPrice === null ? "" : String(Number(l.estimatedPrice)) })) : (wanted?.lines ?? []));
  const stores = o.data?.stores.filter((s) => s.status === "ACTIVE") ?? [];
  const store = f.warehouseId || String(stores.find((s) => s.defaultStore)?.id ?? stores[0]?.id ?? "");
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const total = lines.reduce((s, l) => s + (Number(l.quantity) || 0) * (Number(l.price) || 0), 0);
  const save = useSave<void>(() => ({ method: r ? "PUT" : "POST", path: r ? `/requisitions/${r.id}` : "/requisitions", body: { ...f, warehouseId: Number(store), departmentId: f.departmentId ? Number(f.departmentId) : null, neededBy: f.neededBy || null, lines: lines.map((l) => ({ productId: l.item.id, quantity: Number(l.quantity), estimatedPrice: l.price === "" ? null : Number(l.price) })) } }), { say: "Requisition saved", quiet: true, then: (x) => nav(`/hospital/procurement/${x.id ?? r?.id}`) });
  return (
    <>
      <Link to={r ? `/hospital/procurement/${r.id}` : "/hospital/procurement"} className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Back</Link>
      <PageHeader title={r ? `Edit ${r.requisitionNo}` : "New requisition"} />
      <Card>
        <div className="flex flex-col gap-5">
          <div className="grid gap-4 sm:grid-cols-2">
            <div className="sm:col-span-2"><Input label="What is it for" placeholder="Theatre gloves and drapes" value={f.title} onChange={set("title")} /></div>
            <Select label="Category" value={f.category} onChange={set("category")}>{PROCUREMENT_CATEGORIES.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select><Select label="Department" value={f.departmentId} onChange={set("departmentId")}><option value="">Choose…</option>{departmentOptions(departments.data).map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select>
            <Select label="Deliver to" value={store} onChange={set("warehouseId")}>{stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select><Input label="Needed by (optional)" type="date" min={today} value={f.neededBy} onChange={set("neededBy")} />
            <div className="sm:col-span-2"><Field label="Why it is needed" htmlFor="req-reason"><textarea id="req-reason" rows={2} className="input" value={f.reason} onChange={set("reason")} /></Field></div>
          </div>
          <div className="flex flex-col gap-3"><h2 className="font-bold">Items</h2><ItemPicker exclude={lines.map((l) => l.item.id)} onPick={(s: Stock) => setLines([...lines, { item: s, quantity: s.reorderQuantity ? String(Number(s.reorderQuantity)) : "", price: s.unitCost !== undefined ? String(Number(s.unitCost)) : "" }])} />
            {lines.map((l, i) => <div key={l.item.id} className="grid grid-cols-[1fr_1fr_auto] items-end gap-3 border-b border-line pb-3 sm:grid-cols-[2fr_1fr_1fr_1fr_auto]"><div className="col-span-3 text-sm sm:col-span-1 sm:pb-2"><b className="text-navy">{l.item.name}</b><span className="num block text-xs text-slate">{Number(l.item.quantity)} {l.item.unitCode} in stock</span></div>
              <Input label={`Quantity (${l.item.unitCode})`} type="number" min={0} value={l.quantity} onChange={(e) => setLines(lines.map((x, n) => (n === i ? { ...x, quantity: e.target.value } : x)))} /><Input label="Estimated price (₦)" type="number" min={0} value={l.price} onChange={(e) => setLines(lines.map((x, n) => (n === i ? { ...x, price: e.target.value } : x)))} />
              <span className="num hidden pb-3 text-right text-sm font-semibold sm:block">{money((Number(l.quantity) || 0) * (Number(l.price) || 0))}</span><button aria-label={`Remove ${l.item.name}`} className="pb-3 text-slate hover:text-danger" onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>)}
            {lines.length > 0 && <p className="num text-right font-bold text-navy">Estimated total {money(total)}</p>}</div>
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          <Button className="self-end" loading={save.isPending} disabled={!f.title.trim() || !f.reason.trim() || !lines.length || lines.some((l) => !(Number(l.quantity) > 0))} onClick={() => save.mutate()}>Save requisition</Button>
        </div>
      </Card>
    </>
  );
}

export function RequisitionDetail() {
  const { id } = useParams();
  const can = useCan();
  const { stamp, today } = useHospitalTime();
  const [step, setStep] = useState<"quote" | "cancel" | "order" | Quote | null>(null);
  const q = useH<Full>(`/requisitions/${id}`);
  const submit = useSave<void, unknown>(() => ({ path: `/requisitions/${id}/submit` }), { say: "Sent for approval" });
  if (q.isLoading) return <Spinner />;
  const r = q.data;
  if (!r) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const editable = ["DRAFT", "RETURNED"].includes(r.status);
  const buyer = can("hospital.quotations.manage");
  const quoting = !["ORDERED", "REJECTED", "CANCELLED"].includes(r.status);
  const cheapest = Math.min(...r.quotations.map((x) => Number(x.total)));
  return (
    <>
      <Link to="/hospital/procurement" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Procurement</Link>
      <PageHeader title={r.title} description={<span className="flex flex-wrap items-center gap-2"><Status value={r.status} />{r.requisitionNo} · {nameOf(PROCUREMENT_CATEGORIES, r.category)}</span>} actions={<>
        {(r.own || can("hospital.procurement.view_all")) && quoting && <Button variant="ghost" className="text-danger" onClick={() => setStep("cancel")}>Cancel</Button>}
        {r.own && editable && <><Link to={`/hospital/procurement/${r.id}/edit`}><Button variant="secondary">Edit</Button></Link><Button loading={submit.isPending} onClick={() => submit.mutate()}>Send for approval</Button></>}
        {r.status === "APPROVED" && buyer && r.quotationId && <Button onClick={() => setStep("order")}>Create purchase order</Button>}
      </>} />
      <div className="flex flex-col gap-6">
        {r.status === "APPROVED" && !r.quotationId && <Alert tone="info">Approved. {buyer ? "Add and choose a quotation to create the purchase order." : "Procurement will choose a supplier next."}</Alert>}
        <Card title="Request"><Facts items={[["Asked by", r.requesterName], ["Department", r.departmentName], ["Created", stamp(r.createdAt)], ["Needed by", r.neededBy && date(r.neededBy)], ["Deliver to", r.warehouseName], ["Estimated total", money(r.estimatedTotal)], ["Why it is needed", r.reason]]} />
          <div className="mt-6"><Table head={<><Th>Item</Th><Th right>Quantity</Th><Th right>In stock</Th><Th right>Estimated price</Th><Th right>Amount</Th></>}>{r.lines.map((l) => <tr key={l.id}><td className="font-medium text-navy">{l.productName}</td><td className="num text-right">{Number(l.quantity)} {l.unitCode}</td><td className="num text-right">{Number(l.inStock)}</td><td className="num text-right">{l.estimatedPrice === null ? "—" : money(l.estimatedPrice)}</td><td className="num text-right font-semibold">{money(Number(l.quantity) * Number(l.estimatedPrice ?? 0))}</td></tr>)}</Table></div></Card>
        {(r.quotations.length > 0 || (buyer && quoting)) && <Card title="Quotations" description={r.quotationReason ? `Chosen because: ${r.quotationReason}` : undefined} actions={buyer && quoting && <Button variant="secondary" onClick={() => setStep("quote")}><Plus className="size-4" aria-hidden />Add quotation</Button>}>
          {r.quotations.length === 0 ? <p className="text-sm text-slate">None yet.</p> : (
            <Table head={<><Th>Item</Th>{r.quotations.map((x) => <Th key={x.id} right>{x.supplierName}</Th>)}</>}>
              {r.lines.map((l) => { const prices = r.quotations.map((x) => Number(x.lines.find((y) => y.requisitionLineId === l.id)?.unitPrice ?? NaN)); const low = Math.min(...prices.filter((p) => !Number.isNaN(p))); return <tr key={l.id}><td>{l.productName}<span className="num text-slate"> × {Number(l.quantity)}</span></td>{prices.map((p, i) => <td key={i} className={clsx("num text-right", p === low && prices.length > 1 && "font-semibold text-emerald-600")}>{Number.isNaN(p) ? "—" : money(p)}</td>)}</tr>; })}
              <tr className="font-bold text-navy"><td>Total</td>{r.quotations.map((x) => <td key={x.id} className="num text-right">{money(x.total)}{Number(x.total) === cheapest && r.quotations.length > 1 && <span className="block"><Badge tone="green">Lowest</Badge></span>}</td>)}</tr>
              <tr><td className="text-slate">Delivery</td>{r.quotations.map((x) => <td key={x.id} className="text-right">{x.deliveryDays === null ? "—" : `${x.deliveryDays} days`}</td>)}</tr><tr><td className="text-slate">Payment</td>{r.quotations.map((x) => <td key={x.id} className="text-right">{x.paymentTerms ?? "—"}</td>)}</tr>
              <tr><td className="text-slate">Valid until</td>{r.quotations.map((x) => <td key={x.id} className={clsx("text-right", x.validUntil && x.validUntil < today && "text-danger")}>{x.validUntil ? date(x.validUntil) : "—"}</td>)}</tr>
              <tr><td />{r.quotations.map((x) => <td key={x.id} className="text-right">{x.id === r.quotationId ? <Badge tone="green">Chosen</Badge> : buyer && quoting && <Button size="sm" variant="secondary" onClick={() => setStep(x)}>Choose</Button>}</td>)}</tr>
            </Table>
          )}
        </Card>}
        {r.orders.length > 0 && <Card title="Purchase orders"><ul className="divide-y divide-line">{r.orders.map((x) => <li key={x.id} className="flex flex-wrap items-center justify-between gap-3 py-2.5 text-sm">{can("purchases.view") ? <Link className="font-semibold text-navy hover:underline" to={`/hospital/procurement/orders/${x.id}`}>{x.orderNo}</Link> : <b>{x.orderNo}</b>}<Status value={x.status} /><span className="num font-semibold">{money(x.total)}</span></li>)}</ul></Card>}
        {r.approval && <ApprovalPanel a={r.approval} />}
        <Card><Attachments type="REQUISITION" id={r.id} canAdd={quoting && (r.own || buyer)} /></Card>
      </div>
      {step === "quote" && <QuoteForm r={r} onClose={() => setStep(null)} />}
      {step === "cancel" && <ReasonDialog title="Cancel this requisition?" submit="Cancel requisition" danger path={`/requisitions/${r.id}/cancel`} say="Requisition cancelled" onClose={() => setStep(null)} />}
      {step === "order" && <FormDialog title="Create the purchase order" submit="Create order" fields={[{ name: "expectedDate", label: "Expected delivery", type: "date", min: today }]} say="Purchase order created" onClose={() => setStep(null)} send={() => ({ path: `/requisitions/${r.id}/order` })} />}
      {step && typeof step === "object" && <ReasonDialog title={`Choose ${step.supplierName}?`} intro={Number(step.total) > cheapest ? "This is not the lowest quotation, so say why it was chosen." : undefined} required={Number(step.total) > cheapest} submit="Choose quotation" path={`/requisitions/${r.id}/choose`} extra={{ quotationId: step.id }} say="Quotation chosen" onClose={() => setStep(null)} />}
    </>
  );
}

function QuoteForm({ r, onClose }: { r: Full; onClose: () => void }) {
  const { today } = useHospitalTime();
  const suppliers = useH<{ id: number; name: string }[]>("/suppliers");
  const [f, setF] = useState({ supplierId: "", reference: "", quotedOn: today, validUntil: "", deliveryDays: "", paymentTerms: "", notes: "" });
  const [price, setPrice] = useState<Record<number, string>>({});
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const save = useSave<void>(() => ({ path: `/requisitions/${r.id}/quotations`, body: { ...f, supplierId: Number(f.supplierId), validUntil: f.validUntil || null, deliveryDays: f.deliveryDays === "" ? null : Number(f.deliveryDays), lines: r.lines.map((l) => ({ requisitionLineId: l.id, unitPrice: Number(price[l.id]) })) } }), { say: "Quotation added", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title="Add quotation" size="lg" footer={<><span className="num mr-auto self-center font-bold text-navy">{money(r.lines.reduce((s, l) => s + Number(l.quantity) * (Number(price[l.id]) || 0), 0))}</span><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.supplierId || r.lines.some((l) => !price[l.id])} onClick={() => save.mutate()}>Add quotation</Button></>}>
      <div className="flex flex-col gap-4"><div className="grid gap-4 sm:grid-cols-2"><Select label="Supplier" value={f.supplierId} onChange={set("supplierId")}><option value="">Choose…</option>{suppliers.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select><Input label="Their reference (optional)" value={f.reference} onChange={set("reference")} /><Input label="Date of quotation" type="date" max={today} value={f.quotedOn} onChange={set("quotedOn")} /><Input label="Valid until (optional)" type="date" value={f.validUntil} onChange={set("validUntil")} /><Input label="Delivery in days (optional)" type="number" min={0} value={f.deliveryDays} onChange={set("deliveryDays")} /><Input label="Payment terms (optional)" value={f.paymentTerms} onChange={set("paymentTerms")} /></div>
        {r.lines.map((l) => <Input key={l.id} label={`${l.productName}: price of one ${l.unitCode} (₦), for ${Number(l.quantity)}`} type="number" min={0} value={price[l.id] ?? ""} onChange={(e) => setPrice({ ...price, [l.id]: e.target.value })} />)}{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}
