import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, Ban, FilePlus2, FileText, HandCoins, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { NumInput, Pager, ProductPicker, SearchBox, Table, Th, addDays, today, useCan, useDebounced, useToast, useWarehouse } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner, Stat, statusTone } from "../../components/ui";
import { api, errorMessage, get } from "../../lib/api";
import { date, dateTime, money, newKey, titleCase } from "../../lib/format";
import { PriceChoice } from "../../components/PriceChoice";
import { basePrice, lineAmounts, outputRate, priceProblem, priceSent, reprice, sumLines, type PricedLine } from "../../lib/pricing";
import { PdfButtons } from "../../components/PdfButtons";
import { recordPdf } from "../../lib/pdf";
import { logPrint } from "./Till";
import { useUserSession } from "../../lib/session";
import type { Customer, DocRef, MoneyAccount, Page, Product, SaleListRow, TaxCode } from "../../lib/types";
import { CustomerSelect } from "./Pos";
import { ReceiptPreview, useSale } from "./SaleDocs";

const STATUSES = ["", "PAID", "PART_PAID", "UNPAID", "OVERDUE", "CANCELLED"];

export function Sales() {
  const can = useCan();
  const navigate = useNavigate();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const [status, setStatus] = useState(params.get("status") ?? "");
  const [channel, setChannel] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const creating = params.get("new") === "1";
  const list = useQuery({
    queryKey: ["sales", term, status, channel, from, to, page],
    queryFn: () => get<Page<SaleListRow>>(`/api/sales?page=${page}&size=30&q=${encodeURIComponent(term)}&status=${status}&channel=${channel}&from=${from}&to=${to}`),
  });
  return (
    <>
      <PageHeader title="Sales & invoices" description="Every receipt and invoice. Open one to reprint it, take a payment against it or cancel it."
        actions={<>
          {can("sales.create") && <Link to="/app/pos"><Button variant="secondary">Open POS</Button></Link>}
          {can("sales.create") && <Button onClick={() => setParams({ new: "1" })}><FilePlus2 className="size-4" />New invoice</Button>}
        </>} />
      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Invoice or receipt number, customer" />
          <select className="input w-auto" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }} aria-label="Payment status">
            {STATUSES.map((s) => <option key={s} value={s}>{s ? titleCase(s) : "Any status"}</option>)}
          </select>
          <select className="input w-auto" value={channel} onChange={(e) => { setChannel(e.target.value); setPage(0); }} aria-label="Channel">
            <option value="">POS and invoices</option><option value="POS">POS only</option><option value="INVOICE">Invoices only</option>
          </select>
          <input type="date" className="input w-auto" value={from} onChange={(e) => setFrom(e.target.value)} aria-label="From date" />
          <input type="date" className="input w-auto" value={to} onChange={(e) => setTo(e.target.value)} aria-label="To date" />
        </div>
        {list.isLoading ? <Spinner /> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No sales found.</p>}
            head={<><Th>Invoice</Th><Th>Date</Th><Th>Customer</Th><Th>Type</Th><Th right>Total</Th><Th right>Balance</Th><Th>Status</Th></>}>
            {list.data?.items.map((s) => (
              <tr key={s.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => navigate(`/app/sales/${s.id}`)}>
                <td><Link to={`/app/sales/${s.id}`} className="font-semibold text-navy hover:text-emerald-600">{s.invoiceNo}</Link>{s.receiptNo && <p className="text-xs text-slate">{s.receiptNo}</p>}</td>
                <td className="whitespace-nowrap">{date(s.saleDate)}{s.dueDate && Number(s.balance) > 0 && <p className="text-xs text-slate">Due {date(s.dueDate)}</p>}</td>
                <td>{s.customerName ?? <span className="text-slate">Walk-in</span>}</td>
                <td><Badge tone={s.channel === "INVOICE" ? "navy" : "slate"}>{s.channel === "INVOICE" ? "Invoice" : "POS"}</Badge></td>
                <td className="num text-right font-semibold">{money(s.total)}</td>
                <td className="num text-right">{Number(s.balance) > 0 ? money(s.balance) : "—"}</td>
                <td><Badge tone={statusTone(s.paymentStatus)}>{titleCase(s.paymentStatus)}</Badge></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      </Card>
      {creating && <InvoiceDialog onClose={() => setParams({})} />}
    </>
  );
}

// ------------------------------------------------------------------ invoice builder

interface InvLine extends PricedLine {
  productId: number; sku: string; unitCode: string; available: number; stocked: boolean; taxCodeId: number | null;
  quantity: string; discount: string;
}

function InvoiceDialog({ onClose }: { onClose: () => void }) {
  const { me } = useUserSession();
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const navigate = useNavigate();
  const [warehouse] = useWarehouse();
  const [customer, setCustomer] = useState<Customer | null>(null);
  const [lines, setLines] = useState<InvLine[]>([]);
  const [saleDate, setSaleDate] = useState(today());
  const [dueDate, setDueDate] = useState("");
  const [notes, setNotes] = useState("");
  const [payNow, setPayNow] = useState("");
  const [method, setMethod] = useState("BANK_TRANSFER");
  const [reference, setReference] = useState("");
  const [key] = useState(newKey);
  const taxCodes = useQuery({ queryKey: ["tax-codes"], queryFn: () => get<TaxCode[]>("/api/catalog/tax-codes"), staleTime: 300_000 });
  const inclusive = !!me?.organisation?.pricesIncludeTax;
  const vat = !!me?.organisation?.vatRegistered;
  const wholesale = customer?.priceTier === "WHOLESALE";
  const terms = customer?.paymentTermsDays || me?.organisation?.defaultCreditDays || 30;
  const due = dueDate || addDays(saleDate, terms);

  const priced = useMemo(() => lines.map((l) => lineAmounts(Number(l.quantity) || 0, Number(l.price) || 0, Number(l.discount) || 0, outputRate(l.taxCodeId, taxCodes.data, vat), inclusive)), [lines, taxCodes.data, vat, inclusive]);
  const t = sumLines(priced);
  const paying = Math.min(Number(payNow) || 0, t.total);

  const add = (p: Product) => setLines((ls) => ls.some((l) => l.productId === p.id) ? ls : [...ls, {
    productId: p.id, name: p.name, sku: p.sku, unitCode: p.unitCode, available: Number(p.available), stocked: p.stocked, taxCodeId: p.taxCodeId,
    listPrice: Number(p.sellingPrice), wholesalePrice: p.wholesalePrice == null ? null : Number(p.wholesalePrice), quantity: "1",
    needsCost: p.needsCost, price: String(basePrice({ listPrice: Number(p.sellingPrice), wholesalePrice: Number(p.wholesalePrice) || null }, wholesale) || ""), discount: "",
  }]);
  const upd = (i: number, patch: Partial<InvLine>) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, ...patch } : l)));

  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/sales", {
      idempotencyKey: key,
      body: {
        warehouseId: warehouse?.id, customerId: customer?.id, channel: "INVOICE", date: saleDate, dueDate: due, notes: notes || undefined,
        lines: lines.map((l) => {
          return { productId: l.productId, quantity: Number(l.quantity), ...priceSent(l, wholesale), discount: Number(l.discount) > 0 ? Number(l.discount) : undefined };
        }),
        payments: paying > 0 ? [{ method, amount: paying, reference: reference || undefined }] : [],
      },
    }),
    onSuccess: (r) => {
      ["sales", "customers", "stock", "products", "dashboard"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `Invoice ${r.number} created` });
      navigate(`/app/sales/${r.id}`);
    },
  });
  const valid = !!customer && lines.length > 0 && lines.every((l) => Number(l.quantity) > 0 && !priceProblem(l, wholesale));

  return (
    <Dialog open onClose={onClose} title="New invoice" size="xl"
      footer={<>
        <span className="mr-auto self-center text-sm text-slate">Total <span className="num text-lg font-bold text-navy">{money(t.total)}</span>{t.total - paying > 0 && <> · <span className="text-danger">{money(t.total - paying)} on account</span></>}</span>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={save.isPending} disabled={!valid || (t.total - paying > 0 && !can("sales.credit"))} onClick={() => save.mutate()}>Create invoice</Button>
      </>}>
      <div className="grid gap-4 md:grid-cols-4">
        <div className="md:col-span-2"><CustomerSelect value={customer} onChange={(c) => { setCustomer(c); setLines((ls) => ls.map((l) => reprice(l, c?.priceTier === "WHOLESALE"))); }} required /></div>
        <Input label="Invoice date" type="date" value={saleDate} onChange={(e) => setSaleDate(e.target.value)} disabled={!can("sales.backdate")} />
        <Input label="Due date" type="date" value={due} min={saleDate} onChange={(e) => setDueDate(e.target.value)} hint={!dueDate ? `${terms} days' terms` : undefined} />
      </div>
      {customer && Number(customer.creditLimit) > 0 && (
        <p className="mt-2 text-sm text-slate">Credit limit {money(customer.creditLimit)} · currently owes <span className="font-semibold text-navy">{money(customer.balance)}</span></p>
      )}
      <div className="mt-4"><ProductPicker onPick={add} warehouseId={warehouse?.id} placeholder="Add products to the invoice" /></div>
      <div className="mt-3 overflow-x-auto rounded-xl ring-1 ring-line">
        <table className="w-full min-w-[760px] text-sm">
          <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2.5 pl-4">Item</th><th className="table-head text-right">Qty</th><th className="table-head text-right">Unit price</th><th className="table-head text-right">Discount</th><th className="table-head text-right">VAT</th><th className="table-head text-right">Amount</th><th className="w-10" /></tr></thead>
          <tbody>
            {lines.length === 0 && <tr><td colSpan={7} className="py-8 text-center text-slate">No items yet.</td></tr>}
            {lines.map((l, i) => (
              <tr key={l.productId} className="border-b border-line/70 last:border-0">
                <td className="py-2 pl-4"><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}{l.stocked ? ` · ${l.available} ${l.unitCode} available` : ""}</p></td>
                <td className="px-2"><NumInput label={`Quantity of ${l.name}`} value={l.quantity} onChange={(v) => upd(i, { quantity: v })} className="ml-auto w-20" /></td>
                <td className="px-2 py-2"><PriceChoice line={l} wholesale={wholesale} canBargain={can("sales.price_override", "sales.negotiate")} onChange={(p) => upd(i, p)} /></td>
                <td className="px-2"><NumInput label={`Discount on ${l.name}`} value={l.discount} onChange={(v) => upd(i, { discount: v })} className="ml-auto w-28" /></td>
                <td className="num px-2 text-right text-slate">{money(priced[i].tax)}</td>
                <td className="num px-2 text-right font-semibold">{money(priced[i].gross)}</td>
                <td className="pr-3"><button type="button" onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))} className="rounded p-1 text-slate hover:text-danger" aria-label={`Remove ${l.name}`}><Trash2 className="size-4" /></button></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      <div className="mt-4 grid gap-4 md:grid-cols-[1fr_320px]">
        <div className="space-y-3">
          <Field label="Notes on the invoice" htmlFor="inv-notes"><textarea id="inv-notes" className="input min-h-20" value={notes} onChange={(e) => setNotes(e.target.value)} placeholder="Delivery details, project reference…" /></Field>
            <div className="grid gap-3 rounded-xl bg-cloud p-4 sm:grid-cols-3">
              <p className="text-sm font-semibold text-navy sm:col-span-3">Payment received now (optional)</p>
              <Input label="Amount (₦)" type="number" min="0" step="0.01" value={payNow} onChange={(e) => setPayNow(e.target.value)} placeholder="0.00" />
              <Select label="Method" value={method} onChange={(e) => setMethod(e.target.value)}>
                <option value="BANK_TRANSFER">Transfer</option><option value="CASH">Cash</option><option value="CARD">Card</option><option value="CHEQUE">Cheque</option>
              </Select>
              <Input label="Reference" value={reference} onChange={(e) => setReference(e.target.value)} />
            </div>
        </div>
        <dl className="space-y-1.5 rounded-xl bg-cloud p-4 text-sm">
          <div className="flex justify-between"><dt className="text-slate">Subtotal</dt><dd className="num">{money(t.subtotal)}</dd></div>
          {t.discount > 0 && <div className="flex justify-between"><dt className="text-slate">Discount</dt><dd className="num">−{money(t.discount)}</dd></div>}
          <div className="flex justify-between"><dt className="text-slate">Net</dt><dd className="num">{money(t.net)}</dd></div>
          <div className="flex justify-between"><dt className="text-slate">VAT</dt><dd className="num">{money(t.tax)}</dd></div>
          <div className="flex justify-between border-t border-line pt-2 text-base font-bold text-navy"><dt>Total</dt><dd className="num">{money(t.total)}</dd></div>
          {paying > 0 && <div className="flex justify-between"><dt className="text-slate">Paid now</dt><dd className="num">−{money(paying)}</dd></div>}
          <div className="flex justify-between font-semibold text-danger"><dt>Balance due {date(due)}</dt><dd className="num">{money(t.total - paying)}</dd></div>
        </dl>
      </div>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
      {!customer && <p className="mt-3 text-sm text-slate">Choose the customer the invoice is for.</p>}
    </Dialog>
  );
}

