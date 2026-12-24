import { useMutation, useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link } from "react-router-dom";
import { Alert, Button, Field, Input, Select } from "../../components/ui";
import { ApiError, api, errorMessage, get } from "../../lib/api";
import { useTab } from "../../lib/branding";
import { InstallButton } from "../../pwa/InstallButton";
import type { Plan } from "../admin/Plans";
import { ApprovalExample, FenceScene } from "../public/Fragments";
import { LifetimeCard, PlanCards } from "../public/PlanCards";
import { HospitalMark } from "./HospitalMark";

const DAY: [string, string][] = [
  ["Shift rosters", "Plan a week or a month by department. Overlaps, leave and thin cover show up before the roster is published, not after."],
  ["Leave", "Staff ask on their phone, the head of department decides, and balances and the roster follow."],
  ["Attendance reports", "Expected days, late minutes, half days and absences by person, department or branch, ready as Excel or PDF."],
  ["Staff records", "Posts, licences, documents and next of kin, with a warning before a practising licence runs out."],
];
const STOCK: [string, string][] = [
  ["Given to a named patient", "Every issue carries the patient's ID, who gave it and who collected it."],
  ["Too early is stopped", "If the refill date has not come, the reason must be written down and managers are told."],
  ["Nothing is deleted", "Records cannot be edited or removed by anybody. Mistakes are put right with a return, which is recorded too."],
  ["Expiry and low stock", "Batches near expiry and items running low are raised while there is still time to act."],
];

export function HospitalLanding() {
  useTab("Hospital OS by InventryPro", null);
  const [message, setMessage] = useState("");
  const plans = useQuery({ queryKey: ["public", "plans", "HOSPITAL"], queryFn: () => get<Plan[]>("/api/public/plans?product=HOSPITAL") });
  return (
    <div className="theme-hospital min-h-screen bg-white text-charcoal">
      <header className="border-b border-line bg-white">
        <div className="mx-auto flex max-w-6xl items-center justify-between gap-4 px-4 py-3">
          <Link to="/hospital" className="flex items-center gap-2.5 font-display text-lg font-extrabold text-navy"><HospitalMark className="size-9" />Hospital OS</Link>
          <nav className="flex items-center gap-1 text-sm font-semibold sm:gap-4" aria-label="Page"><a href="#stores" className="hidden px-2 py-2 text-slate hover:text-navy md:block">Stores</a><a href="#approvals" className="hidden px-2 py-2 text-slate hover:text-navy md:block">Approvals</a><a href="#pricing" className="hidden px-2 py-2 text-slate hover:text-navy sm:block">Pricing</a><Link to="/hospital/login" className="px-2 py-2 text-navy hover:underline">Sign in</Link><a href="#demo" className="hidden sm:block"><Button size="sm">Request a demo</Button></a></nav>
        </div>
      </header>
      <main>
        <section className="bg-navy text-white"><div className="mx-auto grid max-w-6xl items-center gap-10 px-4 py-14 lg:grid-cols-[1.05fr_1fr] lg:py-20">
          <div><h1 className="font-display text-4xl font-extrabold leading-[1.08] text-white sm:text-5xl">Know who is on duty and where every drug went.</h1><p className="mt-5 max-w-lg text-lg text-white/80">Hospital OS runs the working side of a hospital: attendance, shifts, leave, stores, dispensing, purchasing and approvals.</p>
            <div className="mt-8 flex flex-wrap gap-3"><a href="#demo"><Button size="lg">Request a demo</Button></a><a href="#pricing"><Button size="lg" variant="ghost" className="text-white hover:bg-white/10">See pricing</Button></a><InstallButton variant="ghost" className="text-white hover:bg-white/10" /></div></div>
          <FenceScene className="text-white" />
        </div></section>

        <section className="mx-auto max-w-6xl px-4 py-16 lg:py-24"><div className="grid gap-10 lg:grid-cols-[1fr_1.6fr]">
          <div><h2 className="text-3xl font-extrabold">Clock in only counts at the hospital</h2><p className="mt-3 text-slate">Draw an area on the map for each site, then walk to its edge with your phone to see exactly where it starts and stops. Staff outside it cannot clock in, and refused attempts are kept.</p></div>
          <dl className="grid gap-x-10 gap-y-8 sm:grid-cols-2">{DAY.map(([t, d]) => <div key={t} className="border-t-2 border-emerald pt-4"><dt className="font-bold text-navy">{t}</dt><dd className="mt-1 text-slate">{d}</dd></div>)}</dl>
        </div></section>

        <section id="stores" className="scroll-mt-4 bg-cloud"><div className="mx-auto max-w-6xl px-4 py-16 lg:py-24"><h2 className="max-w-2xl text-3xl font-extrabold">Drugs and consumables that can be accounted for</h2>
          <ol className="mt-10 grid gap-8 md:grid-cols-2 lg:grid-cols-4">{STOCK.map(([t, d]) => <li key={t}><h3 className="text-lg font-bold">{t}</h3><p className="mt-2 text-slate">{d}</p></li>)}</ol></div></section>

        <section id="approvals" className="mx-auto max-w-6xl scroll-mt-4 px-4 py-16 lg:py-24"><div className="grid items-center gap-10 lg:grid-cols-2">
          <div><h2 className="text-3xl font-extrabold">Purchases follow your rules</h2><p className="mt-3 text-slate">Decide which roles approve, in what order and above what amount. Move the slider to see how a request changes route.</p><p className="mt-4 text-slate">Compare quotations side by side, turn the approved one into a purchase order, and receive it into the store. Expenses and petty cash follow their own route.</p></div>
          <ApprovalExample />
        </div></section>

        <section id="pricing" className="scroll-mt-4 bg-cloud"><div className="mx-auto max-w-6xl px-4 py-16 lg:py-24"><h2 className="text-3xl font-extrabold">Pricing</h2><p className="mt-2 text-slate">Prices in naira. Reports can always be exported, whatever your plan or its status.</p>
          {plans.error ? <div className="mt-6"><Alert tone="info">Prices could not be loaded. Request a demo and we will send them.</Alert></div> : <PlanCards plans={plans.data ?? []} action={() => ({ to: "#demo", label: "Request a demo" })} />}
          <LifetimeCard><a href="#demo" onClick={() => setMessage((m) => m || "We would like to discuss the lifetime plan.")}><Button className="w-full">Discuss the price</Button></a></LifetimeCard></div></section>

        <section id="demo" className="mx-auto max-w-6xl scroll-mt-4 px-4 py-16 lg:py-24"><div className="grid gap-10 lg:grid-cols-[1fr_1.3fr]"><div><h2 className="text-3xl font-extrabold">See it with your own departments</h2><p className="mt-3 text-slate">Tell us about the hospital and we will arrange a time. Accounts are set up by InventryPro, so nobody can register a hospital in your name.</p></div><DemoForm message={message} onMessage={setMessage} /></div></section>
      </main>
      <footer className="bg-navy text-sm text-white/75"><div className="mx-auto flex max-w-6xl flex-wrap justify-between gap-4 px-4 py-8"><p>© {new Date().getFullYear()} InventryPro</p><p className="flex gap-5"><Link to="/" className="hover:text-white">InventryPro</Link><Link to="/hospital/login" className="hover:text-white">Hospital sign in</Link></p></div></footer>
    </div>
  );
}

