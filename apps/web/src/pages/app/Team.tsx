import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Activity, BarChart3, Building2, KeyRound, Mail, Pencil, Plus, ShieldCheck, Store, UserPlus } from "lucide-react";
import { useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { SearchBox, Table, Th, Tabs, useCan, useFeature, useLifetime, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, statusTone } from "../../components/ui";
import { errorMessage, get, post, put } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { WorkHere } from "../hospital/clinical/CareTeam";

// ------------------------------------------------------------------ types and data

export interface StaffRow {
  id: number;
  fullName: string;
  email: string;
  phone: string | null;
  status: "ACTIVE" | "INVITED" | "DISABLED";
  owner: boolean;
  allBranches: boolean;
  defaultBranchId: number | null;
  lastLoginAt: string | null;
  lockedUntil: string | null;
  mustChangePassword: boolean;
  createdAt: string;
  lastActivityAt: string | null;
  roles: { id: number; name: string }[];
  branchIds: number[];
}

interface RoleRow { id: number; code: string; name: string; description: string | null; systemRole: boolean; users: number; permissions: string[] }
interface Permission { code: string; module: string; description: string }
interface RolesResponse { roles: RoleRow[]; permissions: Permission[] }

export interface BranchRow {
  id: number;
  code: string;
  name: string;
  addressLine: string | null;
  city: string | null;
  state: string | null;
  phone: string | null;
  email: string | null;
  headOffice: boolean;
  status: "ACTIVE" | "RESERVED" | "INACTIVE";
  warehouses: { id: number; branchId: number; code: string; name: string; kind: "SHOP" | "WAREHOUSE"; defaultWarehouse: boolean; status: string }[];
}

export const useBranches = () => useQuery({ queryKey: ["branches"], queryFn: () => get<BranchRow[]>("/api/branches") });
const useStaff = (enabled = true) => useQuery({ queryKey: ["staff"], queryFn: () => get<StaffRow[]>("/api/users"), enabled });
const useRoles = (enabled = true) => useQuery({ queryKey: ["roles"], queryFn: () => get<RolesResponse>("/api/roles"), enabled });

/** Random, easy-to-read temporary password that meets the sign-in rules (10+ characters, varied). */
export function generatePassword() {
  const words = "Mango Kola Tiger River Cedar Lagos Delta Orbit Amber Falcon Palm Comet Ivory Jade Maple".split(" ");
  const n = new Uint32Array(4);
  crypto.getRandomValues(n);
  return `${words[n[0] % words.length]}-${words[n[1] % words.length]}-${String(n[2] % 9000 + 1000)}${"!#$%&*?"[n[3] % 7]}`;
}

const useDepartments = (on: boolean) => useQuery({ queryKey: ["hospital", "/departments"], queryFn: () => get<{ id: number; name: string }[]>("/api/hospital/departments"), enabled: on });

function limitText(limit?: { max: number; used: number }) {
  if (!limit || limit.max < 0 || limit.max >= 100000) return null;
  return `${limit.used} of ${limit.max} on your plan`;
}

// ------------------------------------------------------------------ page

type TabKey = "staff" | "branches" | "roles";

export function Team() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = (params.get("tab") as TabKey) ?? (can("users.manage") ? "staff" : "branches");
  return (
    <>
      <PageHeader title="Team and branches" description="Add branches, give each member of staff the roles and branches they work in, and see what they do." />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[
        { value: "staff", label: "Staff", hidden: !can("users.manage") },
        { value: "branches", label: "Branches and stores" },
        { value: "roles", label: "Roles and access", hidden: !can("users.manage") },
      ]} />
      {tab === "staff" && <StaffTab />}
      {tab === "branches" && <BranchesTab />}
      {tab === "roles" && <RolesTab />}
    </>
  );
}

// ------------------------------------------------------------------ staff

