import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Crown, Plus, Search, Stamp, Trash2, Upload } from "lucide-react";
import { lazy, Suspense, useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { ApiError, api, get } from "../../lib/api";
import { date, dateTime, money, titleCase } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import { Alert, Badge, Button, Card, Dialog, Empty, Input, PageHeader, Select, Spinner, statusTone } from "../../components/ui";
import { ImportDialog } from "../../components/ImportDialog";
import { Tabs } from "../../components/kit";
import { TenantBranding } from "../app/Settings";
import type { Plan } from "./Plans";
import { AccountDialog, DetailsDialog, ExtendDialog, ModulesDialog, PaymentDialog, PRODUCT_NAME, useAdmin, type AccountAction, type Product, type Setup } from "./shared";
import { RECORD_TABS, TenantOverview, TenantRecords, type RecordTab } from "./TenantRecords";

const HospitalDetail = lazy(() => import("./HospitalDetail"));

interface Page<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
}
interface TenantRow {
  id: number;
  name: string;
  product: Product;
  isDemo: boolean;
  status: string;
  email: string;
  phone: string;
  city?: string;
  state?: string;
  subscriptionStatus: string;
  billingCycle: string;
  currentPeriodEnd?: string;
  trialEndsAt?: string;
  planName: string;
  ownerEmail?: string;
  createdAt: string;
}

export function subscriptionBadge(status: string, cycle?: string) {
  if (cycle === "LIFETIME") return <Badge tone="navy"><Crown className="size-3" aria-hidden /> lifetime</Badge>;
  return <Badge tone={statusTone(status)}>{titleCase(status)}</Badge>;
}

const LISTS = {
  "": { title: "Organisations", description: "Every business and hospital on InventryPro, with its plan and account status.", one: "Organisation", many: "organisations" },
  BUSINESS: { title: "Business OS", description: "Every business on InventryPro, with its plan and account status.", one: "Business", many: "businesses" },
  HOSPITAL: { title: "Hospital OS", description: "Every hospital on InventryPro, with its plan and account status.", one: "Hospital", many: "hospitals" },
};

