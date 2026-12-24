import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Crown, Pencil, Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Tabs } from "../../components/kit";
import { ApiError, api, get } from "../../lib/api";
import { money } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, Toggle } from "../../components/ui";

export interface Plan {
  id: number;
  code: string;
  name: string;
  description: string;
  product: "BUSINESS" | "HOSPITAL";
  billingType: "RECURRING" | "LIFETIME";
  monthlyPrice: number;
  annualPrice: number;
  currency: string;
  trialDays: number;
  isPublic: boolean;
  status: "ACTIVE" | "ARCHIVED";
  sortOrder: number;
  limits: Record<string, number>;
  features: Record<string, boolean>;
  subscribers?: number;
}

export const FEATURES: Record<Plan["product"], Record<string, string>> = {
  BUSINESS: {
    ACCOUNTING: "Full double-entry accounting and financial statements",
    ADVANCED_REPORTS: "Advanced stock, sales and branch analytics",
    ADVANCED_CONTROLS: "Purchase requisitions and custom roles",
  },
  HOSPITAL: {
    HOSPITAL_STAFF: "Staff and HR records", HOSPITAL_ATTENDANCE: "GPS attendance", HOSPITAL_SHIFTS: "Shift scheduling", HOSPITAL_LEAVE: "Leave management", HOSPITAL_STORES: "Inventory and stores", HOSPITAL_DISPENSING: "Patient drug dispensing",
    HOSPITAL_PROCUREMENT: "Procurement and approval workflows", HOSPITAL_EXPENSES: "Expense requests", HOSPITAL_REPORTS: "Hospital reports", HOSPITAL_BRANDING: "Hospital branding", ADVANCED_CONTROLS: "Custom roles", ACCOUNTING: "Full double-entry accounting",
  },
};
export const LIMITS: Record<string, string> = { MAX_BRANCHES: "Branches or sites", MAX_USERS: "Users", MAX_STORAGE_MB: "File storage (MB)" };

const limitText = (n?: number) => (n === undefined || n === -1 ? "Unlimited" : String(n));

export function Plans() {
  const { me } = useAdminSession();
  const q = useQuery({ queryKey: ["admin", "plans"], queryFn: () => get<Plan[]>("/api/platform/plans", "admin") });
  const [params, setParams] = useSearchParams();
  const product: Plan["product"] = params.get("product") === "HOSPITAL" ? "HOSPITAL" : "BUSINESS";
  const [editing, setEditing] = useState<Plan | "new" | null>(null);
  const canEdit = me?.role === "SUPER_ADMIN" || me?.role === "BILLING";
  return (
    <>
      <PageHeader
        title="Plans"
        description="What businesses and hospitals pay and what each plan allows. Price changes apply to new purchases and renewals; current periods keep the price that was paid."
        actions={canEdit && <Button onClick={() => setEditing("new")}><Plus className="size-4" aria-hidden /> New plan</Button>}
      />
      <Tabs value={product} onChange={(v) => setParams({ product: v }, { replace: true })} tabs={[{ value: "BUSINESS", label: "Business OS" }, { value: "HOSPITAL", label: "Hospital OS" }]} />
      {q.isLoading ? <Spinner /> : (
        <div className="grid gap-5 md:grid-cols-2 xl:grid-cols-4">
          {q.data?.filter((p) => p.product === product).map((p) => (
            <article key={p.id} className={`card flex flex-col p-5 ${p.billingType === "LIFETIME" ? "ring-2 ring-gold/60" : ""}`}>
              <div className="flex items-start justify-between gap-2">
                <div>
                  <h2 className="flex items-center gap-2 text-lg font-bold">
                    {p.billingType === "LIFETIME" && <Crown className="size-5 text-gold" aria-hidden />}
                    {p.name}
                  </h2>
                  <p className="text-xs font-semibold tracking-wide text-slate">{p.code}</p>
                </div>
                <div className="flex flex-col items-end gap-1">
                  {p.status === "ARCHIVED" ? <Badge tone="red">archived</Badge> : p.isPublic ? <Badge tone="green">on sale</Badge> : <Badge tone="navy">admin only</Badge>}
                </div>
              </div>
              {p.billingType === "LIFETIME" ? (
                <p className="mt-4 font-display text-2xl font-extrabold text-navy">Free for life</p>
              ) : (
                <div className="mt-4">
                  <p className="num font-display text-2xl font-extrabold text-navy">{money(p.monthlyPrice)}<span className="text-sm font-medium text-slate">/month</span></p>
                  <p className="num text-sm text-slate">{money(p.annualPrice)}/year · {p.trialDays}-day trial</p>
                </div>
              )}
              <p className="mt-3 text-sm text-slate">{p.description}</p>
              <ul className="mt-4 space-y-1.5 text-sm">
                {Object.entries(LIMITS).map(([k, label]) => (
                  <li key={k} className="flex justify-between"><span className="text-slate">{label}</span><span className="font-semibold">{limitText(p.limits[k])}</span></li>
                ))}
                {Object.entries(FEATURES[p.product]).map(([k, label]) => (
                  <li key={k} className={p.features[k] ? "text-charcoal" : "text-slate/60 line-through"}>{label}</li>
                ))}
              </ul>
              <div className="mt-auto flex items-center justify-between border-t border-line pt-4 text-sm">
                <span className="text-slate">{p.subscribers ?? 0} {p.subscribers === 1 ? "subscriber" : "subscribers"}</span>
                {canEdit && <Button variant="secondary" size="sm" onClick={() => setEditing(p)}><Pencil className="size-3.5" aria-hidden /> Edit</Button>}
              </div>
            </article>
          ))}
        </div>
      )}
      <Card className="mt-6" title="About the Lifetime plan">
        <p className="text-sm text-slate">
          An account on a lifetime plan is never invoiced, never charged and never expires. The home pages show it as “Price is based on discussion”, but nobody can choose it at sign-up or checkout: you give it to a
          business or hospital with <strong>Change plan</strong> on its page, or when you create it. You can edit what it allows here.
        </p>
      </Card>
      {editing && <PlanDialog product={product} plan={editing === "new" ? null : editing} onClose={() => setEditing(null)} />}
    </>
  );
}

