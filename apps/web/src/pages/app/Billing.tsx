import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Crown, CreditCard, ShieldCheck } from "lucide-react";
import { useState } from "react";
import { ApiError, api, get, post } from "../../lib/api";
import { date, dateTime, money, titleCase } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { useFinancialTransaction } from "../../pwa/busy";
import { Alert, Badge, Button, Card, Empty, PageHeader, Spinner, Toggle, statusTone } from "../../components/ui";
import type { Plan } from "../admin/Plans";

interface Overview {
  subscription: {
    status: string; billingCycle: string; planId: number; planName: string; planCode: string; priceAmount: number; currency: string;
    trialEndsAt?: string; currentPeriodEnd?: string; graceEndsAt?: string; autoRenew: boolean; cancelAtPeriodEnd: boolean;
    cardLast4?: string; cardBrand?: string; hasSavedCard: boolean; lifetime: boolean; pendingPlanName?: string; pendingCycle?: string;
  };
  gateway: { name: string; configured: boolean; testMode: boolean };
  invoices: { id: number; invoiceNo: string; purpose: string; total: number; currency: string; status: string; issuedAt: string; dueAt?: string; paidAt?: string; planName: string }[];
  payments: { reference: string; amount: number; currency: string; status: string; failureReason?: string; createdAt: string; invoiceNo: string }[];
}

