import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Crown, Search, UserMinus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { api, errorMessage, get } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import type { Product } from "./shared";
import { Alert, Badge, Button, Card, Dialog, Empty, Input, PageHeader, Spinner, statusTone } from "../../components/ui";

interface TenantRow { id: number; name: string; status: string; email: string; ownerEmail?: string; planName: string }
interface Person {
  id: number; fullName: string; email: string; phone: string | null; status: string; owner: boolean; allBranches: boolean;
  lastLoginAt: string | null; createdAt: string; roles: string | null; branches: string | null;
}

/**
 * Choose who owns each business. An owner has full access to every branch, the warehouse and the business settings.
 * A business always keeps at least one active owner.
 */
export function Owners({ product = "BUSINESS" }: { product?: Product }) {
  const hospital = product === "HOSPITAL";
  const one = hospital ? "hospital" : "business";
  const { me } = useAdminSession();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const tenantId = Number(params.get("tenant")) || null;
  const search = useQuery({
    queryKey: ["admin", "owner-search", product, q],
    queryFn: () => get<{ items: TenantRow[] }>(`/api/platform/tenants?q=${encodeURIComponent(q)}&product=${product}&page=0&size=10`, "admin"),
  });
  const pick = (id: number) => setParams({ tenant: String(id) });
  const byId = /^\d+$/.test(q.trim()) ? Number(q.trim()) : null;

  return (
    <>
      <PageHeader title={hospital ? "Hospital owners" : "Business owners"} description={`Pick a ${one} to see everyone in it and their roles, then choose who its owners are. Owners have full access, including every ${hospital ? "site and module" : "branch and the warehouse"}.`} />
      <div className="grid gap-6 lg:grid-cols-[320px_minmax(0,1fr)]">
        <Card title={hospital ? "Hospital" : "Business"}>
          <div className="relative">
            <Search className="pointer-events-none absolute left-3 top-1/2 size-4 -translate-y-1/2 text-slate" aria-hidden />
            <input className="input pl-9" value={q} onChange={(e) => setQ(e.target.value)} placeholder="ID, name or email" aria-label={`Find a ${one}`} />
          </div>
          {byId && <Button className="mt-3 w-full" variant="secondary" onClick={() => pick(byId)}>Open {one} {byId}</Button>}
          <ul className="mt-3 divide-y divide-line">
            {search.data?.items.map((t) => (
              <li key={t.id}>
                <button onClick={() => pick(t.id)} aria-current={tenantId === t.id}
                  className={`w-full rounded-lg px-2 py-2.5 text-left transition hover:bg-cloud ${tenantId === t.id ? "bg-cloud" : ""}`}>
                  <span className="block font-semibold text-navy">{t.name} <span className="font-normal text-slate">#{t.id}</span></span>
                  <span className="block text-xs text-slate">{t.ownerEmail ?? t.email} · {t.planName}</span>
                </button>
              </li>
            ))}
          </ul>
          {search.data?.items.length === 0 && <p className="mt-3 text-sm text-slate">No {one} matches.</p>}
        </Card>
        {tenantId ? <People tenantId={tenantId} canChange={me?.role === "SUPER_ADMIN"} /> : (
          <Card><Empty title={`Choose a ${one}`}>Search by its ID, name or email, then pick it from the list.</Empty></Card>
        )}
      </div>
    </>
  );
}

