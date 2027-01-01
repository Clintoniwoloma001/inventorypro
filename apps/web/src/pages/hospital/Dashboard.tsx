import clsx from "clsx";
import { ArrowRight, Check, ChevronRight } from "lucide-react";
import type { ReactNode } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Tabs, useCan, useFeature } from "../../components/kit";
import { Alert, Card, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { Scorecards, type Summary } from "./AttendanceOverview";
import { DayHome } from "./clinical/DayHome";
import { ClockCard, type Today } from "./ClockCard";
import { Performance } from "./management/Performance";
import { nameOf, PROCUREMENT_CATEGORIES, useH } from "./kit";

interface Dash {
  today: string;
  clock?: Today;
  attendance?: Record<"PRESENT" | "LATE" | "NOT_IN_YET" | "ABSENT" | "ON_LEAVE" | "SCHEDULED", number>;
  inNow?: number;
  week?: { date: string; onTime: number; late: number; absent: number }[];
  staff?: number;
  leaveWaiting?: number;
  approvalsWaiting?: number;
  approvals?: { id: number; documentNo: string; title: string; category: string | null; amount: number; requesterName: string; stageName: string }[];
  stock?: { items: number; outOfStock: number; low: number; value?: number };
  expired?: number;
  expiring?: number;
  expiringNext?: { productId: number; productName: string; batchNo: string; quantity: number; unitCode: string; expiryDate: string; warehouseName: string }[];
  dispensing?: { today: number; patients: number; early: number };
  orders?: { outstanding: number; late: number; monthTotal?: number };
  toPay?: { count: number; total: number };
  setup?: { departments: number; staff: number; locations: number; workflows: number; items: number; beds?: number | null };
}

function Figure({ to, label, value, note, warn }: { to: string; label: string; value: ReactNode; note?: ReactNode; warn?: boolean }) {
  return (
    <Link to={to} className="group bg-white p-4 transition hover:bg-cloud sm:p-5">
      <p className="text-sm font-medium text-slate">{label}</p>
      <p className={clsx("num mt-1 font-display font-extrabold [overflow-wrap:anywhere]", typeof value === "string" && value.length > 9 ? "text-lg sm:text-2xl" : "text-2xl", warn ? "text-danger" : "text-navy")}>{value}</p>
      {note && <p className="mt-0.5 text-xs text-slate">{note}</p>}
    </Link>
  );
}

const greeting = (name: string) => `Hello, ${name.replace(/^(dr|prof|mr|mrs|ms|miss|engr|pharm|sr|matron|nurse)\.? +/i, "").split(" ")[0]}`;

/** Owners and administrators get the whole hospital's figures beside their own day; everybody else sees only their day. */
export function HospitalDashboard() {
  const can = useCan(), reports = useFeature("HOSPITAL_REPORTS");
  const { me } = useUserSession();
  const [params, setParams] = useSearchParams();
  if (!reports || !can("management.view")) return <MyDay />;
  const tab = params.get("tab") === "day" ? "day" : "hospital";
  const tabs = <Tabs value={tab} onChange={(t) => setParams(t === "day" ? { tab: t } : {})} tabs={[{ value: "hospital", label: "The hospital" }, { value: "day", label: "My day" }]} />;
  return tab === "day" ? <MyDay tabs={tabs} /> : <><PageHeader title={greeting(me!.user.name)} />{tabs}<Performance /></>;
}

function MyDay({ tabs }: { tabs?: ReactNode }) {
  const { me } = useUserSession();
  const can = useCan();
  const q = useH<Dash>("/dashboard", { every: 60_000 });
  const d = q.data;
  const n = d?.attendance;
  const receipts = useH<{ count: number }>(me?.entitlements.features.HOSPITAL_STORES ? "/receipts/waiting" : null, { every: 60_000 }).data?.count ?? 0;
  const month = useH<Summary>(n && can("hospital.attendance.view") ? `/attendance/summary?from=${d!.today.slice(0, 7)}-01&to=${d!.today}` : null);
  if (q.isLoading) return <Spinner />;
  if (!d) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const due = n ? n.PRESENT + n.LATE + n.NOT_IN_YET + n.ABSENT : 0;
  const steps: [boolean, string, string][] = d.setup ? [[d.setup.departments > 0, "Add your departments", "/hospital/settings?tab=departments"], ...(d.setup.beds != null ? [[d.setup.beds > 0, "Add your wards and beds", "/hospital/settings?tab=wards"] as [boolean, string, string]] : []), [d.setup.staff > 0, "Add your staff", "/hospital/staff"], [d.setup.locations > 0, "Set where staff clock in", "/hospital/geofence"],
    [d.setup.workflows > 0, "Set up purchase approvals", "/hospital/settings/procurement-approvals"], [d.setup.items > 0, "Add items to the store", "/hospital/inventory"]] : [];
  const left = steps.filter(([done]) => !done);
  const figures: ReactNode[] = [];
  if (d.approvalsWaiting !== undefined) figures.push(<Figure key="a" to="/hospital/approvals" label="Waiting for you" value={d.approvalsWaiting} note="approvals" />);
  if (receipts > 0) figures.push(<Figure key="r" to="/hospital/receipts" label="Goods to confirm" value={receipts} note="received, not yet confirmed" />);
  if (d.leaveWaiting !== undefined) figures.push(<Figure key="l" to="/hospital/leave?tab=requests" label="Leave requests" value={d.leaveWaiting} note="to decide" />);
  if (d.dispensing) figures.push(<Figure key="d" to="/hospital/dispensing" label="Patients served today" value={d.dispensing.patients} note={`${d.dispensing.early} early refill${d.dispensing.early === 1 ? "" : "s"} in 30 days`} />);
  if (d.stock) figures.push(<Figure key="s" to="/hospital/inventory?filter=out" label="Out of stock" value={d.stock.outOfStock} warn={d.stock.outOfStock > 0} note={`${d.stock.low} more running low, of ${d.stock.items} items`} />);
  if (d.stock?.value !== undefined) figures.push(<Figure key="v" to="/hospital/inventory" label="Stock value" value={money(d.stock.value)} />);
  if (d.orders) figures.push(<Figure key="o" to="/hospital/procurement?tab=orders" label="Orders to receive" value={d.orders.outstanding} warn={d.orders.late > 0} note={d.orders.late > 0 ? `${d.orders.late} past the expected date` : d.orders.monthTotal !== undefined ? `${money(d.orders.monthTotal)} ordered this month` : undefined} />);
  if (d.toPay) figures.push(<Figure key="p" to="/hospital/expenses?status=APPROVED" label="Approved, to pay" value={d.toPay.count} note={money(d.toPay.total)} />);
  if (d.staff !== undefined) figures.push(<Figure key="t" to="/hospital/staff" label="Active staff" value={d.staff} />);
  const peak = Math.max(1, ...(d.week ?? []).map((w) => w.onTime + w.late + w.absent));
  return (
    <>
      <PageHeader title={greeting(me!.user.name)} description={new Intl.DateTimeFormat("en-NG", { weekday: "long", day: "numeric", month: "long", year: "numeric" }).format(new Date(`${d.today}T12:00:00`))} />
      {tabs}
      <div className="flex flex-col gap-6">
        {d.clock && <ClockCard today={d.clock} />}
        <DayHome />
        {left.length > 0 && (
          <Card title="Finish setting up" description={`${steps.length - left.length} of ${steps.length} done`}>
            <ul className="divide-y divide-line">
              {steps.map(([done, text, to]) => (
                <li key={text}><Link to={to} className="flex items-center gap-3 py-2.5 font-medium hover:text-emerald-600">
                  <span className={clsx("flex size-6 items-center justify-center rounded-full", done ? "bg-emerald text-white" : "ring-2 ring-inset ring-line")}>{done && <Check className="size-4" aria-hidden />}</span>
                  <span className={clsx(done && "text-slate line-through")}>{text}</span>{!done && <ChevronRight className="ml-auto size-4 text-slate" aria-hidden />}<span className="sr-only">{done ? "done" : "to do"}</span>
                </Link></li>
              ))}
            </ul>
          </Card>
        )}
        {figures.length > 0 && <div className="card grid grid-cols-2 gap-px overflow-hidden bg-line lg:grid-cols-4">{figures}{Array.from({ length: (4 - (figures.length % 4)) % 4 }, (_, i) => <div key={i} aria-hidden className={clsx("bg-white", (i > 0 || figures.length % 2 === 0) && "hidden lg:block")} />)}</div>}
        {month.data && month.data.totals.expected > 0 && (
          <section>
            <div className="mb-3 flex items-center justify-between"><h2 className="text-lg font-bold">Attendance this month</h2><Link to="/hospital/attendance" className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline">Details<ArrowRight className="size-4" aria-hidden /></Link></div>
            <Scorecards s={month.data} />
          </section>
        )}
        <div className="grid items-start gap-6 lg:grid-cols-2">
          {n && (
            <Card title="Attendance today" description={due ? `${d.inNow} at work now, ${due} due so far` : "Nobody has been due yet today"} actions={<Link to="/hospital/attendance?tab=register" className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline">Register<ArrowRight className="size-4" aria-hidden /></Link>}>
              <dl className="grid grid-cols-3 gap-4 text-sm sm:grid-cols-6">
                {([["PRESENT", "On time"], ["LATE", "Late"], ["NOT_IN_YET", "Not in yet"], ["ABSENT", "Absent"], ["ON_LEAVE", "On leave"], ["SCHEDULED", "Due later"]] as const).map(([k, l]) => <div key={k}><dd className={clsx("num font-display text-xl font-extrabold", k === "ABSENT" && n[k] > 0 ? "text-danger" : "text-navy")}>{n[k]}</dd><dt className="text-xs text-slate">{l}</dt></div>)}
              </dl>
              {d.week && (
                <div className="mt-6">
                  <div className="flex h-32 items-end gap-2 sm:gap-3">
                    {d.week.map((w) => {
                      const total = w.onTime + w.late + w.absent;
                      return (
                        <div key={w.date} className="flex h-full flex-1 flex-col justify-end" title={`${date(w.date)}: ${w.onTime} on time, ${w.late} late, ${w.absent} absent`}>
                          <div className="flex flex-col gap-0.5 overflow-hidden rounded-t" style={{ height: `${(total / peak) * 100}%` }}>
                            {w.absent > 0 && <span style={{ flexGrow: w.absent }} className="basis-0 bg-danger" />}{w.late > 0 && <span style={{ flexGrow: w.late }} className="basis-0 bg-gold" />}{w.onTime > 0 && <span style={{ flexGrow: w.onTime }} className="basis-0 bg-emerald" />}
                          </div>
                          <span className="border-t border-line pt-1 text-center text-xs text-slate">{new Intl.DateTimeFormat("en-NG", { weekday: "short" }).format(new Date(`${w.date}T12:00:00`))}</span>
                          <span className="sr-only">{w.onTime} on time, {w.late} late, {w.absent} absent</span>
                        </div>
                      );
                    })}
                  </div>
                  <p className="mt-3 flex flex-wrap gap-4 text-xs text-slate">{[["bg-emerald", "On time"], ["bg-gold", "Late"], ["bg-danger", "Absent"]].map(([c, l]) => <span key={l} className="flex items-center gap-1.5"><i className={clsx("size-2.5 rounded-sm", c)} />{l}</span>)}</p>
                </div>
              )}
            </Card>
          )}
          {!!d.approvals?.length && (
            <Card title="Waiting for your approval" actions={<Link to="/hospital/approvals" className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline">All<ArrowRight className="size-4" aria-hidden /></Link>}>
              <ul className="divide-y divide-line">
                {d.approvals.map((a) => (
                  <li key={a.id}><Link to={`/hospital/approvals/${a.id}`} className="flex items-center justify-between gap-4 py-3 hover:text-emerald-600">
                    <span className="min-w-0"><span className="block truncate font-semibold text-navy">{a.title}</span><span className="block truncate text-xs text-slate">{a.documentNo} · {a.requesterName}{a.category ? ` · ${nameOf(PROCUREMENT_CATEGORIES, a.category)}` : ""}</span></span>
                    <span className="num shrink-0 font-semibold">{money(a.amount)}</span>
                  </Link></li>
                ))}
              </ul>
            </Card>
          )}
          {!!d.expiringNext?.length && (
            <Card title="Expiry" description={`${d.expired} batch${d.expired === 1 ? "" : "es"} expired, ${d.expiring} within 90 days`} actions={<Link to="/hospital/inventory?tab=expiry" className="flex items-center gap-1 text-sm font-semibold text-emerald-600 hover:underline">All<ArrowRight className="size-4" aria-hidden /></Link>}>
              <ul className="divide-y divide-line text-sm">
                {d.expiringNext.map((b) => (
                  <li key={`${b.productId}-${b.batchNo}-${b.warehouseName}`} className="flex items-center justify-between gap-4 py-2.5"><span className="min-w-0"><span className="block truncate font-semibold text-navy">{b.productName}</span><span className="text-xs text-slate">Batch {b.batchNo} · {Number(b.quantity)} {b.unitCode}</span></span>
                    <span className={clsx("num shrink-0 font-medium", b.expiryDate < d.today && "text-danger")}>{date(b.expiryDate)}</span></li>
                ))}
              </ul>
            </Card>
          )}
        </div>
        {!d.clock && figures.length === 0 && !n && <Alert tone="info">{can("hospital.attendance.self") ? "Your account is not linked to a staff record yet. Ask HR to link it so you can clock in and request leave." : "There is nothing to show for your role yet."}</Alert>}
      </div>
    </>
  );
}
