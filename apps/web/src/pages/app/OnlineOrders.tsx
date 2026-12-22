import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { MessageCircle, Phone } from "lucide-react";
import { useEffect, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { PdfButtons } from "../../components/PdfButtons";
import { Pager, SearchBox, Table, Tabs, Th, useCan, useDebounced, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Spinner } from "../../components/ui";
import { apiFile, errorMessage, get, post, put } from "../../lib/api";
import { dateTime, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";

interface OrderRow { id: number; orderNo: string; customerName: string; customerPhone: string; status: string; total: number; items: number; createdAt: string; proofAt: string | null; shopName: string }
interface Order extends OrderRow {
  deliveryAddress: string | null; note: string | null; statusReason: string | null; bankName: string; accountName: string; accountNumber: string; proofFileId: number | null;
  saleId: number | null; invoiceNo: string | null; confirmedByName: string | null; confirmedAt: string | null; deliveredAt: string | null;
  lines: { productId: number; name: string; unitCode: string; quantity: number; unitPrice: number; amount: number }[];
}
export interface PaymentAccount { bankName?: string; accountName?: string; accountNumber?: string; instructions?: string | null }

const STATUS: Record<string, { label: string; tone: "gold" | "green" | "navy" | "red" | "slate" }> = {
  PAYMENT_SENT: { label: "Check payment", tone: "gold" }, AWAITING_PAYMENT: { label: "Not paid yet", tone: "slate" }, CONFIRMED: { label: "To deliver", tone: "navy" },
  DELIVERED: { label: "Delivered", tone: "green" }, CANCELLED: { label: "Cancelled", tone: "red" },
};
const badge = (s: string) => <Badge tone={STATUS[s]?.tone ?? "slate"}>{STATUS[s]?.label ?? s}</Badge>;

/** Orders customers placed from products in WhatsApp messages. */
export function OnlineOrders() {
  const [params, setParams] = useSearchParams();
  const [status, setStatus] = useState("");
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const open = Number(params.get("id")) || null;
  const list = useQuery({ queryKey: ["online-orders", status, term, page], queryFn: () => get<Page<OrderRow>>(`/api/online-orders?status=${status}&q=${encodeURIComponent(term)}&page=${page}&size=25`), refetchInterval: 60_000 });
  const items = list.data?.items ?? [];
  return (
    <>
      <PageHeader title="Online orders" description="Orders from products you sent on WhatsApp. Check that the money has reached your account, confirm, then call the customer to arrange delivery." />
      <Tabs value={status} onChange={(s) => { setStatus(s); setPage(0); }} tabs={[{ value: "", label: "All" }, ...Object.entries(STATUS).map(([value, s]) => ({ value, label: s.label }))]} />
      <Card>
        <div className="mb-4"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Order number, name or phone" /></div>
        {list.isLoading ? <Spinner /> : list.isError ? <Alert tone="error">{errorMessage(list.error)}</Alert> : (
          <Table empty={items.length === 0 && <p className="py-10 text-center text-slate">No orders here. Add products to a WhatsApp message to let customers order.</p>}
            head={<><Th>Order</Th><Th>Customer</Th><Th>Shop</Th><Th right>Total</Th><Th>Status</Th><Th /></>}>
            {items.map((o) => (
              <tr key={o.id} className="hover:bg-cloud/60">
                <td><p className="num font-semibold text-navy">{o.orderNo}</p><p className="text-xs text-slate">{dateTime(o.createdAt)}</p></td>
                <td><p className="font-medium text-navy">{o.customerName}</p><p className="num text-xs text-slate">+{o.customerPhone}</p></td>
                <td className="text-slate">{o.shopName}</td><td className="num text-right font-medium">{money(o.total)}</td><td>{badge(o.status)}</td>
                <td className="text-right"><Button size="sm" variant="secondary" onClick={() => setParams({ id: String(o.id) })}>Open</Button></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={25} total={list.data.total} onChange={setPage} />}
      </Card>
      {open && <OrderDialog key={open} id={open} onClose={() => setParams({})} />}
    </>
  );
}

function OrderDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const act = useCan()("sales.create");
  const q = useQuery({ queryKey: ["online-order", id], queryFn: () => get<Order>(`/api/online-orders/${id}`) });
  const proof = useQuery({ queryKey: ["online-order-proof", q.data?.proofFileId], queryFn: async () => (await apiFile("GET", `/api/online-orders/${id}/proof`)).blob, enabled: !!q.data?.proofFileId, staleTime: Infinity });
  const [picture, setPicture] = useState<string>();
  const [asking, setAsking] = useState<"reject-payment" | "cancel" | null>(null);
  const [reason, setReason] = useState("");
  useEffect(() => {
    if (!proof.data) return;
    const url = URL.createObjectURL(proof.data);
    setPicture(url);
    return () => URL.revokeObjectURL(url);
  }, [proof.data]);
  const move = useMutation({
    mutationFn: (what: "confirm" | "delivered" | "reject-payment" | "cancel") => post<Order>(`/api/online-orders/${id}/${what}`, what === "confirm" || what === "delivered" ? undefined : { reason }),
    onSuccess: (o) => {
      qc.setQueryData(["online-order", id], o);
      qc.invalidateQueries({ queryKey: ["online-orders"] });
      qc.invalidateQueries({ queryKey: ["products"] });
      setAsking(null);
      setReason("");
      toast({ tone: "success", title: `${o.orderNo}: ${STATUS[o.status]?.label}` });
    },
  });
  const o = q.data;
  const cancellable = o?.status === "AWAITING_PAYMENT" || o?.status === "PAYMENT_SENT";
  return (
    <Dialog open onClose={onClose} title={o ? `Order ${o.orderNo}` : "Order"} size="xl"
      footer={o && act && (asking ? <><Button variant="secondary" onClick={() => setAsking(null)}>Back</Button><Button variant={asking === "cancel" ? "danger" : "primary"} loading={move.isPending} disabled={reason.trim().length < 3} onClick={() => move.mutate(asking)}>{asking === "cancel" ? "Cancel the order" : "Ask for payment again"}</Button></> : <>
        {cancellable && <Button variant="ghost" onClick={() => setAsking("cancel")}>Cancel order</Button>}
        {o.status === "PAYMENT_SENT" && <><Button variant="secondary" onClick={() => setAsking("reject-payment")}>Payment not received</Button><Button loading={move.isPending} onClick={() => move.mutate("confirm")}>Money received, confirm order</Button></>}
        {o.status === "CONFIRMED" && <Button loading={move.isPending} onClick={() => move.mutate("delivered")}>Mark delivered</Button>}
      </>)}>
      {q.isLoading ? <Spinner /> : !o ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="space-y-5">
          {move.error && <Alert tone="error">{errorMessage(move.error)}</Alert>}
          {asking && <Input label={asking === "cancel" ? "Why is it cancelled? The customer sees this." : "What should the customer know? They see this and can upload again."} value={reason} maxLength={500} onChange={(e) => setReason(e.target.value)} autoFocus />}
          {o.status === "PAYMENT_SENT" && !asking && <Alert tone="warning" title="Check your bank account first">A screenshot can be faked. Confirm only when {money(o.total)} is in {o.bankName} {o.accountNumber}. Confirming records the sale and takes the goods out of stock.</Alert>}
          <div className="grid gap-6 lg:grid-cols-2">
            <div className="space-y-4">
              <div className="flex items-center justify-between"><div><p className="text-lg font-bold text-navy">{o.customerName}</p><p className="num text-slate">+{o.customerPhone}</p></div>{badge(o.status)}</div>
              <div className="flex flex-wrap gap-2">
                <a className="inline-flex items-center gap-1.5 rounded-xl px-3 py-2 text-sm font-semibold text-navy ring-1 ring-line hover:bg-cloud" href={`tel:+${o.customerPhone}`}><Phone className="size-4" aria-hidden />Call</a>
                <a className="inline-flex items-center gap-1.5 rounded-xl px-3 py-2 text-sm font-semibold text-navy ring-1 ring-line hover:bg-cloud" target="_blank" rel="noopener noreferrer"
                  href={`https://wa.me/${o.customerPhone}?text=${encodeURIComponent(`Hello ${o.customerName}, about your order ${o.orderNo}: `)}`}><MessageCircle className="size-4" aria-hidden />WhatsApp</a>
              </div>
              <p className="text-sm"><span className="text-slate">Deliver to: </span>{o.deliveryAddress ?? "to be agreed with the customer"}</p>
              {o.note && <p className="text-sm"><span className="text-slate">Note: </span>{o.note}</p>}
              {o.statusReason && <p className="text-sm"><span className="text-slate">Reason given: </span>{o.statusReason}</p>}
              <ul className="divide-y divide-line rounded-xl px-4 text-sm ring-1 ring-line">
                {o.lines.map((l) => <li key={l.productId} className="flex justify-between gap-3 py-2.5"><span><span className="font-semibold text-navy">{l.name}</span><span className="num block text-slate">{Number(l.quantity)} {l.unitCode} × {money(l.unitPrice)}</span></span><span className="num">{money(l.amount)}</span></li>)}
                <li className="num flex justify-between py-2.5 font-bold text-navy"><span>Total</span><span>{money(o.total)}</span></li>
              </ul>
              {o.saleId && <p className="text-sm">Sale <Link className="font-semibold text-navy underline" to={`/app/sales/${o.saleId}`}>{o.invoiceNo}</Link>, confirmed {dateTime(o.confirmedAt)}{o.confirmedByName && ` by ${o.confirmedByName}`}</p>}
              {o.status !== "AWAITING_PAYMENT" && <div className="flex flex-wrap gap-2"><PdfButtons printLabel="Customer's receipt" source={() => ({ method: "GET", path: `/api/online-orders/${id}/receipt`, filename: `receipt-${o.orderNo}.pdf` })} /></div>}
            </div>
            <div>
              <p className="mb-2 text-sm font-semibold text-navy">Payment receipt{o.proofAt && <span className="font-normal text-slate"> uploaded {dateTime(o.proofAt)}</span>}</p>
              {!o.proofFileId ? <p className="rounded-xl bg-cloud p-6 text-center text-sm text-slate">The customer has not uploaded one yet.</p> : proof.isError ? <Alert tone="error">{errorMessage(proof.error)}</Alert> : picture ? <img src={picture} alt="Payment receipt from the customer" className="max-h-[60vh] w-full rounded-xl object-contain ring-1 ring-line" /> : <Spinner />}
            </div>
          </div>
        </div>
      )}
    </Dialog>
  );
}

export function usePaymentAccount(enabled = true) {
  return useQuery({ queryKey: ["payment-account"], queryFn: () => get<PaymentAccount>("/api/online-orders/account"), enabled });
}

/** Settings: the account customers pay online orders into. Only the owner can change it. */
export function PaymentAccountSettings() {
  const account = usePaymentAccount();
  const { me } = useUserSession();
  return (
    <>
      <p className="mb-1 text-sm text-slate"><Link to="/app/settings" className="hover:text-navy">Settings</Link> › Online orders</p>
      <PageHeader title="Online orders" description="Where customers pay when they order a product you sent on WhatsApp." />
      {account.isLoading ? <Spinner /> : account.isError ? <Alert tone="error">{errorMessage(account.error)}</Alert> : <AccountForm account={account.data!} owner={!!me?.user.owner} />}
    </>
  );
}

function AccountForm({ account, owner }: { account: PaymentAccount; owner: boolean }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [f, setF] = useState({ bankName: account.bankName ?? "", accountName: account.accountName ?? "", accountNumber: account.accountNumber ?? "", instructions: account.instructions ?? "" });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  const save = useMutation({ mutationFn: () => put<PaymentAccount>("/api/online-orders/account", f), onSuccess: (a) => { qc.setQueryData(["payment-account"], a); toast({ tone: "success", title: "Payment account saved" }); } });
  return (
    <Card title="Payment account" description="Customers see this after they order. Their receipt carries the letterhead set under Document branding & print.">
      <form className="grid max-w-2xl gap-4 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        <Input label="Bank" required maxLength={120} disabled={!owner} value={f.bankName} onChange={set("bankName")} />
        <Input label="Account number" required maxLength={40} inputMode="numeric" disabled={!owner} value={f.accountNumber} onChange={set("accountNumber")} />
        <div className="sm:col-span-2"><Input label="Account name" required maxLength={160} disabled={!owner} value={f.accountName} onChange={set("accountName")} /></div>
        <div className="sm:col-span-2"><Input label="Payment instructions (optional)" maxLength={500} disabled={!owner} value={f.instructions} onChange={set("instructions")} /></div>
        <div className="space-y-3 sm:col-span-2">
          {!owner && <Alert tone="info">Only the business owner can change this account.</Alert>}
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          {owner && <Button type="submit" loading={save.isPending}>Save</Button>}
        </div>
      </form>
    </Card>
  );
}