function StaffTab() {
  const { me, reload } = useUserSession();
  const hospital = me?.product === "HOSPITAL";
  const departments = useDepartments(hospital);
  const [joining, setJoining] = useState(false);
  const staff = useStaff();
  const branches = useBranches();
  const [q, setQ] = useState("");
  const [branch, setBranch] = useState("");
  const [editing, setEditing] = useState<StaffRow | "new" | null>(null);
  const [password, setPassword] = useState<StaffRow | null>(null);
  const toast = useToast();
  const names = useMemo(() => new Map((branches.data ?? []).map((b) => [b.id, b.name])), [branches.data]);
  const resend = useMutation({
    mutationFn: (u: StaffRow) => post(`/api/users/${u.id}/resend-invite`),
    onSuccess: (_, u) => toast({ tone: "success", title: "Invitation sent", body: `${u.fullName} will get a new email with a link to choose a password.` }),
    onError: (e) => toast({ tone: "error", title: "Could not send", body: errorMessage(e) }),
  });
  const term = q.trim().toLowerCase();
  const rows = (staff.data ?? []).filter((u) =>
    (!term || u.fullName.toLowerCase().includes(term) || u.email.toLowerCase().includes(term) || u.roles.some((r) => r.name.toLowerCase().includes(term)))
    && (!branch || u.allBranches || u.owner || u.branchIds.includes(Number(branch))));
  const limit = limitText(me?.entitlements.limits.MAX_USERS);
  return (
    <Card title="Staff" description={<>Everyone who can sign in{limit ? ` · ${limit}` : ""}. Roles decide what they can do; branches decide where.</>}
      actions={<>{hospital && !me?.employee && <Button variant="secondary" onClick={() => setJoining(true)}>Work as a doctor here</Button>}<Button onClick={() => setEditing("new")}><UserPlus className="size-4" />Add staff</Button></>}>
      <div className="mb-4 flex flex-wrap items-center gap-2">
        <SearchBox value={q} onChange={setQ} placeholder="Name, email or role" />
        <select className="input w-auto" aria-label="Branch" value={branch} onChange={(e) => setBranch(e.target.value)}>
          <option value="">All branches</option>
          {branches.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
        </select>
      </div>
      {staff.isLoading ? <Spinner /> : staff.isError ? <Alert tone="error">{errorMessage(staff.error)}</Alert> : (
        <Table empty={rows.length === 0 && <p className="py-10 text-center text-slate">No staff match.</p>}
          head={<><Th>Name</Th><Th>Roles</Th><Th>Branches</Th><Th>Status</Th><Th>Last signed in</Th><Th>Last activity</Th><Th /></>}>
          {rows.map((u) => {
            const locked = u.lockedUntil && new Date(u.lockedUntil) > new Date();
            return (
              <tr key={u.id} className="hover:bg-cloud/60">
                <td>
                  <p className="font-semibold text-navy">{u.fullName}{u.id === me?.user.id && <span className="ml-1.5 text-xs font-normal text-slate">(you)</span>}</p>
                  <p className="text-xs text-slate">{u.email}{u.phone ? ` · ${u.phone}` : ""}</p>
                </td>
                <td><div className="flex flex-wrap gap-1">{u.owner ? <Badge tone="navy">Owner</Badge> : u.roles.map((r) => <Badge key={r.id}>{r.name}</Badge>)}</div></td>
                <td className="text-slate">{u.allBranches || u.owner ? "All branches" : u.branchIds.map((id) => names.get(id) ?? `#${id}`).join(", ")}</td>
                <td>
                  <Badge tone={locked ? "red" : statusTone(u.status)}>{locked ? "Locked" : u.status === "INVITED" ? "Invited" : titleCase(u.status)}</Badge>
                  {u.mustChangePassword && u.status === "ACTIVE" && <p className="mt-1 text-xs text-slate">Temporary password</p>}
                </td>
                <td className="whitespace-nowrap text-slate">{u.lastLoginAt ? dateTime(u.lastLoginAt) : "Never"}</td>
                <td className="whitespace-nowrap text-slate">{u.lastActivityAt ? dateTime(u.lastActivityAt) : "—"}</td>
                <td>
                  <div className="flex justify-end gap-1">
                    <Link to={hospital ? `/hospital/audit?userId=${u.id}` : `/app/activity?userId=${u.id}`} title="Activity" aria-label={`${u.fullName}'s activity`} className="rounded-lg p-2 text-slate hover:bg-cloud hover:text-navy"><Activity className="size-4" /></Link>
                    {!u.owner && u.id !== me?.user.id && (
                      <button onClick={() => setPassword(u)} title="Set a temporary password" aria-label={`Set a temporary password for ${u.fullName}`} className="rounded-lg p-2 text-slate hover:bg-cloud hover:text-navy"><KeyRound className="size-4" /></button>
                    )}
                    {u.status === "INVITED" && (
                      <button onClick={() => resend.mutate(u)} title="Send the invitation again" aria-label={`Send ${u.fullName} the invitation again`} className="rounded-lg p-2 text-slate hover:bg-cloud hover:text-navy"><Mail className="size-4" /></button>
                    )}
                    {(!u.owner || me?.user.owner) && (
                      <button onClick={() => setEditing(u)} title="Edit" aria-label={`Edit ${u.fullName}`} className="rounded-lg p-2 text-slate hover:bg-cloud hover:text-navy"><Pencil className="size-4" /></button>
                    )}
                  </div>
                </td>
              </tr>
            );
          })}
        </Table>
      )}
      {editing && <StaffForm user={editing === "new" ? null : editing} onClose={() => setEditing(null)} />}
      {joining && <WorkHere departments={departments.data?.map((d) => [d.id, d.name]) ?? []} branches={me!.branches.map((b) => [b.id, b.name])} onClose={() => setJoining(false)} onDone={() => { reload(); }} />}
      {password && <TemporaryPassword user={password} onClose={() => setPassword(null)} />}
    </Card>
  );
}

function StaffForm({ user, onClose }: { user: StaffRow | null; onClose: () => void }) {
  const { me } = useUserSession();
  const qc = useQueryClient();
  const toast = useToast();
  const roles = useRoles();
  const branches = useBranches();
  const [fullName, setFullName] = useState(user?.fullName ?? "");
  const [email, setEmail] = useState(user?.email ?? "");
  const [phone, setPhone] = useState(user?.phone ?? "");
  const [roleIds, setRoleIds] = useState<number[]>(user?.roles.map((r) => r.id) ?? []);
  const [allBranches, setAllBranches] = useState(user ? user.allBranches : false);
  const [branchIds, setBranchIds] = useState<number[]>(user?.branchIds ?? (me?.user.defaultBranchId ? [me.user.defaultBranchId] : []));
  const [status, setStatus] = useState(user?.status === "DISABLED" ? "DISABLED" : "ACTIVE");
  const hospital = me?.product === "HOSPITAL";
  const departments = useDepartments(hospital && !user);
  const [jobTitle, setJobTitle] = useState("");
  const [departmentId, setDepartmentId] = useState("");
  const [signIn, setSignIn] = useState<"invite" | "password">("invite");
  const [temporary, setTemporary] = useState(generatePassword);
  const [created, setCreated] = useState<{ name: string; email: string; password: string } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const owner = user?.owner;
  const canGiveAll = !!me?.user.allBranches || !!me?.user.owner;
  const activeBranches = (branches.data ?? []).filter((b) => b.status !== "INACTIVE" && (canGiveAll || me?.branches.some((x) => x.id === b.id)));
  const choosable = (roles.data?.roles ?? []).filter((r) => r.code !== "BUSINESS_OWNER" || me?.user.owner);
  const save = useMutation({
    mutationFn: async () => {
      if (!owner && roleIds.length === 0) throw new Error("Choose at least one role.");
      if (!owner && !allBranches && branchIds.length === 0) throw new Error("Choose the branch (or branches) this person works in.");
      const body = { fullName, phone: phone || null, roleIds: owner ? user!.roles.map((r) => r.id) : roleIds, allBranches: owner ? true : allBranches, branchIds: allBranches ? [] : branchIds };
      if (user) return put(`/api/users/${user.id}`, { ...body, status: owner ? "ACTIVE" : status });
      if (hospital) return post("/api/hospital/accounts", { ...body, email, jobTitle: jobTitle || null, departmentId: departmentId ? Number(departmentId) : null, temporaryPassword: signIn === "password" ? temporary : null });
      return post("/api/users", { ...body, email, temporaryPassword: signIn === "password" ? temporary : null });
    },
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["staff"] });
      qc.invalidateQueries({ queryKey: ["roles"] });
      qc.invalidateQueries({ queryKey: ["hospital"] });
      if (!user && signIn === "password") setCreated({ name: fullName, email, password: temporary });
      else {
        toast({ tone: "success", title: user ? "Saved" : "Invitation sent", body: user ? `${fullName}'s access is updated. It applies straight away.` : `${fullName} will get an email to choose a password and sign in.` });
        onClose();
      }
    },
    onError: (e) => setError(errorMessage(e)),
  });
  if (created) {
    return (
      <Dialog open onClose={onClose} title="Staff member added" footer={<Button onClick={onClose}>Done</Button>}>
        <Alert tone="success" title={`${created.name} can sign in now`}>Give them these details. They will choose their own password the first time they sign in.</Alert>
        <dl className="mt-4 space-y-2 rounded-xl bg-cloud p-4 text-sm">
          <div className="flex justify-between gap-3"><dt className="text-slate">Sign-in address</dt><dd className="font-medium">{window.location.origin}{hospital ? "/hospital/login" : "/login"}</dd></div>
          <div className="flex justify-between gap-3"><dt className="text-slate">Email</dt><dd className="font-medium">{created.email}</dd></div>
          <div className="flex justify-between gap-3"><dt className="text-slate">Temporary password</dt><dd className="font-mono font-semibold">{created.password}</dd></div>
        </dl>
      </Dialog>
    );
  }
  const toggle = (list: number[], id: number) => (list.includes(id) ? list.filter((x) => x !== id) : [...list, id]);
  return (
    <Dialog open onClose={onClose} title={user ? `Edit ${user.fullName}` : "Add staff"} size="lg"
      footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => { setError(null); save.mutate(); }}>{user ? "Save" : signIn === "invite" ? "Add and send invitation" : "Add staff member"}</Button></>}>
      <div className="space-y-5">
        {error && <Alert tone="error">{error}</Alert>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Input label="Full name" value={fullName} onChange={(e) => setFullName(e.target.value)} autoFocus />
          <Input label="Phone (optional)" value={phone} onChange={(e) => setPhone(e.target.value)} />
          <Input label="Email (used to sign in)" type="email" value={email} onChange={(e) => setEmail(e.target.value)} disabled={!!user}
            hint={user ? "The sign-in email cannot be changed." : undefined} />
          {hospital && !user && (
            <>
              <Input label="Job title (optional)" placeholder="Medical officer" value={jobTitle} onChange={(e) => setJobTitle(e.target.value)} />
              <Select label="Department" value={departmentId} onChange={(e) => setDepartmentId(e.target.value)}><option value="">None</option>{departments.data?.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}</Select>
            </>
          )}
          {user && !owner && (
            <Select label="Account" value={status} onChange={(e) => setStatus(e.target.value as "ACTIVE" | "DISABLED")}
              hint={status === "DISABLED" ? "They are signed out everywhere and cannot sign in. Their records stay." : undefined}>
              <option value="ACTIVE">Active: can sign in</option>
              <option value="DISABLED">Disabled: cannot sign in</option>
            </Select>
          )}
        </div>

        {owner ? <Alert tone="info" title="Business owner">The owner always has full access to every branch.</Alert> : (
          <>
            <fieldset>
              <legend className="mb-2 text-sm font-semibold text-navy">Role: what they can do</legend>
              {roles.isLoading ? <Spinner /> : (
                <div className="grid gap-2 sm:grid-cols-2">
                  {choosable.map((r) => (
                    <label key={r.id} className={clsx("flex cursor-pointer gap-3 rounded-xl p-3 ring-1 transition", roleIds.includes(r.id) ? "bg-emerald-50/70 ring-emerald" : "ring-line hover:bg-cloud")}>
                      <input type="checkbox" className="mt-1" checked={roleIds.includes(r.id)} onChange={() => setRoleIds(toggle(roleIds, r.id))} />
                      <span><span className="block text-sm font-semibold text-navy">{r.name}</span><span className="block text-xs text-slate">{r.description}</span></span>
                    </label>
                  ))}
                </div>
              )}
            </fieldset>
            <fieldset>
              <legend className="mb-2 text-sm font-semibold text-navy">Branches: where they work</legend>
              <div className="space-y-2">
                {canGiveAll && (
                  <label className="flex items-center gap-2 text-sm"><input type="radio" checked={allBranches} onChange={() => setAllBranches(true)} />All branches, including ones you add later</label>
                )}
                <label className="flex items-center gap-2 text-sm"><input type="radio" checked={!allBranches} onChange={() => setAllBranches(false)} />Only these branches (they see only these branches' sales, stock and activity)</label>
                {!allBranches && (
                  <div className="ml-6 grid gap-2 sm:grid-cols-2">
                    {activeBranches.map((b) => (
                      <label key={b.id} className={clsx("flex cursor-pointer items-center gap-2 rounded-xl px-3 py-2 text-sm ring-1", branchIds.includes(b.id) ? "bg-emerald-50/70 ring-emerald" : "ring-line")}>
                        <input type="checkbox" checked={branchIds.includes(b.id)} onChange={() => setBranchIds(toggle(branchIds, b.id))} />
                        <span className="font-medium text-navy">{b.name}</span>{b.headOffice && <span className="text-xs text-slate">Head office</span>}
                      </label>
                    ))}
                  </div>
                )}
              </div>
            </fieldset>
          </>
        )}

        {!user && (
          <fieldset>
            <legend className="mb-2 text-sm font-semibold text-navy">How they sign in the first time</legend>
            <div className="space-y-2 text-sm">
              <label className="flex items-start gap-2"><input type="radio" className="mt-1" checked={signIn === "invite"} onChange={() => setSignIn("invite")} /><span>Email them an invitation link to choose a password (valid 7 days)</span></label>
              <label className="flex items-start gap-2"><input type="radio" className="mt-1" checked={signIn === "password"} onChange={() => setSignIn("password")} /><span>Set a temporary password now and give it to them (for staff who do not check email). They choose their own at first sign-in.</span></label>
              {signIn === "password" && (
                <div className="ml-6 flex items-end gap-2">
                  <div className="flex-1"><Input label="Temporary password" value={temporary} onChange={(e) => setTemporary(e.target.value)} className="font-mono" hint="At least 10 characters." /></div>
                  <Button variant="secondary" onClick={() => setTemporary(generatePassword())}>New</Button>
                </div>
              )}
            </div>
          </fieldset>
        )}
      </div>
    </Dialog>
  );
}

