import { useQuery } from "@tanstack/react-query";
import { Fragment, useState, type ReactNode } from "react";
import { Pager, SearchBox, Table, Th, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, Spinner, Stat, statusTone } from "../../components/ui";
import { type ApiError, get } from "../../lib/api";
import { date, dateTime, money, titleCase } from "../../lib/format";
import type { Page } from "../../lib/types";

export type Section = "sales" | "orders" | "customers" | "staff" | "stock" | "stock-outs" | "warehouses" | "movements" | "transfers" | "purchases" | "payments" | "expenses" | "suppliers" | "messages" | "audit";
export type RecordTab = "overview" | Section;
type Rec = Record<string, unknown> & { id: number | string };

export const RECORD_TABS: { value: RecordTab; label: string }[] = [
  { value: "overview", label: "Overview" }, { value: "sales", label: "Sales" }, { value: "orders", label: "Online orders" }, { value: "customers", label: "Customers" }, { value: "staff", label: "Staff" },
  { value: "stock", label: "Stock" }, { value: "stock-outs", label: "Stock-outs" }, { value: "warehouses", label: "Shops and warehouses" }, { value: "movements", label: "Stock movements" },
  { value: "transfers", label: "Transfers" }, { value: "purchases", label: "Purchases" }, { value: "payments", label: "Payments" }, { value: "expenses", label: "Expenses" },
  { value: "suppliers", label: "Suppliers" }, { value: "messages", label: "Messages" }, { value: "audit", label: "Audit trail" },
];

const text = (v: unknown) => (v === null || v === undefined || v === "" ? "—" : String(v));
const count = (v: unknown) => Number(v ?? 0).toLocaleString("en-NG");
const percent = (v: unknown) => (v === null || v === undefined ? "—" : `${Number(v)}%`);
const two = (main: unknown, small: unknown) => <><p className="font-semibold text-navy">{text(main)}</p>{small ? <p className="text-xs text-slate">{String(small)}</p> : null}</>;
const status = (v: unknown) => <Badge tone={statusTone(String(v ?? ""))}>{titleCase(String(v ?? ""))}</Badge>;
const profit = (v: unknown) => <span className={Number(v) < 0 ? "text-danger" : ""}>{money(v)}</span>;

interface Column { head: string; right?: boolean; cell: (r: Rec) => ReactNode }
const col = (head: string, cell: (r: Rec) => ReactNode, right = false): Column => ({ head, cell, right });

/** Sections whose rows have a date, so a period can be chosen. */
const DATED: Section[] = ["sales", "orders", "movements", "transfers", "purchases", "payments", "expenses", "messages", "audit"];