export function Tenants({ product: fixed }: { product?: Product }) {
  const [params, setParams] = useSearchParams();
  const q = params.get("q") ?? "";
  const status = params.get("status") ?? "";
  const page = Number(params.get("page") ?? 0);
  const product = fixed ?? ((params.get("product") as Product | null) || "");
  const words = LISTS[fixed ?? ""];
  const put = (next: Record<string, string>) => setParams((p) => { const n = new URLSearchParams(p); n.delete("page"); for (const [k, v] of Object.entries(next)) if (v) n.set(k, v); else n.delete(k); return n; }, { replace: true });
  const [creating, setCreating] = useState(false);
  const { me } = useAdminSession();
  const list = useQuery({
    queryKey: ["admin", "tenants", q, status, product, page],
    queryFn: () => get<Page<TenantRow>>(`/api/platform/tenants?q=${encodeURIComponent(q)}&status=${status}&product=${product}&page=${page}&size=25`, "admin"),
  });
  const canEdit = me?.role === "SUPER_ADMIN" || me?.role === "BILLING";
  return (
    <>
      <PageHeader
        title={words.title}
        description={words.description}
        actions={<>
          {fixed === "HOSPITAL" && me?.role !== "BILLING" && <Link to="/admin/hospitals/areas"><Button variant="secondary">Attendance areas map</Button></Link>}
          {fixed === "HOSPITAL" && <Link to="/admin/hospitals/demo"><Button variant="secondary">Demo hospital</Button></Link>}
          {canEdit && fixed !== "HOSPITAL" && <Button variant={fixed ? "primary" : "secondary"} onClick={() => setCreating(true)}><Plus className="size-4" aria-hidden /> New business</Button>}
          {canEdit && fixed !== "BUSINESS" && <Link to="/admin/hospitals/new"><Button><Plus className="size-4" aria-hidden /> New hospital</Button></Link>}
        </>}
      />
      <div className="card p-4">
        <div className="flex flex-wrap gap-3">
          <label className="relative min-w-60 flex-1">
            <span className="sr-only">Search</span>
            <Search className="absolute top-3 left-3 size-4 text-slate" aria-hidden />
            <input className="input pl-9" placeholder="Name, email, phone or ID" value={q} onChange={(e) => put({ q: e.target.value })} />
          </label>
          {!fixed && <select className="input w-auto" value={product} onChange={(e) => put({ product: e.target.value })} aria-label="Filter by product"><option value="">Both products</option><option value="BUSINESS">Business OS</option><option value="HOSPITAL">Hospital OS</option></select>}
          <select className="input w-auto" value={status} onChange={(e) => put({ status: e.target.value })} aria-label="Filter by status">
            <option value="">All statuses</option>
            <option value="TRIALING">On trial</option>
            <option value="ACTIVE">Active</option>
            <option value="LIFETIME">Lifetime</option>
            <option value="PAST_DUE">Past due</option>
            <option value="EXPIRED">Expired</option>
            <option value="CANCELLED">Cancelled</option>
            <option value="PENDING_PAYMENT">Waiting for activation</option>
            <option value="SUSPENDED">Suspended</option>
            <option value="CLOSED">Deactivated</option>
          </select>
        </div>
        <div className="mt-4 overflow-x-auto">
          {list.isLoading ? (
            <Spinner />
          ) : list.isError ? (
            <Alert tone="error">Could not load the list. {(list.error as ApiError).message}</Alert>
          ) : !list.data?.items.length ? (
            <Empty title={`No ${words.many} match`} />
          ) : (
            <table className="w-full min-w-[720px] text-sm">
              <thead>
                <tr className="border-b border-line">
                  <th className="table-head py-2">{words.one}</th>
                  <th className="table-head py-2">Plan</th>
                  <th className="table-head py-2">Subscription</th>
                  <th className="table-head py-2">Renews / ends</th>
                  <th className="table-head py-2">Account</th>
                  <th className="table-head py-2">Joined</th>
                </tr>
              </thead>
              <tbody className="divide-y divide-line">
                {list.data.items.map((t) => (
                  <tr key={t.id} className="hover:bg-cloud/60">
                    <td className="py-3">
                      <Link to={`/admin/tenants/${t.id}`} className="font-semibold text-navy hover:underline">{t.name}</Link>
                      <p className="text-xs text-slate">#{t.id} · {t.ownerEmail ?? t.email}{!fixed && ` · ${PRODUCT_NAME[t.product]}`}{t.isDemo && " · demo"}</p>
                    </td>
                    <td className="py-3">{t.planName}</td>
                    <td className="py-3">{subscriptionBadge(t.subscriptionStatus, t.billingCycle)}</td>
                    <td className="py-3 text-slate">{t.billingCycle === "LIFETIME" ? "Never" : date(t.currentPeriodEnd ?? t.trialEndsAt)}</td>
                    <td className="py-3"><Badge tone={statusTone(t.status)}>{t.status === "CLOSED" ? "Deactivated" : titleCase(t.status)}</Badge></td>
                    <td className="py-3 text-slate">{date(t.createdAt)}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          )}
        </div>
        {list.data && list.data.total > list.data.size && (
          <div className="mt-4 flex items-center justify-between text-sm text-slate">
            <span>{list.data.total} {words.many}</span>
            <div className="flex gap-2">
              <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => put({ page: String(page - 1) })}>Previous</Button>
              <Button variant="secondary" size="sm" disabled={(page + 1) * list.data.size >= list.data.total} onClick={() => put({ page: String(page + 1) })}>Next</Button>
            </div>
          </div>
        )}
      </div>
      <CreateTenantDialog open={creating} onClose={() => setCreating(false)} />
    </>
  );
}

function CreateTenantDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const nav = useNavigate();
  const plans = useQuery({ queryKey: ["admin", "plans"], queryFn: () => get<Plan[]>("/api/platform/plans", "admin"), enabled: open });
  const [v, setV] = useState({ name: "", email: "", phone: "", addressLine: "", city: "", state: "", ownerName: "", ownerEmail: "", planId: "", cycle: "MONTHLY" });
  const [error, setError] = useState<ApiError | null>(null);
  const create = useMutation({
    mutationFn: () => {
      const plan = plans.data?.find((p) => String(p.id) === v.planId);
      return api<{ tenantId: number }>("POST", "/api/platform/tenants", {
        realm: "admin",
        body: {
          business: { name: v.name, businessType: "SOLE_PROPRIETORSHIP", industry: "SOLAR_ELECTRICAL", email: v.email, phone: v.phone, addressLine: v.addressLine, city: v.city, state: v.state, country: "NG", currency: "NGN", vatRegistered: false },
          administrator: { fullName: v.ownerName, email: v.ownerEmail || v.email },
          branch: { name: "Head Office", city: v.city, state: v.state },
          planId: Number(v.planId),
          billingCycle: plan?.billingType === "LIFETIME" ? "LIFETIME" : v.cycle,
          acceptTerms: true,
        },
      });
    },
    onSuccess: (r) => {
      onClose();
      nav(`/admin/tenants/${r.tenantId}`);
    },
    onError: (e) => setError(e as ApiError),
  });
  const set = (k: keyof typeof v) => (e: React.ChangeEvent<HTMLInputElement | HTMLSelectElement>) => setV({ ...v, [k]: e.target.value });
  const chosen = plans.data?.find((p) => String(p.id) === v.planId);
  const fe = error?.fields ?? {};
  return (
    <Dialog open={open} onClose={onClose} title="Create a business" wide
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={create.isPending} onClick={() => create.mutate()} disabled={!v.planId}>Create and invite owner</Button></>}>
      <div className="grid gap-4 sm:grid-cols-2">
        <Input label="Business name" value={v.name} onChange={set("name")} error={fe["business.name"]} />
        <Input label="Business email" type="email" value={v.email} onChange={set("email")} error={fe["business.email"]} />
        <Input label="Phone" value={v.phone} onChange={set("phone")} error={fe["business.phone"]} />
        <Input label="Address" value={v.addressLine} onChange={set("addressLine")} error={fe["business.addressLine"]} />
        <Input label="City" value={v.city} onChange={set("city")} />
        <Input label="State" value={v.state} onChange={set("state")} />
        <Input label="Owner's full name" value={v.ownerName} onChange={set("ownerName")} error={fe["administrator.fullName"]} />
        <Input label="Owner's email" type="email" value={v.ownerEmail} onChange={set("ownerEmail")} hint="They receive an invitation to choose a password." error={fe["administrator.email"]} />
        <Select label="Plan" value={v.planId} onChange={set("planId")}>
          <option value="">Choose a plan</option>
          {plans.data?.filter((p) => p.status === "ACTIVE" && p.product !== "HOSPITAL").map((p) => (
            <option key={p.id} value={p.id}>{p.name}{p.billingType === "LIFETIME" ? " (no payment ever)" : ""}</option>
          ))}
        </Select>
        {chosen?.billingType !== "LIFETIME" && (
          <Select label="Billing" value={v.cycle} onChange={set("cycle")}>
            <option value="MONTHLY">Monthly</option>
            <option value="ANNUAL">Annual</option>
          </Select>
        )}
      </div>
      {error && <div className="mt-4"><Alert tone="error">{error.message}</Alert></div>}
    </Dialog>
  );
}

