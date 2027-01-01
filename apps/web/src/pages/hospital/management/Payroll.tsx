import { FileText, Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { SearchBox, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, dateTime, money } from "../../../lib/format";
import { useUserSession } from "../../../lib/session";
import { Facts, FormDialog, H, List, query, ReasonDialog, saveFile, sentence, Status, useH, useHospitalTime, useSave, type F } from "../kit";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { PersonPicker } from "../clinical/shared";
import { useAccountField } from "./money";

interface Part { name: string; amount: number; taxed?: boolean; pensioned?: boolean }
interface Person { id: number; employeeNo: string; fullName: string; jobTitle: string | null; branchId: number; branchName: string; departmentName: string | null; basic: number | null; allowances: Part[] | null; deductions: Part[] | null; annualRent: number | null; pension: boolean | null; taxed: boolean | null; bankName: string | null; accountNo: string | null; accountName: string | null; payStatus: string | null }
interface Line { id: number; employeeId: number; employeeNo: string; employeeName: string; departmentName: string | null; basic: number; allowances: Part[]; gross: number; tax: number; pensionEmployee: number; pensionEmployer: number; loan: number; lateness: number; otherDeductions: Part[] | null; deductions: Part[] | null; net: number; bankName: string | null; accountNo: string | null; accountName: string | null }
interface Run { id: number; runNo: string; month: string; branchName: string; title: string; status: string; gross: number; tax: number; pensionEmployee: number; net: number; loans: number | null; preparedByName: string | null; approvedByName: string | null; paidByName: string | null; paidOn: string | null; cancelReason: string | null; lines: Line[]; mayApprove: boolean }
interface Loan { id: number; loanNo: string; fullName: string; employeeNo: string; departmentName: string | null; amount: number; months: number; monthly: number; balance: number | null; reason: string; status: string; decidedByName: string | null; decisionNote: string | null; createdAt: string; entries: { kind: string; amount: number; balanceAfter: number; byName: string; createdAt: string }[] }
interface Settings { pensionEmployeePercent: number; pensionEmployerPercent: number; rentReliefPercent: number; rentReliefCap: number; taxBands: { upTo: number | null; rate: number }[]; confirmedByName: string | null; confirmedAt: string | null }

const monthName = (v: string) => new Intl.DateTimeFormat("en-NG", { month: "long", year: "numeric" }).format(new Date(`${v.slice(0, 7)}-15T12:00:00`));
const MOVES: Record<string, string> = { PAID_OUT: "Paid out", PAYROLL: "Taken from salary", REPAID: "Paid back", REPAYMENT: "Paid back", REVERSED: "Put back, payroll cancelled" };

export function Payroll() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const pay = can("payroll.manage", "payroll.approve"), tab = params.get("tab") ?? (params.get("run") || pay ? "runs" : "loans");
  const settings = useH<Settings>(pay ? "/payroll/settings" : null);
  return (
    <>
      <PageHeader title="Payroll and loans" />
      {pay && settings.data && !settings.data.confirmedAt && <div className="mb-4"><Alert tone="warning" title="Check the tax and pension figures before the first payroll">They follow Nigeria's 2026 personal income tax rules as we understand them. Your accountant should confirm them under Tax and pension.</Alert></div>}
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "runs", label: "Payroll", hidden: !pay }, { value: "people", label: "Pay of each person", hidden: !pay }, { value: "loans", label: "Staff loans", hidden: !can("loans.manage") }, { value: "owed", label: "Tax and pension to pay", hidden: !pay }, { value: "settings", label: "Tax and pension", hidden: !pay }]} />
      {tab === "runs" ? <Runs /> : tab === "people" ? <People /> : tab === "loans" ? <Loans /> : tab === "owed" ? <Owed /> : settings.data ? <Settings key={settings.dataUpdatedAt} s={settings.data} /> : <Spinner />}
    </>
  );
}

