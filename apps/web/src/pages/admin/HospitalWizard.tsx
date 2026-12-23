import clsx from "clsx";
import { useAdminSession } from "../../lib/session";
import { HereButton } from "../../components/geofence/HereButton";
import { Check, Plus, Trash2 } from "lucide-react";
import { lazy, Suspense, useMemo, useState } from "react";
import { useNavigate } from "react-router-dom";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { useToast } from "../../components/kit";
import { Alert, Button, Card, Input, PageHeader, Select, Spinner, Toggle } from "../../components/ui";
import { ApiError, api, errorMessage, upload } from "../../lib/api";
import { money, titleCase } from "../../lib/format";
import { parsePoint, type Point } from "../../lib/geofence";
import { Facts, Fields, bodyFrom, valuesFrom, type F } from "../hospital/kit";
import { detailFields, useAdmin } from "./shared";
import { FEATURES, LIMITS, type Plan } from "./Plans";

const FenceMap = lazy(() => import("../../components/geofence/FenceMap"));
const STEPS = ["Hospital", "Owner", "Subscription", "Branding", "Setup", "Check and create"];
const DEPARTMENTS: [string, string][] = [["ADMIN", "Administration"], ["OPD", "Outpatients"], ["WARD", "Wards"], ["PHARM", "Pharmacy"], ["LAB", "Laboratory"], ["THEATRE", "Theatre"], ["RAD", "Radiology"], ["MAT", "Maternity"], ["ER", "Emergency"], ["STORES", "Stores"], ["ACCT", "Accounts"], ["SEC", "Security"]];
const PERSON: F[] = [{ name: "fullName", label: "Full name", required: true }, { name: "email", label: "Email", type: "email", required: true }, { name: "phone", label: "Phone", type: "tel" }];
const BRAND: F[] = [
  { name: "displayName", label: "Name shown in the app" }, { name: "slug", label: "Sign-in address", required: true, hint: "Small letters, digits and hyphens. It ends the hospital's own sign-in link." },
  { name: "primaryColour", label: "Main colour", type: "colour" }, { name: "accentColour", label: "Button colour", type: "colour" }, { name: "secondaryColour", label: "Sign-in page colour", type: "colour" },
  { name: "sidebarStyle", label: "Sidebar", type: "select", required: true, options: [["DARK", "Main colour"], ["LIGHT", "White"], ["BRAND", "Button colour"]] }, { name: "loginHeading", label: "Sign-in heading" }, { name: "loginMessage", label: "Sign-in message" },
];
const HOSPITAL = detailFields(true);
const slugOf = (name: string) => name.toLowerCase().normalize("NFKD").replace(/[^a-z0-9]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 60);
interface Area extends Point { name: string; building: string; radiusM: number }

