import { Check, Crown } from "lucide-react";
import { useState, type ReactNode } from "react";
import clsx from "clsx";
import { Link } from "react-router-dom";
import { Button } from "../../components/ui";
import { money } from "../../lib/format";
import type { Plan } from "../admin/Plans";

const HOSPITAL: Record<string, string> = {
  HOSPITAL_STAFF: "Staff records", HOSPITAL_ATTENDANCE: "GPS attendance", HOSPITAL_SHIFTS: "Shift rosters", HOSPITAL_LEAVE: "Leave", HOSPITAL_STORES: "Inventory and stores", HOSPITAL_DISPENSING: "Patient drug dispensing",
  HOSPITAL_PROCUREMENT: "Procurement and approvals", HOSPITAL_EXPENSES: "Expense requests", HOSPITAL_REPORTS: "Reports on screen", HOSPITAL_BRANDING: "Your own branding",
};
const count = (n: number | undefined, one: string, many: string) => (n === undefined ? null : n === -1 ? `Unlimited ${many}` : `${n} ${n === 1 ? one : many}`);

function lines(p: Plan) {
  if (p.product === "HOSPITAL") return [count(p.limits.MAX_USERS, "user account", "user accounts"), count(p.limits.MAX_BRANCHES, "site", "sites"), ...Object.entries(HOSPITAL).filter(([k]) => p.features[k]).map(([, l]) => l)];
  return [count(p.limits.MAX_BRANCHES, "branch", "branches"), count(p.limits.MAX_USERS, "user", "users"), "Inventory, sales and purchasing", p.features.ACCOUNTING && "Full accounting and statements", p.features.ADVANCED_REPORTS && "Advanced reporting", p.features.ADVANCED_CONTROLS && "Approvals and custom roles"];
}

/** Prices come from the plans InventryPro administrators keep; nothing here is written into the page. */
export function PlanCards({ plans, action }: { plans: Plan[]; action: (p: Plan) => { to: string; label: string } }) {
  const [annual, setAnnual] = useState(false);
  return (
    <>
      <div className="mt-6 inline-flex rounded-xl border border-line bg-white p-1 text-sm font-semibold" role="group" aria-label="Billing period">
        {[false, true].map((a) => <button key={String(a)} aria-pressed={annual === a} onClick={() => setAnnual(a)} className={clsx("rounded-lg px-4 py-2", annual === a ? "bg-navy text-white" : "text-slate")}>{a ? "Annual" : "Monthly"}</button>)}
      </div>
      <div className="mt-8 grid gap-6 md:grid-cols-3">
        {plans.map((p) => {
          const a = action(p);
          return (
            <div key={p.id} className="flex flex-col rounded-2xl border border-line bg-white p-6">
              <h3 className="text-xl font-bold">{p.name}</h3><p className="mt-1 text-sm text-slate">{p.description}</p>
              <p className="num mt-5 font-display text-2xl font-extrabold text-navy">{money(annual ? p.annualPrice : p.monthlyPrice)}<span className="text-base font-medium text-slate"> a {annual ? "year" : "month"}</span></p>
              <ul className="mt-5 flex flex-1 flex-col gap-2 text-sm">{lines(p).filter(Boolean).map((l) => <li key={String(l)} className="flex gap-2"><Check className="mt-0.5 size-4 shrink-0 text-emerald" aria-hidden />{l}</li>)}</ul>
              {a.to.startsWith("#") ? <a href={a.to} className="mt-6"><Button className="w-full" variant="secondary">{a.label}</Button></a> : <Link to={a.to} className="mt-6"><Button className="w-full" variant="secondary">{a.label}</Button></Link>}
            </div>
          );
        })}
      </div>
    </>
  );
}

/** Shown for enquiries only: InventryPro staff give this plan, so it is never a choice at sign-up or checkout. */
export function LifetimeCard({ children }: { children: ReactNode }) {
  return (
    <section aria-labelledby="lifetime-plan" className="mt-6 flex flex-col gap-6 rounded-2xl border border-line bg-white p-6 ring-2 ring-gold/60 md:flex-row md:items-center md:justify-between">
      <div>
        <h3 id="lifetime-plan" className="flex items-center gap-2 text-xl font-bold"><Crown className="size-5 text-gold" aria-hidden />Lifetime</h3>
        <p className="mt-2 font-display text-2xl font-extrabold text-navy">Price is based on discussion</p>
        <ul className="mt-4 flex flex-col gap-2 text-sm sm:flex-row sm:gap-6">{["No monthly or annual subscription", "Never expires"].map((l) => <li key={l} className="flex gap-2"><Check className="mt-0.5 size-4 shrink-0 text-emerald" aria-hidden />{l}</li>)}</ul>
      </div>
      <div className="shrink-0">{children}</div>
    </section>
  );
}
