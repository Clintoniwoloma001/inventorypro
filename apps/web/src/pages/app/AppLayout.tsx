import clsx from "clsx";
import {
  BarChart3, Bell, BookOpenCheck, Boxes, Settings as SettingsIcon, Building2, History, Mail, CreditCard, LayoutDashboard, LogOut, Menu, MessageCircle, Package, ReceiptText, ScanBarcode, ShoppingBag, ShoppingCart, Truck, Users, Warehouse, X,
} from "lucide-react";
import { useEffect, useState, type ReactNode } from "react";
import { NavLink, Navigate, Outlet, useLocation } from "react-router-dom";
import { Logo } from "../../brand/Logo";
import { ToastProvider } from "../../components/kit";
import { Alert, Spinner } from "../../components/ui";
import { hospitalPath } from "../hospital/paths";
import { usePrivateImage, useTab } from "../../lib/branding";
import { homeFor, useUserSession } from "../../lib/session";
import { InstallButton } from "../../pwa/InstallButton";
import { installAudioUnlock } from "../../lib/alarm";
import { isStandalone } from "../../pwa/install";
import { signOutDevice, syncPush } from "../../pwa/push";
import { ChangePasswordButton, ForcedPassword } from "./ChangePassword";
import { rememberProduct, SignedInElsewhere } from "../public/ProductSwitch";
import { AlarmBanner, AlarmNudge, NotificationBell } from "./Notifications";

interface Item {
  to: string;
  label: string;
  icon: typeof LayoutDashboard;
  end?: boolean;
  any: string[];
}

const SECTIONS: { title?: string; items: Item[] }[] = [
  { items: [{ to: "/app", label: "Dashboard", icon: LayoutDashboard, end: true, any: [] }] },
  {
    title: "Sell",
    items: [
      { to: "/app/pos", label: "Point of sale", icon: ScanBarcode, any: ["sales.create"] },
      { to: "/app/sales", label: "Sales & invoices", icon: ReceiptText, any: ["sales.view_own", "sales.view_all"] },
      { to: "/app/orders", label: "Online orders", icon: ShoppingBag, any: ["sales.create", "sales.view_all"] },
      { to: "/app/customers", label: "Customers", icon: Users, any: ["customers.view"] },
      { to: "/app/whatsapp", label: "WhatsApp", icon: MessageCircle, any: ["whatsapp.send", "whatsapp.bulk"] },
    ],
  },
  {
    title: "Stock",
    items: [
      { to: "/app/inventory", label: "Inventory", icon: Package, any: ["products.view"] },
      { to: "/app/stock", label: "Stock", icon: Warehouse, any: ["inventory.view"] },
      { to: "/app/warehouse", label: "Warehouse", icon: Boxes, any: ["warehouse.manage"] },
    ],
  },
  {
    title: "Buy",
    items: [
      { to: "/app/purchasing", label: "Purchasing", icon: ShoppingCart, any: ["purchases.view"] },
      { to: "/app/suppliers", label: "Suppliers", icon: Truck, any: ["suppliers.view"] },
    ],
  },
  {
    title: "Money",
    items: [
      { to: "/app/accounting", label: "Accounting", icon: BookOpenCheck, any: ["accounting.view", "expenses.view", "banking.view", "reports.view"] },
    ],
  },
  {
    title: "Manage",
    items: [
      { to: "/app/reports", label: "Reports", icon: BarChart3, any: ["reports.sales", "reports.inventory", "reports.procurement", "reports.accounting"] },
      { to: "/app/daily-report", label: "Daily report", icon: Mail, any: ["audit.view"] },
      { to: "/app/activity", label: "Activity log", icon: History, any: ["audit.view"] },
      { to: "/app/team", label: "Team and branches", icon: Building2, any: ["users.manage", "branches.manage"] },
      { to: "/app/settings", label: "Settings", icon: SettingsIcon, any: ["org.manage"] },
    ],
  },
  {
    title: "Account",
    items: [
      { to: "/app/notifications", label: "Notifications", icon: Bell, any: [] },
      { to: "/app/billing", label: "Subscription", icon: CreditCard, any: ["billing.manage"] },
    ],
  },
];