const COLUMNS: Record<Section, Column[]> = {
  sales: [
    col("Sale", (r) => two(r.invoiceNo ?? r.receiptNo, `${date(r.saleDate)} · ${titleCase(String(r.channel ?? ""))}`)), col("Customer", (r) => text(r.customerName ?? "Walk-in")),
    col("Branch", (r) => two(r.branchName, r.soldBy)), col("Total", (r) => money(r.total), true), col("Profit", (r) => profit(r.grossProfit), true),
    col("On credit", (r) => money(r.creditAmount), true), col("Status", (r) => status(r.status)),
  ],
  orders: [
    col("Order", (r) => two(r.orderNo, dateTime(r.createdAt))), col("Customer", (r) => two(r.customerName, `+${text(r.customerPhone)}`)), col("Deliver to", (r) => text(r.deliveryAddress)), col("Shop", (r) => text(r.location)),
    col("Total", (r) => money(r.total), true), col("Payment receipt", (r) => dateTime(r.proofAt)), col("Sale", (r) => text(r.invoiceNo)), col("Status", (r) => <>{status(r.status)}{r.statusReason ? <p className="mt-1 text-xs text-slate">{String(r.statusReason)}</p> : null}</>),
  ],
  customers: [
    col("Customer", (r) => two(r.name, r.code)), col("Contact", (r) => two(r.phone, r.email)), col("Address", (r) => [r.addressLine, r.city, r.state].filter(Boolean).join(", ") || "—"),
    col("Purchases", (r) => count(r.purchases), true), col("Spent", (r) => money(r.spent), true), col("Owes", (r) => money(r.balance), true),
    col("Last purchase", (r) => date(r.lastPurchase)), col("Status", (r) => status(r.status)),
  ],
  staff: [
    col("Name", (r) => <>{two(r.fullName, r.roles)}{r.owner ? <Badge tone="navy">owner</Badge> : null}</>), col("Contact", (r) => two(r.phone, r.email)), col("Branches", (r) => text(r.branches)),
    col("Sales made", (r) => two(money(r.salesTotal), `${count(r.salesCount)} sales`), true), col("Last sign-in", (r) => (r.canSignIn ? dateTime(r.lastLoginAt) : "No sign-in")), col("Status", (r) => status(r.status)),
  ],
  stock: stockColumns(), "stock-outs": stockColumns(),
  warehouses: [
    col("Location", (r) => two(r.name, r.code)), col("Kind", (r) => titleCase(String(r.kind))), col("Branch", (r) => text(r.branchName)), col("Products held", (r) => count(r.products), true),
    col("Units", (r) => count(r.units), true), col("Stock value", (r) => money(r.value), true), col("Status", (r) => status(r.status)),
  ],
  movements: [
    col("When", (r) => dateTime(r.createdAt)), col("Product", (r) => two(r.productName, r.location)), col("Type", (r) => titleCase(String(r.movementType))), col("Quantity", (r) => count(r.quantity), true),
    col("Left after", (r) => count(r.balanceQuantity), true), col("Value", (r) => money(r.value), true), col("Document", (r) => two(r.sourceNumber, r.notes)), col("By", (r) => text(r.madeBy)),
  ],
  transfers: [
    col("Transfer", (r) => two(r.transferNo, dateTime(r.createdAt))), col("From", (r) => text(r.fromName)), col("To", (r) => text(r.toName)), col("Value", (r) => money(r.totalValue), true),
    col("Short", (r) => money(r.shortageValue), true), col("Received", (r) => dateTime(r.receivedAt)), col("Status", (r) => status(r.status)),
  ],
  purchases: [col("Order", (r) => two(r.orderNo, date(r.orderDate))), col("Supplier", (r) => text(r.supplierName)), col("Branch", (r) => text(r.branchName)), col("Total", (r) => money(r.total), true), col("Status", (r) => status(r.status))],
  payments: [
    col("Payment", (r) => two(r.paymentNo, date(r.paymentDate))), col("Customer or supplier", (r) => text(r.partyName)), col("Direction", (r) => titleCase(String(r.direction))), col("Method", (r) => titleCase(String(r.method))),
    col("Amount", (r) => money(r.amount), true), col("By", (r) => text(r.madeBy)), col("Status", (r) => status(r.status)),
  ],
  expenses: [
    col("Expense", (r) => two(r.expenseNo, date(r.expenseDate))), col("Description", (r) => two(r.description, r.payee)), col("Account", (r) => text(r.accountName)), col("Branch", (r) => text(r.branchName)),
    col("Total", (r) => money(r.total), true), col("Status", (r) => status(r.status)),
  ],
  suppliers: [col("Supplier", (r) => two(r.name, r.code)), col("Contact", (r) => two(r.phone, r.email)), col("City", (r) => [r.city, r.state].filter(Boolean).join(", ") || "—"), col("Owed to them", (r) => money(r.balance), true), col("Status", (r) => status(r.status))],
  messages: [
    col("To", (r) => two(r.recipientName, r.phone)), col("Message", (r) => <p className="max-w-md whitespace-pre-line break-words">{text(r.body)}</p>), col("Campaign", (r) => text(r.campaignName)),
    col("Sent by", (r) => two(r.sentBy, dateTime(r.sentAt ?? r.createdAt))), col("Status", (r) => <>{status(r.status)}{r.error ? <p className="mt-1 text-xs text-danger">{String(r.error)}</p> : null}</>),
  ],
  audit: [
    col("When", (r) => dateTime(r.createdAt)), col("Who", (r) => two(r.actorName, titleCase(String(r.actorType ?? "")))), col("What", (r) => two(r.summary, titleCase(String(r.action)))),
    col("Branch", (r) => text(r.branchName)), col("IP address", (r) => text(r.ipAddress)),
  ],
};

function stockColumns(): Column[] {
  return [
    col("Product", (r) => two(r.name, r.sku)), col("Where", (r) => two(r.location, `${titleCase(String(r.kind))} · ${text(r.branchName)}`)), col("On hand", (r) => `${count(r.quantity)} ${text(r.unitCode)}`, true),
    col("Reserved", (r) => count(r.reserved), true), col("Re-order at", (r) => count(r.reorderLevel), true), col("Value", (r) => money(r.value), true), col("Price", (r) => money(r.sellingPrice), true),
    col("Level", (r) => <Badge tone={r.stockStatus === "OUT" ? "red" : r.stockStatus === "LOW" ? "gold" : "green"}>{r.stockStatus === "OUT" ? "Out of stock" : r.stockStatus === "LOW" ? "Low" : "In stock"}</Badge>),
  ];
}