function Runs() {
  const can = useCan();
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const q = useH<Run[]>("/payroll/runs");
  const [adding, setAdding] = useState(false);
  const branches = me!.branches;
  const fields: F[] = [{ name: "month", label: "Any day of the month", type: "date", required: true }, ...(branches.length > 1 ? [{ name: "branchId", label: "Branch", type: "select", required: true, options: branches.map((b) => [b.id, b.name]) } satisfies F] : [])];
  return (
    <Card title="Payrolls" actions={can("payroll.manage") && <Button size="sm" onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Prepare payroll</Button>}>
      <List q={q} rows={q.data} empty="No payroll yet. First set the pay of each person." onOpen={(r) => setParams({ run: String(r.id) })} cols={[
        { head: "Payroll", main: true, cell: (r) => <>{r.title}<span className="num block text-xs font-normal text-slate">{r.runNo}</span></> }, { head: "Before deductions", right: true, cell: (r) => money(r.gross) }, { head: "Tax", right: true, cell: (r) => money(r.tax) }, { head: "To pay out", right: true, cell: (r) => <b>{money(r.net)}</b> }, { head: "Status", cell: (r) => <Status value={r.status} /> },
      ]} />
      {adding && <FormDialog title="Prepare payroll" intro="Takes everybody active with a salary set. Loans and cash penalties for lateness are taken off by themselves. Nothing is posted until it is approved." fields={fields} initial={{ month: today, branchId: String(branches[0]?.id ?? "") }} submit="Prepare" say="Payroll prepared" send={(b) => ({ path: "/payroll/runs", body: { ...b, branchId: b.branchId ?? branches[0].id, changes: [] } })} onClose={() => setAdding(false)} onDone={(r: { id: number }) => setParams({ run: String(r.id) })} />}
      {params.get("run") && <RunView id={Number(params.get("run"))} onClose={() => setParams({})} />}
    </Card>
  );
}

