import { ArrowLeft, Mail, Phone, Plus, Upload, UserPlus } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { SearchBox, useCan, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Field, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { Attachments, departmentOptions, Facts, FormDialog, label, Paged, Pick, query, sentence, Status, useDepartments, useH, useHospitalTime, valuesFrom, type F } from "./kit";
import { GiveAccount, useGivable } from "./StaffAccounts";

export interface Employee {
  id: number; employeeNo: string; fullName: string; jobTitle: string | null; phone: string | null; email: string | null; status: string; hiredOn: string | null; employmentType: string; departmentId: number | null; departmentName: string | null; branchId: number; branchName: string;
  managerId: number | null; managerName: string | null; userId: number | null; userEmail: string | null; userStatus: string | null; lastLoginAt: string | null; roles: string | null;
}
interface Full extends Employee { gender: string | null; dateOfBirth: string | null; addressLine: string | null; licenceNo: string | null; emergencyName: string | null; emergencyPhone: string | null; emergencyRelationship: string | null; history: { fromStatus: string | null; toStatus: string; effectiveOn: string; reason: string | null; changedByName: string | null }[] }

export const EMPLOYMENT = [["FULL_TIME", "Full time"], ["PART_TIME", "Part time"], ["CONTRACT", "Contract"], ["LOCUM", "Locum"], ["INTERN", "Intern"], ["VOLUNTEER", "Volunteer"]] as [string, string][];

export function Staff() {
  const can = useCan();
  const nav = useNavigate();
  const [q, setQ] = useState("");
  const [dep, setDep] = useState("");
  const [status, setStatus] = useState("ACTIVE");
  const [account, setAccount] = useState("");
  const [giving, setGiving] = useState<Employee | null>(null);
  const [page, setPage] = useState(0);
  const [adding, setAdding] = useState(false);
  const term = useDebounced(q, 250);
  const departments = useDepartments();
  const list = useH<Page<Employee>>(`/staff${query({ q: term, departmentId: dep, status, withoutAccount: account || undefined, page })}`, { keep: true });
  return (
    <>
      <PageHeader title="Staff" description={list.data && `${list.data.total} ${list.data.total === 1 ? "person" : "people"}`} actions={<>
        {can("users.manage") && <Button variant="secondary" onClick={() => nav("/hospital/staff/accounts")}><UserPlus className="size-4" aria-hidden />Create accounts</Button>}
        {can("hospital.staff.manage") && <Button variant="secondary" onClick={() => nav("/hospital/staff/import")}><Upload className="size-4" aria-hidden />Import staff</Button>}
        {can("hospital.staff.manage") && <Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Add staff</Button>}</>} />
      <Card>
        <div className="mb-5 flex flex-wrap gap-2"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, staff number, job or phone" /><Pick label="Department" value={dep} onChange={(v) => { setDep(v); setPage(0); }} all="All departments" options={departmentOptions(departments.data)} /><Pick label="Status" value={status} onChange={(v) => { setStatus(v); setPage(0); }} all="All" options={[["ACTIVE", "Active"], ["SUSPENDED", "Suspended"], ["LEFT", "Left"]]} /><Pick label="Account" value={account} onChange={(v) => { setAccount(v); setPage(0); }} all="With or without account" options={[["true", "No account"]]} /></div>
        <Paged q={list} page={page} onPage={setPage} onOpen={(e) => nav(`/hospital/staff/${e.id}`)} empty={term || dep || account ? "Nobody matches." : "No staff yet."} actions={can("users.manage") ? (e) => (!e.userId && e.status === "ACTIVE" ? <Button size="sm" variant="secondary" className="whitespace-nowrap" onClick={() => setGiving(e)}>Create account</Button> : null) : undefined} cols={[
          { head: "Name", main: true, cell: (e) => <>{e.fullName}<span className="block text-xs font-normal text-slate">{e.employeeNo}</span></> }, { head: "Job", cell: (e) => <>{e.jobTitle ?? "—"}<span className="block text-xs text-slate">{e.departmentName ?? "No department"}</span></> },
          { head: "Phone", cell: (e) => e.phone ?? "—" }, { head: "Account", cell: (e) => (e.userId ? <>{e.roles ?? "No role"}{e.userStatus !== "ACTIVE" && <span className="ml-1.5"><Status value={e.userStatus} /></span>}</> : <span className="text-slate">None</span>) }, { head: "Status", cell: (e) => <Status value={e.status} /> },
        ]} />
      </Card>
      {giving && <GiveAccount person={giving} onClose={() => setGiving(null)} />}
      {adding && <EmployeeForm onClose={() => setAdding(false)} onDone={(id) => nav(`/hospital/staff/${id}`)} />}
    </>
  );
}

export function EmployeeForm({ employee, onClose, onDone }: { employee?: Full; onClose: () => void; onDone?: (id: number) => void }) {
  const { me } = useUserSession();
  const can = useCan();
  const departments = useDepartments();
  const people = useH<Page<Employee>>("/staff?status=ACTIVE&size=100");
  const roles = useGivable(!employee && can("users.manage"));
  const [account, setAccount] = useState(false);
  const [picked, setPicked] = useState<number[]>([]);
  if (departments.isLoading || people.isLoading) return null;
  const fields: F[] = [
    { name: "fullName", label: "Full name", required: true }, { name: "jobTitle", label: "Job title" }, { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) },
    { name: "managerId", label: "Reports to", type: "select", options: people.data?.items.filter((p) => p.id !== employee?.id).map((p) => [p.id, p.fullName]) }, { name: "employmentType", label: "Employment", type: "select", required: true, options: EMPLOYMENT }, { name: "hiredOn", label: "Started on", type: "date" },
    { name: "phone", label: "Phone", type: "tel" }, { name: "email", label: "Email", type: "email", required: account, hint: account ? "They sign in with this address." : undefined },
    ...(me!.branches.length > 1 || employee ? [{ name: "branchId", label: "Site", type: "select", required: true, options: me!.branches.map((b) => [b.id, b.name]) } as F] : []),
    { name: "licenceNo", label: "Professional licence" }, { name: "gender", label: "Sex", type: "select", options: [["FEMALE", "Female"], ["MALE", "Male"], ["OTHER", "Other"]] }, { name: "dateOfBirth", label: "Date of birth", type: "date" }, { name: "addressLine", label: "Address", wide: true },
    { name: "emergencyName", label: "Emergency contact" }, { name: "emergencyPhone", label: "Their phone", type: "tel" }, { name: "emergencyRelationship", label: "Relationship" }, { name: "employeeNo", label: "Staff number", hint: "Given automatically if empty." },
  ];
  return (
    <FormDialog title={employee ? `Edit ${employee.fullName}` : "Add staff"} fields={fields} initial={valuesFrom(fields, employee, { employmentType: "FULL_TIME", branchId: String(me!.branches[0]?.id ?? "") })} say={employee ? "Record saved" : account ? "Staff added and invited" : "Staff added"} onClose={onClose} onDone={(r) => onDone?.(r.id)}
      send={(b) => { const e = { branchId: me!.branches[0]?.id, ...b, userId: employee?.userId ?? null }; return employee ? { method: "PUT", path: `/staff/${employee.id}`, body: e } : { path: "/staff", body: { employee: e, account: account ? { roleIds: picked } : null } }; }}>
      {!employee && can("users.manage") && (
        <div className="rounded-xl bg-cloud p-4">
          <label className="flex items-center gap-2.5 font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={account} onChange={(e) => setAccount(e.target.checked)} />Give them an account</label>
          <p className="mt-1 text-sm text-slate">They get an email to choose their own password. Without one they cannot clock in themselves.</p>
          {account && <div className="mt-3"><Field label="Roles"><div className="grid gap-1.5 sm:grid-cols-2">{roles.data?.map((r) => <label key={r.id} className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={picked.includes(r.id)} onChange={() => setPicked((p) => (p.includes(r.id) ? p.filter((x) => x !== r.id) : [...p, r.id]))} />{r.name}</label>)}</div></Field></div>}
        </div>
      )}
    </FormDialog>
  );
}