function People({ tenantId, canChange }: { tenantId: number; canChange: boolean }) {
  const tenant = useQuery({ queryKey: ["admin", "tenant", tenantId], queryFn: () => get<{ tenant: { id: number; status: string }; organisation: { name: string } }>(`/api/platform/tenants/${tenantId}`, "admin") });
  const people = useQuery({ queryKey: ["admin", "tenant-users", tenantId], queryFn: () => get<Person[]>(`/api/platform/tenants/${tenantId}/users`, "admin") });
  const [change, setChange] = useState<{ person: Person; owner: boolean } | null>(null);
  if (tenant.isError || people.isError) return <Alert tone="error">{errorMessage(tenant.error ?? people.error)}</Alert>;
  if (!tenant.data || !people.data) return <Spinner />;
  const owners = people.data.filter((p) => p.owner && p.status !== "DISABLED");
  return (
    <Card title={`${tenant.data.organisation?.name ?? "Business"} · #${tenantId}`}
      description={`${people.data.length} ${people.data.length === 1 ? "person" : "people"} · ${owners.length} owner${owners.length === 1 ? "" : "s"}`}>
      {!canChange && <div className="mb-4"><Alert tone="info">Only super administrators can change owners.</Alert></div>}
      <div className="overflow-x-auto">
        <table className="w-full min-w-[720px] text-sm">
          <thead><tr className="border-b border-line"><th className="table-head py-2.5">Person</th><th className="table-head">Roles</th><th className="table-head">Branches</th>
            <th className="table-head">Status</th><th className="table-head">Last signed in</th><th className="table-head" /></tr></thead>
          <tbody>
            {people.data.map((p) => (
              <tr key={p.id} className="border-b border-line/70 last:border-0">
                <td className="py-3">
                  <p className="font-semibold text-navy">{p.fullName} {p.owner && <Badge tone="navy"><Crown className="size-3" aria-hidden /> owner</Badge>}</p>
                  <p className="text-xs text-slate">{p.email}{p.phone ? ` · ${p.phone}` : ""} · user #{p.id}</p>
                </td>
                <td className="text-slate">{p.roles ?? "No role"}</td>
                <td className="text-slate">{p.allBranches || p.owner ? "All branches" : p.branches ?? "None"}</td>
                <td><Badge tone={statusTone(p.status)}>{titleCase(p.status)}</Badge></td>
                <td className="whitespace-nowrap text-slate">{p.lastLoginAt ? dateTime(p.lastLoginAt) : "Never"}</td>
                <td className="text-right">
                  {canChange && (p.owner
                    ? <Button size="sm" variant="ghost" disabled={owners.length <= 1 && p.status !== "DISABLED"} title={owners.length <= 1 ? "A business needs at least one owner" : undefined}
                        onClick={() => setChange({ person: p, owner: false })}><UserMinus className="size-4" />Remove as owner</Button>
                    : <Button size="sm" variant="secondary" disabled={p.status === "DISABLED"} onClick={() => setChange({ person: p, owner: true })}><Crown className="size-4" />Make owner</Button>)}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
      {change && <ChangeOwner tenantId={tenantId} person={change.person} owner={change.owner} onClose={() => setChange(null)} />}
    </Card>
  );
}

function ChangeOwner({ tenantId, person, owner, onClose }: { tenantId: number; person: Person; owner: boolean; onClose: () => void }) {
  const qc = useQueryClient();
  const [reason, setReason] = useState("");
  const save = useMutation({
    mutationFn: () => api("POST", `/api/platform/tenants/${tenantId}/users/${person.id}/owner`, { realm: "admin", body: { owner, reason } }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["admin", "tenant-users", tenantId] });
      qc.invalidateQueries({ queryKey: ["admin", "tenant", tenantId] });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={owner ? `Make ${person.fullName} a business owner` : `Remove ${person.fullName} as a business owner`}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={save.isPending} disabled={reason.trim().length < 3} onClick={() => save.mutate()}>{owner ? "Make owner" : "Remove as owner"}</Button></>}>
      <div className="space-y-4">
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <p className="text-sm text-slate">
          {owner
            ? `${person.fullName} will get full access to this business: every branch, the warehouse, staff, reports and settings. Current owners keep their access.`
            : `${person.fullName} loses owner access straight away. They keep their other roles${person.roles && person.roles !== "Business Owner" ? ` (${person.roles.replace(/(^|, )Business Owner/, "").replace(/^, /, "")})` : "; with no other role, they become a Business Administrator"}.`}
        </p>
        <Input label="Reason (kept in the audit logs and shown to the business)" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={255} required
          placeholder={owner ? "e.g. Owner asked to hand over the account" : "e.g. Left the business"} />
      </div>
    </Dialog>
  );
}