function TemporaryPassword({ user, onClose }: { user: StaffRow; onClose: () => void }) {
  const [password, setPassword] = useState(generatePassword);
  const [done, setDone] = useState(false);
  const qc = useQueryClient();
  const toast = useToast();
  const link = useMutation({ mutationFn: () => post(`/api/users/${user.id}/password-link`), onSuccess: () => { toast({ tone: "success", title: "Link sent", body: `${user.fullName} will get an email with a link to choose a new password.` }); onClose(); } });
  const save = useMutation({
    mutationFn: () => post(`/api/users/${user.id}/password`, { password }),
    onSuccess: () => { setDone(true); qc.invalidateQueries({ queryKey: ["staff"] }); },
  });
  return (
    <Dialog open onClose={onClose} title={`New password for ${user.fullName}`}
      footer={done ? <Button onClick={onClose}>Done</Button> : <><Button variant="ghost" onClick={onClose}>Cancel</Button><Button variant="secondary" loading={link.isPending} onClick={() => link.mutate()}>Email them a link instead</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Set password</Button></>}>
      {done ? (
        <Alert tone="success" title="Password set">Give {user.fullName} this password: <span className="font-mono font-semibold">{password}</span>. They are signed out everywhere, and will choose their own password when they next sign in.</Alert>
      ) : (
        <div className="space-y-4">
          <p className="text-sm text-slate">For when someone forgets their password or is locked out. It unlocks the account and signs them out everywhere.</p>
          {(save.error ?? link.error) && <Alert tone="error">{errorMessage(save.error ?? link.error)}</Alert>}
          <div className="flex items-end gap-2">
            <div className="flex-1"><Input label="Temporary password" value={password} onChange={(e) => setPassword(e.target.value)} className="font-mono" /></div>
            <Button variant="secondary" onClick={() => setPassword(generatePassword())}>New</Button>
          </div>
        </div>
      )}
    </Dialog>
  );
}

