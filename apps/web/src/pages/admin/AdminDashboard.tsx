import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router-dom";
import { get } from "../../lib/api";
import { date, money } from "../../lib/format";
import { Alert, Badge, Card, Empty, PageHeader, Spinner, Stat, statusTone } from "../../components/ui";

interface Dashboard {
  tenants: { total: number; active: number; suspended: number; newLast30Days: number };
  subscriptions: { trialing: number; paying: number; pastDue: number; expired: number; cancelled: number; pendingPayment: number; lifetime: number };
  mrr: number;
  arr: number;
  churnedLast30Days: number;
  churnRatePercent: number;
  revenueLast30Days: { live: number; test: number };
  growth: { month: string; newTenants: number }[];
  recentPayments: Payment[];
  failedPayments: Payment[];
  upcomingRenewals: { tenantId: number; tenantName: string; planName: string; billingCycle: string; priceAmount: number; currentPeriodEnd: string; autoRenew: boolean; cardLast4?: string }[];
  recentTenants: { id: number; name: string; status: string; createdAt: string; subscriptionStatus: string; planName: string }[];
}
interface Payment {
  reference: string;
  amount: number;
  currency: string;
  status: string;
  testMode: boolean;
  failureReason?: string;
  createdAt: string;
  tenantId: number;
  tenantName: string;
}

const n = (v: unknown) => Number(v ?? 0);

export function AdminDashboard() {
  const q = useQuery({ queryKey: ["admin", "dashboard"], queryFn: () => get<Dashboard>("/api/platform/dashboard", "admin"), refetchInterval: 60_000 });
  if (q.isLoading) return <Spinner />;
  if (q.isError || !q.data) return <Alert tone="error">Could not load the dashboard.</Alert>;
  const d = q.data;
  const maxGrowth = Math.max(1, ...d.growth.map((g) => n(g.newTenants)));
  return (
    <>
      <PageHeader title="Platform overview" description="Subscriptions and revenue across every business on InventryPro." />
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <Stat label="Businesses" value={n(d.tenants.total)} hint={`${n(d.tenants.newLast30Days)} new in 30 days`} />
        <Stat label="Paying" value={n(d.subscriptions.paying) + n(d.subscriptions.pastDue)} hint={`${n(d.subscriptions.pastDue)} past due`} tone="green" />
        <Stat label="On free trial" value={n(d.subscriptions.trialing)} />
        <Stat label="Lifetime" value={n(d.subscriptions.lifetime)} hint="Never billed" />
        <Stat label="Monthly recurring revenue" value={money(d.mrr)} hint="Lifetime plans excluded" />
        <Stat label="Annual run rate" value={money(d.arr)} />
        <Stat label="Collected, 30 days" value={money(d.revenueLast30Days.live)} hint={n(d.revenueLast30Days.test) > 0 ? `${money(d.revenueLast30Days.test)} in test mode, not real money` : "Live payments only"} />
        <Stat label="Churn, 30 days" value={`${d.churnRatePercent}%`} hint={`${n(d.churnedLast30Days)} cancelled or expired`} tone={n(d.churnedLast30Days) > 0 ? "red" : undefined} />
      </div>

      <div className="mt-6 grid gap-6 lg:grid-cols-3">
        <Card title="New businesses by month" className="lg:col-span-2">
          {d.growth.length === 0 ? (
            <Empty title="No sign-ups yet" />
          ) : (
            <div className="flex h-48 items-end gap-2" role="img" aria-label="New businesses per month">
              {d.growth.map((g) => (
                <div key={g.month} className="flex flex-1 flex-col items-center gap-1">
                  <span className="num text-xs font-semibold text-navy">{n(g.newTenants)}</span>
                  <div className="w-full max-w-10 rounded-t-md bg-emerald" style={{ height: `${(n(g.newTenants) / maxGrowth) * 140 + 4}px` }} />
                  <span className="text-[11px] text-slate">{g.month.slice(2)}</span>
                </div>
              ))}
            </div>
          )}
        </Card>
        <Card title="Subscription status">
          <ul className="space-y-2.5 text-sm">
            {[
              ["Active", n(d.subscriptions.paying)],
              ["Trial", n(d.subscriptions.trialing)],
              ["Lifetime", n(d.subscriptions.lifetime)],
              ["Past due", n(d.subscriptions.pastDue)],
              ["Awaiting first payment", n(d.subscriptions.pendingPayment)],
              ["Expired", n(d.subscriptions.expired)],
              ["Cancelled", n(d.subscriptions.cancelled)],
              ["Suspended accounts", n(d.tenants.suspended)],
            ].map(([k, v]) => (
              <li key={k as string} className="flex justify-between">
                <span className="text-slate">{k}</span>
                <span className="num font-semibold text-navy">{v}</span>
              </li>
            ))}
          </ul>
        </Card>
      </div>

      <div className="mt-6 grid gap-6 lg:grid-cols-2">
        <Card title="Recent payments">
          <PaymentList items={d.recentPayments} empty="No payments yet." />
        </Card>
        <Card title="Failed payments">
          <PaymentList items={d.failedPayments} empty="No failed payments." />
        </Card>
        <Card title="Renewals in the next 14 days">
          {d.upcomingRenewals.length === 0 ? (
            <Empty title="Nothing due" />
          ) : (
            <ul className="divide-y divide-line text-sm">
              {d.upcomingRenewals.map((r) => (
                <li key={r.tenantId} className="flex items-center justify-between py-2.5">
                  <Link to={`/admin/tenants/${r.tenantId}`} className="font-medium text-navy hover:underline">
                    {r.tenantName}
                  </Link>
                  <span className="text-slate">
                    {r.planName} · {money(r.priceAmount)} · {date(r.currentPeriodEnd)}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </Card>
        <Card title="Newest businesses">
          <ul className="divide-y divide-line text-sm">
            {d.recentTenants.map((t) => (
              <li key={t.id} className="flex items-center justify-between py-2.5">
                <Link to={`/admin/tenants/${t.id}`} className="font-medium text-navy hover:underline">
                  {t.name}
                </Link>
                <span className="flex items-center gap-2 text-slate">
                  {t.planName} <Badge tone={statusTone(t.subscriptionStatus)}>{t.subscriptionStatus?.toLowerCase()}</Badge>
                </span>
              </li>
            ))}
          </ul>
        </Card>
      </div>
    </>
  );
}

function PaymentList({ items, empty }: { items: Payment[]; empty: string }) {
  if (items.length === 0) return <Empty title={empty} />;
  return (
    <ul className="divide-y divide-line text-sm">
      {items.map((p) => (
        <li key={p.reference} className="flex items-center justify-between gap-3 py-2.5">
          <div className="min-w-0">
            <Link to={`/admin/tenants/${p.tenantId}`} className="font-medium text-navy hover:underline">
              {p.tenantName}
            </Link>
            <p className="truncate text-xs text-slate">{p.failureReason ?? p.reference}</p>
          </div>
          <div className="flex shrink-0 items-center gap-2">
            {p.testMode && <Badge tone="gold">test</Badge>}
            <span className="num font-semibold">{money(p.amount, p.currency)}</span>
          </div>
        </li>
      ))}
    </ul>
  );
}
