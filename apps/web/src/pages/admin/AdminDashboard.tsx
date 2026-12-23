import { useQuery } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router-dom";
import { Tabs } from "../../components/kit";
import { PRODUCT_NAME, type Product } from "./shared";
import { get } from "../../lib/api";
import { date, dateTime, money } from "../../lib/format";
import { Alert, Badge, Card, Empty, PageHeader, Spinner, Stat, statusTone } from "../../components/ui";

interface Dashboard {
  tenants: { total: number; active: number; suspended: number; newLast30Days: number };
  subscriptions: { trialing: number; paying: number; pastDue: number; expired: number; cancelled: number; pendingPayment: number; lifetime: number };
  products: ProductRow[];
  recentActivity: { id: number; actorName: string; summary: string; createdAt: string; tenantId: number | null; tenantName: string | null; product: Product | null }[];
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
interface ProductRow { product: Product; total: number; active: number; suspended: number; deactivated: number; trialing: number; subscribed: number; expired: number; pendingActivation: number; users: number; activeUsers: number; mrr: number }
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
  const [params, setParams] = useSearchParams();
  const q = useQuery({ queryKey: ["admin", "dashboard"], queryFn: () => get<Dashboard>("/api/platform/dashboard", "admin"), refetchInterval: 60_000 });
  if (q.isLoading) return <Spinner />;
  if (q.isError || !q.data) return <Alert tone="error">Could not load the dashboard.</Alert>;
  const d = q.data;
  const product = (params.get("product") as Product | null) || "";
  const chosen = d.products.filter((p) => !product || p.product === product);
  const sum = (k: keyof ProductRow) => chosen.reduce((a, p) => a + n(p[k]), 0);
  const of = (p: Product) => d.products.find((x) => x.product === p);
  const statuses: [string, number, string][] = [["Active", sum("subscribed"), "ACTIVE"], ["Trial", sum("trialing"), "TRIALING"], ["Expired", sum("expired"), "EXPIRED"], ["Suspended", sum("suspended"), "SUSPENDED"], ["Waiting for activation", sum("pendingActivation"), "PENDING_PAYMENT"], ["Deactivated", sum("deactivated"), "CLOSED"]];
  const activity = d.recentActivity.filter((a) => !product || a.product === product);
  const biggest = Math.max(1, ...d.products.map((p) => n(p.total)));
  const maxGrowth = Math.max(1, ...d.growth.map((g) => n(g.newTenants)));
  return (
    <>
      <PageHeader title="Platform overview" description="Business OS and Hospital OS together. Demo accounts are left out." />
      <Tabs value={product || "ALL"} onChange={(v) => setParams(v === "ALL" ? {} : { product: v }, { replace: true })} tabs={[{ value: "ALL", label: "All products" }, { value: "BUSINESS", label: "Business OS" }, { value: "HOSPITAL", label: "Hospital OS" }]} />
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <Stat label={product ? (product === "HOSPITAL" ? "Hospitals" : "Businesses") : "Organisations"} value={sum("total")} hint={product ? `${sum("active")} open` : `${n(of("BUSINESS")?.total)} businesses, ${n(of("HOSPITAL")?.total)} hospitals`} />
        <Stat label="Active subscriptions" value={sum("subscribed")} hint={product ? undefined : `${n(of("BUSINESS")?.subscribed)} businesses, ${n(of("HOSPITAL")?.subscribed)} hospitals`} tone="green" />
        <Stat label="Users" value={sum("users")} hint={`${sum("activeUsers")} signed in within 30 days`} />
        <Stat label="Monthly recurring revenue" value={money(sum("mrr"))} hint="Lifetime plans excluded" />
      </div>
      <div className="mt-6 grid gap-6 lg:grid-cols-3">
        <Card title="By status" description="Choose one to see who.">
          <ul className="flex flex-col divide-y divide-line text-sm">{statuses.map(([label, count, status]) => <li key={status}><Link className="flex justify-between gap-3 py-2.5 hover:text-emerald-600" to={`/admin/tenants?status=${status}${product && `&product=${product}`}`}><span>{label}</span><span className="num font-semibold text-navy">{count}</span></Link></li>)}</ul>
        </Card>
        <Card title="Organisations by product">
          <ul className="flex flex-col gap-5">{(["BUSINESS", "HOSPITAL"] as const).map((p) => { const r = of(p); return <li key={p}><div className="mb-1.5 flex justify-between text-sm"><Link className="font-semibold text-navy hover:underline" to={p === "HOSPITAL" ? "/admin/hospitals" : "/admin/businesses"}>{PRODUCT_NAME[p]}</Link><span className="num font-semibold">{n(r?.total)}</span></div><div className="h-3 rounded-r-sm bg-cloud" title={`${n(r?.total)} organisations`}><div className={`h-3 rounded-r ${p === "HOSPITAL" ? "bg-[#00909a]" : "bg-navy"}`} style={{ width: `${(n(r?.total) / biggest) * 100}%` }} /></div><p className="mt-1 text-xs text-slate">{n(r?.subscribed)} subscribed, {n(r?.trialing)} on trial, {money(r?.mrr ?? 0)} a month</p></li>; })}</ul>
        </Card>
        <Card title="Recent activity" actions={<Link to="/admin/audit" className="text-sm font-semibold text-emerald-600 hover:underline">All</Link>}>
          {activity.length === 0 ? <Empty title="Nothing recorded lately" /> : <ul className="divide-y divide-line text-sm">{activity.slice(0, 6).map((a) => <li key={a.id} className="py-2"><p className="line-clamp-2 text-charcoal">{a.summary}</p><p className="text-xs text-slate">{a.actorName}, {dateTime(a.createdAt)}</p></li>)}</ul>}
        </Card>
      </div>
      {!product && <><h2 className="mb-4 mt-10 text-xl font-bold">Revenue and growth</h2>
      <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
        <Stat label="New in 30 days" value={n(d.tenants.newLast30Days)} />
        <Stat label="Paying" value={n(d.subscriptions.paying) + n(d.subscriptions.pastDue)} hint={`${n(d.subscriptions.pastDue)} past due`} tone="green" />
        <Stat label="Lifetime" value={n(d.subscriptions.lifetime)} hint="Never billed" />
        <Stat label="Annual run rate" value={money(d.arr)} />
        <Stat label="Collected, 30 days" value={money(d.revenueLast30Days.live)} hint={n(d.revenueLast30Days.test) > 0 ? `${money(d.revenueLast30Days.test)} in test mode, not real money` : "Live payments only"} />
        <Stat label="Churn, 30 days" value={`${d.churnRatePercent}%`} hint={`${n(d.churnedLast30Days)} cancelled or expired`} tone={n(d.churnedLast30Days) > 0 ? "red" : undefined} />
      </div>

      <div className="mt-6 grid gap-6 lg:grid-cols-3">
        <Card title="New organisations by month" className="lg:col-span-2">
          {d.growth.length === 0 ? (
            <Empty title="No sign-ups yet" />
          ) : (
            <div className="flex h-48 items-end gap-2" role="img" aria-label="New organisations per month">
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
        <Card title="Newest organisations">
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
      </div></>}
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
