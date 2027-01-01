import { useState } from "react";
import { Link } from "react-router-dom";
import { Pager, SearchBox, useDebounced } from "../../components/kit";
import { Badge, Button, Card, PageHeader } from "../../components/ui";
import { dateTime } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { List, Pick, Status, query, type F } from "../hospital/kit";
import { HospitalStaffDialog, StaffPasswordDialog } from "./HospitalStaffDialogs";
import { AdminForm, PRODUCT_NAME, useAdmin, useAdminSave, type Product } from "./shared";

interface Person { id: number; fullName: string; email: string; phone: string | null; status: string; owner: boolean; lastLoginAt: string | null; tenantId: number; tenantName: string; product: Product; tenantStatus: string; isDemo: boolean; roles: string | null }

/** Everybody with an account, in every organisation. */
export function People() {
  const [q, setQ] = useState("");
  const [product, setProduct] = useState("");
  const [who, setWho] = useState("");
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useAdmin<Page<Person>>(`/people${query({ q: term, product, owners: who === "OWNERS", page, size: 25 })}`);
  return (
    <>
      <PageHeader title="Users and access" description="Everyone with an account in any business or hospital. Open their organisation to change what they can do." />
      <Card>
        <div className="mb-4 flex flex-wrap items-end gap-3">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, email or organisation" />
          <Pick label="Product" value={product} onChange={(v) => { setProduct(v); setPage(0); }} options={[["BUSINESS", "Business OS"], ["HOSPITAL", "Hospital OS"]]} all="Both products" />
          <Pick label="People" value={who} onChange={(v) => { setWho(v); setPage(0); }} options={[["OWNERS", "Owners only"]]} all="Everyone" />
        </div>
        <List q={list} rows={list.data?.items} empty="Nobody matches" cols={[
          { head: "Name", main: true, cell: (p) => <>{p.fullName} {p.owner && <Badge tone="navy">owner</Badge>}<span className="block text-xs font-normal text-slate">{p.email}</span></> },
          { head: "Organisation", cell: (p) => <><Link className="font-medium text-navy hover:underline" to={`/admin/tenants/${p.tenantId}${p.product === "HOSPITAL" ? "?tab=people" : ""}`}>{p.tenantName}</Link><span className="block text-xs text-slate">{PRODUCT_NAME[p.product]}{p.isDemo && ", demo"}</span></> },
          { head: "Roles", cell: (p) => p.roles ?? "No role" }, { head: "Last signed in", cell: (p) => (p.lastLoginAt ? dateTime(p.lastLoginAt) : "Never") }, { head: "Status", cell: (p) => <Status value={p.status} /> },
        ]} />
        {list.data && <Pager page={page} size={25} total={list.data.total} onChange={setPage} />}
      </Card>
    </>
  );
}

interface Member { id: number; fullName: string; email: string; phone: string | null; status: string; owner: boolean; lastLoginAt: string | null; roles: string | null }
const WHY: F = { name: "reason", label: "Reason", required: true, wide: true, hint: "Kept in the audit log." };