export function StaffDetail() {
  const { id } = useParams();
  const can = useCan();
  const { today, stamp } = useHospitalTime();
  const [edit, setEdit] = useState(false);
  const [giving, setGiving] = useState(false);
  const [status, setStatus] = useState(false);
  const q = useH<Full>(`/staff/${id}`);
  if (q.isLoading) return <Spinner />;
  const e = q.data;
  if (!e) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const manage = can("hospital.staff.manage");
  return (
    <>
      <Link to="/hospital/staff" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Staff</Link>
      <PageHeader title={e.fullName} description={<span className="flex flex-wrap items-center gap-2"><Status value={e.status} />{[e.jobTitle, e.departmentName, e.employeeNo].filter(Boolean).join(" · ")}</span>} actions={manage && <><Button variant="secondary" onClick={() => setStatus(true)}>Change status</Button><Button onClick={() => setEdit(true)}>Edit</Button></>} />
      <div className="grid items-start gap-6 lg:grid-cols-[1.6fr_1fr]">
        <div className="flex flex-col gap-6">
          <Card title="Employment"><Facts items={[["Department", e.departmentName ?? "None"], ["Reports to", e.managerName ?? "Nobody set"], ["Employment", EMPLOYMENT.find(([k]) => k === e.employmentType)?.[1]], ["Started", e.hiredOn && date(e.hiredOn)], ["Site", e.branchName], ["Professional licence", e.licenceNo]]} /></Card>
          <Card title="Personal details">
            <div className="mb-4 flex flex-wrap gap-2">{e.phone && <a className="btn-chip" href={`tel:${e.phone}`}><Phone className="size-4" aria-hidden />{e.phone}</a>}{e.email && <a className="btn-chip" href={`mailto:${e.email}`}><Mail className="size-4" aria-hidden />{e.email}</a>}</div>
            <Facts items={[["Sex", e.gender && sentence(e.gender)], ["Date of birth", e.dateOfBirth && date(e.dateOfBirth)], ["Address", e.addressLine], ["Emergency contact", e.emergencyName && [e.emergencyName, e.emergencyRelationship, e.emergencyPhone].filter(Boolean).join(", ")]]} />
          </Card>
          <Card><Attachments type="EMPLOYEE" id={e.id} canAdd={manage} /></Card>
        </div>
        <div className="flex flex-col gap-6">
          <Card title="Account">{e.userId ? <Facts items={[["Signs in as", e.userEmail], ["Access", <Status key="a" value={e.userStatus} />], ["Roles", e.roles], ["Last signed in", e.lastLoginAt ? stamp(e.lastLoginAt) : "Never"]]} /> : <p className="text-sm text-slate">No account. They cannot sign in or clock in themselves.{can("users.manage") && e.status === "ACTIVE" && <Button size="sm" className="mt-3 flex" onClick={() => setGiving(true)}>Create account</Button>}</p>}</Card>
          <Card title="History">{e.history.length === 0 ? <p className="text-sm text-slate">No changes yet.</p> : <ol className="flex flex-col gap-3 text-sm">{e.history.map((h, i) => <li key={i} className="border-l-2 border-line pl-3"><p className="font-semibold text-navy">{label(h.toStatus)} <Badge>{date(h.effectiveOn)}</Badge></p><p className="text-slate">{h.reason}{h.changedByName && ` · ${h.changedByName}`}</p></li>)}</ol>}</Card>
        </div>
      </div>
      {giving && <GiveAccount person={e} onClose={() => setGiving(false)} />}
      {edit && <EmployeeForm employee={e} onClose={() => setEdit(false)} />}
      {status && <FormDialog title={`Change ${e.fullName}'s status`} intro="Suspending or leaving stops their account at once. Their past records are kept." submit="Change status" say="Status changed" onClose={() => setStatus(false)} initial={{ status: e.status === "ACTIVE" ? "SUSPENDED" : "ACTIVE", effectiveOn: today, reason: "" }}
        fields={[{ name: "status", label: "New status", type: "select", required: true, options: ([["ACTIVE", "Active"], ["SUSPENDED", "Suspended"], ["LEFT", "Left the hospital"]] as [string, string][]).filter(([k]) => k !== e.status) }, { name: "effectiveOn", label: "From", type: "date", required: true }, { name: "reason", label: "Reason", type: "textarea", required: true, wide: true }]} send={() => ({ path: `/staff/${e.id}/status` })} />}
    </>
  );
}
