import { zodResolver } from "@hookform/resolvers/zod";
import { useQuery } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { useForm } from "react-hook-form";
import { Link, Navigate, useLocation, useNavigate, useSearchParams } from "react-router-dom";
import { z } from "zod";
import { Alert, Button, Input, Select } from "../../components/ui";
import { ApiError, api, get, post } from "../../lib/api";
import { money } from "../../lib/format";
import { homeFor, useUserSession } from "../../lib/session";
import { AuthShell } from "../admin/AuthShell";
import type { Plan } from "../admin/Plans";
import { InstallButton } from "../../pwa/InstallButton";
import { ProductSwitch, SignedInElsewhere, type Product, type SignInState } from "./ProductSwitch";

const loginSchema = z.object({ email: z.email("Enter your email address"), password: z.string().min(1, "Enter your password") });

export function Login() {
  const { me, login } = useUserSession();
  const nav = useNavigate();
  const [error, setError] = useState<string | null>(null);
  const asked = useLocation().state as SignInState | null;
  const f = useForm({ resolver: zodResolver(loginSchema), defaultValues: { email: asked?.email ?? "", password: "" } });
  if (me?.product === "HOSPITAL" && asked?.chosen) return <SignedInElsewhere me={me} />;
  if (me) return <Navigate to={homeFor(me)} replace />;
  return (
    <AuthShell title="Sign in" subtitle={<>New to InventryPro? <Link className="font-semibold text-emerald-600 hover:underline" to="/register">Start a free trial</Link></>}>
      <div className="mb-5"><ProductSwitch current="BUSINESS" email={f.watch("email")} /></div>
      <form noValidate className="space-y-4" onSubmit={f.handleSubmit(async (v) => {
        setError(null);
        try {
          nav(homeFor(await login(v.email, v.password)), { replace: true });
        } catch (e) {
          setError(e instanceof ApiError ? e.message : "Could not sign in.");
        }
      })}>
        {error && <Alert tone="error">{error}</Alert>}
        <Input label="Email" type="email" autoComplete="username" {...f.register("email")} error={f.formState.errors.email?.message} />
        <Input label="Password" type="password" autoComplete="current-password" {...f.register("password")} error={f.formState.errors.password?.message} />
        <div className="text-right text-sm"><Link to="/app/forgot-password" className="text-slate hover:text-navy">Forgot your password?</Link></div>
        <Button type="submit" className="w-full" loading={f.formState.isSubmitting}>Sign in</Button>
        <InstallButton block variant="ghost" />
      </form>
    </AuthShell>
  );
}

const registerSchema = z.object({
  businessName: z.string().trim().min(2, "Enter your business name"),
  businessType: z.string(),
  businessEmail: z.email("Enter the business email"),
  phone: z.string().regex(/^[+0-9 ()-]{7,40}$/, "Enter a valid phone number"),
  addressLine: z.string().trim().min(3, "Enter the business address"),
  city: z.string().trim().min(2, "Enter the city"),
  state: z.string().trim().min(2, "Enter the state"),
  fullName: z.string().trim().min(2, "Enter your full name"),
  email: z.email("Enter your email address"),
  password: z.string().min(10, "Use at least 10 characters"),
  planId: z.string().min(1, "Choose a plan"),
  billingCycle: z.enum(["MONTHLY", "ANNUAL"]),
  acceptTerms: z.literal(true, { error: "Accept the terms to continue" }),
});
type RegisterForm = z.input<typeof registerSchema>;

