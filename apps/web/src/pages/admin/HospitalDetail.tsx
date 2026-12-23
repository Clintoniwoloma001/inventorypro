import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { GeofenceStudio } from "../../components/geofence/GeofenceStudio";
import { Tabs } from "../../components/kit";
import { Alert, Badge, Button, Card, Empty, PageHeader, Spinner, Stat, statusTone } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, dateTime, money, titleCase } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import { TenantBranding } from "../app/Settings";
import { BrandingEditor } from "../hospital/BrandingEditor";
import { Facts, nameOf } from "../hospital/kit";
import { WorkflowBuilder } from "../hospital/Workflows";
import { TenantPeople } from "./People";
import { AccountDialog, DetailsDialog, ExtendDialog, HOSPITAL_TYPES, ModulesDialog, PaymentDialog, useAdmin, type AccountAction, type Setup } from "./shared";
import { TenantRecords } from "./TenantRecords";
import { AssignPlanDialog, DeleteDialog, subscriptionBadge, type TenantDetailData } from "./Tenants";

type Tab = "overview" | "people" | "subscription" | "areas" | "approvals" | "branding" | "documents" | "activity";
type Open = AccountAction | "details" | "modules" | "plan" | "extend" | "payment" | "delete" | null;

/** One hospital, run from the same portal as every business. */
export default function HospitalDetail({ d }: { d: TenantDetailData }) {
  const { me } = useAdminSession();
  const [params, setParams] = useSearchParams();
  const [open, setOpen] = useState<Open>(null);
  const id = d.tenant.id;
  const s = useAdmin<Setup>(`/tenants/${id}/setup`);
  const boss = me?.role === "SUPER_ADMIN";
  const money_ = boss || me?.role === "BILLING";
  const support = boss || me?.role === "SUPPORT";
  const tabs: { value: Tab; label: string; hidden?: boolean }[] = [{ value: "overview", label: "Overview" }, { value: "people", label: "People", hidden: !support }, { value: "subscription", label: "Subscription" }, { value: "areas", label: "Attendance areas", hidden: !support },
    { value: "approvals", label: "Approval workflows", hidden: !support }, { value: "branding", label: "Branding", hidden: !boss }, { value: "documents", label: "Documents", hidden: !boss }, { value: "activity", label: "Activity", hidden: !support }];
  const wanted = params.get("tab");
  const tab = tabs.find((t) => t.value === wanted && !t.hidden)?.value ?? "overview";
  const root = `/api/platform/tenants/${id}`;
  const sub = d.subscription;
  const st = d.tenant.status;
  const c = s.data?.counts;
  return (
    <>
      <PageHeader title={d.tenant.name} description={<>Hospital #{id}, joined {date(d.tenant.createdAt)} {d.tenant.isDemo && <Badge tone="gold">demo</Badge>}</>}
        actions={<>
          {boss && <Button variant="secondary" onClick={() => setOpen("details")}>Edit details</Button>}
          {money_ && st === "ACTIVE" && <Button variant="secondary" onClick={() => setOpen("suspend")}>Suspend</Button>}
          {money_ && st === "SUSPENDED" && <Button onClick={() => setOpen("reactivate")}>Reactivate</Button>}
          {boss && st !== "CLOSED" && <Button variant="secondary" onClick={() => setOpen("deactivate")}>Deactivate</Button>}
          {boss && st === "CLOSED" && <Button onClick={() => setOpen("restore")}>Restore</Button>}
        </>} />
      {st !== "ACTIVE" && <div className="mb-6"><Alert tone="error" title={st === "CLOSED" ? "Deactivated" : titleCase(st)}>{d.tenant.statusReason}</Alert></div>}
      <Tabs value={tab} onChange={(t) => setParams({ tab: t }, { replace: true })} tabs={tabs} />
      {tab === "overview" && (s.isLoading ? <Spinner /> : !s.data ? <Alert tone="error">{errorMessage(s.error)}</Alert> : (
        <div className="flex flex-col gap-6">
          {c && <div className="grid grid-cols-2 gap-4 lg:grid-cols-4">
            <Stat label="Active staff" value={c.staff} hint={`${c.departments} departments`} /><Stat label="Clock-ins, 30 days" value={c.clockIns} hint={`${c.locations} attendance areas`} /><Stat label="Dispensed, 30 days" value={c.dispensings} hint={`${c.patients} patients on record`} />
            <Stat label="Requisitions, 30 days" value={c.requisitions} hint={`${c.approvalsWaiting} approvals waiting`} /><Stat label="Items in store" value={c.items} /><Stat label="User accounts" value={d.usage.users} hint={d.usage.lastActivity ? `Last signed in ${dateTime(d.usage.lastActivity)}` : "Nobody has signed in yet"} /><Stat label="Active workflows" value={c.workflows} /><Stat label="Sites" value={d.usage.branches} />
          </div>}
          <div className="grid items-start gap-6 lg:grid-cols-2">
            <Card title="Hospital"><Facts items={[["Kind", nameOf(HOSPITAL_TYPES, s.data.profile?.hospitalType)], ["Registration number", d.organisation.registrationNumber], ["Contact person", s.data.profile?.contactPerson], ["Phone", d.organisation.phone], ["Email", d.organisation.email], ["Address", [d.organisation.addressLine, d.organisation.city, d.organisation.state].filter(Boolean).join(", ")], ["Website", s.data.profile?.website], ["Time zone", s.data.timezone]]} /></Card>
            <Card title="Owner" actions={support && <Button size="sm" variant="secondary" onClick={() => setParams({ tab: "people" })}>Change owner</Button>}>
              {d.owner ? <><p className="font-semibold text-navy">{d.owner.fullName}</p><p className="text-sm text-slate">{d.owner.email}</p><div className="mt-3"><Badge tone={statusTone(d.owner.status)}>{titleCase(d.owner.status)}</Badge></div></> : <Empty title="No owner" />}
            </Card>
            <Card title="Modules" className="lg:col-span-2" actions={money_ && <Button size="sm" variant="secondary" onClick={() => setOpen("modules")}>Change modules</Button>}>
              <ul className="grid gap-x-8 gap-y-2 text-sm sm:grid-cols-2">{s.data.modules.map((m) => <li key={m.key} className="flex items-start justify-between gap-3 border-b border-line py-2"><span>{m.label}{m.override !== null && <span className="block text-xs text-slate">Set by hand: {m.reason}</span>}</span><Badge tone={m.enabled ? "green" : "slate"}>{m.enabled ? "On" : "Off"}</Badge></li>)}</ul>
            </Card>
          </div>
          {boss && <div className="border-t border-line pt-5"><Button variant="ghost" className="text-danger" onClick={() => setOpen("delete")}>Delete this hospital for good</Button></div>}
        </div>
      ))}
      {tab === "people" && <TenantPeople tenantId={id} hospital />}
      {tab === "subscription" && <div className="grid items-start gap-6 lg:grid-cols-2">
        <Card title="Subscription" className="lg:col-span-2" actions={money_ && <>{sub.billingCycle !== "LIFETIME" && <><Button size="sm" variant="secondary" onClick={() => setOpen("extend")}>Set end date</Button><Button size="sm" variant="secondary" onClick={() => setOpen("payment")}>Record payment</Button></>}<Button size="sm" onClick={() => setOpen("plan")}>Change plan</Button></>}>
          <Facts items={[["Plan", sub.planName], ["Status", <span key="s">{subscriptionBadge(sub.status, sub.billingCycle)}</span>], ["Billing", sub.billingCycle === "LIFETIME" ? "Never pays" : `${titleCase(sub.billingCycle)}, ${money(sub.priceAmount, sub.currency)}`], [sub.status === "TRIALING" ? "Trial ends" : "Period ends", sub.billingCycle === "LIFETIME" ? "Never" : date(sub.status === "TRIALING" ? sub.trialEndsAt : sub.currentPeriodEnd)], ["Grace ends", sub.graceEndsAt && date(sub.graceEndsAt)]]} />
        </Card>
        <Card title="Invoices">{d.invoices.length === 0 ? <Empty title="No invoices" /> : <ul className="divide-y divide-line text-sm">{d.invoices.map((i) => <li key={i.id} className="flex justify-between gap-3 py-2.5"><span>{i.invoiceNo}<span className="block text-xs text-slate">{i.planName}, {date(i.issuedAt)}</span></span><span className="text-right"><span className="num font-semibold">{money(i.total, i.currency)}</span><span className="block"><Badge tone={statusTone(i.status)}>{titleCase(i.status)}</Badge></span></span></li>)}</ul>}</Card>
        <Card title="History">{d.events.length === 0 ? <Empty title="Nothing yet" /> : <ul className="divide-y divide-line text-sm">{d.events.map((e, i) => <li key={i} className="py-2.5"><span className="font-medium text-navy">{titleCase(e.eventType)}</span> <span className="text-slate">{e.details}</span><span className="block text-xs text-slate">{e.actor}, {dateTime(e.createdAt)}</span></li>)}</ul>}</Card>
      </div>}
      {tab === "areas" && <GeofenceStudio load={`${root}/attendance-locations`} root={`${root}/attendance-locations`} realm="admin" canEdit={boss} />}
      {tab === "approvals" && <WorkflowBuilder root={`${root}/workflows`} realm="admin" />}
      {tab === "branding" && <BrandingEditor root={`${root}/branding`} realm="admin" name={d.tenant.name} />}
      {tab === "documents" && <TenantBranding tenantId={id} />}
      {tab === "activity" && <TenantRecords tenantId={id} section="audit" />}
      {(open === "suspend" || open === "reactivate" || open === "deactivate" || open === "restore") && <AccountDialog action={open} tenantId={id} name={d.tenant.name} onClose={() => setOpen(null)} />}
      {open === "details" && <DetailsDialog tenantId={id} onClose={() => setOpen(null)} />}
      {open === "modules" && s.data && <ModulesDialog tenantId={id} modules={s.data.modules} onClose={() => setOpen(null)} />}
      {open === "extend" && <ExtendDialog tenantId={id} trial={sub.status === "TRIALING"} onClose={() => setOpen(null)} />}
      {open === "payment" && <PaymentDialog tenantId={id} amount={sub.priceAmount} onClose={() => setOpen(null)} />}
      {open === "delete" && <DeleteDialog tenantId={id} name={d.tenant.name} hospital onClose={() => setOpen(null)} />}
      {open === "plan" && <AssignPlanDialog open product="HOSPITAL" tenantId={id} current={sub} onClose={() => setOpen(null)} />}
    </>
  );
}
