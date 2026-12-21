import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router-dom";
import { ApiError, get } from "../../lib/api";
import { dateTime, money } from "../../lib/format";
import { Alert, Badge, Button, Card, Empty, PageHeader, Spinner, statusTone } from "../../components/ui";

interface PaymentRow {
  reference: string;
  provider: string;
  testMode: boolean;
  amount: number;
  currency: string;
  status: string;
  channel?: string;
  initiatedBy: string;
  failureReason?: string;
  createdAt: string;
  verifiedAt?: string;
  invoiceNo: string;
  purpose: string;
  tenantId: number;
  tenantName: string;
}
interface WebhookEvent {
  id: number;
  provider: string;
  eventType: string;
  reference?: string;
  status: string;
  error?: string;
  receivedAt: string;
}

export function Payments() {
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: ["admin", "payments", status, page],
    queryFn: () => get<{ items: PaymentRow[]; total: number; size: number }>(`/api/platform/payments?status=${status}&page=${page}`, "admin"),
  });
  const hooks = useQuery({ queryKey: ["admin", "webhooks"], queryFn: () => get<WebhookEvent[]>("/api/platform/webhook-events", "admin") });
  return (
    <>
      <PageHeader title="Payments" description="Every subscription payment attempt. A payment counts only after InventryPro has verified it with the payment provider." />
      <Card actions={
        <select className="input w-auto" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }} aria-label="Filter by status">
          <option value="">All</option><option value="SUCCESS">Successful</option><option value="INITIATED">Started</option>
          <option value="FAILED">Failed</option><option value="ABANDONED">Abandoned</option><option value="MISMATCH">Amount mismatch</option>
        </select>} title="Transactions">
        {list.isLoading ? <Spinner /> : list.isError ? <Alert tone="error">Could not load payments. {(list.error as ApiError).message}</Alert> : !list.data?.items.length ? <Empty title="No payments yet" /> : (
          <div className="overflow-x-auto">
            <table className="w-full min-w-[760px] text-sm">
              <thead><tr className="border-b border-line">
                <th className="table-head py-2">Business</th><th className="table-head py-2">Invoice</th><th className="table-head py-2">Amount</th>
                <th className="table-head py-2">Status</th><th className="table-head py-2">Provider</th><th className="table-head py-2">Started</th>
              </tr></thead>
              <tbody className="divide-y divide-line">
                {list.data.items.map((p) => (
                  <tr key={p.reference}>
                    <td className="py-2.5"><Link className="font-medium text-navy hover:underline" to={`/admin/tenants/${p.tenantId}`}>{p.tenantName}</Link>
                      <p className="text-xs text-slate">{p.reference}</p></td>
                    <td className="py-2.5">{p.invoiceNo}<p className="text-xs text-slate">{p.purpose.toLowerCase()}</p></td>
                    <td className="num py-2.5 font-semibold">{money(p.amount, p.currency)}</td>
                    <td className="py-2.5"><Badge tone={statusTone(p.status)}>{p.status.toLowerCase()}</Badge>{p.failureReason && <p className="mt-1 max-w-56 text-xs text-slate">{p.failureReason}</p>}</td>
                    <td className="py-2.5">{p.provider.toLowerCase()} {p.testMode && <Badge tone="gold">test</Badge>}</td>
                    <td className="py-2.5 text-slate">{dateTime(p.createdAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        )}
        {list.data && list.data.total > list.data.size && (
          <div className="mt-4 flex justify-end gap-2">
            <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</Button>
            <Button variant="secondary" size="sm" disabled={(page + 1) * list.data.size >= list.data.total} onClick={() => setPage(page + 1)}>Next</Button>
          </div>
        )}
      </Card>
      <Card className="mt-6" title="Webhook deliveries" description="Notifications received from the payment provider. Each is verified with the provider before it changes anything.">
        {!hooks.data?.length ? <Empty title="No webhooks received yet" /> : (
          <ul className="divide-y divide-line text-sm">
            {hooks.data.map((h) => (
              <li key={h.id} className="flex flex-wrap items-center justify-between gap-2 py-2.5">
                <span><span className="font-medium text-navy">{h.eventType}</span> <span className="text-slate">{h.reference}</span>{h.error && <span className="text-danger"> · {h.error}</span>}</span>
                <span className="flex items-center gap-2 text-slate"><Badge tone={statusTone(h.status)}>{h.status.toLowerCase()}</Badge>{dateTime(h.receivedAt)}</span>
              </li>
            ))}
          </ul>
        )}
      </Card>
    </>
  );
}
