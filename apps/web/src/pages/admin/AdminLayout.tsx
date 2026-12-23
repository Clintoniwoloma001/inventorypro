import clsx from "clsx";
import { Building2, CreditCard, Crown, Gauge, Hospital, Layers, LogOut, Menu, Palette, ScrollText, Settings, ShieldCheck, Store, Users, X, type LucideIcon } from "lucide-react";
import { useState } from "react";
import { NavLink, Navigate, Outlet, useLocation } from "react-router-dom";
import { Logo } from "../../brand/Logo";
import { ToastProvider } from "../../components/kit";
import { Spinner } from "../../components/ui";
import { useAdminSession } from "../../lib/session";
import { AdminChangePassword } from "./AdminAuth";

const NAV: { title: string | null; items: { to: string; label: string; icon: LucideIcon; end?: boolean; roles?: string[] }[] }[] = [
  { title: null, items: [{ to: "/admin", label: "Platform overview", icon: Gauge, end: true }] },
  { title: "Products", items: [{ to: "/admin/businesses", label: "Business OS", icon: Store }, { to: "/admin/hospitals", label: "Hospital OS", icon: Hospital }, { to: "/admin/tenants", label: "Organisations", icon: Building2 }] },
  { title: "People", items: [{ to: "/admin/hospital-owners", label: "Hospital owners", icon: Crown, roles: ["SUPER_ADMIN", "SUPPORT"] }, { to: "/admin/owners", label: "Business owners", icon: Crown, roles: ["SUPER_ADMIN", "SUPPORT"] }, { to: "/admin/people", label: "Users and access", icon: Users, roles: ["SUPER_ADMIN", "SUPPORT"] }, { to: "/admin/admins", label: "InventryPro staff", icon: ShieldCheck, roles: ["SUPER_ADMIN"] }] },
  { title: "Money", items: [{ to: "/admin/plans", label: "Subscription plans", icon: Layers }, { to: "/admin/payments", label: "Billing and payments", icon: CreditCard, roles: ["SUPER_ADMIN", "BILLING"] }] },
  { title: "Platform", items: [{ to: "/admin/branding", label: "Branding and configuration", icon: Palette }, { to: "/admin/audit", label: "Audit log", icon: ScrollText }, { to: "/admin/settings", label: "System settings", icon: Settings }] },
];

export function AdminLayout() {
  const { me, loading, logout } = useAdminSession();
  const [open, setOpen] = useState(false);
  const location = useLocation();
  if (loading) return <Spinner />;
  if (!me) return <Navigate to="/admin/login" replace state={{ from: location.pathname }} />;
  if (me.mustChangePassword) return <AdminChangePassword forced />;
  const sections = NAV.map((s) => ({ ...s, items: s.items.filter((n) => !n.roles || n.roles.includes(me.role)) })).filter((s) => s.items.length > 0);

  const nav = (
    <nav className="flex flex-col gap-1" aria-label="Platform administration">
      {sections.map((s, i) => <div key={i} className="mb-3 flex flex-col gap-0.5">
      {s.title && <p className="px-3 pb-1 text-xs font-semibold text-white/45">{s.title}</p>}
      {s.items.map(({ to, label, icon: Icon, end }) => (
        <NavLink
          key={to}
          to={to}
          end={end}
          onClick={() => setOpen(false)}
          className={({ isActive }) =>
            clsx("flex items-center gap-3 rounded-xl px-3 py-2 text-[15px] font-medium transition", isActive ? "bg-white/10 text-white" : "text-white/65 hover:bg-white/5 hover:text-white")
          }
        >
          <Icon className="size-5" aria-hidden />
          {label}
        </NavLink>
      ))}
      </div>)}
    </nav>
  );

  return (
    <div className="min-h-screen lg:pl-64">
      <aside className="fixed inset-y-0 left-0 hidden w-64 flex-col bg-navy px-4 py-6 lg:flex">
        <Logo dark className="px-2" />
        <p className="mt-2 px-2 text-xs font-semibold uppercase tracking-wider text-gold">Platform admin</p>
        <div className="mt-6 min-h-0 flex-1 overflow-y-auto">{nav}</div>
        <AdminFooter name={me.name} role={me.role} onLogout={logout} />
      </aside>
      <header className="sticky top-0 z-30 flex items-center justify-between bg-navy px-4 py-3 lg:hidden">
        <Logo dark />
        <button onClick={() => setOpen(true)} className="rounded-lg p-2 text-white" aria-label="Open menu">
          <Menu className="size-6" />
        </button>
      </header>
      {open && (
        <div className="fixed inset-0 z-40 bg-navy/60 lg:hidden" onClick={() => setOpen(false)}>
          <div className="flex h-full w-72 flex-col bg-navy px-4 py-5" onClick={(e) => e.stopPropagation()}>
            <div className="flex items-center justify-between">
              <Logo dark />
              <button onClick={() => setOpen(false)} className="rounded-lg p-2 text-white" aria-label="Close menu">
                <X className="size-6" />
              </button>
            </div>
            <div className="mt-6 min-h-0 flex-1 overflow-y-auto">{nav}</div>
            <AdminFooter name={me.name} role={me.role} onLogout={logout} />
          </div>
        </div>
      )}
      <main className="mx-auto max-w-7xl px-4 py-6 sm:px-6 lg:px-10 lg:py-10">
        <ToastProvider><Outlet /></ToastProvider>
      </main>
    </div>
  );
}

function AdminFooter({ name, role, onLogout }: { name: string; role: string; onLogout: () => void }) {
  return (
    <div className="border-t border-white/10 pt-4">
      <p className="truncate px-2 text-sm font-semibold text-white">{name}</p>
      <p className="px-2 text-xs text-white/50">{role.replace("_", " ").toLowerCase()}</p>
      <button onClick={onLogout} className="mt-3 flex w-full items-center gap-2 rounded-xl px-2 py-2 text-sm text-white/65 hover:bg-white/5 hover:text-white">
        <LogOut className="size-4" aria-hidden /> Sign out
      </button>
    </div>
  );
}