// ------------------------------------------------------------------ branches

export function BranchesTab() {
  const { me } = useUserSession();
  const can = useCan();
  const branches = useBranches();
  const staff = useStaff(can("users.manage"));
  const [editing, setEditing] = useState<BranchRow | "new" | null>(null);
  const [store, setStore] = useState<{ branch: BranchRow; warehouse: BranchRow["warehouses"][number] | null } | null>(null);
  const manage = can("branches.manage");
  const limit = limitText(me?.entitlements.limits.MAX_BRANCHES);
  const people = (b: BranchRow) => (staff.data ?? []).filter((u) => u.status !== "DISABLED" && !u.allBranches && !u.owner && u.branchIds.includes(b.id));
  return (
    <>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <p className="text-sm text-slate">Each branch has its own stores (stock locations), cash account and staff.{limit ? ` Active branches: ${limit}.` : ""}</p>
        {manage && <Button onClick={() => setEditing("new")}><Plus className="size-4" />Add branch</Button>}
      </div>
      {branches.isLoading ? <Spinner /> : (
        <div className="grid gap-4 lg:grid-cols-2">
          {branches.data?.map((b) => {
            const team = people(b);
            return (
              <section key={b.id} className={clsx("card p-5", b.status === "INACTIVE" && "opacity-70")}>
                <div className="flex items-start justify-between gap-3">
                  <div className="flex gap-3">
                    <span className="flex size-10 shrink-0 items-center justify-center rounded-xl bg-navy/5"><Building2 className="size-5 text-navy" aria-hidden /></span>
                    <div>
                      <h3 className="font-bold text-navy">{b.name} <span className="text-xs font-medium text-slate">{b.code}</span></h3>
                      <p className="text-sm text-slate">{[b.addressLine, b.city, b.state].filter(Boolean).join(", ") || "No address yet"}{b.phone ? ` · ${b.phone}` : ""}</p>
                    </div>
                  </div>
                  <div className="flex shrink-0 flex-wrap justify-end gap-1">
                    {b.headOffice && <Badge tone="navy">Head office</Badge>}
                    <Badge tone={b.status === "RESERVED" ? "gold" : statusTone(b.status)}>{b.status === "RESERVED" ? "Not trading yet" : titleCase(b.status)}</Badge>
                  </div>
                </div>
                <div className="mt-4 grid gap-4 sm:grid-cols-2">
                  <div>
                    <p className="mb-1.5 text-xs font-bold uppercase tracking-wider text-slate">Stores</p>
                    {b.warehouses.length === 0 ? <p className="text-sm text-slate">Created when the branch starts trading.</p> : (
                      <ul className="space-y-1 text-sm">
                        {b.warehouses.map((w) => (
                          <li key={w.id} className="flex items-center gap-2">
                            <Store className="size-3.5 text-slate" aria-hidden />
                            <span className={clsx("font-medium", w.status === "INACTIVE" ? "text-slate line-through" : "text-navy")}>{w.name}</span>
                            {w.defaultWarehouse && <span className="text-xs text-slate">main</span>}
                            {w.kind === "WAREHOUSE" && <span className="rounded-md bg-gold-50 px-1.5 py-0.5 text-[11px] font-semibold text-[#9a6b00]">warehouse · only you</span>}
                            {manage && <button className="ml-auto text-xs font-semibold text-emerald-600 hover:underline" onClick={() => setStore({ branch: b, warehouse: w })}>Edit</button>}
                          </li>
                        ))}
                      </ul>
                    )}
                    {manage && b.status !== "INACTIVE" && <button className="mt-2 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setStore({ branch: b, warehouse: null })}>+ Add store</button>}
                  </div>
                  {staff.data && (
                    <div>
                      <p className="mb-1.5 text-xs font-bold uppercase tracking-wider text-slate">Staff based here ({team.length})</p>
                      {team.length === 0 ? <p className="text-sm text-slate">Only owners and all-branch staff.</p> : (
                        <ul className="space-y-1 text-sm">
                          {team.slice(0, 6).map((u) => <li key={u.id}><span className="font-medium text-navy">{u.fullName}</span> <span className="text-slate">· {u.roles.map((r) => r.name).join(", ")}</span></li>)}
                          {team.length > 6 && <li className="text-slate">and {team.length - 6} more</li>}
                        </ul>
                      )}
                    </div>
                  )}
                </div>
                <div className="mt-4 flex flex-wrap gap-2 border-t border-line pt-3">
                  {me?.product !== "HOSPITAL" && can("reports.sales", "reports.inventory") && <Link to={`/app/reports?branchId=${b.id}`} className="btn-chip"><BarChart3 className="size-4" />Reports</Link>}
                  {can("audit.view") && <Link to={`${me?.product === "HOSPITAL" ? "/hospital/audit" : "/app/activity"}?branchId=${b.id}`} className="btn-chip"><Activity className="size-4" />Activity</Link>}
                  {manage && <button className="btn-chip" onClick={() => setEditing(b)}><Pencil className="size-4" />Edit branch</button>}
                </div>
              </section>
            );
          })}
        </div>
      )}
      {editing && <BranchForm branch={editing === "new" ? null : editing} onClose={() => setEditing(null)} />}
      {store && <StoreForm branch={store.branch} warehouse={store.warehouse} onClose={() => setStore(null)} />}
    </>
  );
}

function BranchForm({ branch, onClose }: { branch: BranchRow | null; onClose: () => void }) {
  const qc = useQueryClient();
  const { me, reload } = useUserSession();
  const hospital = me?.product === "HOSPITAL";
  const toast = useToast();
  const [f, setF] = useState({
    code: branch?.code ?? "", name: branch?.name ?? "", addressLine: branch?.addressLine ?? "", city: branch?.city ?? "", state: branch?.state ?? "",
    phone: branch?.phone ?? "", email: branch?.email ?? "", status: branch?.status ?? "ACTIVE",
  });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: k === "code" ? e.target.value.toUpperCase().replace(/[^A-Z0-9-]/g, "") : e.target.value });
  const save = useMutation({
    mutationFn: () => {
      const body = { ...f, addressLine: f.addressLine || null, city: f.city || null, state: f.state || null, phone: f.phone || null, email: f.email || null };
      return branch ? put(`/api/branches/${branch.id}`, body) : post("/api/branches", body);
    },
    onSuccess: async () => {
      await qc.invalidateQueries({ queryKey: ["branches"] });
      await reload();
      toast({ tone: "success", title: branch ? "Branch saved" : "Branch added", body: !branch && f.status === "ACTIVE" ? `${f.name} has its own store and cash account. Add staff to it next.` : undefined });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={branch ? `Edit ${branch.name}` : "Add branch"} size="lg"
      footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => save.mutate()}>{branch ? "Save" : "Add branch"}</Button></>}>
      <div className="space-y-4">
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <div className="grid gap-4 sm:grid-cols-[2fr_1fr]">
          <Input label="Branch name" value={f.name} onChange={set("name")} placeholder={hospital ? "e.g. Lekki Clinic" : "e.g. Lekki Shop"} autoFocus />
          <Input label="Short code" value={f.code} onChange={set("code")} placeholder="LEKKI" hint="On documents. Capitals, digits, hyphens." />
        </div>
        <Input label="Address" value={f.addressLine} onChange={set("addressLine")} />
        <div className="grid gap-4 sm:grid-cols-2">
          <Input label="City" value={f.city} onChange={set("city")} />
          <Input label="State" value={f.state} onChange={set("state")} />
          <Input label="Phone" value={f.phone} onChange={set("phone")} />
          <Input label="Email" type="email" value={f.email} onChange={set("email")} />
        </div>
        <Select label="Status" value={f.status} onChange={set("status")} disabled={branch?.headOffice}
          hint={branch?.headOffice ? "The head office always stays active." : `Only active branches can ${hospital ? "see patients" : "sell"} and receive stock. Closing a branch needs its stock moved out first.`}>
          <option value="ACTIVE">{hospital ? "Open" : "Active: trading"}</option>
          <option value="RESERVED">{hospital ? "Not open yet" : "Not trading yet"}</option>
          <option value="INACTIVE">Closed</option>
        </Select>
      </div>
    </Dialog>
  );
}