// ------------------------------------------------------------------ sale detail

export function SaleDetail() {
  const { id } = useParams();
  const can = useCan();
  const sale = useSale(Number(id));
  const [pay, setPay] = useState(false);
  const [cancel, setCancel] = useState(false);
  const s = sale.data;
  if (sale.isLoading) return <Spinner />;
  if (!s) return <Alert tone="error">{errorMessage(sale.error)}</Alert>;
  const open = s.status !== "CANCELLED" && Number(s.balance) > 0;
  return (
    <>
      <Link to="/app/sales" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" />Sales</Link>
      <PageHeader title={`${s.channel === "INVOICE" ? "Invoice" : "Sale"} ${s.invoiceNo}`}
        description={<span className="flex flex-wrap items-center gap-2"><Badge tone={statusTone(s.paymentStatus)}>{titleCase(s.paymentStatus)}</Badge>{dateTime(s.createdAt)} · {s.branchName} · by {s.cashierName}</span>}
        actions={<>
          <PdfButtons source={() => recordPdf(`/api/documents/sales/${s.id}/receipt`, `receipt-${s.receiptNo ?? s.invoiceNo}.pdf`)} printLabel="Receipt"
            onPrint={() => logPrint(s.id, "RECEIPT")} download={false} />
          <PdfButtons source={() => recordPdf(`/api/documents/sales/${s.id}/invoice`, `invoice-${s.invoiceNo}.pdf`)} printLabel="Print invoice"
            printIcon={<FileText className="size-4" />} variant="navy" onPrint={() => logPrint(s.id, "INVOICE")} />
          {open && can("receipts.create") && s.customerId && <Button onClick={() => setPay(true)}><HandCoins className="size-4" />Record payment</Button>}
          {s.status !== "CANCELLED" && can("sales.cancel") && <Button variant="ghost" className="text-danger" onClick={() => setCancel(true)}><Ban className="size-4" />Cancel sale</Button>}
        </>} />
      {s.status === "CANCELLED" && <div className="mb-5"><Alert tone="error" title="This sale was cancelled">{s.cancelReason} {s.cancelledByName && `· by ${s.cancelledByName}`} {s.cancelledAt && `on ${dateTime(s.cancelledAt)}`}. The stock was returned and the accounts reversed.</Alert></div>}
      <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Stat label="Total" value={money(s.total)} />
        <Stat label="Paid" value={money(Number(s.total) - Number(s.balance))} tone="green" />
        <Stat label="Balance" value={money(s.balance)} tone={Number(s.balance) > 0 && s.status !== "CANCELLED" ? "red" : undefined} hint={s.dueDate ? `Due ${date(s.dueDate)}` : undefined} />
        {s.grossProfit != null ? <Stat label="Gross profit" value={money(s.grossProfit)} /> : <Stat label="Items" value={s.lines.length} />}
      </div>
      <div className="grid gap-6 lg:grid-cols-[1fr_360px]">
        <div className="space-y-6">
          <Card title="Items">
            <Table head={<><Th>Item</Th><Th right>Qty</Th><Th right>Price</Th><Th right>Discount</Th><Th right>VAT</Th><Th right>Amount</Th></>}>
              {s.lines.map((l) => (
                <tr key={l.id}>
                  <td><p className="font-medium text-navy">{l.productName}</p><p className="text-xs text-slate">{l.sku}</p></td>
                  <td className="num text-right">{Number(l.quantity)} {l.unitCode}</td><td className="num text-right">{money(l.unitPrice)}</td>
                  <td className="num text-right">{Number(l.discountAmount) ? money(l.discountAmount) : "—"}</td>
                  <td className="num text-right text-slate">{money(l.taxAmount)}</td><td className="num text-right font-semibold">{money(l.grossAmount)}</td>
                </tr>
              ))}
            </Table>
          </Card>
          <Card title="Payments">
            {s.payments.length === 0 ? <p className="text-sm text-slate">No payments yet.</p> : (
              <Table head={<><Th>Number</Th><Th>Date</Th><Th>Method</Th><Th>Into</Th><Th right>Amount</Th><Th>Status</Th></>}>
                {s.payments.map((p) => (
                  <tr key={p.id}><td className="font-medium">{p.paymentNo}</td><td>{date(p.paymentDate)}</td><td>{titleCase(p.method)}{p.reference && <p className="text-xs text-slate">{p.reference}</p>}</td>
                    <td className="text-slate">{p.accountName}</td><td className="num text-right font-semibold">{money(p.amount)}</td><td><Badge tone={statusTone(p.status)}>{titleCase(p.status)}</Badge></td></tr>
                ))}
              </Table>
            )}
          </Card>
          <Card title="Customer">
            {s.customerName ? (
              <div className="text-sm"><Link to={`/app/customers?id=${s.customerId}`} className="font-semibold text-navy hover:text-emerald-600">{s.customerName}</Link>
                <p className="text-slate">{[s.customerPhone, s.customerEmail].filter(Boolean).join(" · ")}</p>
                <p className="text-slate">{[s.customerAddress, s.customerCity, s.customerState].filter(Boolean).join(", ")}</p></div>
            ) : <p className="text-sm text-slate">Walk-in customer</p>}
          </Card>
        </div>
        <div><p className="label">Receipt</p><ReceiptPreview sale={s} /></div>
      </div>
      {pay && <PaymentDialog saleId={s.id} customerName={s.customerName ?? ""} balance={Number(s.balance)} onClose={() => setPay(false)} />}
      {cancel && <CancelDialog saleId={s.id} number={s.invoiceNo} onClose={() => setCancel(false)} />}
    </>
  );
}