const SIZE = 25;

export function TenantRecords({ tenantId, section }: { tenantId: number; section: Section }) {
  const [q, setQ] = useState("");
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<Rec | null>(null);
  const term = useDebounced(q, 250);
  const list = useQuery({
    queryKey: ["admin", "tenant", String(tenantId), section, term, from, to, page],
    queryFn: () => get<Page<Rec>>(`/api/platform/tenants/${tenantId}/data/${section}?q=${encodeURIComponent(term)}&page=${page}&size=${SIZE}${from && `&from=${from}`}${to && `&to=${to}`}`, "admin"),
  });
  const columns = COLUMNS[section];
  const opens = section === "sales" || section === "audit";
  const items = list.data?.items ?? [];
  return (
    <Card>
      <div className="mb-4 flex flex-wrap items-end gap-2">
        <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search" />
        {DATED.includes(section) && <>
          <label className="text-xs font-semibold text-slate">From<input type="date" className="input w-auto py-2" value={from} max={to || undefined} onChange={(e) => { setFrom(e.target.value); setPage(0); }} /></label>
          <label className="text-xs font-semibold text-slate">To<input type="date" className="input w-auto py-2" value={to} min={from || undefined} onChange={(e) => { setTo(e.target.value); setPage(0); }} /></label>
        </>}
        {list.data && <p className="ml-auto text-sm text-slate">{count(list.data.total)} in all</p>}
      </div>
      {list.isLoading ? <Spinner /> : list.isError ? <Alert tone="error">{(list.error as ApiError).message}</Alert> : (
        <Table empty={items.length === 0 && <p className="py-10 text-center text-slate">Nothing here{term || from || to ? " for this search" : " yet"}.</p>}
          head={<>{columns.map((c) => <Th key={c.head} right={c.right}>{c.head}</Th>)}{opens && <Th />}</>}>
          {items.map((r) => (
            <tr key={r.id} className="align-top hover:bg-cloud/60">
              {columns.map((c) => <td key={c.head} className={c.right ? "num text-right" : undefined}>{c.cell(r)}</td>)}
              {opens && <td className="text-right"><Button size="sm" variant="secondary" onClick={() => setOpen(r)}>Details</Button></td>}
            </tr>
          ))}
        </Table>
      )}
      {list.data && <Pager page={page} size={SIZE} total={list.data.total} onChange={setPage} />}
      {open && section === "sales" && <SaleDialog tenantId={tenantId} saleId={open.id} onClose={() => setOpen(null)} />}
      {open && section === "audit" && <AuditDialog entry={open} onClose={() => setOpen(null)} />}
    </Card>
  );
}

function Facts({ items }: { items: [string, ReactNode][] }) {
  return <dl className="grid grid-cols-[auto_1fr] gap-x-4 gap-y-2 text-sm">{items.map(([k, v]) => <Fragment key={k}><dt className="text-slate">{k}</dt><dd className="break-words text-right font-medium text-navy">{v}</dd></Fragment>)}</dl>;
}