function RunView({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { today } = useHospitalTime();
  const q = useH<Run>(`/payroll/runs/${id}`);
  const account = useAccountField("Paid from");
  const [step, setStep] = useState<"paid" | "cancel" | null>(null);
  const approve = useSave<void>(() => ({ path: `/payroll/runs/${id}/approve` }), { say: "Payroll approved and posted to the accounts" });
  const r = q.data;
  const bank = () => {
    const cell = (v: unknown) => `"${String(v ?? "").replace(/"/g, '""').replace(/^[=+\-@]/, "'$&")}"`;
    const csv = [["Name", "Bank", "Account number", "Account name", "Amount"], ...r!.lines.map((l) => [l.employeeName, l.bankName, l.accountNo, l.accountName, Number(l.net).toFixed(2)])].map((x) => x.map(cell).join(",")).join("\r\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob(["\ufeff" + csv], { type: "text/csv" }));
    a.download = `${r!.runNo}-bank-list.csv`;
    a.click();
  };
  return (
    <Dialog open onClose={onClose} size="xl" title={r?.title ?? "Payroll"} footer={r && <>
      <Button variant="secondary" onClick={bank}>Bank list</Button>
      {can("payroll.manage") && ["DRAFT", "APPROVED"].includes(r.status) && <Button variant="secondary" onClick={() => setStep("cancel")}>Cancel payroll</Button>}
      {r.status === "DRAFT" && r.mayApprove && <Button loading={approve.isPending} onClick={() => approve.mutate()}>Approve</Button>}
      {r.status === "APPROVED" && <Button onClick={() => setStep("paid")}>Record as paid</Button>}
    </>}>
      {q.isLoading ? <Spinner /> : !r ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          <Facts items={[["Status", <Status key="s" value={r.status} />], ["To pay out", money(r.net)], ["Before deductions", money(r.gross)], ["Tax", money(r.tax)], ["Prepared by", r.preparedByName], ["Approved by", r.approvedByName], ["Paid", r.paidOn && `${date(r.paidOn)}, recorded by ${r.paidByName}`], ["Cancelled because", r.cancelReason]]} />
          {r.status === "DRAFT" && !r.mayApprove && <Alert tone="info">Somebody else must approve it: the person who prepares a payroll cannot also approve it, except the owner.</Alert>}
          <List rows={r.lines} empty="Nobody on it" cols={[
            { head: "Name", main: true, cell: (l) => <>{l.employeeName}<span className="block text-xs font-normal text-slate">{[l.employeeNo, l.departmentName].filter(Boolean).join(" · ")}</span></> }, { head: "Gross", right: true, cell: (l) => money(l.gross) }, { head: "Tax", right: true, cell: (l) => money(l.tax) }, { head: "Pension", right: true, cell: (l) => money(l.pensionEmployee) }, { head: "Loan", right: true, cell: (l) => money(l.loan) }, { head: "Lateness", right: true, hidden: !r.lines.some((l) => Number(l.lateness) > 0), cell: (l) => money(l.lateness) }, { head: "To pay", right: true, cell: (l) => <b>{money(l.net)}</b> },
          ]} actions={(l) => <Button size="sm" variant="ghost" onClick={() => saveFile(`${H}/payslips/${l.id}.pdf?download=true`, "payslip.pdf")}><FileText className="size-4" aria-hidden />Payslip</Button>} />
        </div>
      )}
      {step === "paid" && <FormDialog title={`Record ${money(r!.net)} as paid`} intro="Pay the staff from your bank first. This records it and lets each person see their payslip." fields={[{ name: "paidOn", label: "Paid on", type: "date", required: true, max: today }, ...account]} initial={{ paidOn: today, moneyAccountId: "" }} submit="Record as paid" say="Recorded as paid" send={() => ({ path: `/payroll/runs/${id}/paid` })} onClose={() => setStep(null)} />}
      {step === "cancel" && <ReasonDialog title="Cancel this payroll?" intro="Anything posted to the accounts and taken from loans is put back." submit="Cancel payroll" danger path={`/payroll/runs/${id}/cancel`} say="Payroll cancelled" onClose={() => setStep(null)} />}
    </Dialog>
  );
}

function People() {
  const can = useCan();
  const [q, setQ] = useState("");
  const list = useH<Person[]>(`/payroll/people${query({ q: useDebounced(q, 250) })}`, { keep: true });
  const [open, setOpen] = useState<Person | null>(null);
  const total = (p: Person) => Number(p.basic ?? 0) + (p.allowances ?? []).reduce((a, x) => a + Number(x.amount), 0);
  return (
    <Card title="Pay of each person" description="Each month starts from these figures.">
      <div className="mb-4"><SearchBox value={q} onChange={setQ} placeholder="Name or staff number" /></div>
      <List q={list} rows={list.data} empty="No staff match" onOpen={can("payroll.manage") ? setOpen : undefined} cols={[
        { head: "Name", main: true, cell: (p) => <>{p.fullName}<span className="block text-xs font-normal text-slate">{[p.employeeNo, p.jobTitle, p.departmentName].filter(Boolean).join(" · ")}</span></> }, { head: "Basic", right: true, cell: (p) => (p.basic === null ? "—" : money(p.basic)) }, { head: "With allowances", right: true, cell: (p) => (p.basic === null ? "—" : money(total(p))) },
        { head: "Bank", cell: (p) => (p.accountNo ? `${p.bankName ?? ""} ${p.accountNo}` : "—") }, { head: "Pay", cell: (p) => (p.basic === null ? <Badge tone="gold">Not set</Badge> : p.payStatus === "PAUSED" ? <Badge>Paused</Badge> : <Badge tone="green">Set</Badge>) },
      ]} />
      {open && <PayForm p={open} onClose={() => setOpen(null)} />}
    </Card>
  );
}

function Parts({ title, rows, set, taxed }: { title: string; rows: Part[]; set: (r: Part[]) => void; taxed?: boolean }) {
  const change = (i: number, p: Partial<Part>) => set(rows.map((r, n) => (n === i ? { ...r, ...p } : r)));
  return (
    <fieldset>
      <legend className="label">{title}</legend>
      <div className="flex flex-col gap-2">
        {rows.map((r, i) => (
          <div key={i} className="flex flex-wrap items-center gap-2">
            <input className="input min-w-32 flex-1" aria-label="Name" placeholder="Housing" value={r.name} onChange={(e) => change(i, { name: e.target.value })} />
            <input className="input w-36" type="number" min={0} aria-label="Amount a month" placeholder="Amount" value={r.amount || ""} onChange={(e) => change(i, { amount: Number(e.target.value) })} />
            {taxed && <><label className="flex items-center gap-1.5 text-sm"><input type="checkbox" checked={r.taxed !== false} onChange={(e) => change(i, { taxed: e.target.checked })} />Taxed</label><label className="flex items-center gap-1.5 text-sm"><input type="checkbox" checked={!!r.pensioned} onChange={(e) => change(i, { pensioned: e.target.checked })} />Pension</label></>}
            <Button type="button" size="sm" variant="ghost" onClick={() => set(rows.filter((_, n) => n !== i))}>Remove</Button>
          </div>
        ))}
        <Button type="button" size="sm" variant="secondary" className="self-start" onClick={() => set([...rows, { name: "", amount: 0 }])}><Plus className="size-4" aria-hidden />Add</Button>
      </div>
    </fieldset>
  );
}

function PayForm({ p, onClose }: { p: Person; onClose: () => void }) {
  const [v, setV] = useState({ basic: String(p.basic ?? ""), annualRent: String(p.annualRent ?? ""), bankName: p.bankName ?? "", accountNo: p.accountNo ?? "", accountName: p.accountName ?? p.fullName, pension: p.pension ?? true, taxed: p.taxed ?? true, paused: p.payStatus === "PAUSED" });
  const [plus, setPlus] = useState<Part[]>(p.allowances ?? []), [less, setLess] = useState<Part[]>(p.deductions ?? []);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  const clean = (l: Part[]) => l.filter((x) => x.name.trim() && x.amount > 0);
  const save = useSave<void>(() => ({ method: "PUT", path: `/payroll/people/${p.id}`, body: { basic: Number(v.basic), annualRent: Number(v.annualRent) || 0, bankName: v.bankName || null, accountNo: v.accountNo || null, accountName: v.accountName || null, pension: v.pension, taxed: v.taxed, status: v.paused ? "PAUSED" : "ACTIVE", allowances: clean(plus), deductions: clean(less) } }), { say: "Pay saved", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title={`Pay of ${p.fullName}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={v.basic === ""} loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="flex flex-col gap-5">
        <div className="grid gap-4 sm:grid-cols-2"><Input label="Basic pay a month" type="number" min={0} value={v.basic} onChange={set("basic")} /><Input label="Rent paid a year (optional)" type="number" min={0} hint="Lowers the tax. Keep proof of it." value={v.annualRent} onChange={set("annualRent")} /></div>
        <Parts title="Allowances each month" rows={plus} set={setPlus} taxed /><Parts title="Other deductions each month" rows={less} set={setLess} />
        <div className="flex flex-wrap gap-5 text-sm">{([["taxed", "Take income tax"], ["pension", "Take pension"], ["paused", "Leave out of payroll for now"]] as const).map(([k, l]) => <label key={k} className="flex items-center gap-2"><input type="checkbox" checked={v[k]} onChange={(e) => setV({ ...v, [k]: e.target.checked })} />{l}</label>)}</div>
        <div className="grid gap-4 sm:grid-cols-3"><Input label="Bank" value={v.bankName} onChange={set("bankName")} /><Input label="Account number" inputMode="numeric" value={v.accountNo} onChange={set("accountNo")} /><Input label="Account name" value={v.accountName} onChange={set("accountName")} /></div>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

function Loans() {
  const { today } = useHospitalTime();
  const q = useH<Loan[]>("/loans");
  const account = useAccountField();
  const [open, setOpen] = useState<Loan | null>(null), [act, setAct] = useState<["yes" | "no" | "out" | "back", Loan] | null>(null), [asking, setAsking] = useState(false);
  const rows = q.data ?? [], close = () => setAct(null), l = act?.[1];
  return (
    <>
      <Tiles><Tile label="Waiting for a decision" value={rows.filter((r) => r.status === "REQUESTED").length} /><Tile label="Still owed by staff" value={money(rows.filter((r) => r.status === "ACTIVE").reduce((a, r) => a + Number(r.balance), 0))} /><Tile label="Loans being paid back" value={rows.filter((r) => r.status === "ACTIVE").length} /></Tiles>
      <Card title="Loans" actions={<Button size="sm" variant="secondary" onClick={() => setAsking(true)}>Request for somebody</Button>}>
        <List q={q} rows={q.data} empty="No loans" onOpen={setOpen} cols={[
          { head: "Name", main: true, cell: (r) => <>{r.fullName}<span className="block text-xs font-normal text-slate">{r.loanNo} · {r.reason}</span></> }, { head: "Amount", right: true, cell: (r) => money(r.amount) }, { head: "Each month", right: true, cell: (r) => `${money(r.monthly)} for ${r.months}` }, { head: "Still owed", right: true, cell: (r) => (r.status === "ACTIVE" ? money(r.balance) : "—") }, { head: "Status", cell: (r) => <LoanStatus value={r.status} /> },
        ]} actions={(r) => <span className="inline-flex gap-2">{r.status === "REQUESTED" && <><Button size="sm" onClick={() => setAct(["yes", r])}>Approve</Button><Button size="sm" variant="secondary" onClick={() => setAct(["no", r])}>Refuse</Button></>}{r.status === "APPROVED" && <Button size="sm" onClick={() => setAct(["out", r])}>Record as paid out</Button>}{r.status === "ACTIVE" && <Button size="sm" variant="secondary" onClick={() => setAct(["back", r])}>Record repayment</Button>}</span>} />
      </Card>
      {asking && <AskLoan forSomebody onClose={() => setAsking(false)} />}
      {open && <LoanView l={rows.find((x) => x.id === open.id) ?? open} onClose={() => setOpen(null)} />}
      {act?.[0] === "yes" && <FormDialog title={`Approve a loan for ${l!.fullName}`} fields={[{ name: "amount", label: "Amount", type: "number", min: 1, required: true }, { name: "months", label: "Months to pay it back", type: "number", min: 1, max: 120, required: true }, { name: "note", label: "Note", wide: true }]} initial={{ amount: String(l!.amount), months: String(l!.months), note: "" }} submit="Approve" say="Loan approved" send={(b) => ({ path: `/loans/${l!.id}/decide`, body: { ...b, approve: true } })} onClose={close} />}
      {act?.[0] === "no" && <ReasonDialog title={`Refuse the loan for ${l!.fullName}?`} submit="Refuse" field="note" path={`/loans/${l!.id}/decide`} extra={{ approve: false }} say="Loan refused" onClose={close} />}
      {act && ["out", "back"].includes(act[0]) && <FormDialog title={act[0] === "out" ? `Record ${money(l!.amount)} paid to ${l!.fullName}` : `Repayment from ${l!.fullName}`} intro={act[0] === "out" ? "This records money you have already given. Repayments then come off the salary each month." : `${money(l!.balance)} is still owed.`} fields={[...(act[0] === "back" ? [{ name: "amount", label: "Amount", type: "number", min: 1, required: true } satisfies F] : []), { name: "on", label: "Date", type: "date", required: true, max: today }, ...account]} initial={{ on: today, amount: "", moneyAccountId: "" }} submit="Record" say="Recorded" send={() => ({ path: `/loans/${l!.id}/${act[0] === "out" ? "pay-out" : "repay"}` })} onClose={close} />}
    </>
  );
}

function LoanView({ l, onClose }: { l: Loan; onClose: () => void }) {
  return (
    <Dialog open onClose={onClose} size="lg" title={`Loan ${l.loanNo}`}>
      <div className="flex flex-col gap-5">
        <Facts items={[["Name", l.fullName], ["Status", <Status key="s" value={l.status} />], ["Amount", money(l.amount)], ["Each month", `${money(l.monthly)} for ${l.months} months`], ["Still owed", l.balance !== null && money(l.balance)], ["For", l.reason], ["Decided by", l.decidedByName], ["Note", l.decisionNote]]} />
        <List rows={l.entries} keyOf={(_, i) => i} empty="No money moved yet" cols={[{ head: "What", main: true, cell: (e) => MOVES[e.kind] ?? sentence(e.kind) }, { head: "Amount", right: true, cell: (e) => money(e.amount) }, { head: "Left to pay", right: true, cell: (e) => money(e.balanceAfter) }, { head: "When", cell: (e) => dateTime(e.createdAt) }, { head: "By", cell: (e) => e.byName }]} />
      </div>
    </Dialog>
  );
}

function AskLoan({ forSomebody, onClose }: { forSomebody?: boolean; onClose: () => void }) {
  const [who, setWho] = useState("");
  return <FormDialog title="Request a loan" fields={[{ name: "amount", label: "Amount", type: "number", min: 1, required: true }, { name: "months", label: "Months to pay it back", type: "number", min: 1, max: 120, required: true }, { name: "reason", label: "What is it for?", type: "textarea", required: true, wide: true }]} submit="Send request" say="Request sent" send={(b) => ({ path: "/loans", body: { ...b, employeeId: who ? Number(who) : null } })} onClose={onClose}>{forSomebody && <PersonPicker label="Member of staff" value={who} onChange={setWho} all="Choose the person" />}</FormDialog>;
}

function Owed() {
  const can = useCan();
  const { today } = useHospitalTime();
  const q = useH<{ tax: number; pension: number; salaries: number; paid: { id: number; kind: string; amount: number; paidOn: string; accountName: string; reference: string | null; byName: string }[] }>("/payroll/owed");
  const account = useAccountField("Paid from");
  const [pay, setPay] = useState<"TAX" | "PENSION" | null>(null);
  if (!q.data) return q.isLoading ? <Spinner /> : <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const d = q.data, name = { TAX: "Income tax and other deductions", PENSION: "Pension" };
  return (
    <>
      <Tiles><Tile label={name.TAX} value={money(d.tax)} note="taken from staff, not yet passed on" /><Tile label="Pension" value={money(d.pension)} note="staff and hospital parts" /><Tile label="Salaries approved, not paid" value={money(d.salaries)} /></Tiles>
      <Card title="Passed on" actions={can("payroll.approve") && <>{Number(d.tax) > 0 && <Button size="sm" variant="secondary" onClick={() => setPay("TAX")}>Record tax paid</Button>}{Number(d.pension) > 0 && <Button size="sm" variant="secondary" onClick={() => setPay("PENSION")}>Record pension paid</Button>}</>}>
        <List rows={d.paid} empty="Nothing recorded yet" cols={[{ head: "What", main: true, cell: (r) => name[r.kind as "TAX"] ?? sentence(r.kind) }, { head: "Amount", right: true, cell: (r) => money(r.amount) }, { head: "Paid", cell: (r) => date(r.paidOn) }, { head: "From", cell: (r) => r.accountName }, { head: "Reference", cell: (r) => r.reference ?? "—" }, { head: "By", cell: (r) => r.byName }]} />
      </Card>
      {pay && <FormDialog title={`${name[pay]} paid`} intro="This records a payment you have already made." fields={[{ name: "amount", label: "Amount", type: "number", min: 0.01, required: true }, { name: "paidOn", label: "Paid on", type: "date", required: true, max: today }, { name: "reference", label: "Receipt number" }, ...account]} initial={{ amount: String(pay === "TAX" ? d.tax : d.pension), paidOn: today, reference: "", moneyAccountId: "" }} submit="Record" say="Payment recorded" send={(b) => ({ path: "/payroll/remit", body: { ...b, kind: pay } })} onClose={() => setPay(null)} />}
    </>
  );
}

function Settings({ s }: { s: Settings }) {
  const can = useCan();
  const edit = can("payroll.approve");
  const [v, setV] = useState({ pensionEmployeePercent: String(s.pensionEmployeePercent), pensionEmployerPercent: String(s.pensionEmployerPercent), rentReliefPercent: String(s.rentReliefPercent), rentReliefCap: String(s.rentReliefCap) });
  const [bands, setBands] = useState(s.taxBands.map((b) => ({ upTo: b.upTo === null ? "" : String(b.upTo), rate: String(b.rate) })));
  const [sure, setSure] = useState(false);
  const save = useSave<void>(() => ({ method: "PUT", path: "/payroll/settings", body: { ...Object.fromEntries(Object.entries(v).map(([k, x]) => [k, Number(x)])), taxBands: bands.map((b) => ({ upTo: b.upTo === "" ? null : Number(b.upTo), rate: Number(b.rate) })), confirmed: sure } }), { say: "Saved" });
  return (
    <Card title="Tax and pension" description={s.confirmedAt ? `Confirmed by ${s.confirmedByName}, ${dateTime(s.confirmedAt)}` : "Not confirmed yet"}>
      <fieldset disabled={!edit} className="flex flex-col gap-5">
        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-4">{([["pensionEmployeePercent", "Pension from staff, %"], ["pensionEmployerPercent", "Pension from the hospital, %"], ["rentReliefPercent", "Rent relief, %"], ["rentReliefCap", "Most rent relief a year"]] as const).map(([k, l]) => <Input key={k} label={l} type="number" min={0} value={v[k]} onChange={(e) => setV({ ...v, [k]: e.target.value })} />)}</div>
        <div><p className="label">Income tax on a year's taxable pay</p><div className="flex flex-col gap-2">{bands.map((b, i) => <div key={i} className="flex flex-wrap items-center gap-2 text-sm"><span className="w-24 text-slate">{i === 0 ? "First, up to" : b.upTo === "" ? "Above that" : "Then, up to"}</span>{(b.upTo !== "" || i < bands.length - 1) && <input className="input w-44" type="number" aria-label="Up to" value={b.upTo} onChange={(e) => setBands(bands.map((x, n) => (n === i ? { ...x, upTo: e.target.value } : x)))} />}<input className="input w-24" type="number" aria-label="Percent" value={b.rate} onChange={(e) => setBands(bands.map((x, n) => (n === i ? { ...x, rate: e.target.value } : x)))} /><span>%</span></div>)}</div></div>
        {edit && <><label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={sure} onChange={(e) => setSure(e.target.checked)} />Our accountant has confirmed these figures</label><Button className="self-start" loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}
      </fieldset>
    </Card>
  );
}

/** What everybody sees of their own pay. */
export function MyPay() {
  const q = useH<{ slips: { id: number; runNo: string; month: string; paidOn: string; gross: number; net: number }[]; loans: Loan[] }>("/my-pay");
  const [asking, setAsking] = useState(false), [open, setOpen] = useState<Loan | null>(null);
  const { me } = useUserSession();
  return (
    <>
      <PageHeader title="My pay" actions={me?.employee && <Button onClick={() => setAsking(true)}>Request a loan</Button>} />
      <div className="grid items-start gap-6 lg:grid-cols-2">
        <Card title="Payslips"><List q={q} rows={q.data?.slips} empty="No payslips yet" cols={[{ head: "Month", main: true, cell: (s) => monthName(s.month) }, { head: "Paid to you", right: true, cell: (s) => money(s.net) }, { head: "Paid", cell: (s) => date(s.paidOn) }]} actions={(s) => <Button size="sm" variant="secondary" onClick={() => saveFile(`${H}/payslips/${s.id}.pdf?download=true`, "payslip.pdf")}><FileText className="size-4" aria-hidden />Download</Button>} /></Card>
        <Card title="Loans"><List q={q} rows={q.data?.loans} empty="No loans" onOpen={setOpen} cols={[{ head: "Loan", main: true, cell: (l) => l.reason }, { head: "Amount", right: true, cell: (l) => money(l.amount) }, { head: "Left to pay", right: true, cell: (l) => (l.status === "ACTIVE" ? money(l.balance) : "—") }, { head: "Status", cell: (l) => <LoanStatus value={l.status} /> }]} /></Card>
      </div>
      {asking && <AskLoan onClose={() => setAsking(false)} />}{open && <LoanView l={open} onClose={() => setOpen(null)} />}
    </>
  );
}

const LOAN: Record<string, [string, "green" | "gold" | "red" | "navy" | "slate"]> = { REQUESTED: ["Asked for", "gold"], APPROVED: ["Approved, to pay out", "navy"], REFUSED: ["Refused", "red"], ACTIVE: ["Being repaid", "navy"], CLEARED: ["Paid back", "green"] };
function LoanStatus({ value }: { value: string }) {
  return <Badge tone={LOAN[value]?.[1] ?? "slate"}>{LOAN[value]?.[0] ?? value}</Badge>;
}
