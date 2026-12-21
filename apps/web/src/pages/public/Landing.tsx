import { useQuery } from "@tanstack/react-query";
import { BarChart3, Boxes, Building2, Calculator, Check, ReceiptText, ShieldCheck, Smartphone } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { Logo } from "../../brand/Logo";
import { Button } from "../../components/ui";
import { get } from "../../lib/api";
import { money } from "../../lib/format";
import { InstallButton } from "../../pwa/InstallButton";
import type { Plan } from "../admin/Plans";

const FEATURES = [
  { icon: Boxes, title: "Stock you can trust", text: "Every unit in and out is recorded against a branch and warehouse, so counts and costs always add up." },
  { icon: ReceiptText, title: "Fast, honest sales", text: "Sell from the counter or on credit; stock, receipts and accounts update together or not at all." },
  { icon: Calculator, title: "Real accounting", text: "Double-entry books, VAT and withholding tax, with statements your accountant will recognise." },
  { icon: Building2, title: "Every branch, one view", text: "Run several shops and stores, with each person seeing only what their role allows." },
  { icon: BarChart3, title: "Know your profit", text: "See what sells, what sits on the shelf and what each sale actually earned." },
  { icon: Smartphone, title: "Works like an app", text: "Install InventryPro on your phone, tablet or computer straight from the browser." },
];