/** The people of one organisation: owners, administrators, invitations and access. */
export function TenantPeople({ tenantId, hospital }: { tenantId: number; hospital: boolean }) {
  const { me } = useAdminSession();
  const q = useAdmin<Member[]>(`/tenants/${tenantId}/users`);
  const [add, setAdd] = useState(false);
  const [owner, setOwner] = useState<Member | null>(null);
  const [access, setAccess] = useState<Member | null>(null);
  const [staff, setStaff] = useState<Member | "new" | null>(null);
  const [password, setPassword] = useState<Member | null>(null);
  const invite = useAdminSave<Member>((p) => ({ path: `/tenants/${tenantId}/users/${p.id}/invite` }), "Invitation sent again");
  const can = me?.role === "SUPER_ADMIN";
  const owners = q.data?.filter((p) => p.owner && p.status !== "DISABLED").length ?? 0;
  const word = hospital ? "hospital" : "business";
  return (
    <Card title="People" description={`${q.data?.length ?? 0} with an account, ${owners} ${owners === 1 ? "owner" : "owners"}`} actions={can && <>{hospital && <Button variant="secondary" onClick={() => setStaff("new")}>Add staff</Button>}<Button onClick={() => setAdd(true)}>Invite owner or administrator</Button></>}>
      <List q={q} rows={q.data} empty="Nobody yet" cols={[
        { head: "Name", main: true, cell: (p) => <>{p.fullName} {p.owner && <Badge tone="navy">owner</Badge>}<span className="block text-xs font-normal text-slate">{p.email}</span></> },
        { head: "Roles", cell: (p) => p.roles ?? "No role" }, { head: "Last signed in", cell: (p) => (p.lastLoginAt ? dateTime(p.lastLoginAt) : "Never") }, { head: "Status", cell: (p) => <Status value={p.status} /> },
      ]} actions={can ? (p) => (
        <span className="inline-flex flex-wrap justify-end gap-2">
          {p.status === "INVITED" && <Button size="sm" variant="secondary" loading={invite.isPending && invite.variables?.id === p.id} onClick={() => invite.mutate(p)}>Send invitation again</Button>}
          {p.status !== "DISABLED" && (!p.owner || owners > 1) && <Button size="sm" variant="secondary" onClick={() => setOwner(p)}>{p.owner ? "Remove as owner" : "Make owner"}</Button>}
          {hospital && !p.owner && p.status !== "DISABLED" && <Button size="sm" variant="secondary" onClick={() => setStaff(p)}>Roles</Button>}
          {p.status !== "DISABLED" && <Button size="sm" variant="secondary" onClick={() => setPassword(p)}>Password</Button>}
          {!p.owner && <Button size="sm" variant="ghost" onClick={() => setAccess(p)}>{p.status === "DISABLED" ? "Restore access" : "Stop access"}</Button>}
        </span>
      ) : undefined} />
      {add && <AdminForm title="Invite somebody" intro="They get an email with a link to choose their own password." submit="Send invitation" say="Invitation sent" onClose={() => setAdd(false)}
        fields={[{ name: "fullName", label: "Full name", required: true }, { name: "email", label: "Email", type: "email", required: true }, { name: "phone", label: "Phone", type: "tel" }, { name: "as", label: "Access", type: "select", required: true, options: [["ADMIN", "Administrator"], ["OWNER", "Owner"]] }, WHY]}
        initial={{ fullName: "", email: "", phone: "", as: "ADMIN", reason: "" }} send={({ as, ...b }) => ({ path: `/tenants/${tenantId}/users`, body: { ...b, owner: as === "OWNER" } })} />}
      {staff && <HospitalStaffDialog tenantId={tenantId} userId={staff === "new" ? undefined : staff.id} onClose={() => setStaff(null)} />}
      {password && <StaffPasswordDialog tenantId={tenantId} user={password} onClose={() => setPassword(null)} />}
      {owner && <AdminForm title={owner.owner ? `Remove ${owner.fullName} as an owner` : `Make ${owner.fullName} an owner`} submit={owner.owner ? "Remove as owner" : "Make owner"} danger={owner.owner} say="Owner changed" onClose={() => setOwner(null)} fields={[WHY]}
        intro={owner.owner ? "They keep their other roles." : `They get full access to the ${word}. To replace the current owner, remove that owner afterwards.`} send={(b) => ({ path: `/tenants/${tenantId}/users/${owner.id}/owner`, body: { owner: !owner.owner, reason: b.reason } })} />}
      {access && <AdminForm title={access.status === "DISABLED" ? `Restore the access of ${access.fullName}` : `Stop the access of ${access.fullName}`} submit={access.status === "DISABLED" ? "Restore access" : "Stop access"} danger={access.status !== "DISABLED"} say="Access changed" onClose={() => setAccess(null)} fields={[WHY]}
        intro={access.status === "DISABLED" ? undefined : "They are signed out at once. Everything they recorded is kept."} send={(b) => ({ path: `/tenants/${tenantId}/users/${access.id}/status`, body: { active: access.status === "DISABLED", reason: b.reason } })} />}
    </Card>
  );
}