export function useMoneyAccounts(enabled = true) {
  return useQuery({ queryKey: ["money-accounts"], queryFn: () => get<MoneyAccount[]>("/api/accounting/money-accounts"), enabled, staleTime: 60_000 });
}

/** Records money received against one invoice (or, from the customer page, against the oldest open invoices). */
export function PaymentDialog({ saleId, customerId, customerName, balance, onClose }: { saleId?: number; customerId?: number; customerName: string; balance: number; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [amount, setAmount] = useState(balance > 0 ? String(balance) : "");
  const [method, setMethod] = useState("BANK_TRANSFER");
  const [account, setAccount] = useState("");
  const [reference, setReference] = useState("");
  const [day, setDay] = useState(today());
  const [key] = useState(newKey);
  const accounts = useMoneyAccounts();
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", saleId ? `/api/sales/${saleId}/payments` : `/api/customers/${customerId}/payments`, {
      idempotencyKey: key, body: { amount: Number(amount), method, moneyAccountId: account ? Number(account) : undefined, reference: reference || undefined, date: day },
    }),
    onSuccess: (r) => {
      ["sale", "sales", "customers", "customer", "dashboard", "alerts", "payments"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `Payment ${r.number} recorded`, body: `${money(amount)} from ${customerName}` });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={`Receive payment · ${customerName}`}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!(Number(amount) > 0)} onClick={() => save.mutate()}>Record payment</Button></>}>
      <div className="space-y-4">
        {balance > 0 && <p className="text-sm text-slate">Outstanding: <span className="num font-semibold text-navy">{money(balance)}</span></p>}
        <Input label="Amount (₦)" type="number" min="0" step="0.01" value={amount} onChange={(e) => setAmount(e.target.value)} autoFocus />
        <div className="grid grid-cols-2 gap-3">
          <Select label="Method" value={method} onChange={(e) => setMethod(e.target.value)}>
            <option value="BANK_TRANSFER">Transfer</option><option value="CASH">Cash</option><option value="CARD">Card</option><option value="CHEQUE">Cheque</option>
          </Select>
          <Input label="Date" type="date" value={day} max={today()} onChange={(e) => setDay(e.target.value)} />
        </div>
        <Select label="Paid into" value={account} onChange={(e) => setAccount(e.target.value)}>
          <option value="">Default for the method</option>{accounts.data?.map((a) => <option key={a.id} value={a.id}>{a.name}</option>)}
        </Select>
        <Input label="Reference" value={reference} onChange={(e) => setReference(e.target.value)} placeholder="Transfer reference, cheque number…" />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function CancelDialog({ saleId, number, onClose }: { saleId: number; number: string; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [reason, setReason] = useState("");
  const [key] = useState(newKey);
  const save = useMutation({
    mutationFn: () => api("POST", `/api/sales/${saleId}/cancel`, { idempotencyKey: key, body: { reason } }),
    onSuccess: () => {
      ["sale", "sales", "stock", "products", "customers", "dashboard"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "warning", title: `${number} cancelled`, body: "Stock returned and the books reversed." });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={`Cancel ${number}?`}
      footer={<><Button variant="secondary" onClick={onClose}>Keep sale</Button><Button variant="danger" loading={save.isPending} disabled={reason.trim().length < 3} onClick={() => save.mutate()}>Cancel sale</Button></>}>
      <p className="mb-4 text-sm text-slate">The items go back into stock, payments taken at the sale are reversed and the invoice is marked cancelled. This cannot be undone.</p>
      <Input label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} autoFocus />
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}