function PlanDialog({ plan, product, onClose }: { plan: Plan | null; product: Plan["product"]; onClose: () => void }) {
  const qc = useQueryClient();
  const [f, setF] = useState(() => ({
    product,
    code: plan?.code ?? "",
    name: plan?.name ?? "",
    description: plan?.description ?? "",
    billingType: plan?.billingType ?? "RECURRING",
    monthlyPrice: String(plan?.monthlyPrice ?? ""),
    annualPrice: String(plan?.annualPrice ?? ""),
    trialDays: String(plan?.trialDays ?? 14),
    isPublic: plan?.isPublic ?? true,
    status: plan?.status ?? "ACTIVE",
    sortOrder: String(plan?.sortOrder ?? 50),
    limits: { MAX_BRANCHES: plan?.limits.MAX_BRANCHES ?? 1, MAX_USERS: plan?.limits.MAX_USERS ?? 2, MAX_STORAGE_MB: plan?.limits.MAX_STORAGE_MB ?? -1 } as Record<string, number>,
    features: Object.fromEntries(Object.keys(FEATURES[product]).map((k) => [k, !!plan?.features[k]])) as Record<string, boolean>,
  }));
  const lifetime = f.billingType === "LIFETIME";
  const save = useMutation({
    mutationFn: () =>
      api(plan ? "PUT" : "POST", plan ? `/api/platform/plans/${plan.id}` : "/api/platform/plans", {
        realm: "admin",
        body: {
          ...f,
          monthlyPrice: lifetime ? 0 : f.monthlyPrice || "0",
          annualPrice: lifetime ? 0 : f.annualPrice || "0",
          trialDays: lifetime ? 0 : Number(f.trialDays || 0),
          isPublic: lifetime ? false : f.isPublic,
          sortOrder: Number(f.sortOrder || 0),
        },
      }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["admin", "plans"] });
      onClose();
    },
  });
  const err = save.error as ApiError | null;
  const fe = err?.fields ?? {};
  return (
    <Dialog open onClose={onClose} title={plan ? `Edit ${plan.name}` : "New plan"} wide
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Save plan</Button></>}>
      <div className="space-y-5">
        <div className="grid gap-4 sm:grid-cols-2">
          <Input label="Name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} error={fe.name} />
          <Input label="Code" value={f.code} onChange={(e) => setF({ ...f, code: e.target.value.toUpperCase() })} error={fe.code} hint="Capital letters, digits and underscores." />
          <div className="sm:col-span-2">
            <Input label="Description" value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} error={fe.description} />
          </div>
          <Select label="Billing" value={f.billingType} onChange={(e) => setF({ ...f, billingType: e.target.value as Plan["billingType"] })}
            hint={plan?.subscribers ? "Cannot change while anyone is on this plan." : undefined} disabled={!!plan?.subscribers}>
            <option value="RECURRING">Recurring (monthly or annual)</option>
            <option value="LIFETIME">Lifetime (never pays)</option>
          </Select>
          <Select label="Status" value={f.status} onChange={(e) => setF({ ...f, status: e.target.value as Plan["status"] })}>
            <option value="ACTIVE">Active</option>
            <option value="ARCHIVED">Archived (nobody new)</option>
          </Select>
        </div>
        {lifetime ? (
          <Alert tone="info" title="Lifetime plan">Price and trial are always zero, and the plan is never offered for sale. Only administrators can assign it.</Alert>
        ) : (
          <div className="grid gap-4 sm:grid-cols-3">
            <Input label="Monthly price (₦)" inputMode="decimal" value={f.monthlyPrice} onChange={(e) => setF({ ...f, monthlyPrice: e.target.value })} error={fe.monthlyPrice} />
            <Input label="Annual price (₦)" inputMode="decimal" value={f.annualPrice} onChange={(e) => setF({ ...f, annualPrice: e.target.value })} error={fe.annualPrice} />
            <Input label="Free trial (days)" inputMode="numeric" value={f.trialDays} onChange={(e) => setF({ ...f, trialDays: e.target.value })} error={fe.trialDays} />
          </div>
        )}
        <div className="grid gap-4 sm:grid-cols-3">
          {Object.entries(LIMITS).map(([k, label]) => (
            <Input key={k} label={`${label} allowed`} inputMode="numeric" value={String(f.limits[k])} hint="-1 for unlimited"
              onChange={(e) => setF({ ...f, limits: { ...f.limits, [k]: Number(e.target.value) } })} />
          ))}
          <Input label="Display order" inputMode="numeric" value={f.sortOrder} onChange={(e) => setF({ ...f, sortOrder: e.target.value })} />
        </div>
        <div className="space-y-4 rounded-xl border border-line p-4">
          {Object.entries(FEATURES[product]).map(([k, label]) => (
            <Toggle key={k} label={label} checked={!!f.features[k]} onChange={(v) => setF({ ...f, features: { ...f.features, [k]: v } })} />
          ))}
          {!lifetime && <Toggle label="Show on the pricing and sign-up pages" checked={f.isPublic} onChange={(v) => setF({ ...f, isPublic: v })} />}
        </div>
        {err && <Alert tone="error">{err.message}</Alert>}
      </div>
    </Dialog>
  );
}