export interface TenantDetailData {
  tenant: { id: number; name: string; product: Product; isDemo: boolean; status: string; statusReason?: string; createdVia: string; createdAt: string };
  organisation: Record<string, string | boolean | null>;
  owner?: { fullName: string; email: string; phone?: string; status: string; emailVerifiedAt?: string; lastLoginAt?: string };
  usage: { users: number; branches: number; products: number; lastActivity?: string };
  subscription: { status: string; billingCycle: string; priceAmount: number; currency: string; trialEndsAt?: string; currentPeriodEnd?: string; graceEndsAt?: string; planName: string; planId: number; billingType: string; cardLast4?: string; autoRenew: boolean; cancelAtPeriodEnd: boolean };
  invoices: { id: number; invoiceNo: string; purpose: string; total: number; currency: string; status: string; issuedAt: string; paidAt?: string; planName: string }[];
  payments: { reference: string; amount: number; currency: string; status: string; testMode: boolean; createdAt: string; failureReason?: string }[];
  events: { eventType: string; fromStatus?: string; toStatus?: string; details?: string; actor: string; createdAt: string }[];
  audit: { actorName: string; action: string; summary: string; createdAt: string }[];
}

export function TenantDetail() {
  const { id } = useParams();
  const { me } = useAdminSession();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["admin", "tenant", id], queryFn: () => get<TenantDetailData>(`/api/platform/tenants/${id}`, "admin") });
  const [dialog, setDialog] = useState<"plan" | AccountAction | "details" | "modules" | "extend" | "payment" | "delete" | "import" | null>(null);
  const [params, setParams] = useSearchParams();
  const seesRecords = me?.role === "SUPER_ADMIN" || me?.role === "SUPPORT";
  const stores = useQuery({ queryKey: ["admin", "stores", id], queryFn: () => get<{ id: number; name: string }[]>(`/api/platform/tenants/${id}/import/stores`, "admin"), enabled: dialog === "import" });
  const setup = useAdmin<Setup>(q.data?.tenant.product === "BUSINESS" && dialog === "modules" ? `/tenants/${id}/setup` : null);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">Organisation not found.</Alert>;
  if (q.data.tenant.product === "HOSPITAL") return <Suspense fallback={<Spinner />}><HospitalDetail d={q.data} /></Suspense>;
  const d = q.data;
  const s = d.subscription;
  const canEdit = me?.role === "SUPER_ADMIN" || me?.role === "BILLING";
  const lifetime = s.billingCycle === "LIFETIME";
  const refresh = () => qc.invalidateQueries({ queryKey: ["admin"] });
  const wanted = params.get("tab");
  const branding = me?.role === "SUPER_ADMIN" && wanted === "letterhead";
  const tab: "account" | "letterhead" | RecordTab = branding ? "letterhead" : seesRecords ? (RECORD_TABS.find((t) => t.value === wanted)?.value ?? (wanted === "account" ? "account" : "overview")) : "account";
  return (
    <>
      <PageHeader
        title={d.tenant.name}
        description={<>Business #{d.tenant.id} · joined {date(d.tenant.createdAt)} · {d.tenant.createdVia === "PLATFORM" ? "created by InventryPro" : "self-registered"}</>}
        actions={(canEdit || seesRecords) && (
          <>
            {seesRecords && <Button variant="secondary" onClick={() => setDialog("import")}><Upload className="size-4" aria-hidden /> Upload products or stock</Button>}
            {me?.role === "SUPER_ADMIN" && <Button variant="secondary" onClick={() => setParams({ tab: "letterhead" }, { replace: true })}><Stamp className="size-4" aria-hidden /> Set letterhead</Button>}
            {canEdit && <Button onClick={() => setDialog("plan")}><Crown className="size-4" aria-hidden /> Change plan</Button>}
            {canEdit && (d.tenant.status === "ACTIVE"
              ? <Button variant="secondary" onClick={() => setDialog("suspend")}>Suspend</Button>
              : d.tenant.status === "SUSPENDED" && <Button variant="secondary" onClick={() => setDialog("reactivate")}>Reactivate</Button>)}
            {me?.role === "SUPER_ADMIN" && (d.tenant.status === "CLOSED" ? <Button variant="secondary" onClick={() => setDialog("restore")}>Restore</Button> : <Button variant="secondary" onClick={() => setDialog("deactivate")}>Deactivate</Button>)}
            {me?.role === "SUPER_ADMIN" && <Button variant="danger" onClick={() => setDialog("delete")}><Trash2 className="size-4" aria-hidden /> Delete</Button>}
          </>
        )}
      />
      {d.tenant.status === "SUSPENDED" && <div className="mb-6"><Alert tone="error" title="Suspended">{d.tenant.statusReason}</Alert></div>}
      {d.tenant.status === "CLOSED" && <div className="mb-6"><Alert tone="error" title="Deactivated">{d.tenant.statusReason}</Alert></div>}
      {seesRecords && <Tabs value={tab} onChange={(t) => setParams({ tab: t }, { replace: true })} tabs={[...RECORD_TABS, { value: "letterhead" as const, label: "Letterhead", hidden: me?.role !== "SUPER_ADMIN" }, { value: "account" as const, label: "Plan and account" }]} />}
      {tab === "overview" && <TenantOverview tenantId={d.tenant.id} onOpen={(t) => setParams({ tab: t })} />}
      {tab === "letterhead" && <TenantBranding tenantId={d.tenant.id} />}
      {tab !== "overview" && tab !== "account" && tab !== "letterhead" && <TenantRecords key={tab} tenantId={d.tenant.id} section={tab} />}
      {tab === "account" && <div className="grid gap-6 lg:grid-cols-3">
        <Card title="Subscription" className="lg:col-span-2" actions={canEdit && <><Button size="sm" variant="secondary" onClick={() => setDialog("modules")}>Modules</Button>{!lifetime && <><Button size="sm" variant="secondary" onClick={() => setDialog("extend")}>Set end date</Button><Button size="sm" variant="secondary" onClick={() => setDialog("payment")}>Record payment</Button></>}</>}>
          <div className="grid gap-4 sm:grid-cols-3">
            <Info label="Plan" value={<span className="flex items-center gap-2">{s.planName} {subscriptionBadge(s.status, s.billingCycle)}</span>} />
            <Info label="Billing" value={lifetime ? "No payments due, ever" : `${titleCase(s.billingCycle)} · ${money(s.priceAmount, s.currency)}`} />
            <Info label={s.status === "TRIALING" ? "Trial ends" : "Current period ends"} value={lifetime ? "Never" : date(s.status === "TRIALING" ? s.trialEndsAt : s.currentPeriodEnd)} />
            {s.graceEndsAt && <Info label="Grace ends" value={date(s.graceEndsAt)} />}
            {!lifetime && <Info label="Saved card" value={s.cardLast4 ? `•••• ${s.cardLast4}${s.autoRenew ? " (auto-renew)" : ""}` : "None"} />}
            {s.cancelAtPeriodEnd && <Info label="Cancellation" value="Ends at period end" />}
          </div>
        </Card>
        <Card title="Usage">
          <div className="grid grid-cols-3 gap-3 text-center">
            <Info label="Users" value={d.usage.users} />
            <Info label="Branches" value={d.usage.branches} />
            <Info label="Products" value={d.usage.products} />
          </div>
          <p className="mt-4 text-sm text-slate">Last sign-in: {dateTime(d.usage.lastActivity)}</p>
        </Card>
        <Card title="Business details" actions={me?.role === "SUPER_ADMIN" && <Button size="sm" variant="secondary" onClick={() => setDialog("details")}>Edit</Button>}>
          <dl className="space-y-2 text-sm">
            {[["Email", d.organisation.email], ["Phone", d.organisation.phone], ["Address", [d.organisation.addressLine, d.organisation.city, d.organisation.state].filter(Boolean).join(", ")],
              ["Type", titleCase(String(d.organisation.businessType ?? ""))], ["TIN", d.organisation.taxIdentificationNumber || "—"], ["VAT registered", d.organisation.vatRegistered ? "Yes" : "No"]].map(([k, v]) => (
              <div key={String(k)} className="flex justify-between gap-3"><dt className="text-slate">{k}</dt><dd className="text-right font-medium text-navy">{String(v ?? "—")}</dd></div>
            ))}
          </dl>
        </Card>
        <Card title="Owner" actions={<Link to={`/admin/owners?tenant=${d.tenant.id}`} className="text-sm font-semibold text-emerald-600 hover:underline">People and owners →</Link>}>
          {!d.owner ? <Empty title="No owner" /> : <><p className="font-semibold text-navy">{d.owner.fullName}</p>
          <p className="text-sm text-slate">{d.owner.email}</p>
          <div className="mt-3 flex flex-wrap gap-2">
            <Badge tone={statusTone(d.owner.status)}>{titleCase(d.owner.status)}</Badge>
            {d.owner.emailVerifiedAt ? <Badge tone="green">email confirmed</Badge> : <Badge tone="gold">email not confirmed</Badge>}
          </div></>}
        </Card>
        <Card title="Payments">
          {d.payments.length === 0 ? <Empty title="No payments" /> : (
            <ul className="divide-y divide-line text-sm">
              {d.payments.map((p) => (
                <li key={p.reference} className="flex items-center justify-between py-2">
                  <span className="flex items-center gap-2"><Badge tone={statusTone(p.status)}>{p.status.toLowerCase()}</Badge>{p.testMode && <Badge tone="gold">test</Badge>}</span>
                  <span className="num font-medium">{money(p.amount, p.currency)}</span>
                </li>
              ))}
            </ul>
          )}
        </Card>
        <Card title="Subscription history" className="lg:col-span-3">
          <ul className="divide-y divide-line text-sm">
            {d.events.map((e, i) => (
              <li key={i} className="flex flex-wrap items-center justify-between gap-2 py-2.5">
                <span className="font-medium text-navy">{titleCase(e.eventType)}{e.details && <span className="font-normal text-slate"> · {e.details}</span>}</span>
                <span className="text-slate">{e.actor} · {dateTime(e.createdAt)}</span>
              </li>
            ))}
          </ul>
        </Card>
      </div>}
      {dialog === "delete" && <DeleteDialog tenantId={d.tenant.id} name={d.tenant.name} onClose={() => setDialog(null)} />}
      {dialog === "import" && stores.data && <ImportDialog base={`/api/platform/tenants/${d.tenant.id}/import`} realm="admin" stores={stores.data} onClose={() => setDialog(null)} onDone={refresh} />}
      {dialog === "import" && stores.isError && <Dialog open onClose={() => setDialog(null)} title="Upload products or stock"><Alert tone="error">{(stores.error as ApiError).message}</Alert></Dialog>}
      <AssignPlanDialog open={dialog === "plan"} onClose={() => setDialog(null)} tenantId={d.tenant.id} current={s} product="BUSINESS" />
      {(dialog === "suspend" || dialog === "reactivate" || dialog === "deactivate" || dialog === "restore") && <AccountDialog action={dialog} tenantId={d.tenant.id} name={d.tenant.name} onClose={() => setDialog(null)} />}
      {dialog === "details" && <DetailsDialog tenantId={d.tenant.id} onClose={() => setDialog(null)} />}
      {dialog === "modules" && setup.data && <ModulesDialog tenantId={d.tenant.id} modules={setup.data.modules} onClose={() => setDialog(null)} />}
      {dialog === "extend" && <ExtendDialog tenantId={d.tenant.id} trial={s.status === "TRIALING"} onClose={() => setDialog(null)} />}
      {dialog === "payment" && <PaymentDialog tenantId={d.tenant.id} amount={s.priceAmount} onClose={() => setDialog(null)} />}
    </>
  );
}