export function Landing() {
  const plans = useQuery({ queryKey: ["public", "plans"], queryFn: () => get<Plan[]>("/api/public/plans") });
  const [annual, setAnnual] = useState(false);
  return (
    <div className="min-h-screen bg-white">
      <header className="sticky top-0 z-30 border-b border-white/10 bg-navy/95 backdrop-blur">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-3 px-4 py-3">
          <Link to="/" aria-label="InventryPro home"><Logo dark /></Link>
          <nav className="flex items-center gap-2">
            <InstallButton variant="ghost" className="hidden text-white hover:bg-white/10 sm:inline-flex" />
            <Link to="/login" className="rounded-xl px-3 py-2 text-sm font-semibold text-white/80 hover:text-white">Sign in</Link>
            <Link to="/register"><Button size="sm">Start free trial</Button></Link>
          </nav>
        </div>
      </header>

      <section className="relative overflow-hidden bg-navy text-white">
        <div className="pointer-events-none absolute -top-40 right-0 size-[520px] rounded-full bg-emerald/20 blur-3xl" />
        <div className="pointer-events-none absolute -bottom-40 -left-20 size-[420px] rounded-full bg-gold/10 blur-3xl" />
        <div className="relative mx-auto grid max-w-6xl gap-12 px-4 py-20 lg:grid-cols-2 lg:py-28">
          <div>
            <p className="inline-flex rounded-full bg-white/10 px-3 py-1 text-sm font-medium text-gold">Built for Nigerian traders and distributors</p>
            <h1 className="mt-5 font-display text-4xl leading-[1.1] font-extrabold text-white sm:text-5xl">Smarter Business.<br /><span className="text-emerald">Greater Profit.</span></h1>
            <p className="mt-5 max-w-xl text-lg text-white/70">Inventory, sales, purchasing and accounting in one place, for businesses that have outgrown notebooks and spreadsheets. Starting with solar and electrical traders.</p>
            <div className="mt-8 flex flex-wrap gap-3">
              <Link to="/register"><Button size="lg">Start your free trial</Button></Link>
              <InstallButton variant="navy" className="!bg-white/10 px-6 py-3.5 hover:!bg-white/15" />
            </div>
            <p className="mt-4 text-sm text-white/50">No card needed for the trial. Prices in naira.</p>
          </div>
          <div className="hidden lg:block">
            <div className="rounded-3xl border border-white/10 bg-white/5 p-6 shadow-2xl backdrop-blur">
              <div className="grid grid-cols-2 gap-4">
                {[["Today's sales", "₦1,284,500.00"], ["Gross margin", "23.4%"], ["Low-stock items", "7"], ["Owed by customers", "₦642,000.00"]].map(([k, v]) => (
                  <div key={k} className="rounded-2xl bg-white/10 p-4">
                    <p className="text-xs text-white/60">{k}</p>
                    <p className="num mt-1 font-display text-xl font-bold">{v}</p>
                  </div>
                ))}
              </div>
              <p className="mt-4 text-center text-xs text-white/40">Illustration only</p>
            </div>
          </div>
        </div>
      </section>

      <section className="mx-auto max-w-6xl px-4 py-20">
        <h2 className="text-center text-3xl font-extrabold">Everything a growing trading business needs</h2>
        <div className="mt-12 grid gap-6 sm:grid-cols-2 lg:grid-cols-3">
          {FEATURES.map(({ icon: Icon, title, text }) => (
            <div key={title} className="rounded-2xl border border-line p-6">
              <span className="flex size-11 items-center justify-center rounded-xl bg-emerald-50 text-emerald-600"><Icon className="size-5" aria-hidden /></span>
              <h3 className="mt-4 text-lg font-bold">{title}</h3>
              <p className="mt-1.5 text-slate">{text}</p>
            </div>
          ))}
        </div>
      </section>

      <section id="pricing" className="bg-cloud py-20">
        <div className="mx-auto max-w-6xl px-4">
          <h2 className="text-center text-3xl font-extrabold">Simple pricing</h2>
          <div className="mt-6 flex justify-center">
            <div className="inline-flex rounded-xl border border-line bg-white p-1 text-sm font-semibold">
              <button onClick={() => setAnnual(false)} className={`rounded-lg px-4 py-2 ${!annual ? "bg-navy text-white" : "text-slate"}`}>Monthly</button>
              <button onClick={() => setAnnual(true)} className={`rounded-lg px-4 py-2 ${annual ? "bg-navy text-white" : "text-slate"}`}>Annual</button>
            </div>
          </div>
          <div className="mt-10 grid gap-6 md:grid-cols-3">
            {plans.data?.map((p, i) => (
              <div key={p.id} className={`card flex flex-col p-6 ${i === 1 ? "ring-2 ring-emerald" : ""}`}>
                {i === 1 && <span className="mb-3 self-start rounded-full bg-emerald-50 px-3 py-1 text-xs font-bold text-emerald-600">Most popular</span>}
                <h3 className="text-xl font-bold">{p.name}</h3>
                <p className="mt-1 text-sm text-slate">{p.description}</p>
                <p className="num mt-5 font-display text-3xl font-extrabold text-navy">{money(annual ? p.annualPrice : p.monthlyPrice)}<span className="text-base font-medium text-slate">/{annual ? "year" : "month"}</span></p>
                <ul className="mt-5 flex-1 space-y-2 text-sm">
                  <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />{p.limits.MAX_BRANCHES === -1 ? "Unlimited" : p.limits.MAX_BRANCHES} branch{p.limits.MAX_BRANCHES === 1 ? "" : "es"}</li>
                  <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />{p.limits.MAX_USERS === -1 ? "Unlimited" : p.limits.MAX_USERS} users</li>
                  <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />Inventory, sales and purchasing</li>
                  {p.features.ACCOUNTING && <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />Full accounting and statements</li>}
                  {p.features.ADVANCED_REPORTS && <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />Advanced reporting</li>}
                  {p.features.ADVANCED_CONTROLS && <li className="flex gap-2"><Check className="size-4 text-emerald" aria-hidden />Approvals and custom roles</li>}
                </ul>
                <Link to={`/register?plan=${p.code}`} className="mt-6"><Button className="w-full" variant={i === 1 ? "primary" : "secondary"}>Start {p.trialDays}-day trial</Button></Link>
              </div>
            ))}
          </div>
        </div>
      </section>

      <footer className="bg-navy py-10 text-sm text-white/60">
        <div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-4">
          <Logo dark />
          <p className="flex items-center gap-2"><ShieldCheck className="size-4 text-emerald" aria-hidden /> Your records are kept separate from every other business.</p>
          <p>© {new Date().getFullYear()} InventryPro</p>
        </div>
      </footer>
    </div>
  );
}