export function Register() {
  const { me, adopt } = useUserSession();
  const [params] = useSearchParams();
  const nav = useNavigate();
  const plans = useQuery({ queryKey: ["public", "plans"], queryFn: () => get<Plan[]>("/api/public/plans") });
  const info = useQuery({ queryKey: ["public", "info"], queryFn: () => get<{ registrationOpen: boolean; supportEmail: string }>("/api/public/info") });
  const [error, setError] = useState<ApiError | null>(null);
  const f = useForm<RegisterForm>({
    resolver: zodResolver(registerSchema),
    defaultValues: { businessType: "SOLE_PROPRIETORSHIP", billingCycle: "MONTHLY", planId: "", acceptTerms: false as unknown as true },
  });
  useEffect(() => {
    if (plans.data && !f.getValues("planId")) {
      const wanted = plans.data.find((p) => p.code === params.get("plan")) ?? plans.data[0];
      if (wanted) f.setValue("planId", String(wanted.id));
    }
  }, [plans.data, params, f]);
  if (me) return <Navigate to="/app" replace />;
  const e = f.formState.errors;
  const fe = error?.fields ?? {};
  const chosen = plans.data?.find((p) => String(p.id) === f.watch("planId"));
  if (info.data && !info.data.registrationOpen) {
    return <AuthShell title="Registration is paused"><Alert tone="info">New sign-ups are paused for now. Contact {info.data.supportEmail || "InventryPro support"} to get started.</Alert></AuthShell>;
  }
  return (
    <AuthShell wide title="Start your free trial" subtitle={<>Already registered? <Link className="font-semibold text-emerald-600 hover:underline" to="/login">Sign in</Link></>}>
      <form noValidate className="space-y-6" onSubmit={f.handleSubmit(async (v) => {
        setError(null);
        try {
          const r = await post<{ accessToken: string }>("/api/public/register", {
            business: { name: v.businessName, businessType: v.businessType, industry: "SOLAR_ELECTRICAL", email: v.businessEmail, phone: v.phone, addressLine: v.addressLine,
              city: v.city, state: v.state, country: "NG", currency: "NGN", vatRegistered: false },
            administrator: { fullName: v.fullName, email: v.email, phone: v.phone, password: v.password },
            branch: { name: "Head Office", addressLine: v.addressLine, city: v.city, state: v.state },
            planId: Number(v.planId), billingCycle: v.billingCycle, acceptTerms: v.acceptTerms,
          });
          await adopt(r.accessToken);
          nav("/app", { replace: true });
        } catch (err) {
          setError(err instanceof ApiError ? err : new ApiError(0, "ERROR", "Could not register."));
        }
      })}>
        <fieldset className="grid gap-4 sm:grid-cols-2">
          <legend className="mb-3 font-display font-bold text-navy">Your business</legend>
          <Input label="Business name" {...f.register("businessName")} error={e.businessName?.message ?? fe["business.name"]} />
          <Select label="Type of business" {...f.register("businessType")}>
            <option value="SOLE_PROPRIETORSHIP">Sole proprietorship / business name</option>
            <option value="PARTNERSHIP">Partnership</option>
            <option value="LIMITED_COMPANY">Limited company</option>
            <option value="COOPERATIVE">Cooperative</option>
            <option value="OTHER">Other</option>
          </Select>
          <Input label="Business email" type="email" {...f.register("businessEmail")} error={e.businessEmail?.message ?? fe["business.email"]} />
          <Input label="Phone" type="tel" {...f.register("phone")} error={e.phone?.message ?? fe["business.phone"]} />
          <div className="sm:col-span-2"><Input label="Address" {...f.register("addressLine")} error={e.addressLine?.message} /></div>
          <Input label="City" {...f.register("city")} error={e.city?.message} />
          <Input label="State" {...f.register("state")} error={e.state?.message} />
        </fieldset>
        <fieldset className="grid gap-4 sm:grid-cols-2">
          <legend className="mb-3 font-display font-bold text-navy">You</legend>
          <Input label="Full name" autoComplete="name" {...f.register("fullName")} error={e.fullName?.message} />
          <Input label="Email for signing in" type="email" autoComplete="username" {...f.register("email")} error={e.email?.message ?? fe["administrator.email"]} />
          <div className="sm:col-span-2">
            <Input label="Password" type="password" autoComplete="new-password" hint="At least 10 characters. A short sentence is easy to remember and hard to guess."
              {...f.register("password")} error={e.password?.message ?? (error?.code === "WEAK_PASSWORD" ? error.message : undefined)} />
          </div>
        </fieldset>
        <fieldset className="grid gap-4 sm:grid-cols-2">
          <legend className="mb-3 font-display font-bold text-navy">Plan</legend>
          <Select label="Plan" {...f.register("planId")} error={e.planId?.message}>
            {plans.data?.map((p) => <option key={p.id} value={p.id}>{p.name}: {money(p.monthlyPrice)}/month</option>)}
          </Select>
          <Select label="Pay" {...f.register("billingCycle")} hint={chosen ? `Free for ${chosen.trialDays} days, then ${money(f.watch("billingCycle") === "ANNUAL" ? chosen.annualPrice : chosen.monthlyPrice)}.` : undefined}>
            <option value="MONTHLY">Monthly</option>
            <option value="ANNUAL">Annually</option>
          </Select>
        </fieldset>
        <label className="flex items-start gap-3 text-sm">
          <input type="checkbox" className="mt-0.5 size-4 accent-emerald" {...f.register("acceptTerms")} />
          <span>I accept the InventryPro terms of service and privacy policy.{e.acceptTerms && <span className="block text-danger">{e.acceptTerms.message}</span>}</span>
        </label>
        {error && <Alert tone="error">{error.message}</Alert>}
        <Button type="submit" size="lg" className="w-full" loading={f.formState.isSubmitting}>Create my account</Button>
      </form>
    </AuthShell>
  );
}

