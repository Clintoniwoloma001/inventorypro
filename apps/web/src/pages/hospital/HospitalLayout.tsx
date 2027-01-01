import clsx from "clsx";
import { Activity, Baby, Sprout, Landmark, BarChart3, BedDouble, Bell, CalendarClock, ClipboardList, FlaskConical, HeartPulse, LineChart, Scan, Scissors, ShieldCheck, Stethoscope, Syringe, Bandage, ConciergeBell, Boxes, CalendarDays, ClipboardCheck, Mail, PackageCheck, ReceiptText, Clock, CreditCard, History, Home, LogOut, MapPin, Menu, Palmtree, Pill, Settings, ShoppingCart, Truck, UserRound, Users, UsersRound, WalletCards, X, Armchair, Banknote, UserRoundSearch, Droplets, FolderOpen, HandCoins, ListTodo, Send, ShieldPlus, Utensils, Wallet, type LucideIcon } from "lucide-react";
import { useEffect, useState, type ReactNode } from "react";
import { Link, Navigate, NavLink, Outlet, useLocation } from "react-router-dom";
import { ToastProvider } from "../../components/kit";
import { Alert, Spinner } from "../../components/ui";
import { installAudioUnlock } from "../../lib/alarm";
import { brandStyle, usePrivateImage, useTab } from "../../lib/branding";
import { useUserSession, type UserMe } from "../../lib/session";
import { InstallButton } from "../../pwa/InstallButton";
import { isStandalone } from "../../pwa/install";
import { signOutDevice, syncPush } from "../../pwa/push";
import { rememberProduct, SignedInElsewhere } from "../public/ProductSwitch";
import { ChangePasswordButton, ForcedPassword } from "../app/ChangePassword";
import { AlarmBanner, AlarmNudge, NotificationBell } from "../app/Notifications";
import { HospitalMark } from "./HospitalMark";
import { useH } from "./kit";

interface Item {
  to: string;
  label: string;
  icon: LucideIcon;
  end?: boolean;
  /** Any one of these permissions; none means everybody. */
  any?: string[];
  /** Every one of these as well. */
  all?: string[];
  module?: string | string[];
}

