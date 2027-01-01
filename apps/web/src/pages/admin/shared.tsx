import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useState, type ReactNode } from "react";
import { useToast } from "../../components/kit";
import { Alert, Button, Dialog, Input, Select, Spinner } from "../../components/ui";
import { ApiError, api, errorMessage, get } from "../../lib/api";
import { Fields, bodyFrom, valuesFrom, type F, type Values } from "../hospital/kit";

export type Product = "BUSINESS" | "HOSPITAL";
export const PRODUCT_NAME: Record<Product, string> = { BUSINESS: "Business OS", HOSPITAL: "Hospital OS" };

/** What every hospital module key means on screen. The server decides which exist and which are on. */
export interface Setup {
  tenant: { id: number; name: string; product: Product; isDemo: boolean; status: string };
  timezone: string;
  modules: { key: string; label: string; enabled: boolean; override: boolean | null; reason: string | null }[];
  profile?: { hospitalType: string; contactPerson: string | null; website: string | null };
  counts?: Record<"staff" | "departments" | "locations" | "clockIns" | "patients" | "dispensings" | "items" | "requisitions" | "workflows" | "approvalsWaiting", number>;
}

export const useAdmin = <T,>(path: string | null) => useQuery({ queryKey: ["admin", path], queryFn: () => get<T>(`/api/platform${path}`, "admin"), enabled: path !== null });

interface Send { method?: "POST" | "PUT" | "DELETE"; path: string; body?: unknown; /** Sent one after the other once the first has succeeded, with the same body. */ then?: string[] }
export function useAdminSave<V = void, R = unknown>(send: (v: V) => Send, say?: string, then?: (r: R, v: V) => void) {
  const qc = useQueryClient();
  const toast = useToast();
  return useMutation<R, Error, V>({
    mutationFn: async (v) => {
      const s = send(v), call = (path: string) => api<R>(s.method ?? "POST", `/api/platform${path}`, { realm: "admin", body: s.body });
      let r = await call(s.path);
      for (const next of s.then ?? []) r = await call(next);
      return r;
    },
    onSuccess: (r, v) => { qc.invalidateQueries({ queryKey: ["admin"] }); if (say) toast({ tone: "success", title: say }); then?.(r, v); },
  });
}