export default function HospitalWizard() {
  const nav = useNavigate();
  const qc = useQueryClient();
  const toast = useToast();
  const { me } = useAdminSession();
  const plans = useAdmin<Plan[]>("/plans");
  const [step, setStep] = useState(0);
  const [h, setH] = useState(() => valuesFrom(HOSPITAL, null, { hospitalType: "GENERAL", country: "NG", timezone: "Africa/Lagos" }));
  const [owner, setOwner] = useState(() => valuesFrom(PERSON, null));
  const [hasAdmin, setHasAdmin] = useState(false);
  const [admin, setAdmin] = useState(() => valuesFrom(PERSON, null));
  const [planId, setPlanId] = useState("");
  const [cycle, setCycle] = useState("MONTHLY");
  const [start, setStart] = useState("PLAN");
  const [endsOn, setEndsOn] = useState("");
  const [why, setWhy] = useState("");
  const [modules, setModules] = useState<Record<string, boolean>>({});
  const [brand, setBrand] = useState(() => valuesFrom(BRAND, null, { primaryColour: "#0b2545", secondaryColour: "#0b8a94", accentColour: "#0b8a94", sidebarStyle: "DARK" }));
  const [slugEdited, setSlugEdited] = useState(false);
  const [images, setImages] = useState<{ logo?: File; favicon?: File }>({});
  const [departments, setDepartments] = useState<Record<string, string>>(() => Object.fromEntries(DEPARTMENTS.slice(0, 5)));
  const [other, setOther] = useState("");
  const [areas, setAreas] = useState<Area[]>([]);
  const [picked, setPicked] = useState(0);
  const [coords, setCoords] = useState("");
  const [focus, setFocus] = useState(0);
  const forSale = plans.data?.filter((p) => p.product === "HOSPITAL" && p.status === "ACTIVE" && (p.billingType !== "LIFETIME" || me?.role === "SUPER_ADMIN")) ?? [];
  const plan = forSale.find((p) => String(p.id) === planId);
  const slug = slugEdited ? String(brand.slug) : slugOf(String(h.name));
  const isOn = (k: string) => modules[k] ?? !!plan?.features[k];
  const fences = useMemo(() => areas.map((a, i) => ({ ...a, key: String(i), id: i, active: true })), [areas]);

  const create = useMutation({
    mutationFn: async () => {
      const changed = Object.fromEntries(Object.entries(modules).filter(([k, v]) => v !== !!plan?.features[k]));
      const made = await api<{ tenantId: number }>("POST", "/api/platform/hospitals", { realm: "admin", body: {
        hospital: bodyFrom(HOSPITAL, h), owner: bodyFrom(PERSON, owner), administrator: hasAdmin ? bodyFrom(PERSON, admin) : null, planId: Number(planId), billingCycle: plan?.billingType === "LIFETIME" ? "LIFETIME" : cycle, start,
        endsOn: start === "PLAN" ? null : endsOn, startReason: start === "PLAN" ? null : why, branding: { ...bodyFrom(BRAND, brand), slug }, modules: Object.keys(changed).length ? changed : null,
        departments: Object.entries(departments).map(([code, name]) => ({ code, name })), locations: areas.map((a) => ({ ...a, building: a.building || null })),
      } });
      // The pictures need the hospital to exist. If one is refused, the hospital is still there and the picture can be added on its page.
      const refused: string[] = [];
      for (const k of ["logo", "favicon"] as const) if (images[k]) await upload(`/api/platform/tenants/${made.tenantId}/branding/${k}`, images[k], "file", "admin").catch((e) => refused.push(`${k === "logo" ? "Logo" : "Browser icon"}: ${errorMessage(e)}`));
      return { ...made, refused };
    },
    onSuccess: (r) => {
      qc.invalidateQueries({ queryKey: ["admin"] });
      toast({ tone: "success", title: "Hospital created", body: "The owner has been sent a link to choose a password." });
      if (r.refused.length) toast({ tone: "error", title: "A picture was not saved", body: r.refused.join(" ") });
      nav(`/admin/tenants/${r.tenantId}`);
    },
  });
  const fe = create.error instanceof ApiError ? create.error.fields : {};
  const under = (p: string) => Object.fromEntries(Object.entries(fe).filter(([k]) => k.startsWith(p + ".")).map(([k, v]) => [k.slice(p.length + 1), v]));

  const next = () => { setStep((s) => Math.min(s + 1, STEPS.length - 1)); window.scrollTo({ top: 0 }); };
  const addArea = (p: Point, radiusM = 100) => { setAreas((a) => [...a, { name: a.length ? `Area ${a.length + 1}` : "Main entrance", building: "", radiusM, latitude: Number(p.latitude.toFixed(7)), longitude: Number(p.longitude.toFixed(7)) }]); setPicked(areas.length); };
  const change = (i: number, x: Partial<Area>) => setAreas((a) => a.map((v, n) => (n === i ? { ...v, ...x } : v)));
  const typed = parsePoint(coords);
  return (
    <>
      <PageHeader title="New hospital" description="Nothing is saved until the last step. The owner chooses their own password from an emailed link." />
      <ol className="mb-6 grid grid-cols-6 gap-1.5" aria-label="Steps">
        {STEPS.map((s, i) => (
          <li key={s}><button type="button" disabled={i > step} onClick={() => setStep(i)} aria-current={i === step ? "step" : undefined} className="w-full text-left disabled:cursor-default">
            <span className={clsx("block h-1.5 rounded-full", i <= step ? "bg-emerald" : "bg-line")} />
            <span className={clsx("mt-2 hidden items-center gap-1 text-sm font-semibold md:flex", i === step ? "text-navy" : "text-slate")}>{i < step && <Check className="size-4" aria-hidden />}{s}</span>
          </button></li>
        ))}
      </ol>
      <p className="mb-3 text-sm font-semibold text-slate md:hidden">Step {step + 1} of {STEPS.length}: {STEPS[step]}</p>
      <form onSubmit={(e) => { e.preventDefault(); if (step < STEPS.length - 1) next(); else create.mutate(); }} className="flex flex-col gap-6">
        {step === 0 && <Card title="About the hospital"><Fields fields={HOSPITAL} values={h} set={setH} errors={under("hospital")} /><p className="mt-4 text-sm text-slate">Amounts are kept in Nigerian naira.</p></Card>}
        {step === 1 && <>
          <Card title="Hospital owner" description="Has full access to this hospital. An email address can belong to one organisation only."><Fields fields={PERSON} values={owner} set={setOwner} errors={under("owner")} /></Card>
          <Card title="Hospital administrator"><Toggle checked={hasAdmin} onChange={setHasAdmin} label="Invite an administrator too" description="Runs the hospital day to day. More can be added later." />{hasAdmin && <div className="mt-5"><Fields fields={PERSON} values={admin} set={setAdmin} errors={under("administrator")} /></div>}</Card>
        </>}
        {step === 2 && <>
          <Card title="Subscription">{plans.isLoading ? <Spinner /> : <div className="grid gap-4 sm:grid-cols-2">
            <Select label="Plan" required value={planId} onChange={(e) => { setPlanId(e.target.value); setModules({}); if (forSale.find((p) => String(p.id) === e.target.value)?.billingType === "LIFETIME") setStart("PLAN"); }}><option value="">Choose a plan</option>{forSale.map((p) => <option key={p.id} value={p.id}>{p.name}{p.billingType === "RECURRING" ? `, ${money(p.monthlyPrice)} a month` : " (no payment ever)"}</option>)}</Select>
            {plan?.billingType !== "LIFETIME" && <Select label="Billing" value={cycle} onChange={(e) => setCycle(e.target.value)}><option value="MONTHLY">Monthly</option><option value="ANNUAL">Annual{plan ? `, ${money(plan.annualPrice)} a year` : ""}</option></Select>}
            {plan?.billingType === "LIFETIME" ? <div className="sm:col-span-2"><Alert tone="info" title="Lifetime plan">This hospital will never be asked to pay a subscription, and its plan never expires. Only a Super Admin can give it.</Alert></div> : <Select label="How it starts" value={start} onChange={(e) => setStart(e.target.value)}><option value="PLAN">{plan?.trialDays ? `The plan's ${plan.trialDays}-day free trial` : "Waiting for the first payment"}</option><option value="TRIAL">A free trial until a day I choose</option><option value="ACTIVE">Active until a day I choose</option></Select>}
            {start !== "PLAN" && <><Input label="Last day" type="date" required value={endsOn} onChange={(e) => setEndsOn(e.target.value)} error={fe.endsOn} /><div className="sm:col-span-2"><Input label="Reason" required minLength={3} value={why} onChange={(e) => setWhy(e.target.value)} hint={start === "ACTIVE" ? "This records no payment. Record money received on the hospital's page." : undefined} /></div></>}
          </div>}</Card>
          {plan && <Card title="Modules" description="These follow the plan. Change one only for a special agreement."><div className="grid gap-5 md:grid-cols-2">{Object.entries(FEATURES.HOSPITAL).map(([k, l]) => <Toggle key={k} label={l} checked={isOn(k)} onChange={(v) => setModules({ ...modules, [k]: v })} description={isOn(k) !== !!plan.features[k] ? "Different from the plan" : undefined} />)}</div></Card>}
        </>}
        {step === 3 && <Card title="Branding" description="The hospital sees its own name, logo and colours. It can be changed at any time.">
          <Fields fields={BRAND} values={{ ...brand, slug }} set={(v) => { if (v.slug !== slug) setSlugEdited(true); setBrand(v); }} errors={under("branding")} />
          <div className="mt-5 grid gap-4 sm:grid-cols-2">{([["logo", "Logo"], ["favicon", "Browser icon"]] as const).map(([k, l]) => <div key={k}><label className="label" htmlFor={`pic-${k}`}>{l} (optional)</label><input id={`pic-${k}`} type="file" accept="image/png,image/jpeg,image/webp" className="input py-2" onChange={(e) => { const f = e.target.files?.[0]; if (f && f.size > 2 * 1024 * 1024) { e.target.value = ""; toast({ tone: "error", title: "Choose a picture of up to 2 MB" }); return; } setImages({ ...images, [k]: f }); }} />{images[k] && <p className="mt-1 text-sm text-slate">{images[k].name} will be added</p>}</div>)}</div>
        </Card>}
        {step === 4 && <>
          <Card title="Departments" description="Tick what the hospital has. Names can be changed later.">
            <div className="flex flex-wrap gap-2">{Object.entries({ ...Object.fromEntries(DEPARTMENTS), ...departments }).map(([code, name]) => { const on = code in departments; return <button key={code} type="button" aria-pressed={on} onClick={() => { const d = { ...departments }; if (on) delete d[code]; else d[code] = name; setDepartments(d); }} className={clsx("inline-flex min-h-10 items-center gap-1.5 rounded-full px-4 text-sm font-semibold ring-1", on ? "bg-emerald text-white ring-emerald" : "bg-white text-slate ring-line hover:text-navy")}>{on && <Check className="size-4" aria-hidden />}{name}</button>; })}</div>
            <div className="mt-4 flex max-w-md items-end gap-2"><div className="flex-1"><Input label="Another department" value={other} onChange={(e) => setOther(e.target.value)} /></div><Button type="button" variant="secondary" disabled={other.trim().length < 2} onClick={() => { const code = other.toUpperCase().replace(/[^A-Z0-9]+/g, "").slice(0, 12) || `DEPT${Object.keys(departments).length + 1}`; setDepartments({ ...departments, [code.length < 2 ? `${code}1` : code]: other.trim() }); setOther(""); }}>Add</Button></div>
          </Card>
          <Card title="Where staff clock in" description="Click the map to add an area, then drag its centre to move it or its edge to change the radius. The hospital can do this later too.">
            <div className="grid gap-4 lg:grid-cols-[320px_minmax(0,1fr)]">
              <div className="flex flex-col gap-4">
                <HereButton className="w-full" onSet={(p, r) => { addArea(p, r); setFocus(focus + 1); }} />
                <div className="flex items-end gap-2"><div className="flex-1"><Input label="Or paste coordinates" placeholder="6.5244, 3.3792" value={coords} onChange={(e) => setCoords(e.target.value)} /></div><Button type="button" variant="secondary" disabled={!typed} onClick={() => { if (typed) { addArea(typed); setCoords(""); setFocus(focus + 1); } }}><Plus className="size-4" aria-hidden />Add</Button></div>
                {areas.map((a, i) => (
                  <div key={i} className={clsx("flex flex-col gap-3 rounded-xl p-4 ring-1", i === picked ? "ring-2 ring-emerald" : "ring-line")} onFocus={() => setPicked(i)}>
                    <Input label="Name" required value={a.name} onChange={(e) => change(i, { name: e.target.value })} /><Input label="Building" value={a.building} onChange={(e) => change(i, { building: e.target.value })} />
                    <Input label="Radius in metres" type="number" required min={10} max={5000} value={a.radiusM} onChange={(e) => change(i, { radiusM: Number(e.target.value) })} />
                    <Button type="button" size="sm" variant="ghost" className="self-start" onClick={() => { setAreas(areas.filter((_, n) => n !== i)); setPicked(0); }}><Trash2 className="size-4" aria-hidden />Remove</Button>
                  </div>
                ))}
              </div>
              <Suspense fallback={<Spinner />}><FenceMap className="h-[420px] rounded-xl" fences={fences} selected={areas.length ? String(picked) : null} editable onSelect={(k) => setPicked(Number(k))} onPick={(p) => addArea(p)} onMove={(p) => change(picked, { latitude: Number(p.latitude.toFixed(7)), longitude: Number(p.longitude.toFixed(7)) })} onResize={(r) => change(picked, { radiusM: Math.round(r) })} focus={{ n: focus, on: "all" }} /></Suspense>
            </div>
          </Card>
        </>}
        {step === 5 && <Card title="Check before creating">
          <Facts items={[["Hospital", String(h.name)], ["Contact", `${h.phone}, ${h.email}`], ["Address", [h.addressLine, h.city, h.state].filter(Boolean).join(", ")], ["Owner", `${owner.fullName}, ${owner.email}`], ["Administrator", hasAdmin ? `${admin.fullName}, ${admin.email}` : "None yet"],
            ["Plan", plan && `${plan.name}${plan.billingType === "LIFETIME" ? "" : `, ${titleCase(cycle)}`}`], ["Starts as", plan?.billingType === "LIFETIME" ? "Active for life, no payments" : start === "PLAN" ? (plan?.trialDays ? `${plan.trialDays}-day free trial` : "Waiting for payment") : `${start === "TRIAL" ? "Free trial" : "Active"} until ${endsOn}`], ["Sign-in link", `${location.host}/hospital/login/${slug}`],
            ["People and storage", plan && Object.entries(LIMITS).map(([k, l]) => `${l}: ${(plan.limits[k] ?? -1) === -1 ? "unlimited" : plan.limits[k]}`).join(", ")], ["Departments", Object.values(departments).join(", ") || "None yet"], ["Attendance areas", areas.map((a) => `${a.name} (${a.radiusM} m)`).join(", ") || "None yet"]]} />
        </Card>}
        {create.error && <Alert tone="error" title="The hospital was not created">{errorMessage(create.error)}{Object.keys(fe).length > 0 && <ul className="mt-1 list-disc pl-5">{Object.entries(fe).map(([k, v]) => <li key={k}>{titleCase(k.split(".").pop()!.replace(/([A-Z])/g, " $1"))}: {v}</li>)}</ul>}</Alert>}
        <div className="flex justify-between gap-3">
          <Button type="button" variant="secondary" onClick={() => (step ? setStep(step - 1) : nav(-1))}>{step ? "Back" : "Cancel"}</Button>
          <Button type="submit" loading={create.isPending} disabled={step === 5 && !plan}>{step === 5 ? "Create hospital and invite owner" : "Continue"}</Button>
        </div>
      </form>
    </>
  );
}
