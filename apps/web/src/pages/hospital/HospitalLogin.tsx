import { useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { Link, Navigate, useLocation, useParams } from "react-router-dom";
import { Alert, Button, Input } from "../../components/ui";
import { errorMessage, get } from "../../lib/api";
import { brandStyle, useTab } from "../../lib/branding";
import { homeFor, useUserSession } from "../../lib/session";
import { InstallButton } from "../../pwa/InstallButton";
import { ProductSwitch, SignedInElsewhere, type SignInState } from "../public/ProductSwitch";
import { HospitalMark } from "./HospitalMark";

interface Look { slug: string; name: string; primaryColour: string | null; secondaryColour: string | null; accentColour: string | null; loginHeading: string | null; loginMessage: string | null; contactLine: string | null; footerText: string | null; hasLogo: boolean; hasFavicon: boolean }

export function HospitalLogin() {
  const { slug } = useParams();
  const { me, login } = useUserSession();
  const location = useLocation();
  const asked = location.state as SignInState | null;
  const look = useQuery({ queryKey: ["public", "branding", slug], queryFn: () => get<Look>(`/api/public/branding/${slug}`), enabled: !!slug, retry: false }).data;
  const base = (import.meta.env.VITE_API_BASE_URL as string | undefined) ?? "";
  const [email, setEmail] = useState(asked?.email ?? "");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);
  useTab(look ? `Sign in, ${look.name}` : "Sign in, Hospital OS", look?.hasFavicon ? `${base}/api/public/branding/${slug}/favicon` : null);
  if (me) {
    if (me.product !== "HOSPITAL" && asked?.chosen) return <SignedInElsewhere me={me} />;
    const from = asked?.from;
    return <Navigate to={me.product === "HOSPITAL" && from?.startsWith("/hospital/") ? from : homeFor(me)} replace />;
  }
  const panel = look?.secondaryColour ? brandStyle({ primaryColour: look.secondaryColour }) : undefined;
  return (
    <div className="theme-hospital grid min-h-screen bg-white lg:grid-cols-[1fr_1.1fr]" style={brandStyle(look)}>
      <div className="flex flex-col justify-between gap-8 bg-navy p-6 text-white sm:p-10 lg:p-14" style={panel}>
        <Link to="/hospital" className="flex items-center gap-3 font-display text-lg font-extrabold">{look?.hasLogo ? <img src={`${base}/api/public/branding/${slug}/logo`} alt="" className="size-11 rounded-lg bg-white object-contain p-1" /> : <HospitalMark className="size-10" />}{look?.name ?? "Hospital OS"}</Link>
        <div className="max-w-md"><p className="font-display text-3xl font-extrabold leading-tight text-white sm:text-4xl">{look?.loginHeading ?? "Your hospital's working day, in one place."}</p><p className="mt-3 text-white/85">{look?.loginMessage ?? "Clock in, see your shifts, request leave and keep every department supplied."}</p></div>
        <p className="hidden text-sm text-white/75 lg:block">{look?.contactLine ?? "Hospital OS by InventryPro"}</p>
      </div>
      <main className="flex items-center justify-center px-5 py-10">
        <form className="flex w-full max-w-sm flex-col gap-4" onSubmit={async (e) => { e.preventDefault(); setError(null); setBusy(true); try { await login(email.trim(), password); } catch (x) { setError(errorMessage(x)); setBusy(false); } }}>
          <h1 className="text-2xl font-extrabold">Sign in</h1>
          <ProductSwitch current="HOSPITAL" email={email} />
          {slug && !look && <p className="sr-only" aria-live="polite">Standard sign-in page</p>}
          {error && <Alert tone="error">{error}</Alert>}
          <Input label="Email" type="email" autoComplete="username" required value={email} onChange={(e) => setEmail(e.target.value)} /><Input label="Password" type="password" autoComplete="current-password" required value={password} onChange={(e) => setPassword(e.target.value)} />
          <Button type="submit" size="lg" loading={busy}>Sign in</Button>
          <Link to="/hospital/forgot-password" className="text-center text-sm text-slate hover:text-navy">Forgot your password?</Link>
          <InstallButton block variant="ghost" />
        </form>
      </main>
    </div>
  );
}