function StoreForm({ branch, warehouse, onClose }: { branch: BranchRow; warehouse: BranchRow["warehouses"][number] | null; onClose: () => void }) {
  const qc = useQueryClient();
  const { reload } = useUserSession();
  const [name, setName] = useState(warehouse?.name ?? `${branch.name} Store ${branch.warehouses.length + 1}`);
  const [code, setCode] = useState(warehouse?.code ?? `${branch.code}-0${branch.warehouses.length + 1}`);
  const [status, setStatus] = useState(warehouse?.status ?? "ACTIVE");
  const [kind, setKind] = useState<"SHOP" | "WAREHOUSE">(warehouse?.kind ?? "SHOP");
  const owner = useCan()("warehouse.manage");
  const save = useMutation({
    mutationFn: () => {
      const body = { branchId: branch.id, code, name, status, kind };
      return warehouse ? put(`/api/warehouses/${warehouse.id}`, body) : post("/api/warehouses", body);
    },
    onSuccess: async () => { await qc.invalidateQueries({ queryKey: ["branches"] }); await reload(); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={warehouse ? `Edit ${warehouse.name}` : `Add a store to ${branch.name}`}
      footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="space-y-4">
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <p className="text-sm text-slate">A store is a place stock is kept: the shop floor, a back room or a warehouse. Stock is counted per store.</p>
        <Input label="Store name" value={name} onChange={(e) => setName(e.target.value)} />
        <Input label="Code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase().replace(/[^A-Z0-9-]/g, ""))} />
        {owner && !warehouse?.defaultWarehouse && (
          <Select label="Type" value={kind} onChange={(e) => setKind(e.target.value as "SHOP" | "WAREHOUSE")}
            hint={kind === "WAREHOUSE" ? "Holds stock for the shops. Only you see it; shops ask it for stock and confirm what arrives." : "Sells, and is seen by this branch's staff."}>
            <option value="SHOP">Shop (sells)</option>
            <option value="WAREHOUSE">Warehouse (only you see it)</option>
          </Select>
        )}
        <Select label="Status" value={status} onChange={(e) => setStatus(e.target.value)}>
          <option value="ACTIVE">Active</option>
          <option value="INACTIVE">Closed</option>
        </Select>
      </div>
    </Dialog>
  );
}

// ------------------------------------------------------------------ roles

function RolesTab() {
  const roles = useRoles();
  const advanced = useFeature("ADVANCED_CONTROLS");
  const lifetime = useLifetime();
  const [editing, setEditing] = useState<RoleRow | "new" | null>(null);
  const [open, setOpen] = useState<number | null>(null);
  const modules = useMemo(() => {
    const m = new Map<string, Permission[]>();
    roles.data?.permissions.forEach((p) => m.set(p.module, [...(m.get(p.module) ?? []), p]));
    return [...m.entries()];
  }, [roles.data]);
  if (roles.isLoading) return <Spinner />;
  if (roles.isError) return <Alert tone="error">{errorMessage(roles.error)}</Alert>;
  return (
    <>
      <div className="mb-4 flex flex-wrap items-center justify-between gap-3">
        <p className="max-w-2xl text-sm text-slate">A role is a set of permissions. Give staff one or more roles; their branches limit where the role applies. Changes take effect straight away.</p>
        {advanced ? <Button onClick={() => setEditing("new")}><ShieldCheck className="size-4" />New role</Button>
          : <span className="text-sm text-slate">Custom roles come with the Business plan.{!lifetime && <> <a href="/app/billing" className="font-semibold text-emerald-600 hover:underline">See plans</a></>}</span>}
      </div>
      <div className="grid gap-3 lg:grid-cols-2">
        {roles.data!.roles.map((r) => {
          const owner = r.code === "BUSINESS_OWNER";
          return (
            <section key={r.id} className="card p-5">
              <div className="flex items-start justify-between gap-3">
                <div>
                  <h3 className="font-bold text-navy">{r.name} {!r.systemRole && <Badge tone="gold">Custom</Badge>}</h3>
                  <p className="text-sm text-slate">{r.description}</p>
                </div>
                <span className="shrink-0 text-sm text-slate">{r.users} {r.users === 1 ? "person" : "people"}</span>
              </div>
              <div className="mt-3 flex flex-wrap gap-1.5">
                {owner ? <Badge tone="navy">Everything</Badge> : modules.map(([module, perms]) => {
                  const n = perms.filter((p) => r.permissions.includes(p.code)).length;
                  return n > 0 && <Badge key={module} tone={n === perms.length ? "green" : "slate"}>{module} {n}/{perms.length}</Badge>;
                })}
              </div>
              {!owner && (
                <div className="mt-3 flex gap-3 text-sm">
                  <button className="font-semibold text-emerald-600 hover:underline" onClick={() => setOpen(open === r.id ? null : r.id)}>{open === r.id ? "Hide details" : "What can they do?"}</button>
                  {advanced && <button className="font-semibold text-emerald-600 hover:underline" onClick={() => setEditing(r)}>Edit</button>}
                </div>
              )}
              {open === r.id && (
                <ul className="mt-3 space-y-1 border-t border-line pt-3 text-sm">
                  {roles.data!.permissions.filter((p) => r.permissions.includes(p.code)).map((p) => <li key={p.code} className="flex gap-2"><span className="text-emerald-600">✓</span>{p.description}</li>)}
                </ul>
              )}
            </section>
          );
        })}
      </div>
      {editing && <RoleForm role={editing === "new" ? null : editing} data={roles.data!} modules={modules} onClose={() => setEditing(null)} />}
    </>
  );
}

function RoleForm({ role, data, modules, onClose }: { role: RoleRow | null; data: RolesResponse; modules: [string, Permission[]][]; onClose: () => void }) {
  const { me } = useUserSession();
  const qc = useQueryClient();
  const [name, setName] = useState(role?.name ?? "");
  const [description, setDescription] = useState(role?.description ?? "");
  const [chosen, setChosen] = useState<string[]>(role?.permissions ?? []);
  const mine = new Set(me?.permissions ?? []);
  const save = useMutation({
    mutationFn: () => {
      const body = { name, description: description || null, permissions: chosen };
      return role ? put(`/api/roles/${role.id}`, body) : post("/api/roles", body);
    },
    onSuccess: () => { qc.invalidateQueries({ queryKey: ["roles"] }); qc.invalidateQueries({ queryKey: ["staff"] }); onClose(); },
  });
  const flip = (code: string) => setChosen(chosen.includes(code) ? chosen.filter((c) => c !== code) : [...chosen, code]);
  return (
    <Dialog open onClose={onClose} title={role ? `Edit ${role.name}` : "New role"} size="xl"
      footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={chosen.length === 0 || !name.trim()} onClick={() => save.mutate()}>Save role</Button></>}>
      <div className="space-y-4">
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Input label="Role name" value={name} onChange={(e) => setName(e.target.value)} placeholder="e.g. Senior Cashier" autoFocus />
          <Select label="Start from" value="" onChange={(e) => { const r = data.roles.find((x) => x.id === Number(e.target.value)); if (r) setChosen(r.permissions.filter((p) => mine.has(p))); }}>
            <option value="">Copy another role's permissions…</option>
            {data.roles.filter((r) => r.code !== "BUSINESS_OWNER").map((r) => <option key={r.id} value={r.id}>{r.name}</option>)}
          </Select>
        </div>
        <Input label="Description" value={description} onChange={(e) => setDescription(e.target.value)} />
        <div className="grid gap-4 md:grid-cols-2">
          {modules.map(([module, perms]) => {
            const all = perms.every((p) => chosen.includes(p.code));
            return (
              <fieldset key={module} className="rounded-xl p-4 ring-1 ring-line">
                <legend className="px-1 text-sm font-bold text-navy">{module}</legend>
                <button type="button" className="mb-2 text-xs font-semibold text-emerald-600 hover:underline"
                  onClick={() => setChosen(all ? chosen.filter((c) => !perms.some((p) => p.code === c)) : [...new Set([...chosen, ...perms.filter((p) => mine.has(p.code)).map((p) => p.code)])])}>
                  {all ? "Clear all" : "Select all"}
                </button>
                <div className="space-y-1.5">
                  {perms.map((p) => (
                    <label key={p.code} className={clsx("flex items-start gap-2 text-sm", !mine.has(p.code) && "opacity-50")} title={mine.has(p.code) ? undefined : "You cannot give a permission you do not have"}>
                      <input type="checkbox" className="mt-1" checked={chosen.includes(p.code)} disabled={!mine.has(p.code)} onChange={() => flip(p.code)} />
                      <span>{p.description}</span>
                    </label>
                  ))}
                </div>
              </fieldset>
            );
          })}
        </div>
      </div>
    </Dialog>
  );
}