/** Subscription screens do not exist for lifetime businesses; their links land on the dashboard. */
export function NotForLifetime({ children }: { children: ReactNode }) {
  const { me } = useUserSession();
  if (me?.subscription?.billingCycle === "LIFETIME") return <Navigate to={homeFor(me)} replace />;
  return <>{children}</>;
}

export function AppLayout() {
  const { me, loading, logout } = useUserSession();
  const [open, setOpen] = useState(false);
  const location = useLocation();
  const userId = me?.user.id;
  const product = me?.product;
  const iconId = product === "HOSPITAL" ? null : me?.branding?.faviconFileId;
  useTab(me?.organisation?.name ?? "InventryPro", usePrivateImage(iconId ? `/api/branding/favicon?v=${iconId}` : null));
  useEffect(() => {
    if (userId == null) return;
    rememberProduct(product);
    installAudioUnlock();
    // A device that already allows notifications rings for whoever is signed in on it now, and only for them.
    syncPush(userId);
  }, [userId, product]);
  if (loading) return <Spinner />;
  if (!me) return <Navigate to="/app/login" replace state={{ from: location.pathname }} />;
  if (me.product === "HOSPITAL" && isStandalone() && location.pathname === "/app") return <SignedInElsewhere me={me} />;
  // Shared screens and older notifications link to /app; hospital people have the same screens under /hospital.
  if (me.product === "HOSPITAL") return <Navigate to={hospitalPath(location.pathname, location.search)} replace />;
  if (me.user.mustChangePassword) return <ForcedPassword />;
  const signOut = async () => {
    // Stop this device ringing for this person before the session ends (shared tills and phones).
    await signOutDevice().catch(() => {});
    await logout();
  };
  const lifetime = me.subscription?.billingCycle === "LIFETIME";
  const can = (perms: string[]) => perms.length === 0 || perms.some((p) => me.permissions.includes(p));
  const visible = (i: Item) => can(i.any) && !(lifetime && i.to.startsWith("/app/billing"));
  // A screen typed into the address bar is refused the same way as its menu item (the API refuses its data anyway).
  const blocked = SECTIONS.flatMap((s) => s.items).find((i) => i.to !== "/app" && (location.pathname === i.to || location.pathname.startsWith(i.to + "/")) && !can(i.any));
  const sub = me.subscription;
  const pos = location.pathname.startsWith("/app/pos");

  const nav = (
    <nav className="flex flex-col gap-5" aria-label="Main">
      {SECTIONS.map((s, i) => {
        const items = s.items.filter(visible);
        if (items.length === 0) return null;
        return (
          <div key={i}>
            {s.title && <p className="mb-1.5 px-3 text-[11px] font-bold uppercase tracking-wider text-white/40">{s.title}</p>}
            <div className="flex flex-col gap-0.5">
              {items.map(({ to, label, icon: Icon, end }) => (
                <NavLink key={to} to={to} end={end} onClick={() => setOpen(false)}
                  className={({ isActive }) => clsx("flex items-center gap-3 rounded-xl px-3 py-2 text-[14.5px] font-medium transition",
                    isActive ? "bg-emerald text-white shadow-sm shadow-emerald/30" : "text-white/70 hover:bg-white/5 hover:text-white")}>
                  <Icon className="size-[18px]" aria-hidden />{label}
                </NavLink>
              ))}
            </div>
          </div>
        );
      })}
    </nav>
  );

  const account = (
    <div className="border-t border-white/10 pt-4">
      <p className="truncate px-3 text-sm font-semibold text-white">{me.organisation?.name}</p>
      <p className="truncate px-3 text-xs text-white/50">{me.user.name}</p>
      <div className="mt-3 flex flex-col gap-1">
        <InstallButton block variant="ghost" className="justify-start text-white/80 hover:bg-white/10" />
        <ChangePasswordButton className="text-white/70 hover:bg-white/5 hover:text-white" />
        <button onClick={signOut} className="flex items-center gap-3 rounded-xl px-3 py-2 text-sm text-white/70 hover:bg-white/5 hover:text-white">
          <LogOut className="size-4" aria-hidden /> Sign out
        </button>
      </div>
    </div>
  );

  return (
    <ToastProvider>
      <AlarmBanner />
      <div className="min-h-screen lg:pl-64">
        <aside className="fixed inset-y-0 left-0 z-30 hidden w-64 flex-col gap-6 overflow-y-auto bg-navy px-3 py-5 lg:flex">
          <div className="px-3"><Logo dark /></div>
          <div className="flex-1">{nav}</div>
          {account}
        </aside>

        <header className="sticky top-0 z-20 border-b border-line bg-white/90 backdrop-blur">
          <div className="flex items-center gap-3 px-4 py-2.5 sm:px-6">
            <button onClick={() => setOpen(true)} className="rounded-lg p-2 text-navy hover:bg-cloud lg:hidden" aria-label="Open menu"><Menu className="size-6" /></button>
            <div className="lg:hidden"><Logo /></div>
            <div className="ml-auto flex items-center gap-2">
              {!pos && can(["sales.create"]) && (
                <NavLink to="/app/pos" className="hidden items-center gap-2 rounded-xl bg-emerald px-3.5 py-2 text-sm font-semibold text-white shadow-sm shadow-emerald/30 hover:bg-emerald-600 sm:flex">
                  <ScanBarcode className="size-4" aria-hidden /> New sale
                </NavLink>
              )}
              <NotificationBell />
              <div className="hidden text-right md:block">
                <p className="text-sm font-semibold text-navy">{me.user.name}</p>
                <p className="text-xs text-slate">{me.organisation?.name}</p>
              </div>
            </div>
          </div>
        </header>

        {open && (
          <div className="fixed inset-0 z-40 bg-navy/60 lg:hidden" onClick={() => setOpen(false)}>
            <div className="flex h-full w-72 flex-col gap-6 overflow-y-auto bg-navy px-3 py-5" onClick={(e) => e.stopPropagation()}>
              <div className="flex items-center justify-between px-3"><Logo dark /><button onClick={() => setOpen(false)} className="rounded-lg p-2 text-white" aria-label="Close menu"><X className="size-6" /></button></div>
              <div className="flex-1">{nav}</div>
              {account}
            </div>
          </div>
        )}

        <main className={clsx("mx-auto px-4 py-6 sm:px-6 sm:py-8", pos ? "max-w-[1500px]" : "max-w-7xl")}>
          {sub && ["EXPIRED", "CANCELLED", "PENDING_PAYMENT"].includes(sub.status) && (
            <div className="mb-6"><Alert tone="warning" title="Your subscription is not active">You can view your records, but nothing new can be saved until the subscription is paid.</Alert></div>
          )}
          {sub?.status === "PAST_DUE" && <div className="mb-6"><Alert tone="warning" title="Payment overdue">Renew your subscription to avoid losing the ability to record sales.</Alert></div>}
          <AlarmNudge />
          {blocked ? <NoAccess label={blocked.label} /> : <Outlet />}
        </main>
      </div>
    </ToastProvider>
  );
}

function NoAccess({ label }: { label: string }) {
  return (
    <div className="mx-auto max-w-lg py-16 text-center">
      <h1 className="text-2xl font-extrabold">No access to {label}</h1>
      <p className="mt-2 text-slate">Your role does not include this part of InventryPro. Ask the business owner if you need it.</p>
      <NavLink to="/app" className="mt-6 inline-block font-semibold text-navy hover:underline">Back to the dashboard</NavLink>
    </div>
  );
}