function Info({ label, value }: { label: string; value: React.ReactNode }) {
  return (
    <div>
      <p className="text-xs font-semibold uppercase tracking-wide text-slate">{label}</p>
      <div className="mt-1 font-semibold text-navy">{value}</div>
    </div>
  );
}

export function AssignPlanDialog({ open, onClose, tenantId, current, product }: { open: boolean; onClose: () => void; tenantId: number; current: TenantDetailData["subscription"]; product: Product }) {
  const qc = useQueryClient();
  const { me } = useAdminSession();
  const plans = useQuery({ queryKey: ["admin", "plans"], queryFn: () => get<Plan[]>("/api/platform/plans", "admin"), enabled: open });
  const [planId, setPlanId] = useState("");
  const [cycle, setCycle] = useState("MONTHLY");
  const [reason, setReason] = useState("");
  const chosen = plans.data?.find((p) => String(p.id) === planId);
  const m = useMutation({
    mutationFn: () => api("PUT", `/api/platform/tenants/${tenantId}/plan`, { realm: "admin", body: { planId: Number(planId), cycle: chosen?.billingType === "LIFETIME" ? null : cycle, reason } }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["admin"] });
      onClose();
    },
  });
  return (
    <Dialog open={open} onClose={onClose} title="Change plan"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={m.isPending} disabled={!planId || reason.trim().length < 3} onClick={() => m.mutate()}>Apply</Button></>}>
      <div className="space-y-4">
        <p className="text-sm text-slate">Currently on <strong className="text-navy">{current.planName}</strong>. The change applies immediately and no payment is taken.</p>
        <Select label="New plan" value={planId} onChange={(e) => setPlanId(e.target.value)}>
          <option value="">Choose a plan</option>
          {plans.data?.filter((p) => p.status === "ACTIVE" && p.product === product && (product === "BUSINESS" || p.billingType !== "LIFETIME" || me?.role === "SUPER_ADMIN")).map((p) => (
            <option key={p.id} value={p.id}>{p.name} {p.billingType === "LIFETIME" ? "· free for life" : `· ${money(p.monthlyPrice)}/month`}</option>
          ))}
        </Select>
        {chosen?.billingType === "LIFETIME" && (
          <Alert tone="success" title="Lifetime plan">This account will never be asked to pay a subscription. Any open invoice is cancelled and its plan never expires.</Alert>
        )}
        {chosen && chosen.billingType !== "LIFETIME" && (
          <>
            <Select label="Billing" value={cycle} onChange={(e) => setCycle(e.target.value)}>
              <option value="MONTHLY">Monthly</option>
              <option value="ANNUAL">Annual</option>
            </Select>
            {current.billingCycle === "LIFETIME" && <Alert tone="warning">This ends the lifetime plan. They get the configured grace days before its first payment is due.</Alert>}
          </>
        )}
        <Input label="Reason (recorded in the audit log)" value={reason} onChange={(e) => setReason(e.target.value)} placeholder="e.g. Founding customer agreement" />
        {m.error && <Alert tone="error">{(m.error as ApiError).message}</Alert>}
      </div>
    </Dialog>
  );
}

