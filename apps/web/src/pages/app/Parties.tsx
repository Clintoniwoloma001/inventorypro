import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { HandCoins, MessageCircle, Pencil, Plus, Send } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Pager, SearchBox, Table, Th, today, useCan, useDebounced, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner, Stat, Toggle, statusTone } from "../../components/ui";
import { api, errorMessage, get, post, put } from "../../lib/api";
import { date, money, newKey, titleCase } from "../../lib/format";
import type { Customer, DocRef, OpenItem, Page, Supplier } from "../../lib/types";
import { PaymentDialog, useMoneyAccounts } from "./Sales";
import { WhatsAppCustomerDialog } from "./WhatsApp";

const MONTHS = ["January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December"];

interface CustomerDetail extends Customer {
  openItems?: (OpenItem & { overdue: number })[];
  payments?: { id: number; paymentNo: string; kind: string; method: string; amount: number; paymentDate: string; reference: string | null; status: string }[];
  sales: { id: number; invoiceNo: string; saleDate: string; dueDate: string | null; total: number; status: string; creditAmount: number }[];
}

export function Customers() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const [owing, setOwing] = useState(params.get("owing") === "1");
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<Customer | "new" | null>(params.get("new") ? "new" : null);
  const term = useDebounced(q, 250);
  const openId = params.get("id") ? Number(params.get("id")) : null;
  const balances = can("customers.balances");
  const list = useQuery({ queryKey: ["customers", term, owing, page], queryFn: () => get<Page<Customer>>(`/api/customers?page=${page}&size=30&q=${encodeURIComponent(term)}${owing ? "&owing=true" : ""}`) });
  const owed = (list.data?.items ?? []).reduce((s, c) => s + Number(c.balance || 0), 0);
  return (
    <>
      <PageHeader title="Customers" description="Who you sell to, what they owe and how they pay. Credit limits and terms apply to invoices."
        actions={can("customers.manage", "sales.create") && <Button onClick={() => setEditing("new")}><Plus className="size-4" />Add customer</Button>} />
      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, code, phone or email" />
          {balances && <label className="flex items-center gap-2 rounded-xl px-3 py-2 text-sm font-medium ring-1 ring-line"><input type="checkbox" checked={owing} onChange={(e) => { setOwing(e.target.checked); setPage(0); }} />Owing money</label>}
          {balances && owing && <span className="text-sm text-slate">Shown: <span className="num font-semibold text-navy">{money(owed)}</span> owed</span>}
        </div>
        {list.isLoading ? <Spinner /> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No customers yet.</p>}
            head={<><Th>Customer</Th><Th>Contact</Th><Th right>Credit limit</Th>{balances && <Th right>Balance</Th>}{balances && <Th right>Overdue</Th>}<Th>Last sale</Th><Th>Status</Th></>}>
            {list.data?.items.map((c) => (
              <tr key={c.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => setParams({ id: String(c.id) })}>
                <td><p className="font-semibold text-navy">{c.name}</p><p className="text-xs text-slate">{c.code}{c.categoryName ? ` · ${c.categoryName}` : ""}</p></td>
                <td className="text-slate">{c.phone ?? "—"}{c.email && <p className="text-xs">{c.email}</p>}</td>
                <td className="num text-right">{Number(c.creditLimit) > 0 ? money(c.creditLimit) : "—"}</td>
                {balances && <td className={clsx("num text-right font-semibold", Number(c.balance) > 0 ? "text-navy" : "text-slate")}>{money(c.balance)}</td>}
                {balances && <td className={clsx("num text-right", Number(c.overdue) > 0 ? "font-semibold text-danger" : "text-slate")}>{Number(c.overdue) > 0 ? money(c.overdue) : "—"}</td>}
                <td className="text-slate">{c.lastSale ? date(c.lastSale) : "—"}</td>
                <td><Badge tone={statusTone(c.status)}>{titleCase(c.status)}</Badge></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      </Card>
      {openId && <CustomerView id={openId} onClose={() => setParams({})} onEdit={(c) => setEditing(c)} />}
      {editing && <CustomerForm customer={editing === "new" ? null : editing} onClose={() => { setEditing(null); if (params.get("new")) setParams({}); }} />}
    </>
  );
}

function CustomerView({ id, onClose, onEdit }: { id: number; onClose: () => void; onEdit: (c: Customer) => void }) {
  const can = useCan();
  const [pay, setPay] = useState(false);
  const [chat, setChat] = useState(false);
  const c = useQuery({ queryKey: ["customer", id], queryFn: () => get<CustomerDetail>(`/api/customers/${id}`) });
  const d = c.data;
  return (
    <Dialog open onClose={onClose} title={d?.name ?? "Customer"} size="xl"
      footer={d && <>
        {can("customers.manage") && <Button variant="secondary" onClick={() => onEdit(d)}><Pencil className="size-4" />Edit</Button>}
        {can("whatsapp.send") && d.phone && <Button variant="secondary" onClick={() => setChat(true)}><MessageCircle className="size-4" />WhatsApp</Button>}
        {can("sales.create") && <Link to="/app/sales?new=1"><Button variant="secondary">New invoice</Button></Link>}
        {can("receipts.create") && Number(d.balance) > 0 && <Button onClick={() => setPay(true)}><HandCoins className="size-4" />Receive payment</Button>}
      </>}>
      {!d ? <Spinner /> : (
        <div className="space-y-5">
          <div className="grid gap-3 sm:grid-cols-3">
            <Stat label="Balance owed" value={d.balance != null ? money(d.balance) : "—"} tone={Number(d.balance) > 0 ? "red" : undefined} />
            <Stat label="Credit limit" value={Number(d.creditLimit) > 0 ? money(d.creditLimit) : "No limit"} hint={Number(d.creditLimit) > 0 ? `${money(Math.max(0, Number(d.creditLimit) - Number(d.balance)))} available` : undefined} />
            <Stat label="Payment terms" value={d.paymentTermsDays ? `${d.paymentTermsDays} days` : "Business default"} />
          </div>
          <div className="grid gap-1 text-sm text-slate sm:grid-cols-2">
            <p><span className="font-semibold text-navy">{d.code}</span>{d.contactPerson ? ` · ${d.contactPerson}` : ""}</p>
            <p>{[d.phone, d.email].filter(Boolean).join(" · ")}</p>
            <p>{[d.addressLine, d.city, d.state].filter(Boolean).join(", ")}</p>
            {d.taxIdentificationNumber && <p>TIN {d.taxIdentificationNumber}</p>}
          </div>
          {d.openItems && (
            <div>
              <h3 className="mb-2 font-bold">Open invoices</h3>
              {d.openItems.length === 0 ? <p className="text-sm text-slate">Nothing outstanding.</p> : (
                <div className="overflow-x-auto rounded-xl ring-1 ring-line"><table className="w-full text-sm">
                  <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2 pl-4">Document</th><th className="table-head">Date</th><th className="table-head">Due</th><th className="table-head text-right">Amount</th><th className="table-head pr-4 text-right">Open</th></tr></thead>
                  <tbody>{d.openItems.map((o) => (
                    <tr key={o.id} className="border-b border-line/70 last:border-0">
                      <td className="py-2 pl-4">{o.docType === "SALE" ? <Link to={`/app/sales/${o.docId}`} className="font-semibold text-emerald-600 hover:underline">{o.docNumber}</Link> : <span className="font-medium">{o.docNumber}</span>}{o.side !== "CHARGE" && <Badge tone="green">Credit</Badge>}</td>
                      <td>{date(o.docDate)}</td><td className={clsx(o.overdue ? "font-semibold text-danger" : "")}>{date(o.dueDate)}{o.overdue ? " · overdue" : ""}</td>
                      <td className="num text-right">{money(o.amount)}</td><td className="num pr-4 text-right font-semibold">{money(o.openAmount)}</td>
                    </tr>))}</tbody></table></div>
              )}
            </div>
          )}
          <div className="grid gap-5 lg:grid-cols-2">
            <div>
              <h3 className="mb-2 font-bold">Recent sales</h3>
              <ul className="divide-y divide-line rounded-xl ring-1 ring-line text-sm">
                {d.sales.length === 0 && <li className="px-4 py-3 text-slate">None yet.</li>}
                {d.sales.map((s) => <li key={s.id} className="flex justify-between px-4 py-2"><Link to={`/app/sales/${s.id}`} className="font-medium text-navy hover:text-emerald-600">{s.invoiceNo}</Link><span className="text-slate">{date(s.saleDate)}</span><span className="num font-semibold">{money(s.total)}</span></li>)}
              </ul>
            </div>
            {d.payments && (
              <div>
                <h3 className="mb-2 font-bold">Payments</h3>
                <ul className="divide-y divide-line rounded-xl ring-1 ring-line text-sm">
                  {d.payments.length === 0 && <li className="px-4 py-3 text-slate">None yet.</li>}
                  {d.payments.map((p) => <li key={p.id} className="flex justify-between px-4 py-2"><span className="font-medium">{p.paymentNo}</span><span className="text-slate">{date(p.paymentDate)} · {titleCase(p.method)}</span><span className="num font-semibold text-emerald-600">{money(p.amount)}</span></li>)}
                </ul>
              </div>
            )}
          </div>
          {d.notes && <p className="rounded-xl bg-cloud p-3 text-sm text-slate">{d.notes}</p>}
        </div>
      )}
      {pay && d && <PaymentDialog customerId={d.id} customerName={d.name} balance={Number(d.balance)} onClose={() => setPay(false)} />}
      {chat && d && <WhatsAppCustomerDialog customer={d} onClose={() => setChat(false)} />}
    </Dialog>
  );
}

function CustomerForm({ customer, onClose }: { customer: Customer | null; onClose: () => void }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const cats = useQuery({ queryKey: ["customer-categories"], queryFn: () => get<{ id: number; name: string; priceTier: string }[]>("/api/customer-categories") });
  const [f, setF] = useState({
    name: customer?.name ?? "", categoryId: customer?.categoryId ? String(customer.categoryId) : "", contactPerson: customer?.contactPerson ?? "",
    email: customer?.email ?? "", phone: customer?.phone ?? "", addressLine: customer?.addressLine ?? "", city: customer?.city ?? "", state: customer?.state ?? "",
    taxIdentificationNumber: customer?.taxIdentificationNumber ?? "", creditLimit: customer ? String(Number(customer.creditLimit)) : "", paymentTermsDays: customer?.paymentTermsDays != null ? String(customer.paymentTermsDays) : "",
    status: customer?.status ?? "ACTIVE", notes: customer?.notes ?? "", birthDay: String(customer?.birthDay ?? 0), birthMonth: String(customer?.birthMonth ?? 0),
  });
  const [quiet, setQuiet] = useState(customer?.greetingsOptOut ?? false);
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, birthDay: Number(f.birthDay), birthMonth: Number(f.birthMonth), greetingsOptOut: quiet, categoryId: f.categoryId ? Number(f.categoryId) : undefined, creditLimit: f.creditLimit ? Number(f.creditLimit) : undefined, paymentTermsDays: f.paymentTermsDays ? Number(f.paymentTermsDays) : undefined, email: f.email || undefined };
      return customer ? put<Customer>(`/api/customers/${customer.id}`, body) : post<Customer>("/api/customers", body);
    },
    onSuccess: (c) => { qc.invalidateQueries({ queryKey: ["customers"] }); qc.invalidateQueries({ queryKey: ["customer"] }); toast({ tone: "success", title: customer ? "Customer updated" : `Customer ${c.code} added` }); onClose(); },
  });
  const errors = (save.error as { fields?: Record<string, string> } | null)?.fields ?? {};
  return (
    <Dialog open onClose={onClose} title={customer ? `Edit ${customer.name}` : "Add customer"} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.name} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="grid gap-4 sm:grid-cols-2">
        {save.error && <div className="sm:col-span-2"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
        <div className="sm:col-span-2"><Input label="Customer or business name" value={f.name} onChange={set("name")} error={errors.name} autoFocus /></div>
        <Input label="Contact person" value={f.contactPerson} onChange={set("contactPerson")} />
        <Select label="Category" value={f.categoryId} onChange={set("categoryId")} hint="Wholesale customers buy at wholesale prices">
          <option value="">None</option>{cats.data?.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
        </Select>
        <Input label="Phone" value={f.phone} onChange={set("phone")} />
        <Input label="Email" type="email" value={f.email} onChange={set("email")} error={errors.email} />
        <div className="sm:col-span-2"><Input label="Address" value={f.addressLine} onChange={set("addressLine")} /></div>
        <Input label="City" value={f.city} onChange={set("city")} />
        <Input label="State" value={f.state} onChange={set("state")} />
        <Input label="TIN" value={f.taxIdentificationNumber} onChange={set("taxIdentificationNumber")} />
        {customer && <Select label="Status" value={f.status} onChange={set("status")}><option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option></Select>}
        {can("customers.credit_manage") && <>
          <Input label="Credit limit (₦)" type="number" min="0" value={f.creditLimit} onChange={set("creditLimit")} hint="0 or blank means no limit" />
          <Input label="Payment terms (days)" type="number" min="0" max="365" value={f.paymentTermsDays} onChange={set("paymentTermsDays")} />
        </>}
        <Select label="Birthday: day" value={f.birthDay} onChange={set("birthDay")} hint="For birthday wishes on WhatsApp">
          <option value="0">Not set</option>{Array.from({ length: 31 }, (_, i) => <option key={i + 1} value={i + 1}>{i + 1}</option>)}
        </Select>
        <Select label="Birthday: month" value={f.birthMonth} onChange={set("birthMonth")}>
          <option value="0">Not set</option>{MONTHS.map((m, i) => <option key={m} value={i + 1}>{m}</option>)}
        </Select>
        <div className="sm:col-span-2"><Toggle checked={!quiet} onChange={(v) => setQuiet(!v)} label="Send birthday and seasonal greetings" description="Turn off for a customer who does not want them." /></div>
        <div className="sm:col-span-2"><Field label="Notes" htmlFor="cnotes"><textarea id="cnotes" className="input min-h-16" value={f.notes} onChange={set("notes")} /></Field></div>
      </div>
    </Dialog>
  );
}

