import clsx from "clsx";
import { ArrowLeftRight, ArrowRight, Check } from "lucide-react";
import { useEffect, useState, type CSSProperties, type ReactNode } from "react";
import { useNavigate } from "react-router-dom";
import { Mark } from "../../brand/Logo";
import { Button, Dialog } from "../../components/ui";
import { useUserSession, type UserMe } from "../../lib/session";
import { signOutDevice } from "../../pwa/push";
import { AuthShell } from "../admin/AuthShell";
import { HospitalMark } from "../hospital/HospitalMark";

export type Product = NonNullable<UserMe["product"]>;

// Each address lies inside its own installed app, so signing in never leaves the app window.
const PRODUCTS: Record<Product, { name: string; line: string; login: string; home: string; colour: string; tint: string; icon: ReactNode }> = {
  BUSINESS: { name: "Business OS", line: "Sales, stock, purchasing and accounts", login: "/app/login", home: "/app", colour: "#23855a", tint: "#edf8f2", icon: <Mark className="size-12" /> },
  HOSPITAL: { name: "Hospital OS", line: "Attendance, shifts, stores and dispensing", login: "/hospital/login", home: "/hospital/dashboard", colour: "#08707a", tint: "#e6f5f6", icon: <HospitalMark className="size-12" /> },
};
/** Handed to a sign-in page by the switcher. */
export interface SignInState { chosen?: boolean; email?: string; from?: string }

const ORDER: Product[] = ["BUSINESS", "HOSPITAL"];
const LAST = "inventrypro.product";

const lastUsed = (): Product | null => {
  try { const v = localStorage.getItem(LAST); return v === "BUSINESS" || v === "HOSPITAL" ? v : null; } catch { return null; }
};
/** Remembers which product this device signs in to. Only the product, never who. */
export const rememberProduct = (p: Product | undefined) => { try { localStorage.setItem(LAST, p ?? "BUSINESS"); } catch { /* private browsing */ } };

/** "Where do you want to sign in?": the two products side by side. */
export function ProductDialog({ open, onClose, current, email }: { open: boolean; onClose: () => void; current?: Product; email?: string }) {
  const nav = useNavigate();
  const [going, setGoing] = useState<Product | null>(null);
  const last = lastUsed();
  useEffect(() => {
    if (!going) return;
    // Long enough to see the choice land, short enough not to wait for.
    const t = setTimeout(() => {
      setGoing(null);
      onClose();
      if (going !== current) nav(PRODUCTS[going].login, { state: { chosen: true, email } satisfies SignInState });
    }, window.matchMedia?.("(prefers-reduced-motion: reduce)").matches ? 0 : 260);
    return () => clearTimeout(t);
  }, [going, current, email, nav, onClose]);
  const chosen = going ?? current ?? null;
  return (
    <Dialog open={open} onClose={onClose} title="Where do you want to sign in?" size="lg">
      <div className="grid gap-3 sm:grid-cols-2 sm:gap-4">
        {ORDER.map((p) => {
          const x = PRODUCTS[p];
          const on = chosen === p;
          const note = current === p ? "You are here" : !current && last === p ? "Last used" : null;
          return (
            <button key={p} type="button" onClick={() => setGoing(p)} aria-current={current === p || undefined} style={{ "--p": x.colour, "--t": x.tint } as CSSProperties}
              className={clsx("product-card group relative flex items-center gap-4 rounded-2xl border-2 p-4 text-left sm:flex-col sm:items-start sm:p-5", on ? "border-(--p) bg-(--t)" : "border-line bg-white hover:border-(--p)")}>
              <span className="product-icon shrink-0">{x.icon}</span>
              <span className="min-w-0 flex-1">
                <span className="block font-display text-lg font-extrabold text-navy">{x.name}</span>
                <span className="mt-0.5 block text-sm text-slate">{x.line}</span>
                {note && <span className="mt-2 block text-xs font-semibold text-(--p)">{note}</span>}
              </span>
              <span className={clsx("flex size-8 shrink-0 items-center justify-center rounded-full transition sm:absolute sm:right-4 sm:top-4", on ? "bg-(--p) text-white" : "bg-cloud text-slate group-hover:bg-(--p) group-hover:text-white")} aria-hidden>
                {on ? <Check className="size-4" /> : <ArrowRight className="size-4" />}
              </span>
            </button>
          );
        })}
      </div>
      <p className="mt-4 text-sm text-slate">Business OS and Hospital OS accounts are separate. Use the email address you were given for the one you choose.</p>
    </Dialog>
  );
}

/** Shows which product this sign-in page belongs to, and opens the switcher. */
export function ProductSwitch({ current, email }: { current: Product; email?: string }) {
  const [open, setOpen] = useState(false);
  const x = PRODUCTS[current];
  return (
    <>
      <button type="button" onClick={() => setOpen(true)} aria-haspopup="dialog" aria-label={`${x.name}. Switch product`}
        className="flex w-full items-center gap-3 rounded-2xl border border-line bg-cloud p-2.5 text-left transition hover:border-slate/40 hover:bg-white">
        <span className="shrink-0 [&>svg]:size-9">{x.icon}</span>
        <span className="min-w-0 flex-1"><span className="block text-xs text-slate">Signing in to</span><span className="block font-display font-bold text-navy">{x.name}</span></span>
        <span className="flex items-center gap-1.5 rounded-xl bg-white px-3 py-2 text-sm font-semibold text-navy shadow-sm"><ArrowLeftRight className="size-4" aria-hidden />Switch</span>
      </button>
      <ProductDialog open={open} onClose={() => setOpen(false)} current={current} email={email} />
    </>
  );
}

/**
 * On computers and Android both installed apps share one sign-in. Opening one app while signed in to the other asks what to do
 * instead of quietly showing the wrong product.
 */
export function SignedInElsewhere({ me }: { me: UserMe }) {
  const { logout } = useUserSession();
  const nav = useNavigate();
  const [busy, setBusy] = useState(false);
  const here: Product = me.product === "HOSPITAL" ? "HOSPITAL" : "BUSINESS";
  const wanted: Product = here === "HOSPITAL" ? "BUSINESS" : "HOSPITAL";
  return (
    <AuthShell product={wanted} title={`You are signed in to ${PRODUCTS[here].name}`} subtitle={`As ${me.user.name}${me.organisation ? `, ${me.organisation.name}` : ""}.`}>
      <div className="flex flex-col gap-3">
        <Button size="lg" loading={busy} onClick={async () => { setBusy(true); await signOutDevice().catch(() => {}); await logout().catch(() => {}); }}>Sign in to {PRODUCTS[wanted].name}</Button>
        <Button size="lg" variant="secondary" disabled={busy} onClick={() => nav(PRODUCTS[here].home, { replace: true })}>Continue to {PRODUCTS[here].name}</Button>
      </div>
      <p className="mt-4 text-sm text-slate">Signing in to {PRODUCTS[wanted].name} signs you out of {PRODUCTS[here].name} on this device.</p>
    </AuthShell>
  );
}