function SaleDialog({ tenantId, saleId, onClose }: { tenantId: number; saleId: number | string; onClose: () => void }) {
  const q = useQuery({ queryKey: ["admin", "tenant", String(tenantId), "sale", saleId], queryFn: () => get<{ sale: Rec; lines: Rec[] }>(`/api/platform/tenants/${tenantId}/sales/${saleId}`, "admin") });
  const s = q.data?.sale;
  return (
    <Dialog open onClose={onClose} title={s ? `Sale ${text(s.invoiceNo ?? s.receiptNo)}` : "Sale"} size="xl">
      {q.isLoading ? <Spinner /> : !s ? <Alert tone="error">{(q.error as ApiError)?.message}</Alert> : (
        <div className="space-y-6">
          <div className="grid gap-6 sm:grid-cols-2">
            <Facts items={[["Date", date(s.saleDate)], ["Status", status(s.status)], ["Customer", text(s.customerName ?? "Walk-in")], ["Phone", text(s.customerPhone)], ["Branch", text(s.branchName)], ["Sold by", text(s.soldBy)]]} />
            <Facts items={[["Subtotal", money(s.subtotal)], ["Discount", money(s.discountTotal)], ["VAT", money(s.taxTotal)], ["Total", money(s.total)], ["Paid at sale", money(s.paidAtSale)], ["On credit", money(s.creditAmount)], ["Cost of goods", money(s.costTotal)], ["Profit", profit(s.grossProfit)]]} />
          </div>
          {!!s.cancelReason && <Alert tone="warning" title={`Cancelled ${dateTime(s.cancelledAt)}`}>{String(s.cancelReason)}</Alert>}
          <div className="px-5 sm:px-6"><Table head={<><Th>Product</Th><Th right>Quantity</Th><Th right>Price</Th><Th right>Discount</Th><Th right>Total</Th><Th right>Cost</Th></>}>
            {q.data!.lines.map((l) => (
              <tr key={l.id}><td>{two(l.productName, l.sku)}</td><td className="num text-right">{count(l.quantity)} {text(l.unitCode)}</td><td className="num text-right">{money(l.unitPrice)}</td>
                <td className="num text-right">{money(l.discountAmount)}</td><td className="num text-right">{money(l.grossAmount)}</td><td className="num text-right">{money(l.costAmount)}</td></tr>
            ))}
          </Table></div>
          {!!s.notes && <p className="text-sm text-slate">{String(s.notes)}</p>}
        </div>
      )}
    </Dialog>
  );
}

function AuditDialog({ entry: e, onClose }: { entry: Rec; onClose: () => void }) {
  let details = e.details;
  if (typeof details === "string") try { details = JSON.parse(details); } catch { /* shown as it is */ }
  return (
    <Dialog open onClose={onClose} title={titleCase(String(e.action))} wide>
      <div className="space-y-4">
        <p className="font-medium text-navy">{text(e.summary)}</p>
        <Facts items={[["When", dateTime(e.createdAt)], ["Who", `${text(e.actorName)} (${titleCase(String(e.actorType ?? ""))})`], ["Record", e.entityType ? `${titleCase(String(e.entityType))} ${text(e.entityId)}` : "—"], ["Branch", text(e.branchName)], ["IP address", text(e.ipAddress)], ["Device", text(e.userAgent)]]} />
        {!!details && <pre className="num overflow-x-auto whitespace-pre-wrap break-words rounded-xl bg-cloud p-4 text-xs">{typeof details === "string" ? details : JSON.stringify(details, null, 2)}</pre>}
      </div>
    </Dialog>
  );
}

interface Insights {
  from: string; to: string;
  counts: Record<string, number>; sales: Record<string, number>; profitAndLoss: Record<string, number>; balances: Record<string, number>; stock: Record<string, number>;
  whatsapp: Record<string, number | null>; email: Record<string, number | null>; branches: Rec[]; topProducts: Rec[];
}

