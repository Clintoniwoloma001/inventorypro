import { useQuery, useQueryClient } from "@tanstack/react-query";
import { ArrowLeft } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { Alert, Button, Card, Dialog, Input, PageHeader, Spinner } from "../../components/ui";
import { errorMessage, get, post } from "../../lib/api";
import type { Page } from "../../lib/types";
import { generatePassword } from "../app/Team";
import { Facts, useH } from "./kit";
import { suggestRole } from "./staffList";

interface Person { id: number; fullName: string; jobTitle: string | null; departmentName: string | null; email: string | null }
interface Role { id: number; code: string; name: string; description: string | null }
/** The roles somebody can be given, which is every one but the owner's. */
export const useGivable = (on = true) => useQuery({ queryKey: ["roles"], queryFn: () => get<{ roles: Role[] }>("/api/roles"), enabled: on, select: (d) => d.roles.filter((r) => r.code !== "BUSINESS_OWNER") });
const create = (id: number, body: object) => post<{ joined: boolean }>(`/api/hospital/staff/${id}/account`, body);

/** One person: any roles, and an invitation or a temporary password. */
export function GiveAccount({ person, onClose }: { person: Person; onClose: () => void }) {
  const qc = useQueryClient();
  const roles = useGivable();
  const [email, setEmail] = useState(person.email ?? "");
  const [chosen, setChosen] = useState<number[] | null>(null);
  const [way, setWay] = useState<"invite" | "password">("invite");
  const [password] = useState(generatePassword);
  const [made, setMade] = useState<{ joined: boolean } | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const picked = chosen ?? (roles.data ?? []).filter((r) => r.code === suggestRole(person.jobTitle)).map((r) => r.id);
  const save = async () => {
    setBusy(true); setError(null);
    try { setMade(await create(person.id, { email: email.trim(), roleIds: picked, temporaryPassword: way === "password" ? password : null })); await qc.invalidateQueries({ queryKey: ["hospital"] }); await qc.invalidateQueries({ queryKey: ["staff"] }); } catch (e) { setError(e); }
    setBusy(false);
  };
  if (made) return (
    <Dialog open onClose={onClose} title="Account created" footer={<Button onClick={onClose}>Done</Button>}>
      {made.joined ? <Alert tone="success">{person.fullName} already signed in here with that address. That account is now joined to their staff record, and its roles are unchanged.</Alert>
        : way === "invite" ? <Alert tone="success">{person.fullName} will get an email to choose a password. The link works for 7 days.</Alert>
        : <div className="flex flex-col gap-4"><Alert tone="success">Give {person.fullName} these details in private. They choose their own password when they first sign in.</Alert><Facts items={[["Sign in at", `${window.location.origin}/hospital/login`], ["Email", email], ["Temporary password", <span key="p" className="font-mono">{password}</span>]]} /></div>}
    </Dialog>
  );
  return (
    <Dialog open onClose={onClose} size="lg" title={`Create an account for ${person.fullName}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={busy} disabled={!email.trim() || !picked.length} onClick={() => void save()}>{way === "invite" ? "Create and send invitation" : "Create account"}</Button></>}>
      <div className="flex flex-col gap-5">
        <Input label="Email" type="email" value={email} onChange={(e) => setEmail(e.target.value)} hint="They sign in with this address." />
        <fieldset><legend className="mb-2 text-sm font-semibold text-navy">What they can do</legend>{roles.isLoading ? <Spinner /> : <div className="grid gap-2 sm:grid-cols-2">{roles.data?.map((r) => <label key={r.id} className={`flex cursor-pointer gap-3 rounded-xl p-3 ring-1 ${picked.includes(r.id) ? "bg-emerald-50/70 ring-emerald" : "ring-line hover:bg-cloud"}`}><input type="checkbox" className="mt-1" checked={picked.includes(r.id)} onChange={() => setChosen(picked.includes(r.id) ? picked.filter((x) => x !== r.id) : [...picked, r.id])} /><span><span className="block text-sm font-semibold text-navy">{r.name}</span><span className="block text-xs text-slate">{r.description}</span></span></label>)}</div>}</fieldset>
        <fieldset><legend className="mb-2 text-sm font-semibold text-navy">How they first sign in</legend><div className="flex flex-col gap-2 text-sm"><label className="flex items-center gap-2"><input type="radio" name="way" checked={way === "invite"} onChange={() => setWay("invite")} />Email them an invitation to choose a password</label><label className="flex items-center gap-2"><input type="radio" name="way" checked={way === "password"} onChange={() => setWay("password")} />Give them a temporary password myself</label></div></fieldset>
        {error != null && <Alert tone="error">{errorMessage(error)}</Alert>}
      </div>
    </Dialog>
  );
}

/** Everybody on the register who cannot sign in yet, for example after bringing in a list. */
export function StaffAccounts() {
  const qc = useQueryClient();
  const roles = useGivable();
  const q = useH<Page<Person>>("/staff?status=ACTIVE&withoutAccount=true&size=100");
  const [emails, setEmails] = useState<Record<number, string>>({});
  const [role, setRole] = useState<Record<number, string>>({});
  const [off, setOff] = useState<number[]>([]);
  const [wrong, setWrong] = useState<Record<number, string>>({});
  const [progress, setProgress] = useState<[number, number] | null>(null);
  const [made, setMade] = useState(0);
  if (q.isLoading || roles.isLoading) return <Spinner />;
  if (q.error || !q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const people = q.data.items, byCode = new Map((roles.data ?? []).map((r) => [r.code, String(r.id)]));
  const emailOf = (p: Person) => emails[p.id] ?? p.email ?? "", roleOf = (p: Person) => role[p.id] ?? byCode.get(suggestRole(p.jobTitle)) ?? "";
  const chosen = people.filter((p) => !off.includes(p.id) && emailOf(p).trim() && roleOf(p));
  const go = async () => {
    setWrong({}); let n = 0, ok = 0; const bad: Record<number, string> = {};
    setProgress([0, chosen.length]);
    for (const p of chosen) {
      try { await create(p.id, { email: emailOf(p).trim(), roleIds: [Number(roleOf(p))], temporaryPassword: null }); ok++; } catch (e) { bad[p.id] = errorMessage(e); }
      setProgress([++n, chosen.length]);
    }
    setMade((m) => m + ok); setWrong(bad); setProgress(null);
    await qc.invalidateQueries({ queryKey: ["hospital"] }); await qc.invalidateQueries({ queryKey: ["staff"] });
  };
  return (
    <>
      <Link to="/hospital/staff" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Staff</Link>
      <PageHeader title="Create accounts" description="Staff who cannot sign in yet. Each gets an email to choose their own password." />
      {made > 0 && <div className="mb-6"><Alert tone="success" title={`${made} ${made === 1 ? "account" : "accounts"} created`}>Their invitations are on the way.</Alert></div>}
      {Object.keys(wrong).length > 0 && <div className="mb-6"><Alert tone="warning" title={`${Object.keys(wrong).length} could not be created`}>The reason is under each name.</Alert></div>}
      <Card title={q.data.total ? `${q.data.total} without an account` : undefined} description={q.data.total > people.length ? "The first 100 are shown. The rest follow once these are done." : undefined}>
        {!people.length ? <p className="text-sm text-slate">Everybody on the staff register has an account.</p> : <>
          <p className="mb-4 text-sm">Roles are suggested from job titles. Check each one: it decides what the person can see and do.</p>
          <ul className="divide-y divide-line">{people.map((p) => (
            <li key={p.id} className="grid items-center gap-2 py-3 sm:grid-cols-[1.3fr_1.3fr_1fr] sm:gap-4">
              <label className="flex items-start gap-3 text-sm"><input type="checkbox" className="mt-1 size-4 accent-[var(--color-emerald)]" checked={!off.includes(p.id)} onChange={() => setOff((o) => (o.includes(p.id) ? o.filter((x) => x !== p.id) : [...o, p.id]))} /><span><b className="text-navy">{p.fullName}</b><span className="block text-xs text-slate">{[p.jobTitle, p.departmentName].filter(Boolean).join(" · ") || "No job title"}</span>{wrong[p.id] && <span className="block text-xs text-danger">{wrong[p.id]}</span>}</span></label>
              <input type="email" className="input py-2 text-sm" aria-label={`Email of ${p.fullName}`} placeholder="Email needed" value={emailOf(p)} onChange={(e) => setEmails({ ...emails, [p.id]: e.target.value })} />
              <select className="input py-2 text-sm" aria-label={`Role of ${p.fullName}`} value={roleOf(p)} onChange={(e) => setRole({ ...role, [p.id]: e.target.value })}>{(roles.data ?? []).map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}</select>
            </li>))}</ul>
          <div className="mt-5 flex flex-wrap items-center justify-end gap-3">{progress ? <p className="text-sm text-slate">Creating {progress[0]} of {progress[1]}. Keep this page open.</p> : people.length - off.length > chosen.length && <p className="text-sm text-slate">{people.length - off.length - chosen.length} need an email address first.</p>}<Button loading={!!progress} disabled={!chosen.length} onClick={() => void go()}>Create {chosen.length} {chosen.length === 1 ? "account" : "accounts"}</Button></div>
        </>}
      </Card>
    </>
  );
}
