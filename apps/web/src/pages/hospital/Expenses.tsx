import { useQuery } from "@tanstack/react-query";
import { ArrowLeft, Plus } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { useCan } from "../../components/kit";
import { Alert, Button, Card, PageHeader, Spinner } from "../../components/ui";
import { errorMessage, get } from "../../lib/api";
import { date, money } from "../../lib/format";
import type { Page } from "../../lib/types";
import { ApprovalPanel, type ApprovalView } from "./ApprovalPages";
import { Attachments, departmentOptions, Facts, FormDialog, Paged, Pick, query, ReasonDialog, Status, useDepartments, useH, useHospitalTime, valuesFrom, type F } from "./kit";

interface Expense { id: number; requestNo: string; kind: string; description: string; payee: string | null; amount: number; neededOn: string | null; status: string; createdAt: string; departmentId: number | null; departmentName: string | null; expenseAccountId: number; categoryName: string; requesterName: string; stageName: string | null; expenseNo?: string | null; paidByName?: string | null; paidAt?: string | null; own?: boolean; approval?: ApprovalView }

export function Expenses() {
  const can = useCan();
  const nav = useNavigate();
  const [params, setParams] = useSearchParams();
  const status = params.get("status") ?? "";
  const [kind, setKind] = useState("");
  const [page, setPage] = useState(0);
  const [asking, setAsking] = useState(false);
  const q = useH<Page<Expense>>(`/expenses${query({ status, kind, page })}`, { keep: true });
  return (
    <>
      <PageHeader title="Expenses" actions={can("hospital.expenses.request") && <Button onClick={() => setAsking(true)}><Plus className="size-4" aria-hidden />Request money</Button>} />
      <Card>
        <div className="mb-5 flex flex-wrap gap-2"><Pick label="Status" value={status} onChange={(v) => { setParams(v ? { status: v } : {}); setPage(0); }} all="Any status" options={[["SUBMITTED", "In approval"], ["RETURNED", "Returned"], ["APPROVED", "Approved, to pay"], ["PAID", "Paid"], ["REJECTED", "Refused"], ["CANCELLED", "Cancelled"]]} /><Pick label="Kind" value={kind} onChange={(v) => { setKind(v); setPage(0); }} all="All kinds" options={[["EXPENSE", "Expenses"], ["PETTY_CASH", "Petty cash"]]} /></div>
        <Paged q={q} page={page} onPage={setPage} onOpen={(e) => nav(`/hospital/expenses/${e.id}`)} empty="No expense requests here." cols={[{ head: "Request", main: true, cell: (e) => <>{e.description}<span className="block text-xs font-normal text-slate">{e.requestNo} · {e.categoryName}</span></> }, { head: "Asked by", cell: (e) => <>{e.requesterName}<span className="block text-xs text-slate">{e.departmentName}</span></> }, { head: "Pay to", cell: (e) => e.payee ?? "—" }, { head: "Amount", right: true, cell: (e) => <b className="text-navy">{money(e.amount)}</b> }, { head: "Status", cell: (e) => <><Status value={e.status} />{e.stageName && <span className="block text-xs text-slate">at {e.stageName}</span>}</> }]} />
      </Card>
      {asking && <ExpenseForm onClose={() => setAsking(false)} onDone={(id) => nav(`/hospital/expenses/${id}`)} />}
    </>
  );
}

function ExpenseForm({ e, onClose, onDone }: { e?: Expense; onClose: () => void; onDone?: (id: number) => void }) {
  const categories = useH<{ id: number; name: string }[]>("/expenses/categories");
  const departments = useDepartments();
  if (categories.isLoading || departments.isLoading) return null;
  const fields: F[] = [{ name: "description", label: "What it is for", required: true, wide: true }, { name: "kind", label: "Kind", type: "select", required: true, options: [["EXPENSE", "Expense"], ["PETTY_CASH", "Petty cash"]] }, { name: "amount", label: "Amount (₦)", type: "number", min: 0.01, required: true }, { name: "expenseAccountId", label: "Category", type: "select", required: true, options: categories.data?.map((c) => [c.id, c.name]) },
    { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) }, { name: "payee", label: "Pay to" }, { name: "neededOn", label: "Needed on", type: "date" }];
  return <FormDialog title={e ? "Change and send again" : "Request money"} submit="Send for approval" fields={fields} initial={valuesFrom(fields, e, { kind: "EXPENSE" })} say="Sent for approval" onClose={onClose} onDone={(r) => onDone?.(r.id)} send={() => (e ? { method: "PUT", path: `/expenses/${e.id}` } : { path: "/expenses" })} />;
}

export function ExpenseDetail() {
  const { id } = useParams();
  const can = useCan();
  const { stamp, today } = useHospitalTime();
  const [step, setStep] = useState<"edit" | "cancel" | "pay" | null>(null);
  const q = useH<Expense>(`/expenses/${id}`);
  const accounts = useQuery({ queryKey: ["money-accounts"], queryFn: () => get<{ id: number; name: string }[]>("/api/accounting/money-accounts"), enabled: can("hospital.expenses.pay") });
  if (q.isLoading) return <Spinner />;
  const e = q.data;
  if (!e) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return (
    <>
      <Link to="/hospital/expenses" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Expenses</Link>
      <PageHeader title={e.description} description={<span className="flex items-center gap-2"><Status value={e.status} />{e.requestNo} · <b className="num text-navy">{money(e.amount)}</b></span>} actions={<>{e.own && ["SUBMITTED", "RETURNED"].includes(e.status) && <Button variant="ghost" className="text-danger" onClick={() => setStep("cancel")}>Cancel</Button>}{e.own && e.status === "RETURNED" && <Button onClick={() => setStep("edit")}>Change and send again</Button>}{e.status === "APPROVED" && can("hospital.expenses.pay") && <Button onClick={() => setStep("pay")}>Record payment</Button>}</>} />
      <div className="flex flex-col gap-6">
        <Card title="Request"><Facts items={[["Asked by", e.requesterName], ["Department", e.departmentName], ["Kind", <Status key="k" value={e.kind} />], ["Category", e.categoryName], ["Pay to", e.payee], ["Needed on", e.neededOn && date(e.neededOn)], ["Asked on", stamp(e.createdAt)], ["Paid", e.paidAt && `${stamp(e.paidAt)} by ${e.paidByName}`], ["Payment record", e.expenseNo]]} /></Card>
        {e.approval && <ApprovalPanel a={e.approval} />}
        <Card><Attachments type="EXPENSE_REQUEST" id={e.id} canAdd={!["REJECTED", "CANCELLED"].includes(e.status) && (!!e.own || can("hospital.expenses.pay"))} title="Receipts and documents" /></Card>
      </div>
      {step === "edit" && <ExpenseForm e={e} onClose={() => setStep(null)} />}
      {step === "cancel" && <ReasonDialog title="Cancel this request?" submit="Cancel request" danger path={`/expenses/${e.id}/cancel`} say="Request cancelled" onClose={() => setStep(null)} />}
      {step === "pay" && accounts.data && <FormDialog title={`Record payment of ${money(e.amount)}`} intro="This records a payment you have already made. It does not move any money." submit="Record payment" say="Payment recorded" onClose={() => setStep(null)} initial={{ moneyAccountId: "", date: today, reference: "" }} fields={[{ name: "moneyAccountId", label: "Paid from", type: "select", required: true, options: accounts.data.map((a) => [a.id, a.name]) }, { name: "date", label: "Date paid", type: "date", required: true, max: today }, { name: "reference", label: "Reference" }]} send={() => ({ path: `/expenses/${e.id}/pay` })} />}
    </>
  );
}