export function ForgotPassword({ product = "BUSINESS" }: { product?: Product }) {
  const [email, setEmail] = useState("");
  const [sent, setSent] = useState(false);
  const [busy, setBusy] = useState(false);
  return (
    <AuthShell product={product} title="Reset your password">
      {sent ? <Alert tone="success">If an account uses that address, we have sent a link to reset the password. It works for one hour.</Alert> : (
        <form className="space-y-4" onSubmit={async (e) => {
          e.preventDefault();
          setBusy(true);
          try { await post("/api/auth/password/forgot", { email }); setSent(true); } finally { setBusy(false); }
        }}>
          <Input label="Email" type="email" value={email} onChange={(e) => setEmail(e.target.value)} required />
          <Button type="submit" className="w-full" loading={busy}>Send reset link</Button>
        </form>
      )}
      <p className="mt-4 text-center text-sm"><Link to={product === "HOSPITAL" ? "/hospital/login" : "/app/login"} className="text-slate hover:text-navy">Back to sign in</Link></p>
    </AuthShell>
  );
}

export function ResetPassword() {
  const [params] = useSearchParams();
  const [password, setPassword] = useState("");
  const [done, setDone] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  return (
    <AuthShell title="Choose a password">
      {done ? <><Alert tone="success">Your password is set.</Alert><Link to="/login"><Button className="mt-4 w-full">Sign in</Button></Link></> : (
        <form className="space-y-4" onSubmit={async (e) => {
          e.preventDefault();
          setBusy(true);
          setError(null);
          try { await post("/api/auth/password/reset", { token: params.get("token"), password }); setDone(true); }
          catch (err) { setError(err instanceof ApiError ? err.message : "Could not set the password."); }
          finally { setBusy(false); }
        }}>
          {error && <Alert tone="error">{error}</Alert>}
          <Input label="New password" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} hint="At least 10 characters." />
          <Button type="submit" className="w-full" loading={busy}>Save password</Button>
        </form>
      )}
    </AuthShell>
  );
}

export function VerifyEmail() {
  const [params] = useSearchParams();
  const q = useQuery({ queryKey: ["verify", params.get("token")], queryFn: () => api("POST", "/api/auth/verify-email", { body: { token: params.get("token") } }), retry: false });
  return (
    <AuthShell title="Confirm your email">
      {q.isLoading ? <p className="text-slate">Checking the link…</p> : q.isError ? <Alert tone="error">{(q.error as ApiError).message}</Alert> : <Alert tone="success">Thank you. Your email address is confirmed.</Alert>}
      <Link to="/app"><Button variant="secondary" className="mt-4 w-full">Continue to InventryPro</Button></Link>
    </AuthShell>
  );
}