export function TenantOverview({ tenantId, onOpen }: { tenantId: number; onOpen: (t: RecordTab) => void }) {
  const [from, setFrom] = useState("");
  const [to, setTo] = useState("");
  const q = useQuery({ queryKey: ["admin", "tenant", String(tenantId), "insights", from, to], queryFn: () => get<Insights>(`/api/platform/tenants/${tenantId}/insights?${from && `from=${from}&`}${to && `to=${to}`}`, "admin") });
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{(q.error as ApiError).message}</Alert>;
  const d = q.data, pl = d.profitAndLoss, loss = Number(pl.netProfit) < 0;
  const counts: [string, unknown, RecordTab][] = [["Customers", d.counts.customers, "customers"], ["Sign-in users", d.counts.users, "staff"], ["Employees", d.counts.employees, "staff"], ["Suppliers", d.counts.suppliers, "suppliers"],
    ["Products", d.counts.products, "stock"], ["Branches", d.counts.branches, "warehouses"], ["Warehouses", d.counts.warehouses, "warehouses"], ["Audit entries", d.counts.auditEntries, "audit"]];
  return (
    <div className="space-y-6">
      <div className="flex flex-wrap items-end gap-3">
        <div className="w-44"><Input label="From" type="date" value={from || d.from} max={to || d.to} onChange={(e) => setFrom(e.target.value)} /></div>
        <div className="w-44"><Input label="To" type="date" value={to || d.to} min={from || d.from} onChange={(e) => setTo(e.target.value)} /></div>
        <p className="pb-3 text-sm text-slate">Sales, profit and messages are for these dates. Stock and balances are as of now.</p>
      </div>
      <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Stat label="Sales" value={money(d.sales.total)} hint={`${count(d.sales.count)} completed · ${count(d.sales.cancelledCount)} cancelled (${money(d.sales.cancelledTotal)})`} />
        <Stat label="Gross profit on sales" value={money(d.sales.grossProfit)} hint={`${money(d.sales.discounts)} given in discounts`} tone={Number(d.sales.grossProfit) < 0 ? "red" : "green"} />
        <Stat label={loss ? "Net loss" : "Net profit"} value={money(Math.abs(Number(pl.netProfit)))} hint="After all costs and expenses" tone={loss ? "red" : "green"} />
        <Stat label="Stock value" value={money(d.stock.value)} hint={`${count(d.stock.outOfStock)} out of stock · ${count(d.stock.lowStock)} low`} />
      </div>
      <div className="grid gap-6 lg:grid-cols-3">
        <Card title="Profit and loss"><Facts items={[["Revenue", money(pl.revenue)], ["Cost of sales", money(pl.costOfSales)], ["Expenses", money(pl.expenses)], ["of which stock losses", money(pl.stockLosses)], [loss ? "Net loss" : "Net profit", profit(pl.netProfit)], ["Till shortages", money(pl.tillShortages)]]} /></Card>
        <Card title="WhatsApp messages" actions={<Button size="sm" variant="ghost" onClick={() => onOpen("messages")}>See all</Button>}>
          <Facts items={[["Sent", count(d.whatsapp.sent)], ["Opened in WhatsApp to send", count(d.whatsapp.opened)], ["Failed", count(d.whatsapp.failed)], ["Skipped", count(d.whatsapp.skipped)], ["Waiting", count(d.whatsapp.waiting)], ["Send rate", percent(d.whatsapp.sendRate)], ["Fail rate", percent(d.whatsapp.failRate)], ["Bulk campaigns", count(d.whatsapp.campaigns)]]} />
        </Card>
        <Card title="Emails"><Facts items={[["Sent", count(d.email.sent)], ["Failed", count(d.email.failed)], ["Waiting", count(d.email.waiting)], ["Send rate", percent(d.email.sendRate)], ["Fail rate", percent(d.email.failRate)]]} /></Card>
        <Card title="What they have">
          <ul className="space-y-2 text-sm">{counts.map(([k, v, t]) => <li key={k} className="flex justify-between"><button className="text-slate underline-offset-2 hover:text-navy hover:underline" onClick={() => onOpen(t)}>{k}</button><span className="num font-medium text-navy">{count(v)}</span></li>)}</ul>
        </Card>
        <Card title="Money owed"><Facts items={[["Customers owe them", money(d.balances.owedByCustomers)], ["They owe suppliers", money(d.balances.owedToSuppliers)], ["Sold on credit in period", money(d.sales.onCredit)]]} /></Card>
        <Card title="Stock" actions={<Button size="sm" variant="ghost" onClick={() => onOpen("stock-outs")}>See stock-outs</Button>}><Facts items={[["In shops", money(Number(d.stock.value) - Number(d.stock.warehouseValue))], ["In warehouses", money(d.stock.warehouseValue)], ["Out of stock", count(d.stock.outOfStock)], ["Running low", count(d.stock.lowStock)]]} /></Card>
      </div>
      <div className="grid gap-6 lg:grid-cols-2">
        <Card title="Branches"><Table head={<><Th>Branch</Th><Th right>Sales</Th><Th right>Total</Th><Th right>Profit</Th></>}>
          {d.branches.map((b) => <tr key={b.id}><td>{two(b.name, b.city)}</td><td className="num text-right">{count(b.salesCount)}</td><td className="num text-right">{money(b.salesTotal)}</td><td className="num text-right">{profit(b.grossProfit)}</td></tr>)}
        </Table></Card>
        <Card title="Best-selling products"><Table empty={d.topProducts.length === 0 && <p className="py-8 text-center text-slate">No sales in these dates.</p>} head={<><Th>Product</Th><Th right>Sold</Th><Th right>Sales before VAT</Th><Th right>Profit</Th></>}>
          {d.topProducts.map((p) => <tr key={p.id}><td className="font-semibold text-navy">{text(p.name)}</td><td className="num text-right">{count(p.quantity)}</td><td className="num text-right">{money(p.netSales)}</td><td className="num text-right">{profit(p.grossProfit)}</td></tr>)}
        </Table></Card>
      </div>
    </div>
  );
}