function DemoForm({ message, onMessage }: { message: string; onMessage: (m: string) => void }) {
  const [f, setF] = useState({ fullName: "", organisation: "", email: "", phone: "", staffCount: "" });
  const send = useMutation({ mutationFn: () => api("POST", "/api/public/demo-requests", { body: { ...f, message } }) });
  const e = send.error instanceof ApiError ? send.error.fields : {};
  const set = (k: keyof typeof f) => (x: { target: { value: string } }) => setF({ ...f, [k]: x.target.value });
  if (send.isSuccess) return <Alert tone="success" title="Request sent">We will write to {f.email}.</Alert>;
  return (
    <form className="grid gap-4 sm:grid-cols-2" onSubmit={(x) => { x.preventDefault(); send.mutate(); }}>
      <Input label="Your name" required autoComplete="name" value={f.fullName} onChange={set("fullName")} error={e.fullName} /><Input label="Hospital" required autoComplete="organization" value={f.organisation} onChange={set("organisation")} error={e.organisation} />
      <Input label="Email" type="email" required autoComplete="email" value={f.email} onChange={set("email")} error={e.email} /><Input label="Phone (optional)" type="tel" autoComplete="tel" value={f.phone} onChange={set("phone")} error={e.phone} />
      <Select label="Staff (optional)" value={f.staffCount} onChange={set("staffCount")}><option value="">Choose…</option><option value="1-25">Up to 25</option><option value="26-100">26 to 100</option><option value="101-250">101 to 250</option><option value="250+">More than 250</option></Select>
      <div className="sm:col-span-2"><Field label="What would you like to see? (optional)" htmlFor="demo-message"><textarea id="demo-message" rows={3} maxLength={1000} className="input" value={message} onChange={(x) => onMessage(x.target.value)} /></Field></div>
      {send.error && !Object.keys(e).length && <div className="sm:col-span-2"><Alert tone="error">{errorMessage(send.error)}</Alert></div>}
      <Button type="submit" size="lg" className="sm:col-span-2 sm:justify-self-start" loading={send.isPending}>Send request</Button>
    </form>
  );
}
