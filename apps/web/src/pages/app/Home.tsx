import { useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { ArrowRight, Crown, FilePlus2, PackagePlus, RefreshCcw, ScanBarcode } from "lucide-react";
import { useMemo } from "react";
import { Link } from "react-router-dom";
import { addDays, today, useCan } from "../../components/kit";
import { Badge, Card, PageHeader, Spinner, Stat, statusTone } from "../../components/ui";
import { get } from "../../lib/api";
import { date, money, titleCase } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { LiveAlert } from "../../lib/types";
import { severityIcon } from "./Notifications";

interface Dashboard {
  salesToday: { count: number; total: number };
  salesMonth: { count: number; total: number; grossProfit?: number };
  mineOnly: boolean;
  series: { day: string; count: number; total: number }[];
  recentSales: { id: number; invoiceNo: string; saleDate: string; total: number; status: string; createdAt: string; customerName: string }[];
  topProducts: { id: number; name: string; quantity: number; revenue: number }[];
  stock?: { products: number; outOfStock: number; lowStock: number; value?: number; warehouse?: { units: number; value: number } };
  receivables?: { total: number; overdue: number };
  payables?: { total: number; dueSoon: number };
  cash?: number;
  expensesMonth?: number;
  alerts: LiveAlert[];
}

export function Home() {
  const { me } = useUserSession();
  const can = useCan();
  const d = useQuery({ queryKey: ["dashboard"], queryFn: () => get<Dashboard>("/api/dashboard"), refetchInterval: 60_000 });
  const days = useMemo(() => {
    const byDay = new Map((d.data?.series ?? []).map((s) => [s.day, Number(s.total)]));
    const start = addDays(today(), -13);
    return Array.from({ length: 14 }, (_, i) => { const day = addDays(start, i); return { day, total: byDay.get(day) ?? 0 }; });
  }, [d.data]);
  if (!me) return null;
  const s = me.subscription;
  const peak = Math.max(1, ...days.map((x) => x.total));
  const data = d.data;
  return (
    <>
      <PageHeader title={`Welcome, ${me.user.name.split(" ")[0]}`} description={`${me.organisation?.name} · ${date(today())}`}
        actions={<>
          {can("sales.create") && <Link to="/app/pos" className="inline-flex items-center gap-2 rounded-xl bg-emerald px-4 py-2.5 font-semibold text-white shadow-sm shadow-emerald/30 hover:bg-emerald-600"><ScanBarcode className="size-4" />New sale</Link>}
          {can("sales.create") && <Link to="/app/sales?new=1" className="inline-flex items-center gap-2 rounded-xl border border-line bg-white px-4 py-2.5 font-semibold text-navy hover:bg-cloud"><FilePlus2 className="size-4" />Invoice</Link>}
          {can("products.manage") && <Link to="/app/inventory?new=1" className="inline-flex items-center gap-2 rounded-xl border border-line bg-white px-4 py-2.5 font-semibold text-navy hover:bg-cloud"><PackagePlus className="size-4" />Product</Link>}
        </>} />

      {d.isLoading ? <Spinner /> : data && (
        <>
          {data.alerts.length > 0 && (
            <div className="mb-6 grid gap-3 md:grid-cols-2">
              {data.alerts.map((a) => (
                <Link key={a.key} to={a.link} className={clsx("flex items-start gap-3 rounded-2xl border bg-white p-4 transition hover:shadow-md",
                  a.severity === "CRITICAL" ? "border-danger/30" : a.severity === "WARNING" ? "border-gold/40" : "border-line")}>
                  <span className="mt-0.5">{severityIcon(a.severity, "size-5")}</span>
                  <span className="min-w-0 flex-1"><span className="block font-semibold text-navy">{a.title}</span><span className="block truncate text-sm text-slate">{a.body}</span></span>
                  <ArrowRight className="mt-1 size-4 text-slate" />
                </Link>
              ))}
            </div>
          )}

          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <Stat label={data.mineOnly ? "My sales today" : "Sales today"} value={money(data.salesToday.total)} hint={`${data.salesToday.count} sale${data.salesToday.count === 1 ? "" : "s"}`} />
            <Stat label="Sales this month" value={money(data.salesMonth.total)} hint={data.salesMonth.grossProfit != null ? `Gross profit ${money(data.salesMonth.grossProfit)}` : `${data.salesMonth.count} sales`} />
            {data.receivables ? <Stat label="Customers owe you" value={money(data.receivables.total)} tone={Number(data.receivables.overdue) > 0 ? "red" : undefined} hint={Number(data.receivables.overdue) > 0 ? `${money(data.receivables.overdue)} overdue` : "Nothing overdue"} />
              : data.stock && <Stat label="Low stock" value={data.stock.lowStock} hint={`${data.stock.outOfStock} out of stock`} />}
            {data.payables ? <Stat label="You owe suppliers" value={money(data.payables.total)} hint={Number(data.payables.dueSoon) > 0 ? `${money(data.payables.dueSoon)} due within 7 days` : "Nothing due this week"} />
              : data.stock && <Stat label="Products" value={data.stock.products} />}
          </div>

          <div className="mt-6 grid gap-6 lg:grid-cols-3">
            <Card title="Last 14 days" className="lg:col-span-2" description={`${money(days.reduce((t, x) => t + x.total, 0))} in sales`}>
              <div className="flex h-48 items-end gap-1.5" role="img" aria-label="Daily sales for the last 14 days">
                {days.map((x) => (
                  <div key={x.day} className="group relative flex h-full flex-1 flex-col justify-end">
                    <div className={clsx("rounded-t-md transition", x.day === today() ? "bg-emerald" : "bg-navy/80 group-hover:bg-navy")} style={{ height: `${Math.max(2, (x.total / peak) * 100)}%` }} />
                    <span className="pointer-events-none absolute -top-7 left-1/2 hidden -translate-x-1/2 whitespace-nowrap rounded bg-navy px-2 py-0.5 text-xs text-white group-hover:block">{money(x.total)}</span>
                  </div>
                ))}
              </div>
              <div className="mt-2 flex justify-between text-xs text-slate"><span>{date(days[0].day)}</span><span>Today</span></div>
            </Card>
            <Card title="Stock">
              {data.stock ? (
                <dl className="space-y-3 text-sm">
                  <div className="flex justify-between"><dt className="text-slate">Products tracked</dt><dd className="num font-semibold">{data.stock.products}</dd></div>
                  <div className="flex justify-between"><dt className="text-slate">Low stock</dt><dd><Link to="/app/stock?filter=low" className="num font-semibold text-[#9a6b00] hover:underline">{data.stock.lowStock}</Link></dd></div>
                  <div className="flex justify-between"><dt className="text-slate">Out of stock</dt><dd><Link to="/app/stock?filter=out" className="num font-semibold text-danger hover:underline">{data.stock.outOfStock}</Link></dd></div>
                  {data.stock.value != null && <div className="flex justify-between"><dt className="text-slate">{data.stock.warehouse ? "In the shops, at cost" : "Value at cost"}</dt><dd className="num font-semibold">{money(data.stock.value)}</dd></div>}
                  {data.stock.warehouse && <div className="flex justify-between"><dt className="text-slate">In the warehouse</dt><dd><Link to="/app/warehouse" className="num font-semibold text-navy hover:underline">{money(data.stock.warehouse.value)}</Link></dd></div>}
                  {data.cash != null && <div className="flex justify-between border-t border-line pt-3"><dt className="text-slate">Cash and bank</dt><dd className="num font-semibold">{money(data.cash)}</dd></div>}
                  {data.expensesMonth != null && <div className="flex justify-between"><dt className="text-slate">Expenses this month</dt><dd className="num font-semibold">{money(data.expensesMonth)}</dd></div>}
                  {can("purchases.create") && <Link to="/app/purchasing?reorder=1" className="mt-2 inline-flex items-center gap-1.5 font-semibold text-emerald-600 hover:underline"><RefreshCcw className="size-4" />Re-order low stock</Link>}
                </dl>
              ) : <p className="text-sm text-slate">Stock figures are not part of your role.</p>}
            </Card>
          </div>

          <div className="mt-6 grid gap-6 lg:grid-cols-3">
            <Card title="Recent sales" className="lg:col-span-2" actions={<Link to="/app/sales" className="text-sm font-semibold text-emerald-600 hover:underline">All sales →</Link>}>
              {data.recentSales.length === 0 ? <p className="text-sm text-slate">No sales yet. <Link to="/app/pos" className="font-semibold text-emerald-600">Make the first one</Link>.</p> : (
                <ul className="-my-2 divide-y divide-line">
                  {data.recentSales.map((r) => (
                    <li key={r.id}><Link to={`/app/sales/${r.id}`} className="flex items-center justify-between gap-3 py-2.5 hover:text-emerald-600">
                      <span><span className="font-semibold text-navy">{r.invoiceNo}</span><span className="block text-xs text-slate">{r.customerName} · {date(r.saleDate)}</span></span>
                      <span className="flex items-center gap-3">{r.status === "CANCELLED" && <Badge tone={statusTone(r.status)}>{titleCase(r.status)}</Badge>}<span className="num font-semibold">{money(r.total)}</span></span>
                    </Link></li>
                  ))}
                </ul>
              )}
            </Card>
            <Card title="Best sellers this month">
              {data.topProducts.length === 0 ? <p className="text-sm text-slate">Nothing sold yet this month.</p> : (
                <ol className="space-y-3">
                  {data.topProducts.map((p, i) => (
                    <li key={p.id} className="flex items-center gap-3">
                      <span className="flex size-7 items-center justify-center rounded-full bg-cloud text-xs font-bold text-navy">{i + 1}</span>
                      <span className="min-w-0 flex-1"><span className="block truncate font-medium text-navy">{p.name}</span><span className="text-xs text-slate">{Number(p.quantity)} sold</span></span>
                      <span className="num text-sm font-semibold">{money(p.revenue)}</span>
                    </li>
                  ))}
                </ol>
              )}
            </Card>
          </div>
        </>
      )}

      {s && s.billingCycle !== "LIFETIME" && (
        <div className="mt-6 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-line bg-white px-5 py-4 text-sm">
          <span className="flex items-center gap-2">{s.billingCycle === "LIFETIME" && <Crown className="size-4 text-gold" />}<span className="font-semibold text-navy">{s.planName} plan</span>
            <Badge tone={s.billingCycle === "LIFETIME" ? "navy" : statusTone(s.status)}>{s.billingCycle === "LIFETIME" ? "Lifetime" : titleCase(s.status)}</Badge>
            <span className="text-slate">{s.status === "TRIALING" ? `Trial ends ${date(s.trialEndsAt)}` : s.currentPeriodEnd && s.billingCycle !== "LIFETIME" ? `Paid until ${date(s.currentPeriodEnd)}` : ""}</span></span>
          {s.billingCycle !== "LIFETIME" && can("billing.manage") && <Link to="/app/billing" className="font-semibold text-emerald-600 hover:underline">Manage subscription →</Link>}
        </div>
      )}
    </>
  );
}