// ------------------------------------------------------------------ suppliers

interface SupplierDetail extends Supplier {
  openItems: (OpenItem & { overdue: number })[];
  orders: { id: number; orderNo: string; orderDate: string; expectedDate: string | null; status: string; total: number }[];
  payments: { id: number; paymentNo: string; method: string; amount: number; paymentDate: string; reference: string | null; status: string }[];
}

export function Suppliers() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const [editing, setEditing] = useState<Supplier | "new" | null>(params.get("new") ? "new" : null);
  const term = useDebounced(q, 250);
  const openId = params.get("id") ? Number(params.get("id")) : null;
  const owingOnly = params.get("owing") === "1";
  const list = useQuery({ queryKey: ["suppliers", term, page], queryFn: () => get<Page<Supplier>>(`/api/suppliers?page=${page}&size=30&q=${encodeURIComponent(term)}`) });
  const items = (list.data?.items ?? []).filter((s) => !owingOnly || Number(s.balance) > 0);
  const owed = items.reduce((s, x) => s + Number(x.balance || 0), 0);
  return (
    <>
      <PageHeader title="Suppliers" description="Who you buy from, what you owe them and when it is due."
        actions={can("suppliers.manage") && <Button onClick={() => setEditing("new")}><Plus className="size-4" />Add supplier</Button>} />
      <div className="mb-6 grid gap-4 sm:grid-cols-3">
        <Stat label="Owed to suppliers" value={money(owed)} />
        <Stat label="Due within 7 days" value={money(items.reduce((s, x) => s + Number(x.dueSoon || 0), 0))} tone={items.some((x) => Number(x.dueSoon) > 0) ? "red" : undefined} />
        <Stat label="Open purchase orders" value={items.reduce((s, x) => s + Number(x.openOrders || 0), 0)} />
      </div>
      <Card>
        <div className="mb-4 flex flex-wrap gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, code, phone or email" />
          <label className="flex items-center gap-2 rounded-xl px-3 py-2 text-sm font-medium ring-1 ring-line"><input type="checkbox" checked={owingOnly} onChange={(e) => setParams(e.target.checked ? { owing: "1" } : {})} />Owed money</label>
        </div>
        {list.isLoading ? <Spinner /> : (
          <Table empty={items.length === 0 && <p className="py-10 text-center text-slate">No suppliers yet.</p>}
            head={<><Th>Supplier</Th><Th>Contact</Th><Th right>Terms</Th><Th right>Balance</Th><Th right>Due soon</Th><Th right>Open orders</Th><Th>Status</Th></>}>
            {items.map((s) => (
              <tr key={s.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => setParams({ id: String(s.id) })}>
                <td><p className="font-semibold text-navy">{s.name}</p><p className="text-xs text-slate">{s.code}{s.vatRegistered ? " · VAT registered" : ""}</p></td>
                <td className="text-slate">{s.phone ?? "—"}{s.contactPerson && <p className="text-xs">{s.contactPerson}</p>}</td>
                <td className="num text-right text-slate">{s.paymentTermsDays ?? 30} days</td>
                <td className="num text-right font-semibold">{money(s.balance)}</td>
                <td className={clsx("num text-right", Number(s.dueSoon) > 0 ? "font-semibold text-danger" : "text-slate")}>{Number(s.dueSoon) > 0 ? money(s.dueSoon) : "—"}</td>
                <td className="num text-right">{s.openOrders || "—"}</td>
                <td><Badge tone={statusTone(s.status)}>{titleCase(s.status)}</Badge></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      </Card>
      {openId && <SupplierView id={openId} onClose={() => setParams({})} onEdit={(s) => setEditing(s)} />}
      {editing && <SupplierForm supplier={editing === "new" ? null : editing} onClose={() => { setEditing(null); if (params.get("new")) setParams({}); }} />}
    </>
  );
}

function SupplierView({ id, onClose, onEdit }: { id: number; onClose: () => void; onEdit: (s: Supplier) => void }) {
  const can = useCan();
  const [pay, setPay] = useState(false);
  const s = useQuery({ queryKey: ["supplier", id], queryFn: () => get<SupplierDetail>(`/api/suppliers/${id}`) });
  const d = s.data;
  return (
    <Dialog open onClose={onClose} title={d?.name ?? "Supplier"} size="xl"
      footer={d && <>
        {can("suppliers.manage") && <Button variant="secondary" onClick={() => onEdit(d)}><Pencil className="size-4" />Edit</Button>}
        {can("purchases.create") && <Link to={`/app/purchasing?new=1&supplier=${d.id}`}><Button variant="secondary">New purchase order</Button></Link>}
        {can("supplier_payments.create") && <Button onClick={() => setPay(true)}><Send className="size-4" />Pay supplier</Button>}
      </>}>
      {!d ? <Spinner /> : (
        <div className="space-y-5">
          <div className="grid gap-3 sm:grid-cols-3">
            <Stat label="We owe" value={money(d.balance)} tone={Number(d.balance) > 0 ? "red" : undefined} />
            <Stat label="Payment terms" value={`${d.paymentTermsDays ?? 30} days`} />
            <Stat label="Bank" value={<span className="text-base">{d.bankName ?? "—"}</span>} hint={d.bankAccountNumber ? `${d.bankAccountName ?? ""} ${d.bankAccountNumber}` : undefined} />
          </div>
          <p className="text-sm text-slate"><span className="font-semibold text-navy">{d.code}</span> · {[d.contactPerson, d.phone, d.email].filter(Boolean).join(" · ")}<br />{[d.addressLine, d.city, d.state].filter(Boolean).join(", ")}</p>
          <div>
            <h3 className="mb-2 font-bold">Unpaid bills</h3>
            {d.openItems.length === 0 ? <p className="text-sm text-slate">Nothing outstanding.</p> : (
              <ul className="divide-y divide-line rounded-xl ring-1 ring-line text-sm">
                {d.openItems.map((o) => <li key={o.id} className="flex flex-wrap justify-between gap-2 px-4 py-2"><span className="font-medium">{o.docNumber}{o.side !== "CHARGE" && <Badge tone="green">Advance</Badge>}</span>
                  <span className={clsx(o.overdue ? "font-semibold text-danger" : "text-slate")}>Due {date(o.dueDate)}</span><span className="num font-semibold">{money(o.openAmount)}</span></li>)}
              </ul>
            )}
          </div>
          <div className="grid gap-5 lg:grid-cols-2">
            <div>
              <h3 className="mb-2 font-bold">Purchase orders</h3>
              <ul className="divide-y divide-line rounded-xl ring-1 ring-line text-sm">
                {d.orders.length === 0 && <li className="px-4 py-3 text-slate">None yet.</li>}
                {d.orders.map((o) => <li key={o.id} className="flex items-center justify-between gap-2 px-4 py-2"><Link to={`/app/purchasing/${o.id}`} className="font-medium text-navy hover:text-emerald-600">{o.orderNo}</Link><Badge tone={statusTone(o.status)}>{titleCase(o.status)}</Badge><span className="num font-semibold">{money(o.total)}</span></li>)}
              </ul>
            </div>
            <div>
              <h3 className="mb-2 font-bold">Payments</h3>
              <ul className="divide-y divide-line rounded-xl ring-1 ring-line text-sm">
                {d.payments.length === 0 && <li className="px-4 py-3 text-slate">None yet.</li>}
                {d.payments.map((p) => <li key={p.id} className="flex justify-between px-4 py-2"><span className="font-medium">{p.paymentNo}</span><span className="text-slate">{date(p.paymentDate)}</span><span className="num font-semibold">{money(p.amount)}</span></li>)}
              </ul>
            </div>
          </div>
        </div>
      )}
      {pay && d && <SupplierPayment supplier={d} onClose={() => setPay(false)} />}
    </Dialog>
  );
}

export function SupplierPayment({ supplier, onClose }: { supplier: Pick<Supplier, "id" | "name" | "balance">; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [amount, setAmount] = useState(Number(supplier.balance) > 0 ? String(supplier.balance) : "");
  const [method, setMethod] = useState("BANK_TRANSFER");
  const [account, setAccount] = useState("");
  const [reference, setReference] = useState("");
  const [day, setDay] = useState(today());
  const [key] = useState(newKey);
  const accounts = useMoneyAccounts();
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/suppliers/${supplier.id}/payments`, { idempotencyKey: key, body: { amount: Number(amount), method, moneyAccountId: account ? Number(account) : undefined, reference: reference || undefined, date: day } }),
    onSuccess: (r) => {
      ["supplier", "suppliers", "purchase-order", "purchase-orders", "dashboard", "alerts", "money-accounts"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `Payment ${r.number} recorded`, body: `${money(amount)} to ${supplier.name}` });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={`Pay ${supplier.name}`}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!(Number(amount) > 0)} onClick={() => save.mutate()}>Record payment</Button></>}>
      <div className="space-y-4">
        <p className="text-sm text-slate">Owed: <span className="num font-semibold text-navy">{money(supplier.balance)}</span>. The payment settles the oldest bills first; anything extra is kept as an advance.</p>
        <Input label="Amount (₦)" type="number" min="0" step="0.01" value={amount} onChange={(e) => setAmount(e.target.value)} autoFocus />
        <div className="grid grid-cols-2 gap-3">
          <Select label="Method" value={method} onChange={(e) => setMethod(e.target.value)}><option value="BANK_TRANSFER">Transfer</option><option value="CASH">Cash</option><option value="CHEQUE">Cheque</option></Select>
          <Input label="Date" type="date" value={day} max={today()} onChange={(e) => setDay(e.target.value)} />
        </div>
        <Select label="Paid from" value={account} onChange={(e) => setAccount(e.target.value)}>
          <option value="">Default for the method</option>{accounts.data?.map((a) => <option key={a.id} value={a.id}>{a.name}{a.balance != null ? ` (${money(a.balance)})` : ""}</option>)}
        </Select>
        <Input label="Reference" value={reference} onChange={(e) => setReference(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function SupplierForm({ supplier, onClose }: { supplier: Supplier | null; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [f, setF] = useState({
    name: supplier?.name ?? "", contactPerson: supplier?.contactPerson ?? "", email: supplier?.email ?? "", phone: supplier?.phone ?? "", addressLine: supplier?.addressLine ?? "",
    city: supplier?.city ?? "", state: supplier?.state ?? "", taxIdentificationNumber: supplier?.taxIdentificationNumber ?? "", vatRegistered: supplier?.vatRegistered ?? false,
    paymentTermsDays: String(supplier?.paymentTermsDays ?? 30), bankName: supplier?.bankName ?? "", bankAccountName: supplier?.bankAccountName ?? "", bankAccountNumber: supplier?.bankAccountNumber ?? "",
    status: supplier?.status ?? "ACTIVE", notes: supplier?.notes ?? "",
  });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, email: f.email || undefined, paymentTermsDays: Number(f.paymentTermsDays) || 0 };
      return supplier ? put<Supplier>(`/api/suppliers/${supplier.id}`, body) : post<Supplier>("/api/suppliers", body);
    },
    onSuccess: (s) => { qc.invalidateQueries({ queryKey: ["suppliers"] }); qc.invalidateQueries({ queryKey: ["supplier"] }); toast({ tone: "success", title: supplier ? "Supplier updated" : `Supplier ${s.code} added` }); onClose(); },
  });
  const errors = (save.error as { fields?: Record<string, string> } | null)?.fields ?? {};
  return (
    <Dialog open onClose={onClose} title={supplier ? `Edit ${supplier.name}` : "Add supplier"} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.name} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="grid gap-4 sm:grid-cols-2">
        {save.error && <div className="sm:col-span-2"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
        <div className="sm:col-span-2"><Input label="Supplier name" value={f.name} onChange={set("name")} error={errors.name} autoFocus /></div>
        <Input label="Contact person" value={f.contactPerson} onChange={set("contactPerson")} />
        <Input label="Phone" value={f.phone} onChange={set("phone")} />
        <Input label="Email" type="email" value={f.email} onChange={set("email")} error={errors.email} />
        <Input label="Payment terms (days)" type="number" min="0" max="365" value={f.paymentTermsDays} onChange={set("paymentTermsDays")} />
        <div className="sm:col-span-2"><Input label="Address" value={f.addressLine} onChange={set("addressLine")} /></div>
        <Input label="City" value={f.city} onChange={set("city")} />
        <Input label="State" value={f.state} onChange={set("state")} />
        <Input label="TIN" value={f.taxIdentificationNumber} onChange={set("taxIdentificationNumber")} />
        <div className="flex items-end pb-2"><Toggle checked={f.vatRegistered} onChange={(v) => setF((s) => ({ ...s, vatRegistered: v }))} label="Charges VAT" /></div>
        <Input label="Bank" value={f.bankName} onChange={set("bankName")} />
        <Input label="Account number" value={f.bankAccountNumber} onChange={set("bankAccountNumber")} />
        <div className="sm:col-span-2"><Input label="Account name" value={f.bankAccountName} onChange={set("bankAccountName")} /></div>
        {supplier && <Select label="Status" value={f.status} onChange={set("status")}><option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option></Select>}
        <div className="sm:col-span-2"><Field label="Notes" htmlFor="snotes"><textarea id="snotes" className="input min-h-16" value={f.notes} onChange={set("notes")} /></Field></div>
      </div>
    </Dialog>
  );
}
