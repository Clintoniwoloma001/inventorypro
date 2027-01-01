import { useState } from "react";
import { Alert, Button, Dialog, Input, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { generatePassword } from "../app/Team";
import { useAdmin, useAdminSave } from "./shared";

interface Options {
  roles: { id: number; name: string; description: string | null }[]; branches: { id: number; name: string }[]; departments: { id: number; name: string }[];
  members: { id: number; fullName: string; phone: string | null; status: string; allBranches: boolean; roleIds: string; branchIds: string }[];
}
const ids = (s: string) => s.replace(/[{}]/g, "").split(",").filter(Boolean).map(Number);

/** InventryPro adds somebody at a hospital, or changes what they can do. The hospital sees it in its own audit trail. */
export function HospitalStaffDialog({ tenantId, userId, onClose }: { tenantId: number; userId?: number; onClose: () => void }) {
  const q = useAdmin<Options>(`/tenants/${tenantId}/access-options`);
  const o = q.data, member = o?.members.find((m) => m.id === userId);
  return <Dialog open onClose={onClose} size="lg" title={userId ? `Roles and branches${member ? ` of ${member.fullName}` : ""}` : "Add a member of staff"}>{q.isLoading ? <Spinner /> : !o || (userId && !member) ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Form tenantId={tenantId} o={o} member={member} onClose={onClose} />}</Dialog>;
}

function Form({ tenantId, o, member, onClose }: { tenantId: number; o: Options; member?: Options["members"][number]; onClose: () => void }) {
  const [v, setV] = useState({ fullName: member?.fullName ?? "", email: "", phone: member?.phone ?? "", jobTitle: "", departmentId: "", reason: "" });
  const [roles, setRoles] = useState<number[]>(member ? ids(member.roleIds) : []);
  const [all, setAll] = useState(member?.allBranches ?? o.branches.length === 1), [branches, setBranches] = useState<number[]>(member ? ids(member.branchIds) : []);
  const [temporary, setTemporary] = useState(""), [done, setDone] = useState(false);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  const save = useAdminSave<void>(() => {
    const access = { fullName: v.fullName, phone: v.phone || null, roleIds: roles, allBranches: all, branchIds: all ? [] : branches };
    return member ? { method: "PUT", path: `/tenants/${tenantId}/staff/${member.id}`, body: { access: { ...access, status: member.status === "DISABLED" ? "DISABLED" : "ACTIVE" }, reason: v.reason } }
      : { path: `/tenants/${tenantId}/staff`, body: { account: { ...access, email: v.email, jobTitle: v.jobTitle || null, departmentId: v.departmentId ? Number(v.departmentId) : null, temporaryPassword: temporary || null }, reason: v.reason } };
  }, member ? "Access changed" : "Account made", () => (temporary ? setDone(true) : onClose()));
  const flip = (l: number[], id: number) => (l.includes(id) ? l.filter((x) => x !== id) : [...l, id]);
  if (done) return <><Alert tone="success" title={`${v.fullName} can sign in now`}>At {window.location.origin}/hospital/login with {v.email} and this password: <span className="font-mono font-semibold">{temporary}</span>. They choose their own when they first sign in.</Alert><Button className="mt-4" onClick={onClose}>Done</Button></>;
  const box = "flex items-center gap-2 rounded-xl bg-cloud px-3 py-2 text-sm font-medium text-navy";
  return (
    <form className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
      <div className="grid gap-4 sm:grid-cols-2">
        <Input label="Full name" required value={v.fullName} onChange={set("fullName")} />
        {!member && <Input label="Email (used to sign in)" type="email" required value={v.email} onChange={set("email")} />}
        <Input label="Phone (optional)" value={v.phone} onChange={set("phone")} />
        {!member && <><Input label="Job title (optional)" value={v.jobTitle} onChange={set("jobTitle")} /><label><span className="label">Department</span><select className="input" value={v.departmentId} onChange={set("departmentId")}><option value="">None</option>{o.departments.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}</select></label></>}
      </div>
      <fieldset><legend className="label">What they can do</legend><div className="grid max-h-64 gap-2 overflow-y-auto sm:grid-cols-2">{o.roles.map((r) => <label key={r.id} className={box} title={r.description ?? undefined}><input type="checkbox" checked={roles.includes(r.id)} onChange={() => setRoles(flip(roles, r.id))} />{r.name}</label>)}</div></fieldset>
      <fieldset><legend className="label">Where they work</legend><div className="grid gap-2 sm:grid-cols-2"><label className={box}><input type="checkbox" checked={all} onChange={(e) => setAll(e.target.checked)} />Every branch</label>{!all && o.branches.map((b) => <label key={b.id} className={box}><input type="checkbox" checked={branches.includes(b.id)} onChange={() => setBranches(flip(branches, b.id))} />{b.name}</label>)}</div></fieldset>
      {!member && <div className="flex flex-wrap items-end gap-2"><div className="min-w-52 flex-1"><Input label="Temporary password" value={temporary} onChange={(e) => setTemporary(e.target.value)} hint="Leave it empty to email them a link to choose their own." /></div><Button type="button" variant="secondary" onClick={() => setTemporary(generatePassword())}>Make one</Button></div>}
      <Input label="Reason" required minLength={3} hint="Kept in the audit log." value={v.reason} onChange={set("reason")} />
      {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      <div className="flex justify-end gap-2"><Button type="button" variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" loading={save.isPending} disabled={!roles.length || (!all && !branches.length)}>{member ? "Save" : "Make account"}</Button></div>
    </form>
  );
}

export function StaffPasswordDialog({ tenantId, user, onClose }: { tenantId: number; user: { id: number; fullName: string; email: string }; onClose: () => void }) {
  const [password, setPassword] = useState(""), [reason, setReason] = useState(""), [done, setDone] = useState(false);
  const save = useAdminSave<void>(() => ({ path: `/tenants/${tenantId}/users/${user.id}/password`, body: { password: password || null, reason } }), password ? "Password set" : "Link sent", () => (password ? setDone(true) : onClose()));
  return (
    <Dialog open onClose={onClose} title={`New password for ${user.fullName}`} footer={done ? <Button onClick={onClose}>Done</Button> : <><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={reason.trim().length < 3} loading={save.isPending} onClick={() => save.mutate()}>{password ? "Set password" : "Email them a link"}</Button></>}>
      {done ? <Alert tone="success" title="Password set">Give {user.fullName} this password: <span className="font-mono font-semibold">{password}</span>. They are signed out everywhere and choose their own when they next sign in.</Alert> : (
        <div className="flex flex-col gap-4">
          <p className="text-sm text-slate">They get a link at {user.email} to choose a new password. If they do not read email, set a temporary one and give it to them.</p>
          <div className="flex items-end gap-2"><div className="flex-1"><Input label="Temporary password (optional)" value={password} onChange={(e) => setPassword(e.target.value)} className="font-mono" /></div><Button variant="secondary" onClick={() => setPassword(generatePassword())}>Make one</Button></div>
          <Input label="Reason" value={reason} onChange={(e) => setReason(e.target.value)} hint="Kept in the audit log." />
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        </div>
      )}
    </Dialog>
  );
}
