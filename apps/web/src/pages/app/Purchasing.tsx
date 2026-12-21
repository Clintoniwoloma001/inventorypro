import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ArrowLeft, Ban, CheckCircle2, FilePlus2, Lock, PackageCheck, ReceiptText, RefreshCcw, Send, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { NumInput, Pager, ProductPicker, SearchBox, Table, Th, WarehouseSelect, addDays, today, useCan, useDebounced, useToast, useWarehouse } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner, Stat, Toggle, statusTone } from "../../components/ui";
import { api, errorMessage, get } from "../../lib/api";
import { date, dateTime, money, newKey, titleCase } from "../../lib/format";
import { inputRate } from "../../lib/pricing";
import { PdfButtons } from "../../components/PdfButtons";
import { recordPdf } from "../../lib/pdf";
import type { DocRef, Page, Product, PurchaseOrder, Supplier, TaxCode } from "../../lib/types";
import { SupplierPayment } from "./Parties";
import { ReorderDialog } from "./Stock";

interface OrderRow {
  id: number; orderNo: string; orderDate: string; expectedDate: string | null; status: string; netTotal: number; taxTotal: number; total: number;
  supplierId: number; supplierName: string; warehouseName: string; createdByName: string | null; late: number; billed: number;
}

const STATUSES = ["", "DRAFT", "APPROVED", "PARTIALLY_RECEIVED", "RECEIVED", "CLOSED", "CANCELLED"];