export const SECTIONS: { title: string; items: Item[] }[] = [
  { title: "Overview", items: [{ to: "/hospital/dashboard", label: "Dashboard", icon: Home }, { to: "/hospital/approvals", label: "Approvals", icon: ClipboardCheck, module: ["HOSPITAL_PROCUREMENT", "HOSPITAL_EXPENSES"] }, { to: "/hospital/tasks", label: "Tasks", icon: ListTodo, module: "HOSPITAL_WORKSPACE" }, { to: "/hospital/library", label: "Documents", icon: FolderOpen, module: "HOSPITAL_WORKSPACE" }] },
  {
    title: "Patient care",
    items: [
      { to: "/hospital/front-desk", label: "Front desk", icon: ConciergeBell, any: ["hospital.patients.manage"], all: ["clinical.queue"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/appointments", label: "Appointments", icon: CalendarClock, any: ["appointments.view"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/clinical/queue", label: "Waiting patients", icon: Stethoscope, any: ["clinical.queue"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/patients", label: "Patients", icon: UserRound, any: ["hospital.patients.view"], module: ["HOSPITAL_DISPENSING", "HOSPITAL_CLINICAL"] },
      { to: "/hospital/clinical/results", label: "Results to read", icon: Activity, any: ["clinical.consult"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/clinical/ward", label: "Wards", icon: BedDouble, any: ["clinical.chart", "clinical.nursing"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/clinical/handover", label: "Handover", icon: HeartPulse, any: ["clinical.nursing"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/pharmacy", label: "Pharmacy", icon: Syringe, any: ["hospital.dispensing.create"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/lab", label: "Laboratory", icon: FlaskConical, any: ["lab.work", "lab.verify"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/clinical/services", label: "Scans and services", icon: Scan, any: ["clinical.reports"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/clinical/theatre", label: "Theatre", icon: Scissors, any: ["clinical.theatre"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/blood", label: "Blood bank", icon: Droplets, any: ["blood.view"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/immunisation", label: "Immunisation", icon: ShieldPlus, any: ["immunisation.give", "immunisation.manage"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/maternity", label: "Maternity and gynaecology", icon: Baby, any: ["maternity.care", "clinical.analytics"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/fertility", label: "Fertility and IVF", icon: Sprout, any: ["fertility.care", "fertility.lab", "clinical.analytics"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/kitchen", label: "Kitchen", icon: Utensils, any: ["kitchen.view"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/send", label: "Send to patients", icon: Send, any: ["patients.send"], module: ["HOSPITAL_CLINICAL", "HOSPITAL_BILLING"] },
    ],
  },
  {
    title: "People",
    items: [
      { to: "/hospital/attendance", label: "Attendance", icon: Clock, any: ["hospital.attendance.self", "hospital.attendance.view"], module: "HOSPITAL_ATTENDANCE" },
      { to: "/hospital/shifts", label: "Shifts", icon: CalendarDays, any: ["hospital.attendance.self", "hospital.shifts.manage", "hospital.attendance.view"], module: "HOSPITAL_SHIFTS" },
      { to: "/hospital/leave", label: "Leave", icon: Palmtree, any: ["hospital.leave.self", "hospital.leave.approve", "hospital.leave.manage"], module: "HOSPITAL_LEAVE" },
      { to: "/hospital/staff", label: "Staff", icon: UsersRound, any: ["hospital.staff.view"], module: "HOSPITAL_STAFF" },
      { to: "/hospital/recruitment", label: "Recruitment", icon: UserRoundSearch, any: ["recruitment.manage"], module: "HOSPITAL_STAFF" },
      { to: "/hospital/payroll", label: "Payroll and loans", icon: Banknote, any: ["payroll.manage", "payroll.approve", "loans.manage"], module: "HOSPITAL_PAYROLL" },
      { to: "/hospital/my-pay", label: "My pay", icon: Wallet, any: ["hospital.attendance.self"], module: "HOSPITAL_PAYROLL" },
    ],
  },
  {
    title: "Operations",
    items: [
      { to: "/hospital/dispensing", label: "Dispensing", icon: Pill, any: ["hospital.dispensing.view", "hospital.dispensing.create"], module: "HOSPITAL_DISPENSING" },
      { to: "/hospital/bills", label: "Patient bills", icon: ReceiptText, any: ["patient_billing.view"], module: "HOSPITAL_BILLING" },
      { to: "/hospital/hmo", label: "HMOs", icon: HandCoins, any: ["hmo.view"], module: "HOSPITAL_BILLING" },
      { to: "/hospital/usage", label: "Items used", icon: Bandage, any: ["hospital.stock.use", "clinical.analytics", "hospital.reports.view"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/accountability", label: "End-of-day reports", icon: ClipboardList, any: ["accountability.report", "accountability.review", "accountability.settings"], module: "HOSPITAL_ACCOUNTABILITY" },
      { to: "/hospital/inventory", label: "Inventory", icon: Boxes, any: ["inventory.view"], module: "HOSPITAL_STORES" },
      { to: "/hospital/receipts", label: "Receipts", icon: PackageCheck, module: "HOSPITAL_STORES" },
      { to: "/hospital/procurement", label: "Procurement", icon: ShoppingCart, any: ["requisitions.create", "purchases.view", "hospital.procurement.view_all"], module: "HOSPITAL_PROCUREMENT" },
      { to: "/hospital/suppliers", label: "Suppliers", icon: Truck, any: ["suppliers.view"], module: "HOSPITAL_PROCUREMENT" },
      { to: "/hospital/expenses", label: "Expenses", icon: WalletCards, any: ["hospital.expenses.request", "expenses.view", "hospital.expenses.pay"], module: "HOSPITAL_EXPENSES" },
      { to: "/hospital/assets", label: "Assets", icon: Armchair, any: ["assets.view"], module: "HOSPITAL_ASSETS" },
      { to: "/hospital/accounting", label: "Accounting", icon: Landmark, any: ["accounting.view"] },
    ],
  },
  {
    title: "Insights",
    items: [
      { to: "/hospital/analytics", label: "Hospital figures", icon: LineChart, any: ["clinical.analytics"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/reports", label: "Reports", icon: BarChart3, any: ["hospital.reports.view", "hospital.attendance.view", "hospital.dispensing.view", "hospital.staff.view"] },
      { to: "/hospital/daily-report", label: "Daily report", icon: Mail, any: ["audit.view"] },
      { to: "/hospital/audit", label: "Audit trail", icon: History, any: ["audit.view"] },
    ],
  },
  {
    title: "Administration",
    items: [
      { to: "/hospital/geofence", label: "Attendance areas", icon: MapPin, any: ["hospital.attendance.manage"], module: "HOSPITAL_ATTENDANCE" },
      { to: "/hospital/team", label: "Users and roles", icon: Users, any: ["users.manage"] },
      { to: "/hospital/clinical/settings", label: "Clinical settings", icon: ShieldCheck, any: ["clinical.settings", "clinical.access_review"], module: "HOSPITAL_CLINICAL" },
      { to: "/hospital/settings", label: "Settings", icon: Settings, any: ["org.manage", "hospital.workflows.manage", "hospital.staff.manage", "hospital.attendance.manage"] },
      { to: "/hospital/billing", label: "Subscription", icon: CreditCard, any: ["billing.manage"] },
    ],
  },
];

/** A lifetime hospital has nothing to pay or renew. */
const settled = (me: UserMe, i: Item) => i.to === "/hospital/billing" && me.subscription?.billingCycle === "LIFETIME";

function allowed(me: UserMe, i: Item) {
  if (i.any && !i.any.some((p) => me.permissions.includes(p))) return "permission";
  if (i.all && !i.all.every((p) => me.permissions.includes(p))) return "permission";
  if (i.module && ![i.module].flat().some((m) => me.entitlements.features[m])) return "module";
  return null;
}

export function HospitalLayout() {
  const { me, loading } = useUserSession();
  const location = useLocation();
  if (loading) return <Spinner />;
  if (!me) return <Navigate to="/hospital/login" replace state={{ from: location.pathname + location.search }} />;
  if (me.product !== "HOSPITAL" && isStandalone() && location.pathname === "/hospital/dashboard") return <SignedInElsewhere me={me} />;
  if (me.product !== "HOSPITAL") return <Navigate to="/app" replace />;
  if (me.user.mustChangePassword) return <ForcedPassword />;
  return <ToastProvider><Shell me={me} /></ToastProvider>;
}

function Shell({ me }: { me: UserMe }) {
  const { logout } = useUserSession();
  const [open, setOpen] = useState(false);
  const { pathname } = useLocation();
  const userId = me.user.id;
  const b = me.branding;
  const logo = usePrivateImage(b?.logoFileId ? `/api/branding/logo?v=${b.logoFileId}` : null);
  const icon = usePrivateImage(b?.faviconFileId ? `/api/branding/favicon?v=${b.faviconFileId}` : null);
  const name = b?.displayName || me.organisation?.name || "Hospital OS";
  useTab(name, icon);
  useEffect(() => {
    rememberProduct("HOSPITAL");
    installAudioUnlock();
    syncPush(userId);
  }, [userId]);
  const waiting = useH<unknown[]>(me.entitlements.features.HOSPITAL_PROCUREMENT || me.entitlements.features.HOSPITAL_EXPENSES ? "/approvals/inbox" : null, { every: 60_000 }).data?.length ?? 0;
  const signOut = async () => {
    await signOutDevice().catch(() => {});
    await logout();
  };
  const item = SECTIONS.flatMap((s) => s.items).find((i) => pathname === i.to || pathname.startsWith(i.to + "/"));
  const blocked = item && allowed(me, item);
  const light = b?.sidebarStyle === "LIGHT";
  const side = clsx(light ? "border-r border-line bg-white" : b?.sidebarStyle === "BRAND" ? "bg-emerald-600" : "bg-navy");
  const sub = me.subscription;

  const brand = (
    <Link to="/hospital/dashboard" onClick={() => setOpen(false)} className="flex min-w-0 items-center gap-2.5">
      {logo ? <img src={logo} alt="" className="size-9 rounded-lg bg-white object-contain p-0.5" /> : <HospitalMark className="size-9" />}
      <span className={clsx("min-w-0 font-display text-[15px] font-extrabold leading-tight", light ? "text-navy" : "text-white")}><span className="line-clamp-2">{name}</span></span>
    </Link>
  );
  const nav = (
    <nav className="flex flex-col gap-5" aria-label="Main">
      {SECTIONS.map((s) => {
        const items = s.items.filter((i) => !allowed(me, i) && !settled(me, i));
        return items.length > 0 && (
          <div key={s.title}>
            <p className={clsx("mb-1.5 px-3 text-[11px] font-bold uppercase tracking-wider", light ? "text-slate" : "text-white/60")}>{s.title}</p>
            <div className="flex flex-col gap-0.5">
              {items.map(({ to, label, icon: Icon }) => (
                <NavLink key={to} to={to} onClick={() => setOpen(false)} className={({ isActive }) => clsx("flex items-center gap-3 rounded-xl px-3 py-2 text-[14.5px] font-medium transition",
                  isActive ? (light ? "bg-emerald-50 text-emerald-600" : b?.sidebarStyle === "BRAND" ? "bg-white text-emerald-600" : "bg-emerald text-white") : light ? "text-slate hover:bg-cloud hover:text-navy" : "text-white/80 hover:bg-white/10 hover:text-white")}>
                  <Icon className="size-[18px]" aria-hidden />{label}
                  {to.endsWith("/approvals") && waiting > 0 && <span className="num ml-auto rounded-full bg-gold px-2 py-0.5 text-xs font-bold text-[#3b2a00]">{waiting}</span>}
                </NavLink>
              ))}
            </div>
          </div>
        );
      })}
    </nav>
  );
  const account = (
    <div className={clsx("border-t pt-4", light ? "border-line" : "border-white/15")}>
      <p className={clsx("truncate px-3 text-sm font-semibold", light ? "text-navy" : "text-white")}>{me.user.name}</p>
      <p className={clsx("truncate px-3 text-xs", light ? "text-slate" : "text-white/70")}>{me.employee?.departmentName ?? (me.user.owner ? "Owner" : "")}</p>
      <div className="mt-3 flex flex-col gap-1">
        <InstallButton block variant="ghost" className={clsx("justify-start", light ? "text-slate" : "text-white/85 hover:bg-white/10")} />
        <ChangePasswordButton className={light ? "text-slate hover:bg-cloud hover:text-navy" : "text-white/80 hover:bg-white/10 hover:text-white"} />
        <button onClick={signOut} className={clsx("flex items-center gap-3 rounded-xl px-3 py-2 text-sm", light ? "text-slate hover:bg-cloud hover:text-navy" : "text-white/80 hover:bg-white/10 hover:text-white")}><LogOut className="size-4" aria-hidden />Sign out</button>
      </div>
      <p className={clsx("mt-3 px-3 text-[11px]", light ? "text-slate" : "text-white/60")}>Hospital OS by InventryPro</p>
    </div>
  );
  const bar: Item[] = [
    { to: "/hospital/dashboard", label: "Home", icon: Home },
    { to: "/hospital/attendance", label: "Attendance", icon: Clock, any: ["hospital.attendance.self", "hospital.attendance.view"], module: "HOSPITAL_ATTENDANCE" },
    { to: "/hospital/front-desk", label: "Front desk", icon: ConciergeBell, any: ["hospital.patients.manage"], all: ["clinical.queue"], module: "HOSPITAL_CLINICAL" },
    { to: "/hospital/clinical/queue", label: "Waiting", icon: Stethoscope, any: ["clinical.consult"], module: "HOSPITAL_CLINICAL" },
    { to: "/hospital/clinical/ward", label: "Ward", icon: BedDouble, any: ["clinical.nursing"], module: "HOSPITAL_CLINICAL" },
    { to: "/hospital/lab", label: "Laboratory", icon: FlaskConical, any: ["lab.work", "lab.verify"], module: "HOSPITAL_CLINICAL" },
    { to: me.entitlements.features.HOSPITAL_CLINICAL ? "/hospital/pharmacy" : "/hospital/dispensing", label: "Dispense", icon: Pill, any: ["hospital.dispensing.create"], module: "HOSPITAL_DISPENSING" },
    { to: "/hospital/approvals", label: "Approvals", icon: ClipboardCheck, module: ["HOSPITAL_PROCUREMENT", "HOSPITAL_EXPENSES"] },
    { to: "/hospital/notifications", label: "Alerts", icon: Bell },
  ];

  const may = bar.filter((i) => !allowed(me, i)), work = may.slice(1, -2).slice(0, 3);
  const shortcuts = may.length <= 5 ? may : [may[0], ...work, may[may.length - 1]];

  return (
    <div className="theme-hospital min-h-screen bg-cloud text-charcoal lg:pl-64" style={brandStyle(b)}>
      <a href="#main" className="sr-only z-50 rounded-lg bg-white px-4 py-2 font-semibold focus:not-sr-only focus:fixed focus:left-4 focus:top-4">Skip to content</a>
      <AlarmBanner />
      <aside className={clsx("fixed inset-y-0 left-0 z-30 hidden w-64 flex-col gap-6 overflow-y-auto px-3 py-5 lg:flex", side)}>
        <div className="px-3">{brand}</div>
        <div className="flex-1">{nav}</div>
        {account}
      </aside>
      {me.demo && <div className="bg-gold px-4 py-1.5 text-center text-sm font-semibold text-[#3b2a00]">Demo hospital. Every person and figure here is invented.</div>}
      <header className="sticky top-0 z-20 border-b border-line bg-white">
        <div className="flex items-center gap-3 px-4 py-2.5 sm:px-6">
          <button onClick={() => setOpen(true)} className="rounded-lg p-2 text-navy hover:bg-cloud lg:hidden" aria-label="Open menu"><Menu className="size-6" /></button>
          <p className="min-w-0 truncate font-display font-bold text-navy lg:hidden">{name}</p>
          {b?.headerText && <p className="hidden truncate text-sm text-slate lg:block">{b.headerText}</p>}
          <div className="ml-auto flex items-center gap-2"><NotificationBell /><p className="hidden text-sm font-semibold text-navy md:block">{me.user.name}</p></div>
        </div>
      </header>
      {open && (
        <div className="fixed inset-0 z-40 bg-navy/60 lg:hidden" onClick={() => setOpen(false)}>
          <div className={clsx("flex h-full w-72 max-w-[85vw] flex-col gap-6 overflow-y-auto px-3 py-5", side)} onClick={(e) => e.stopPropagation()}>
            <div className="flex items-center justify-between gap-2 px-3">{brand}<button onClick={() => setOpen(false)} className={clsx("rounded-lg p-2", light ? "text-navy" : "text-white")} aria-label="Close menu"><X className="size-6" /></button></div>
            <div className="flex-1">{nav}</div>
            {account}
          </div>
        </div>
      )}
      <main id="main" className="mx-auto max-w-7xl px-4 pb-28 pt-6 sm:px-6 sm:pt-8 lg:pb-10">
        {sub && ["EXPIRED", "CANCELLED", "PENDING_PAYMENT"].includes(sub.status) && <div className="mb-6"><Alert tone="warning" title="The hospital's subscription is not active">Records can be read and exported, but nothing new can be saved until it is renewed.</Alert></div>}
        {sub?.status === "PAST_DUE" && me.permissions.includes("billing.manage") && <div className="mb-6"><Alert tone="warning" title="Subscription payment overdue">Renew it before the grace period ends to keep recording.</Alert></div>}
        <AlarmNudge />
        {blocked ? <NoAccess label={item.label} module={blocked === "module"} /> : <Outlet />}
        {b?.footerText && <footer className="mt-10 border-t border-line pt-4 text-center text-xs text-slate">{b.footerText}{b.contactLine && <> · {b.contactLine}</>}</footer>}
      </main>
      <nav className="fixed inset-x-0 bottom-0 z-30 grid auto-cols-fr grid-flow-col border-t border-line bg-white pb-[env(safe-area-inset-bottom)] lg:hidden" aria-label="Shortcuts">
        {shortcuts.map(({ to, label, icon: Icon }) => (
          <NavLink key={to} to={to} className={({ isActive }) => clsx("relative flex flex-col items-center gap-0.5 py-2 text-[11px] font-semibold", isActive ? "text-emerald-600" : "text-slate")}>
            <Icon className="size-5" aria-hidden />{label}
            {to.endsWith("/approvals") && waiting > 0 && <span className="num absolute right-1/4 top-1 rounded-full bg-gold px-1.5 text-[10px] font-bold text-[#3b2a00]">{waiting}</span>}
          </NavLink>
        ))}
      </nav>
    </div>
  );
}

function NoAccess({ label, module }: { label: string; module: boolean }): ReactNode {
  return (
    <div className="mx-auto max-w-lg py-16 text-center">
      <h1 className="text-2xl font-extrabold">{module ? `${label} is not in your plan` : `No access to ${label}`}</h1>
      <p className="mt-2 text-slate">{module ? "The hospital's owner can ask InventryPro to add it." : "Your role does not include this. Ask your hospital administrator if you need it."}</p>
      <Link to="/hospital/dashboard" className="mt-6 inline-block font-semibold text-navy hover:underline">Back to the dashboard</Link>
    </div>
  );
}
