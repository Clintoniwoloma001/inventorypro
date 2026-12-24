import { useQuery } from "@tanstack/react-query";
import { ArrowRight, Check, ShieldCheck } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { Logo, Mark } from "../../brand/Logo";
import { Button } from "../../components/ui";
import { get } from "../../lib/api";
import { InstallButton } from "../../pwa/InstallButton";
import type { Plan } from "../admin/Plans";
import { HospitalMark } from "../hospital/HospitalMark";
import { LifetimeCard, PlanCards } from "./PlanCards";
import { ProductDialog } from "./ProductSwitch";

const BUSINESS = ["Counter and credit sales with receipts", "Stock by branch and warehouse", "Purchasing and supplier balances", "Double-entry accounts, VAT and withholding tax", "WhatsApp and online orders", "Profit by item, branch and period"];
const HOSPITAL = ["GPS attendance with areas drawn on a map", "Shift rosters, leave and staff records", "Drug dispensing by patient and refill date", "Stores, batches and expiry", "Purchases and expenses with your own approval stages", "Attendance and stock reports in Excel and PDF"];
const DETAILS: [string, string][] = [
  ["Stock you can trust", "Every unit in and out is recorded against a branch and warehouse, so counts and costs always add up."],
  ["Fast, honest sales", "Sell from the counter or on credit; stock, receipts and accounts update together or not at all."],
  ["Real accounting", "Double-entry books, VAT and withholding tax, with statements your accountant will recognise."],
  ["Every branch, one view", "Run several shops and stores, with each person seeing only what their role allows."],
  ["Know your profit", "See what sells, what sits on the shelf and what each sale actually earned."],
  ["Works like an app", "Install InventryPro on your phone, tablet or computer straight from the browser."],
];

const Points = ({ items }: { items: string[] }) => <ul className="mt-6 grid gap-x-6 gap-y-3 sm:grid-cols-2">{items.map((t) => <li key={t} className="flex gap-2.5"><Check className="mt-1 size-4 shrink-0 text-emerald" aria-hidden />{t}</li>)}</ul>;

export function Landing() {
  const [choosing, setChoosing] = useState(false);
  const plans = useQuery({ queryKey: ["public", "plans"], queryFn: () => get<Plan[]>("/api/public/plans") });
  const email = useQuery({ queryKey: ["public", "info"], queryFn: () => get<{ registrationOpen: boolean; supportEmail: string }>("/api/public/info") }).data?.supportEmail;
  return (
    <div className="min-h-screen bg-white">
      <header className="bg-navy">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-3 px-4 py-3">
          <Link to="/" aria-label="InventryPro home"><Logo dark /></Link>
          <nav className="flex items-center gap-1 text-sm font-semibold sm:gap-2" aria-label="Main">
            <InstallButton variant="ghost" className="hidden text-white hover:bg-white/10 lg:inline-flex" />
            <a href="#business" className="hidden rounded-xl px-3 py-2 text-white/80 hover:text-white md:block">For business</a><Link to="/hospital" className="hidden rounded-xl px-3 py-2 text-white/80 hover:text-white md:block">For hospitals</Link>
            <button type="button" aria-haspopup="dialog" onClick={() => setChoosing(true)} className="rounded-xl px-3 py-2 text-white/80 hover:text-white">Sign in</button><Link to="/register" className="hidden sm:block"><Button size="sm">Start free trial</Button></Link>
          </nav>
        </div>
      </header>
      <ProductDialog open={choosing} onClose={() => setChoosing(false)} />
      <main>
        <section className="bg-navy text-white"><div className="mx-auto max-w-6xl px-4 pb-20 pt-14 lg:pb-28 lg:pt-20">
          <h1 className="max-w-3xl font-display text-4xl font-extrabold leading-[1.08] text-white sm:text-6xl">One Platform. Complete Operational Control.</h1>
          <p className="mt-6 max-w-2xl text-lg text-white/80">Manage your business or hospital operations with intelligent tools for people, inventory, procurement, attendance and financial visibility.</p>
        </div></section>
        <section className="mx-auto -mt-12 grid max-w-6xl gap-6 px-4 lg:-mt-16 lg:grid-cols-2" aria-label="Products">
          <article id="business" className="flex scroll-mt-4 flex-col rounded-2xl border border-line bg-white p-6 sm:p-8">
            <Mark className="size-12" /><h2 className="mt-5 text-2xl font-extrabold">Business OS</h2><p className="mt-2 text-slate">For traders, distributors and shops with more than one branch.</p><Points items={BUSINESS} />
            <div className="mt-auto flex flex-wrap gap-3 pt-8"><Link to="/register"><Button size="lg">Start your free trial</Button></Link><a href="#pricing"><Button size="lg" variant="ghost">See pricing</Button></a></div>
          </article>
          <article className="theme-hospital flex flex-col rounded-2xl border border-line bg-white p-6 text-charcoal sm:p-8">
            <HospitalMark className="size-12" /><h2 className="mt-5 text-2xl font-extrabold">Hospital OS</h2><p className="mt-2 text-slate">For hospitals, clinics and diagnostic centres.</p><Points items={HOSPITAL} />
            <div className="mt-auto flex flex-wrap gap-3 pt-8"><Link to="/hospital"><Button size="lg">Explore Hospital OS<ArrowRight className="size-4" aria-hidden /></Button></Link><Link to="/hospital/login"><Button size="lg" variant="ghost">Hospital sign in</Button></Link></div>
          </article>
        </section>
        <section className="mx-auto max-w-6xl px-4 py-20"><h2 className="max-w-xl text-3xl font-extrabold">What Business OS takes care of</h2>
          <dl className="mt-10 grid gap-x-10 gap-y-8 sm:grid-cols-2 lg:grid-cols-3">{DETAILS.map(([t, d]) => <div key={t} className="border-t-2 border-emerald pt-4"><dt className="font-bold text-navy">{t}</dt><dd className="mt-1 text-slate">{d}</dd></div>)}</dl></section>
        <section id="pricing" className="scroll-mt-4 bg-cloud py-20"><div className="mx-auto max-w-6xl px-4"><h2 className="text-3xl font-extrabold">Business OS pricing</h2><p className="mt-2 text-slate">No card needed for the trial. Prices in naira. <Link to="/hospital#pricing" className="font-semibold text-navy underline">Hospital OS has its own plans.</Link></p>
          <PlanCards plans={plans.data ?? []} action={(p) => ({ to: `/register?plan=${p.code}`, label: `Start ${p.trialDays}-day trial` })} />
          <LifetimeCard>{email && <><a href={`mailto:${email}?subject=${encodeURIComponent("Business OS lifetime plan")}`}><Button className="w-full">Discuss the price</Button></a><p className="mt-2 break-all text-sm text-slate">{email}</p></>}</LifetimeCard></div></section>
      </main>
      <footer className="bg-navy py-10 text-sm text-white/70"><div className="mx-auto flex max-w-6xl flex-wrap items-center justify-between gap-4 px-4"><Logo dark /><p className="flex items-center gap-2"><ShieldCheck className="size-4 text-emerald" aria-hidden />Your records are kept separate from every other organisation.</p><p>© {new Date().getFullYear()} InventryPro</p></div></footer>
    </div>
  );
}