export function Purchasing() {
  const can = useCan();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const [warehouse] = useWarehouse();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState(params.get("status") ?? "");
  const [page, setPage] = useState(0);
  const [reorder, setReorder] = useState(params.get("reorder") === "1");
  const term = useDebounced(q, 250);
  const list = useQuery({ queryKey: ["purchase-orders", term, status, page], queryFn: () => get<Page<OrderRow>>(`/api/purchases/orders?page=${page}&size=30&q=${encodeURIComponent(term)}&status=${status}`) });
  const creating = params.get("new") === "1";
  return (
    <>
      <PageHeader title="Purchasing" description="Purchase orders from draft to delivery and supplier invoice. Receiving goods adds them to stock."
        actions={<>
          <WarehouseSelect />
          {can("purchases.create") && <Button variant="secondary" onClick={() => setReorder(true)}><RefreshCcw className="size-4" />Re-order low stock</Button>}
          {can("purchases.create") && <Button onClick={() => setParams({ new: "1" })}><FilePlus2 className="size-4" />New purchase order</Button>}
        </>} />
      <Card>
        <div className="mb-4 flex flex-wrap gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Order number or supplier" />
          <select className="input w-auto" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }} aria-label="Status">
            {STATUSES.map((s) => <option key={s} value={s}>{s ? titleCase(s) : "Any status"}</option>)}
          </select>
        </div>
        {list.isLoading ? <Spinner /> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No purchase orders yet.</p>}
            head={<><Th>Order</Th><Th>Supplier</Th><Th>Date</Th><Th>Expected</Th><Th right>Total</Th><Th right>Billed</Th><Th>Status</Th></>}>
            {list.data?.items.map((o) => (
              <tr key={o.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => navigate(`/app/purchasing/${o.id}`)}>
                <td><Link to={`/app/purchasing/${o.id}`} className="font-semibold text-navy hover:text-emerald-600">{o.orderNo}</Link><p className="text-xs text-slate">{o.warehouseName}</p></td>
                <td>{o.supplierName}</td><td>{date(o.orderDate)}</td>
                <td className={clsx(o.late ? "font-semibold text-danger" : "")}>{o.expectedDate ? date(o.expectedDate) : "—"}{o.late ? " · late" : ""}</td>
                <td className="num text-right font-semibold">{money(o.total)}</td><td className="num text-right text-slate">{Number(o.billed) ? money(o.billed) : "—"}</td>
                <td><Badge tone={statusTone(o.status)}>{titleCase(o.status)}</Badge></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      </Card>
      {creating && warehouse && <OrderDialog warehouseId={warehouse.id} supplierId={params.get("supplier") ? Number(params.get("supplier")) : undefined} onClose={() => setParams({})} />}
      {warehouse && <ReorderDialog open={reorder} warehouseId={warehouse.id} onClose={() => { setReorder(false); if (params.get("reorder")) setParams({}); }} />}
    </>
  );
}

interface OrderLineForm { productId: number; name: string; sku: string; unitCode: string; quantity: string; price: string; taxCodeId: string; }

function OrderDialog({ warehouseId, supplierId, onClose }: { warehouseId: number; supplierId?: number; onClose: () => void }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const navigate = useNavigate();
  const [supplier, setSupplier] = useState(supplierId ? String(supplierId) : "");
  const [orderDate, setOrderDate] = useState(today());
  const [expected, setExpected] = useState(addDays(today(), 7));
  const [notes, setNotes] = useState("");
  const [approve, setApprove] = useState(can("purchases.approve"));
  const [lines, setLines] = useState<OrderLineForm[]>([]);
  const [key] = useState(newKey);
  const suppliers = useQuery({ queryKey: ["suppliers", "all"], queryFn: () => get<Page<Supplier>>("/api/suppliers?size=200&status=ACTIVE") });
  const taxCodes = useQuery({ queryKey: ["tax-codes"], queryFn: () => get<TaxCode[]>("/api/catalog/tax-codes"), staleTime: 300_000 });
  const vatCodes = (taxCodes.data ?? []).filter((t) => t.kind === "VAT");
  const totals = useMemo(() => lines.reduce((t, l) => {
    const net = Math.round((Number(l.quantity) || 0) * (Number(l.price) || 0) * 100) / 100;
    const tax = Math.round(net * inputRate(l.taxCodeId ? Number(l.taxCodeId) : null, taxCodes.data)) / 100;
    return { net: t.net + net, tax: t.tax + tax };
  }, { net: 0, tax: 0 }), [lines, taxCodes.data]);
  const add = (p: Product) => setLines((ls) => ls.some((l) => l.productId === p.id) ? ls : [...ls, {
    productId: p.id, name: p.name, sku: p.sku, unitCode: p.unitCode, quantity: String(Number(p.reorderQuantity) || 1), price: String(p.purchasePrice ?? 0), taxCodeId: p.taxCodeId ? String(p.taxCodeId) : "",
  }]);
  const upd = (i: number, patch: Partial<OrderLineForm>) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/purchases/orders", {
      idempotencyKey: key,
      body: { supplierId: Number(supplier), warehouseId, orderDate, expectedDate: expected || undefined, notes: notes || undefined, approve,
        lines: lines.map((l) => ({ productId: l.productId, quantity: Number(l.quantity), unitPrice: Number(l.price), taxCodeId: l.taxCodeId ? Number(l.taxCodeId) : undefined })) },
    }),
    onSuccess: (r) => { qc.invalidateQueries({ queryKey: ["purchase-orders"] }); toast({ tone: "success", title: `Purchase order ${r.number} created` }); navigate(`/app/purchasing/${r.id}`); },
  });
  const valid = !!supplier && lines.length > 0 && lines.every((l) => Number(l.quantity) > 0 && l.price !== "");
  return (
    <Dialog open onClose={onClose} title="New purchase order" size="xl"
      footer={<>
        <span className="mr-auto self-center text-sm text-slate">Total <span className="num text-lg font-bold text-navy">{money(totals.net + totals.tax)}</span> incl. {money(totals.tax)} VAT</span>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={save.isPending} disabled={!valid} onClick={() => save.mutate()}>{approve ? "Create and approve" : "Save draft"}</Button>
      </>}>
      <div className="grid gap-4 md:grid-cols-4">
        <div className="md:col-span-2">
          <Select label="Supplier" value={supplier} onChange={(e) => setSupplier(e.target.value)}>
            <option value="">Choose a supplier…</option>{suppliers.data?.items.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </Select>
        </div>
        <Input label="Order date" type="date" value={orderDate} onChange={(e) => setOrderDate(e.target.value)} />
        <Input label="Expected delivery" type="date" value={expected} min={orderDate} onChange={(e) => setExpected(e.target.value)} />
      </div>
      <div className="mt-4"><ProductPicker onPick={add} placeholder="Add products to order" /></div>
      <div className="mt-3 overflow-x-auto rounded-xl ring-1 ring-line">
        <table className="w-full min-w-[720px] text-sm">
          <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2.5 pl-4">Item</th><th className="table-head text-right">Quantity</th><th className="table-head text-right">Unit cost</th><th className="table-head">Supplier VAT</th><th className="table-head text-right">Amount</th><th className="w-10" /></tr></thead>
          <tbody>
            {lines.length === 0 && <tr><td colSpan={6} className="py-8 text-center text-slate">No items yet.</td></tr>}
            {lines.map((l, i) => (
              <tr key={l.productId} className="border-b border-line/70 last:border-0">
                <td className="py-2 pl-4"><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}</p></td>
                <td className="px-2"><div className="flex items-center justify-end gap-1"><NumInput label={`Quantity of ${l.name}`} value={l.quantity} onChange={(v) => upd(i, { quantity: v })} className="w-24" /><span className="text-xs text-slate">{l.unitCode}</span></div></td>
                <td className="px-2"><NumInput label={`Cost of ${l.name}`} value={l.price} onChange={(v) => upd(i, { price: v })} className="ml-auto w-32" /></td>
                <td className="px-2"><select className="input py-1.5 text-sm" value={l.taxCodeId} onChange={(e) => upd(i, { taxCodeId: e.target.value })} aria-label={`VAT on ${l.name}`}>
                  <option value="">No VAT</option>{vatCodes.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></td>
                <td className="num px-2 text-right font-semibold">{money((Number(l.quantity) || 0) * (Number(l.price) || 0))}</td>
                <td className="pr-3"><button type="button" onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))} className="rounded p-1 text-slate hover:text-danger" aria-label={`Remove ${l.name}`}><Trash2 className="size-4" /></button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="mt-4 grid gap-4 md:grid-cols-[1fr_auto]">
        <Field label="Notes for the supplier" htmlFor="po-notes"><textarea id="po-notes" className="input min-h-16" value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
        {can("purchases.approve") && <div className="flex items-end pb-2"><Toggle checked={approve} onChange={setApprove} label="Approve now" description="Approved orders can be received." /></div>}
      </div>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}

// ------------------------------------------------------------------ order detail

export function PurchaseOrderDetail() {
  const { id } = useParams();
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [receive, setReceive] = useState(false);
  const [bill, setBill] = useState(false);
  const [pay, setPay] = useState(false);
  const [cancel, setCancel] = useState(false);
  const po = useQuery({ queryKey: ["purchase-order", Number(id)], queryFn: () => get<PurchaseOrder>(`/api/purchases/orders/${id}`) });
  const refresh = () => ["purchase-order", "purchase-orders", "stock", "stock-summary", "products", "suppliers", "supplier", "alerts", "dashboard"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
  const action = useMutation({
    mutationFn: (what: "approve" | "close") => api<DocRef>("POST", `/api/purchases/orders/${id}/${what}`, { idempotencyKey: newKey() }),
    onSuccess: (_, what) => { refresh(); toast({ tone: "success", title: what === "approve" ? "Order approved" : "Order closed" }); },
    onError: (e) => toast({ tone: "error", title: "Could not update the order", body: errorMessage(e) }),
  });
  const o = po.data;
  if (po.isLoading) return <Spinner />;
  if (!o) return <Alert tone="error">{errorMessage(po.error)}</Alert>;
  const outstanding = o.lines.some((l) => Number(l.receivedQuantity) < Number(l.quantity));
  const unbilled = o.lines.some((l) => Number(l.invoicedQuantity) < Number(l.receivedQuantity));
  const owed = o.bills.reduce((s, b) => s + Number(b.balance), 0);
  return (
    <>
      <Link to="/app/purchasing" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" />Purchasing</Link>
      <PageHeader title={`Purchase order ${o.orderNo}`}
        description={<span className="flex flex-wrap items-center gap-2"><Badge tone={statusTone(o.status)}>{titleCase(o.status)}</Badge>{o.supplierName} · deliver to {o.warehouseName}{o.expectedDate ? ` by ${date(o.expectedDate)}` : ""}</span>}
        actions={<>
          <PdfButtons source={() => recordPdf(`/api/documents/purchase-orders/${o.id}`, `purchase-order-${o.orderNo}.pdf`)} />
          {o.status === "DRAFT" && can("purchases.approve") && <Button variant="navy" loading={action.isPending} onClick={() => action.mutate("approve")}><CheckCircle2 className="size-4" />Approve</Button>}
          {["APPROVED", "PARTIALLY_RECEIVED"].includes(o.status) && outstanding && can("purchases.receive") && <Button onClick={() => setReceive(true)}><PackageCheck className="size-4" />Receive goods</Button>}
          {unbilled && can("purchases.invoice") && <Button variant="navy" onClick={() => setBill(true)}><ReceiptText className="size-4" />Record supplier invoice</Button>}
          {owed > 0 && can("supplier_payments.create") && <Button variant="secondary" onClick={() => setPay(true)}><Send className="size-4" />Pay supplier</Button>}
          {o.status === "PARTIALLY_RECEIVED" && can("purchases.create", "purchases.approve") && <Button variant="ghost" onClick={() => action.mutate("close")}><Lock className="size-4" />Close short</Button>}
          {["DRAFT", "APPROVED"].includes(o.status) && o.receipts.length === 0 && can("purchases.create", "purchases.approve") && <Button variant="ghost" className="text-danger" onClick={() => setCancel(true)}><Ban className="size-4" />Cancel</Button>}
        </>} />
      {o.status === "DRAFT" && <div className="mb-5"><Alert tone="warning" title="Awaiting approval">Goods cannot be received against this order until it is approved.</Alert></div>}
      <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Stat label="Order total" value={money(o.total)} hint={`incl. ${money(o.taxTotal)} VAT`} />
        <Stat label="Received" value={money(o.receipts.reduce((s, r) => s + Number(r.totalCost), 0))} hint={`${o.receipts.length} delivery(ies)`} />
        <Stat label="Billed" value={money(o.bills.reduce((s, b) => s + Number(b.total), 0))} />
        <Stat label="Unpaid" value={money(owed)} tone={owed > 0 ? "red" : undefined} />
      </div>
      <Card title="Items" className="mb-6">
        <Table head={<><Th>Item</Th><Th right>Ordered</Th><Th right>Received</Th><Th right>Billed</Th><Th right>Unit cost</Th><Th right>VAT</Th><Th right>Amount</Th></>}>
          {o.lines.map((l) => (
            <tr key={l.id}>
              <td><p className="font-medium text-navy">{l.productName}</p><p className="text-xs text-slate">{l.sku}</p></td>
              <td className="num text-right">{Number(l.quantity)} {l.unitCode}</td>
              <td className={clsx("num text-right font-semibold", Number(l.receivedQuantity) >= Number(l.quantity) ? "text-emerald-600" : Number(l.receivedQuantity) > 0 ? "text-[#9a6b00]" : "text-slate")}>{Number(l.receivedQuantity)}</td>
              <td className="num text-right">{Number(l.invoicedQuantity)}</td>
              <td className="num text-right">{money(l.unitPrice)}</td><td className="num text-right text-slate">{Number(l.taxRate) ? `${Number(l.taxRate)}%` : "—"}</td>
              <td className="num text-right font-semibold">{money(l.netAmount)}</td>
            </tr>
          ))}
        </Table>
      </Card>
      <div className="grid gap-6 lg:grid-cols-2">
        <Card title="Deliveries received">
          {o.receipts.length === 0 ? <p className="text-sm text-slate">Nothing received yet.</p> : (
            <ul className="divide-y divide-line text-sm">{o.receipts.map((r) => <li key={r.id} className="flex justify-between py-2"><span className="font-medium">{r.grnNo}{r.deliveryNoteNo && <span className="text-slate"> · DN {r.deliveryNoteNo}</span>}</span><span className="text-slate">{date(r.receivedOn)}</span><span className="num font-semibold">{money(r.totalCost)}</span></li>)}</ul>
          )}
        </Card>
        <Card title="Supplier invoices">
          {o.bills.length === 0 ? <p className="text-sm text-slate">No supplier invoice recorded yet.</p> : (
            <ul className="divide-y divide-line text-sm">{o.bills.map((b) => <li key={b.id} className="flex flex-wrap justify-between gap-2 py-2"><span className="font-medium">{b.billNo} <span className="text-slate">· {b.supplierInvoiceNo}</span></span><span className="text-slate">Due {date(b.dueDate)}</span>
              <span className="num font-semibold">{money(b.total)}{Number(b.balance) > 0 ? <span className="text-danger"> ({money(b.balance)} unpaid)</span> : <Badge tone="green">Paid</Badge>}</span></li>)}</ul>
          )}
        </Card>
      </div>
      <p className="mt-4 text-xs text-slate">Created by {o.createdByName}{o.approvedByName ? ` · approved by ${o.approvedByName} ${o.approvedAt ? dateTime(o.approvedAt) : ""}` : ""}</p>
      {receive && <ReceiveDialog order={o} onClose={() => setReceive(false)} onDone={refresh} />}
      {bill && <BillDialog order={o} onClose={() => setBill(false)} onDone={refresh} />}
      {pay && <SupplierPayment supplier={{ id: o.supplierId, name: o.supplierName, balance: owed }} onClose={() => { setPay(false); refresh(); }} />}
      {cancel && <CancelOrder id={o.id} number={o.orderNo} onClose={() => setCancel(false)} onDone={refresh} />}
    </>
  );
}

function ReceiveDialog({ order, onClose, onDone }: { order: PurchaseOrder; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const [key] = useState(newKey);
  const [day, setDay] = useState(today());
  const [dn, setDn] = useState("");
  const [qty, setQty] = useState<Record<number, string>>(() => Object.fromEntries(order.lines.map((l) => [l.id, String(Math.max(0, Number(l.quantity) - Number(l.receivedQuantity)))])));
  const [batch, setBatch] = useState<Record<number, { no: string; expiry: string }>>({});
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/purchases/orders/${order.id}/receipts`, {
      idempotencyKey: key,
      body: { date: day, deliveryNoteNo: dn || undefined, lines: order.lines.filter((l) => Number(qty[l.id]) > 0).map((l) => ({ orderLineId: l.id, quantity: Number(qty[l.id]), batchNo: batch[l.id]?.no || undefined, expiryDate: batch[l.id]?.expiry || undefined })) },
    }),
    onSuccess: (r) => { onDone(); toast({ tone: "success", title: `Goods received · ${r.number}`, body: "Stock updated." }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={`Receive goods · ${order.orderNo}`} size="xl"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!order.lines.some((l) => Number(qty[l.id]) > 0)} onClick={() => save.mutate()}><PackageCheck className="size-4" />Receive into {order.warehouseName}</Button></>}>
      <div className="mb-4 grid gap-4 sm:grid-cols-2">
        <Input label="Date received" type="date" value={day} max={today()} onChange={(e) => setDay(e.target.value)} />
        <Input label="Delivery note number" value={dn} onChange={(e) => setDn(e.target.value)} />
      </div>
      <div className="overflow-x-auto rounded-xl ring-1 ring-line">
        <table className="w-full min-w-[720px] text-sm">
          <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2.5 pl-4">Item</th><th className="table-head text-right">Outstanding</th><th className="table-head px-2 text-right">Receiving now</th><th className="table-head px-2">Batch</th><th className="table-head pr-4">Expiry</th></tr></thead>
          <tbody>{order.lines.map((l) => {
            const left = Number(l.quantity) - Number(l.receivedQuantity);
            return (
              <tr key={l.id} className={clsx("border-b border-line/70 last:border-0", left <= 0 && "opacity-50")}>
                <td className="py-2 pl-4 font-medium text-navy">{l.productName}</td>
                <td className="num text-right">{left} {l.unitCode}</td>
                <td className="px-2"><NumInput label={`Receiving ${l.productName}`} value={qty[l.id] ?? ""} onChange={(v) => setQty((q) => ({ ...q, [l.id]: v }))} className="ml-auto w-24" disabled={left <= 0} /></td>
                <td className="px-2">{!l.trackBatch ? <span className="text-xs text-slate">Not tracked</span> : <input className="input py-1.5 text-sm" placeholder="Required" value={batch[l.id]?.no ?? ""} onChange={(e) => setBatch((b) => ({ ...b, [l.id]: { no: e.target.value, expiry: b[l.id]?.expiry ?? "" } }))} aria-label={`Batch for ${l.productName}`} />}</td>
                <td className="pr-4">{l.trackBatch && <input type="date" className="input py-1.5 text-sm" value={batch[l.id]?.expiry ?? ""} onChange={(e) => setBatch((b) => ({ ...b, [l.id]: { no: b[l.id]?.no ?? "", expiry: e.target.value } }))} aria-label={`Expiry for ${l.productName}`} />}</td>
              </tr>
            );
          })}</tbody>
        </table>
      </div>
      <p className="mt-3 text-xs text-slate">Anything not delivered stays outstanding on the order. For batch-tracked products, expiry dates trigger alerts 30 days ahead.</p>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}

function BillDialog({ order, onClose, onDone }: { order: PurchaseOrder; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const [key] = useState(newKey);
  const [invoiceNo, setInvoiceNo] = useState("");
  const [day, setDay] = useState(today());
  const [due, setDue] = useState(addDays(today(), order.paymentTermsDays ?? 30));
  const [lines, setLines] = useState<Record<number, { qty: string; price: string }>>(() => Object.fromEntries(order.lines.map((l) => [l.id, { qty: String(Math.max(0, Number(l.receivedQuantity) - Number(l.invoicedQuantity))), price: String(l.unitPrice) }])));
  const total = order.lines.reduce((s, l) => {
    const net = (Number(lines[l.id]?.qty) || 0) * (Number(lines[l.id]?.price) || 0);
    return s + net * (1 + Number(l.taxRate) / 100);
  }, 0);
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/purchases/orders/${order.id}/bills`, {
      idempotencyKey: key,
      body: { supplierInvoiceNo: invoiceNo, invoiceDate: day, dueDate: due, lines: order.lines.filter((l) => Number(lines[l.id]?.qty) > 0).map((l) => ({ orderLineId: l.id, quantity: Number(lines[l.id].qty), unitPrice: Number(lines[l.id].price) })) },
    }),
    onSuccess: (r) => { onDone(); toast({ tone: "success", title: `Supplier invoice recorded · ${r.number}`, body: `Due ${date(due)}` }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={`Supplier invoice · ${order.supplierName}`} size="xl"
      footer={<><span className="mr-auto self-center text-sm text-slate">Invoice total ≈ <span className="num font-bold text-navy">{money(total)}</span></span><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!invoiceNo} onClick={() => save.mutate()}>Record invoice</Button></>}>
      <div className="mb-4 grid gap-4 sm:grid-cols-3">
        <Input label="Supplier's invoice number" value={invoiceNo} onChange={(e) => setInvoiceNo(e.target.value)} autoFocus />
        <Input label="Invoice date" type="date" value={day} onChange={(e) => setDay(e.target.value)} />
        <Input label="Due date" type="date" value={due} min={day} onChange={(e) => setDue(e.target.value)} />
      </div>
      <div className="overflow-x-auto rounded-xl ring-1 ring-line">
        <table className="w-full min-w-[640px] text-sm">
          <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2.5 pl-4">Item</th><th className="table-head text-right">Received, not billed</th><th className="table-head text-right">Quantity billed</th><th className="table-head pr-4 text-right">Unit price billed</th></tr></thead>
          <tbody>{order.lines.map((l) => (
            <tr key={l.id} className="border-b border-line/70 last:border-0">
              <td className="py-2 pl-4 font-medium text-navy">{l.productName}<p className="text-xs text-slate">Ordered at {money(l.unitPrice)}</p></td>
              <td className="num text-right">{Number(l.receivedQuantity) - Number(l.invoicedQuantity)}</td>
              <td className="px-2"><NumInput label={`Billed quantity of ${l.productName}`} value={lines[l.id]?.qty ?? ""} onChange={(v) => setLines((s) => ({ ...s, [l.id]: { ...s[l.id], qty: v } }))} className="ml-auto w-24" /></td>
              <td className="pr-4"><NumInput label={`Billed price of ${l.productName}`} value={lines[l.id]?.price ?? ""} onChange={(v) => setLines((s) => ({ ...s, [l.id]: { ...s[l.id], price: v } }))} className="ml-auto w-32" /></td>
            </tr>
          ))}</tbody>
        </table>
      </div>
      <p className="mt-3 text-xs text-slate">A price different from the order is posted as a purchase price variance. The amount becomes payable to the supplier on the due date, with reminders as it approaches.</p>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}

function CancelOrder({ id, number, onClose, onDone }: { id: number; number: string; onClose: () => void; onDone: () => void }) {
  const toast = useToast();
  const [reason, setReason] = useState("");
  const save = useMutation({
    mutationFn: () => api("POST", `/api/purchases/orders/${id}/cancel`, { idempotencyKey: newKey(), body: { reason } }),
    onSuccess: () => { onDone(); toast({ tone: "warning", title: `${number} cancelled` }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={`Cancel ${number}?`}
      footer={<><Button variant="secondary" onClick={onClose}>Keep order</Button><Button variant="danger" loading={save.isPending} disabled={reason.trim().length < 3} onClick={() => save.mutate()}>Cancel order</Button></>}>
      <Input label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} autoFocus />
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}