/** A form in a dialog that saves to the platform API and keeps any refusal beside the field it is about. */
export function AdminForm({ title, intro, fields, initial, submit = "Save", danger, send, say, onClose, onDone }: {
  title: string; intro?: ReactNode; fields: F[]; initial?: Values; submit?: string; danger?: boolean;
  send: (body: Record<string, unknown>) => Send; say: string; onClose: () => void; onDone?: () => void;
}) {
  const [v, setV] = useState<Values>(() => initial ?? valuesFrom(fields, null));
  const save = useAdminSave<void>(() => { const b = bodyFrom(fields, v); const s = send(b); return { ...s, body: s.body ?? b }; }, say, () => { onDone?.(); onClose(); });
  return (
    <Dialog open onClose={onClose} title={title} size={fields.length > 3 ? "lg" : "md"}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form="admin-form" variant={danger ? "danger" : "primary"} loading={save.isPending}>{submit}</Button></>}>
      <form id="admin-form" className="flex flex-col gap-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {intro && <div className="text-sm text-slate">{intro}</div>}
        <Fields fields={fields} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

const WHY: F = { name: "reason", label: "Reason", required: true, wide: true, hint: "Kept in the audit log and shown to the organisation." };

export type AccountAction = "suspend" | "reactivate" | "deactivate" | "restore";
const ACTIONS: Record<AccountAction, { title: string; intro: string; submit: string; say: string; danger?: boolean }> = {
  suspend: { title: "Suspend", intro: "Everyone there is signed out and can't sign in until you reactivate the account. Their records are kept.", submit: "Suspend", say: "Account suspended", danger: true },
  reactivate: { title: "Reactivate", intro: "Everyone there can sign in again.", submit: "Reactivate", say: "Account reactivated" },
  deactivate: { title: "Deactivate", intro: "Use this when they have stopped using InventryPro. Everyone is signed out. Nothing is deleted, and you can restore the account at any time.", submit: "Deactivate", say: "Account deactivated", danger: true },
  restore: { title: "Restore", intro: "The account opens again with everything it had.", submit: "Restore", say: "Account restored" },
};

export function AccountDialog({ action, tenantId, name, onClose }: { action: AccountAction; tenantId: number; name: string; onClose: () => void }) {
  const a = ACTIONS[action];
  return <AdminForm title={`${a.title} ${name}`} intro={a.intro} fields={[WHY]} submit={a.submit} danger={a.danger} say={a.say} onClose={onClose} send={() => ({ path: `/tenants/${tenantId}/${action}` })} />;
}

export function ExtendDialog({ tenantId, trial, onClose }: { tenantId: number; trial: boolean; onClose: () => void }) {
  return (
    <AdminForm title="Set when it ends" intro="Extend it or bring it forward. No payment is recorded." submit="Set date" say="End date set" onClose={onClose}
      fields={[{ name: "kind", label: "This is", type: "select", required: true, options: [["TRIAL", "A free trial"], ["PAID", "An active subscription"]] }, { name: "endsOn", label: "Last day", type: "date", required: true }, { ...WHY, hint: "Kept in the audit log." }]}
      initial={{ kind: trial ? "TRIAL" : "PAID", endsOn: "", reason: "" }}
      send={(b) => ({ path: `/tenants/${tenantId}/extend`, body: { trial: b.kind === "TRIAL", endsOn: b.endsOn, reason: b.reason } })} />
  );
}

export function PaymentDialog({ tenantId, amount, onClose }: { tenantId: number; amount?: number; onClose: () => void }) {
  return (
    <AdminForm title="Record a payment received" submit="Record payment" say="Payment recorded" onClose={onClose}
      intro="Only for money that has really arrived outside Paystack. It pays the open invoice and starts the paid period."
      fields={[{ name: "amount", label: "Amount in naira", type: "number", min: 1, step: "0.01", required: true }, { name: "channel", label: "Received by", type: "select", required: true, options: [["BANK_TRANSFER", "Bank transfer"], ["CHEQUE", "Cheque"], ["CASH", "Cash"], ["POS", "POS"]] },
        { name: "reference", label: "Bank or receipt reference", required: true }, { name: "note", label: "Note" }]}
      initial={{ amount: amount ? String(amount) : "", channel: "BANK_TRANSFER", reference: "", note: "" }}
      send={() => ({ path: `/tenants/${tenantId}/manual-payment` })} />
  );
}

const zones = (): [string, string][] => {
  const all = typeof Intl.supportedValuesOf === "function" ? Intl.supportedValuesOf("timeZone") : [];
  return [...new Set(["Africa/Lagos", ...all])].map((z) => [z, z.replace(/_/g, " ")]);
};
export const HOSPITAL_TYPES: [string, string][] = [["GENERAL", "General hospital"], ["SPECIALIST", "Specialist hospital"], ["TEACHING", "Teaching hospital"], ["CLINIC", "Clinic"], ["MATERNITY", "Maternity home"], ["DIAGNOSTIC", "Diagnostic centre"], ["PRIMARY_CARE", "Primary care centre"], ["OTHER", "Other"]];
export const detailFields = (hospital: boolean): F[] => [
  { name: "name", label: hospital ? "Hospital name" : "Business name", required: true, wide: true },
  ...(hospital ? [{ name: "hospitalType", label: "Kind of hospital", type: "select" as const, required: true, options: HOSPITAL_TYPES }] : []),
  { name: "registrationNumber", label: "Registration number" },
  ...(hospital ? [{ name: "contactPerson", label: "Contact person" }] : []),
  { name: "phone", label: "Phone", type: "tel", required: true }, { name: "email", label: "Email", type: "email", required: true }, { name: "addressLine", label: "Address", required: true, wide: true },
  { name: "city", label: "City" }, { name: "state", label: "State" }, { name: "country", label: "Country", type: "select", required: true, options: countries() },
  { name: "timezone", label: "Time zone", type: "select", required: true, options: zones() }, ...(hospital ? [{ name: "website", label: "Website", placeholder: "https://" }] : []),
];
function countries(): [string, string][] {
  const names = new Intl.DisplayNames(["en"], { type: "region" });
  return ["NG", "GH", "KE", "UG", "TZ", "RW", "ZA", "ZM", "CM", "BJ", "TG", "CI", "SN", "GM", "SL", "LR", "ET", "EG", "MA", "GB", "US", "CA", "AE", "IN"].map((c) => [c, names.of(c) ?? c]);
}

/** Corrects an organisation's details, in either product. */
export function DetailsDialog({ tenantId, onClose }: { tenantId: number; onClose: () => void }) {
  const t = useAdmin<{ organisation: Record<string, unknown> }>(`/tenants/${tenantId}`);
  const s = useAdmin<Setup>(`/tenants/${tenantId}/setup`);
  if (!t.data || !s.data) return <Dialog open onClose={onClose} title="Edit details">{t.error || s.error ? <Alert tone="error">{errorMessage(t.error ?? s.error)}</Alert> : <Spinner />}</Dialog>;
  const fields = detailFields(s.data.tenant.product === "HOSPITAL");
  return <AdminForm title={`Edit ${s.data.tenant.name}`} fields={fields} initial={valuesFrom(fields, { ...t.data.organisation, ...s.data.profile, timezone: s.data.timezone })} say="Details saved" onClose={onClose} send={() => ({ method: "PUT", path: `/tenants/${tenantId}/details` })} />;
}

/** On, off, or whatever the plan says, module by module. */
export function ModulesDialog({ tenantId, modules, onClose }: { tenantId: number; modules: Setup["modules"]; onClose: () => void }) {
  const [v, setV] = useState<Record<string, string>>(() => Object.fromEntries(modules.map((m) => [m.key, m.override === null ? "PLAN" : m.override ? "ON" : "OFF"])));
  const [reason, setReason] = useState("");
  const changed = modules.filter((m) => v[m.key] !== (m.override === null ? "PLAN" : m.override ? "ON" : "OFF"));
  const save = useAdminSave<void>(() => ({ method: "PUT", path: `/tenants/${tenantId}/modules`, body: { modules: Object.fromEntries(changed.map((m) => [m.key, v[m.key] === "PLAN" ? null : v[m.key] === "ON"])), reason } }), "Modules saved", onClose);
  return (
    <Dialog open onClose={onClose} title="Modules" size="lg" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!changed.length || reason.trim().length < 3} onClick={() => save.mutate()}>Save modules</Button></>}>
      <div className="flex flex-col gap-4">
        <p className="text-sm text-slate">Turning a module off hides it and stops new records. What was recorded before is kept.</p>
        <div className="grid gap-4 sm:grid-cols-2">
          {modules.map((m) => <Select key={m.key} label={m.label} value={v[m.key]} onChange={(e) => setV({ ...v, [m.key]: e.target.value })}><option value="PLAN">As in the plan</option><option value="ON">On</option><option value="OFF">Off</option></Select>)}
        </div>
        <Input label="Reason" value={reason} maxLength={200} onChange={(e) => setReason(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