export function Billing() {
  const qc = useQueryClient();
  const { reload } = useUserSession();
  const q = useQuery({ queryKey: ["billing"], queryFn: () => get<Overview>("/api/billing") });
  const plans = useQuery({ queryKey: ["public", "plans"], queryFn: () => get<Plan[]>("/api/public/plans") });
  const [cycle, setCycle] = useState<"MONTHLY" | "ANNUAL">("MONTHLY");
  const refresh = () => { qc.invalidateQueries({ queryKey: ["billing"] }); reload(); };

  const checkout = useMutation({
    mutationFn: (planId: number) => post<{ authorizationUrl: string }>("/api/billing/checkout", { planId, cycle }),
    // The browser leaves for the payment page. Nothing is activated until InventryPro verifies the payment itself.
    onSuccess: (r) => window.location.assign(r.authorizationUrl),
  });
  const payInvoice = useMutation({
    mutationFn: (id: number) => post<{ authorizationUrl: string }>(`/api/billing/invoices/${id}/pay`),
    onSuccess: (r) => window.location.assign(r.authorizationUrl),
  });
  useFinancialTransaction(checkout.isPending || payInvoice.isPending || checkout.isSuccess || payInvoice.isSuccess);
  const autoRenew = useMutation({ mutationFn: (enabled: boolean) => api("PUT", "/api/billing/auto-renew", { body: { enabled } }), onSuccess: refresh });
  const cancel = useMutation({ mutationFn: (stop: boolean) => post(stop ? "/api/billing/cancel" : "/api/billing/resume", stop ? { reason: "" } : undefined), onSuccess: refresh });
  const forgetCard = useMutation({ mutationFn: () => api("DELETE", "/api/billing/card"), onSuccess: refresh });

  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">Could not load your subscription.</Alert>;
  const { subscription: s, gateway, invoices, payments } = q.data;
  const openInvoice = invoices.find((i) => i.status === "OPEN");
  const actionError = (checkout.error ?? payInvoice.error ?? autoRenew.error ?? cancel.error) as ApiError | null;

  if (s.lifetime) {
    return (
      <>
        <PageHeader title="Subscription" />
        <Card>
          <div className="flex items-center gap-4">
            <span className="flex size-14 items-center justify-center rounded-2xl bg-gold-50"><Crown className="size-7 text-gold" aria-hidden /></span>
            <div>
              <h2 className="text-xl font-bold">{s.planName}</h2>
              <p className="text-slate">Your business has lifetime access. There are no subscription payments, renewals or expiry dates.</p>
            </div>
          </div>
        </Card>
      </>
    );
  }

  return (
    <>
      <PageHeader title="Subscription" description="Your plan, payments and invoices." />
      {gateway.name === "SANDBOX" ? (
        <div className="mb-6"><Alert tone="warning" title="Development sandbox">No payment provider is connected, so checkout opens a test page and no money moves.</Alert></div>
      ) : gateway.testMode && gateway.configured && (
        <div className="mb-6"><Alert tone="warning" title="Test payments">Paystack is in test mode. Use Paystack test cards only; no real money is charged.</Alert></div>
      )}
      {!gateway.configured && <div className="mb-6"><Alert tone="warning" title="Online payment is not available yet">Contact InventryPro support to pay for your subscription.</Alert></div>}
      {actionError && <div className="mb-6"><Alert tone="error">{actionError.message}</Alert></div>}

      <div className="grid gap-6 lg:grid-cols-3">
        <Card title="Current plan" className="lg:col-span-2">
          <div className="flex flex-wrap items-center gap-3">
            <span className="font-display text-2xl font-extrabold text-navy">{s.planName}</span>
            <Badge tone={statusTone(s.status)}>{titleCase(s.status)}</Badge>
            {s.cancelAtPeriodEnd && <Badge tone="red">ends at period end</Badge>}
          </div>
          <dl className="mt-5 grid gap-4 text-sm sm:grid-cols-3">
            <div><dt className="text-slate">Price</dt><dd className="num font-semibold text-navy">{money(s.priceAmount, s.currency)} / {s.billingCycle === "ANNUAL" ? "year" : "month"}</dd></div>
            <div><dt className="text-slate">{s.status === "TRIALING" ? "Trial ends" : "Paid until"}</dt><dd className="font-semibold text-navy">{date(s.status === "TRIALING" ? s.trialEndsAt : s.currentPeriodEnd)}</dd></div>
            {s.graceEndsAt && <div><dt className="text-slate">Grace period ends</dt><dd className="font-semibold text-danger">{date(s.graceEndsAt)}</dd></div>}
            {s.pendingPlanName && <div><dt className="text-slate">Next period</dt><dd className="font-semibold text-navy">{s.pendingPlanName}</dd></div>}
          </dl>
          {openInvoice && (
            <div className="mt-5 flex flex-wrap items-center justify-between gap-3 rounded-xl bg-gold-50 p-4">
              <p className="text-sm"><strong>{openInvoice.invoiceNo}</strong> for {money(openInvoice.total, openInvoice.currency)} is due {date(openInvoice.dueAt)}.</p>
              <Button loading={payInvoice.isPending || payInvoice.isSuccess} disabled={!gateway.configured} onClick={() => payInvoice.mutate(openInvoice.id)}>Pay now</Button>
            </div>
          )}
        </Card>
        <Card title="Payment card">
          {s.hasSavedCard ? (
            <div className="space-y-4">
              <p className="flex items-center gap-2 font-semibold text-navy"><CreditCard className="size-5 text-slate" aria-hidden />{titleCase(s.cardBrand ?? "card")} •••• {s.cardLast4}</p>
              <Toggle label="Renew automatically" description="Charge this card when the period ends." checked={s.autoRenew} onChange={(v) => autoRenew.mutate(v)} disabled={autoRenew.isPending} />
              <Button variant="ghost" size="sm" className="text-danger" loading={forgetCard.isPending} onClick={() => forgetCard.mutate()}>Remove card</Button>
            </div>
          ) : <p className="text-sm text-slate">Your card is saved securely by Paystack after your first payment, so renewals can happen automatically.</p>}
        </Card>
      </div>

      <Card className="mt-6" title={["TRIALING", "EXPIRED", "CANCELLED", "PENDING_PAYMENT"].includes(s.status) ? "Choose a plan and pay" : "Change or renew plan"}
        actions={
          <div className="inline-flex rounded-xl border border-line bg-white p-1 text-sm font-semibold">
            {(["MONTHLY", "ANNUAL"] as const).map((c) => (
              <button key={c} onClick={() => setCycle(c)} className={`rounded-lg px-3 py-1.5 ${cycle === c ? "bg-navy text-white" : "text-slate"}`}>{c === "MONTHLY" ? "Monthly" : "Annual"}</button>
            ))}
          </div>}>
        <div className="grid gap-4 md:grid-cols-3">
          {plans.data?.map((p) => {
            const current = p.id === s.planId && s.billingCycle === cycle;
            return (
              <div key={p.id} className={`rounded-2xl border p-5 ${p.id === s.planId ? "border-emerald bg-emerald-50/40" : "border-line"}`}>
                <h3 className="text-lg font-bold">{p.name}</h3>
                <p className="num mt-1 font-display text-2xl font-extrabold text-navy">{money(cycle === "ANNUAL" ? p.annualPrice : p.monthlyPrice)}<span className="text-sm font-medium text-slate">/{cycle === "ANNUAL" ? "year" : "month"}</span></p>
                <p className="mt-1 text-sm text-slate">{p.limits.MAX_BRANCHES} branch{p.limits.MAX_BRANCHES === 1 ? "" : "es"} · {p.limits.MAX_USERS} users</p>
                <Button className="mt-4 w-full" variant={current ? "secondary" : "primary"} disabled={!gateway.configured || checkout.isPending || checkout.isSuccess}
                  loading={(checkout.isPending || checkout.isSuccess) && checkout.variables === p.id} onClick={() => checkout.mutate(p.id)}>
                  {current ? (s.status === "ACTIVE" || s.status === "PAST_DUE" ? "Renew early" : "Pay for this plan") : p.id === s.planId ? `Switch to ${cycle.toLowerCase()}` : `Choose ${p.name}`}
                </Button>
              </div>
            );
          })}
        </div>
        <p className="mt-4 flex items-center gap-1.5 text-sm text-slate"><ShieldCheck className="size-4 text-emerald" aria-hidden />You pay on Paystack's secure page. InventryPro never sees your card number.</p>
      </Card>

      {(s.status === "ACTIVE" || s.status === "PAST_DUE") && (
        <Card className="mt-6" title="Cancellation">
          {s.cancelAtPeriodEnd ? (
            <div className="flex flex-wrap items-center justify-between gap-3"><p className="text-sm text-slate">Your subscription ends on {date(s.currentPeriodEnd)}. Your records stay available to view.</p>
              <Button variant="secondary" loading={cancel.isPending} onClick={() => cancel.mutate(false)}>Keep my subscription</Button></div>
          ) : (
            <div className="flex flex-wrap items-center justify-between gap-3"><p className="text-sm text-slate">Stop at the end of the period you have paid for. No refunds are made for the remaining time.</p>
              <Button variant="secondary" loading={cancel.isPending} onClick={() => cancel.mutate(true)}>Cancel at period end</Button></div>
          )}
        </Card>
      )}

      <div className="mt-6 grid gap-6 lg:grid-cols-2">
        <Card title="Invoices">
          {invoices.length === 0 ? <Empty title="No invoices yet" /> : (
            <ul className="divide-y divide-line text-sm">
              {invoices.map((i) => (
                <li key={i.id} className="flex items-center justify-between gap-3 py-2.5">
                  <div><p className="font-medium text-navy">{i.invoiceNo}</p><p className="text-xs text-slate">{i.planName} · {titleCase(i.purpose)} · {date(i.issuedAt)}</p></div>
                  <div className="flex items-center gap-2"><Badge tone={statusTone(i.status)}>{i.status.toLowerCase()}</Badge><span className="num font-semibold">{money(i.total, i.currency)}</span></div>
                </li>
              ))}
            </ul>
          )}
        </Card>
        <Card title="Payments">
          {payments.length === 0 ? <Empty title="No payments yet" /> : (
            <ul className="divide-y divide-line text-sm">
              {payments.map((p) => (
                <li key={p.reference} className="flex items-center justify-between gap-3 py-2.5">
                  <div><p className="font-medium text-navy">{p.invoiceNo}</p><p className="text-xs text-slate">{p.failureReason ?? dateTime(p.createdAt)}</p></div>
                  <div className="flex items-center gap-2"><Badge tone={statusTone(p.status)}>{p.status.toLowerCase()}</Badge><span className="num font-semibold">{money(p.amount, p.currency)}</span></div>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </div>
    </>
  );
}