export function DeleteDialog({ tenantId, name, hospital, onClose }: { tenantId: number; name: string; hospital?: boolean; onClose: () => void }) {
  const nav = useNavigate();
  const qc = useQueryClient();
  const [typed, setTyped] = useState("");
  const [reason, setReason] = useState("");
  const m = useMutation({
    mutationFn: () => api("POST", `/api/platform/tenants/${tenantId}/delete`, { realm: "admin", body: { confirmName: typed, reason } }),
    onSuccess: () => {
      nav(hospital ? "/admin/hospitals" : "/admin/tenants", { replace: true });
      qc.removeQueries({ queryKey: ["admin", "tenant", String(tenantId)] });
      qc.invalidateQueries({ queryKey: ["admin", "tenants"] });
    },
  });
  return (
    <Dialog open onClose={onClose} title={hospital ? "Delete this hospital" : "Delete this business"}
      footer={<><Button variant="secondary" onClick={onClose}>Keep it</Button><Button variant="danger" loading={m.isPending} disabled={typed.trim() !== name.trim() || reason.trim().length < 3} onClick={() => m.mutate()}>Delete for good</Button></>}>
      <div className="space-y-4">
        <Alert tone="error" title="This cannot be undone">Everything {name} has recorded is erased: {hospital ? "staff, attendance, patients, dispensing, stock, approvals and files" : "sales, stock, customers, staff, accounts, messages and files"}. Everyone there loses access at once. To stop access but keep the records, deactivate the account instead.</Alert>
        <Input label={`Type "${name}" to confirm`} value={typed} onChange={(e) => setTyped(e.target.value)} autoComplete="off" />
        <Input label="Reason (kept in the InventryPro audit log)" value={reason} onChange={(e) => setReason(e.target.value)} />
        {m.error && <Alert tone="error">{(m.error as ApiError).message}</Alert>}
      </div>
    </Dialog>
  );
}
