import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Landmark, Plus, Receipt, RotateCcw, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { NumInput, Pager, SearchBox, Table, Tabs, Th, UpgradeNotice, today, useCan, useDebounced, useFeature, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, Stat } from "../../components/ui";
import { api, errorMessage, get } from "../../lib/api";
import { date, dateTime, money, newKey, titleCase } from "../../lib/format";
import { blocksFromElement, reportPdf } from "../../lib/pdf";
import { PdfButtons } from "../../components/PdfButtons";
import { useUserSession } from "../../lib/session";
import type { Account, DocRef, MoneyAccount, Page, TaxCode } from "../../lib/types";
import { useMoneyAccounts } from "./Sales";

type Tab = "reports" | "accounts" | "journals" | "expenses" | "banking";

const monthStart = () => today().slice(0, 8) + "01";

/** A hospital asks for and approves expenses on a page of its own, so they are not entered here. */
export function Accounting({ hospital }: { hospital?: boolean }) {
  const can = useCan();
  const full = useFeature("ACCOUNTING");
  const [params, setParams] = useSearchParams();
  const first: Tab = can("accounting.view", "reports.accounting", "dashboard.financial") ? "reports" : "expenses";
  const tab = (params.get("tab") as Tab) || first;
  return (
    <>
      <PageHeader title="Accounting" description={hospital ? "Financial statements, the general ledger and your bank and cash accounts. Every patient bill, payment, purchase and expense posts here automatically." : "Financial statements, the general ledger, expenses and your bank and cash accounts. Every sale, purchase and payment posts here automatically."} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[
        { value: "reports", label: "Reports", hidden: !can("accounting.view", "reports.accounting", "dashboard.financial") },
        { value: "accounts", label: "Chart of accounts", hidden: !can("accounting.view") },
        { value: "journals", label: "Journals", hidden: !can("accounting.view") },
        { value: "expenses", label: "Expenses", hidden: hospital || !can("expenses.view") },
        { value: "banking", label: "Bank & cash", hidden: !can("banking.view") },
      ]} />
      {tab === "reports" && <Reports full={full} />}
      {tab === "accounts" && (full ? <ChartOfAccounts /> : <UpgradeNotice feature="The general ledger" />)}
      {tab === "journals" && (full ? <Journals /> : <UpgradeNotice feature="Journals" />)}
      {tab === "expenses" && !hospital && <Expenses />}
      {tab === "banking" && <Banking />}
    </>
  );
}

// ------------------------------------------------------------------ reports

interface Line { id: number; code: string; name: string; type: string; amount: number }
interface PnL { from: string; to: string; revenue: Line[]; totalRevenue: number; costOfSales: Line[]; totalCostOfSales: number; grossProfit: number; expenses: Line[]; totalExpenses: number; netProfit: number }
interface BalanceSheet { asOf: string; assets: Line[]; liabilities: Line[]; equity: Line[]; currentEarnings: number; totalAssets: number; totalLiabilities: number; totalEquity: number; totalLiabilitiesAndEquity: number; balanced: boolean }
interface TrialBalance { asOf: string; lines: { id: number; code: string; name: string; type: string; debit: number; credit: number }[] }

function Section({ title, lines, total, negative }: { title: string; lines: Line[]; total: number; negative?: boolean }) {
  return (
    <>
      <tr><td colSpan={2} className="pt-4 text-xs font-bold uppercase tracking-wider text-slate">{title}</td></tr>
      {lines.map((l) => <tr key={l.id}><td className="py-1 pl-3"><span className="mr-2 text-xs text-slate">{l.code}</span>{l.name}</td><td className="num py-1 text-right">{money(negative ? -l.amount : l.amount)}</td></tr>)}
      {lines.length === 0 && <tr><td className="py-1 pl-3 text-slate">None</td><td /></tr>}
      <tr className="border-t border-line font-semibold"><td className="py-1.5">Total {title.toLowerCase()}</td><td className="num py-1.5 text-right">{money(total)}</td></tr>
    </>
  );
}

function Reports({ full }: { full: boolean }) {
  const [report, setReport] = useState<"pnl" | "bs" | "tb">("pnl");
  const [from, setFrom] = useState(monthStart());
  const [to, setTo] = useState(today());
  const [asOf, setAsOf] = useState(today());
  const [el, setEl] = useState<HTMLTableElement | null>(null);
  const pnl = useQuery({ queryKey: ["pnl", from, to], queryFn: () => get<PnL>(`/api/accounting/profit-and-loss?from=${from}&to=${to}`), enabled: report === "pnl" });
  const bs = useQuery({ queryKey: ["bs", asOf], queryFn: () => get<BalanceSheet>(`/api/accounting/balance-sheet?asOf=${asOf}`), enabled: report === "bs" && full });
  const tb = useQuery({ queryKey: ["tb", asOf], queryFn: () => get<TrialBalance>(`/api/accounting/trial-balance?asOf=${asOf}`), enabled: report === "tb" && full });
  const titles = { pnl: "Profit and loss", bs: "Balance sheet", tb: "Trial balance" };
  const sub = report === "pnl" ? `${date(from)} to ${date(to)}` : `as at ${date(asOf)}`;
  const tbTotals = (tb.data?.lines ?? []).reduce((t, l) => ({ d: t.d + Number(l.debit), c: t.c + Number(l.credit) }), { d: 0, c: 0 });
  return (
    <Card>
      <div className="mb-5 flex flex-wrap items-end gap-3">
        <div className="flex gap-1 rounded-xl bg-cloud p-1">
          {(["pnl", "bs", "tb"] as const).map((r) => <button key={r} onClick={() => setReport(r)} className={clsx("rounded-lg px-3 py-1.5 text-sm font-semibold", report === r ? "bg-white text-navy shadow-sm" : "text-slate")}>{titles[r]}</button>)}
        </div>
        {report === "pnl" ? <>
          <div className="w-40"><Input label="From" type="date" value={from} onChange={(e) => setFrom(e.target.value)} /></div>
          <div className="w-40"><Input label="To" type="date" value={to} onChange={(e) => setTo(e.target.value)} /></div>
        </> : <div className="w-40"><Input label="As at" type="date" value={asOf} onChange={(e) => setAsOf(e.target.value)} /></div>}
        <span className="ml-auto flex gap-2">
          <PdfButtons source={() => reportPdf({ kind: "FINANCIAL_REPORT", title: titles[report], subtitle: sub, blocks: blocksFromElement(el) })} />
        </span>
      </div>
      {report !== "pnl" && !full ? <UpgradeNotice feature={titles[report]} /> : (
        <div className="mx-auto max-w-3xl">
          {report === "pnl" && (pnl.isLoading ? <Spinner /> : pnl.data && (
            <>
              <div className="mb-5 grid gap-3 sm:grid-cols-3">
                <Stat label="Revenue" value={money(pnl.data.totalRevenue)} /><Stat label="Gross profit" value={money(pnl.data.grossProfit)} tone={pnl.data.grossProfit >= 0 ? "green" : "red"} />
                <Stat label="Net profit" value={money(pnl.data.netProfit)} tone={pnl.data.netProfit >= 0 ? "green" : "red"} />
              </div>
              <table ref={setEl} className="w-full text-sm"><tbody>
                <Section title="Revenue" lines={pnl.data.revenue} total={pnl.data.totalRevenue} />
                <Section title="Cost of sales" lines={pnl.data.costOfSales} total={pnl.data.totalCostOfSales} />
                <tr className="border-t-2 border-navy font-bold text-navy"><td className="py-2">Gross profit</td><td className="num py-2 text-right">{money(pnl.data.grossProfit)}</td></tr>
                <Section title="Expenses" lines={pnl.data.expenses} total={pnl.data.totalExpenses} />
                <tr className="border-t-2 border-navy text-base font-bold text-navy"><td className="py-2">Net profit</td><td className="num py-2 text-right">{money(pnl.data.netProfit)}</td></tr>
              </tbody></table>
            </>
          ))}
          {report === "bs" && (bs.isLoading ? <Spinner /> : bs.data && (
            <>
              {!bs.data.balanced && <div className="mb-4"><Alert tone="error">The balance sheet does not balance. Contact support.</Alert></div>}
              <table ref={setEl} className="w-full text-sm"><tbody>
                <Section title="Assets" lines={bs.data.assets} total={bs.data.totalAssets} />
                <Section title="Liabilities" lines={bs.data.liabilities} total={bs.data.totalLiabilities} />
                <Section title="Equity" lines={[...bs.data.equity, { id: -1, code: "", name: "Current year earnings", type: "EQUITY", amount: bs.data.currentEarnings }]} total={bs.data.totalEquity + Number(bs.data.currentEarnings)} />
                <tr className="border-t-2 border-navy font-bold text-navy"><td className="py-2">Liabilities and equity</td><td className="num py-2 text-right">{money(bs.data.totalLiabilitiesAndEquity)}</td></tr>
              </tbody></table>
            </>
          ))}
          {report === "tb" && (tb.isLoading ? <Spinner /> : tb.data && (
            <table ref={setEl} className="w-full text-sm">
              <thead><tr className="border-b border-line"><th className="table-head py-2">Account</th><th className="table-head text-right">Debit</th><th className="table-head text-right">Credit</th></tr></thead>
              <tbody>
                {tb.data.lines.map((l) => <tr key={l.id} className="border-b border-line/60"><td className="py-1.5"><span className="mr-2 text-xs text-slate">{l.code}</span>{l.name}</td><td className="num text-right">{Number(l.debit) ? money(l.debit) : ""}</td><td className="num text-right">{Number(l.credit) ? money(l.credit) : ""}</td></tr>)}
                <tr className="border-t-2 border-navy font-bold"><td className="py-2">Totals</td><td className="num text-right">{money(tbTotals.d)}</td><td className="num text-right">{money(tbTotals.c)}</td></tr>
              </tbody>
            </table>
          ))}
        </div>
      )}
    </Card>
  );
}

// ------------------------------------------------------------------ chart of accounts

export function useAccounts(enabled = true) {
  return useQuery({ queryKey: ["accounts"], queryFn: () => get<Account[]>("/api/accounting/accounts"), enabled, staleTime: 30_000 });
}

function ChartOfAccounts() {
  const can = useCan();
  const accounts = useAccounts();
  const [ledger, setLedger] = useState<Account | null>(null);
  const [adding, setAdding] = useState(false);
  const depth = useMemo(() => {
    const byId = new Map((accounts.data ?? []).map((a) => [a.id, a]));
    const d = (a: Account): number => (a.parentId && byId.has(a.parentId) ? 1 + d(byId.get(a.parentId)!) : 0);
    return new Map((accounts.data ?? []).map((a) => [a.id, d(a)]));
  }, [accounts.data]);
  return (
    <Card actions={can("accounting.accounts") && <Button onClick={() => setAdding(true)}><Plus className="size-4" />Add account</Button>} title="Chart of accounts" description="Click an account to see every entry posted to it.">
      {accounts.isLoading ? <Spinner /> : (
        <Table head={<><Th>Code</Th><Th>Account</Th><Th>Type</Th><Th right>Balance</Th></>}>
          {accounts.data?.map((a) => (
            <tr key={a.id} className={clsx(a.postable ? "cursor-pointer hover:bg-cloud/60" : "bg-cloud/40")} onClick={() => a.postable && setLedger(a)}>
              <td className="num text-slate">{a.code}</td>
              <td style={{ paddingLeft: `${(depth.get(a.id) ?? 0) * 18 + 12}px` }} className={clsx(a.postable ? "text-navy" : "font-bold text-navy")}>{a.name}{a.systemKey && <span className="ml-2 text-[10px] uppercase tracking-wide text-slate">system</span>}</td>
              <td className="text-slate">{titleCase(a.type)}</td>
              <td className={clsx("num text-right", !a.postable && "font-bold", Number(a.balance) < 0 && "text-danger")}>{Number(a.balance) ? money(a.balance) : "—"}</td>
            </tr>
          ))}
        </Table>
      )}
      {ledger && <LedgerDialog account={ledger} onClose={() => setLedger(null)} />}
      {adding && <AccountDialog accounts={accounts.data ?? []} onClose={() => setAdding(false)} />}
    </Card>
  );
}

function LedgerDialog({ account, onClose }: { account: Account; onClose: () => void }) {
  const [page, setPage] = useState(0);
  const [journal, setJournal] = useState<number | null>(null);
  const rows = useQuery({ queryKey: ["ledger", account.id, page], queryFn: () => get<Page<{ id: number; journalId: number; entryNo: string; entryDate: string; memo: string; sourceType: string; sourceNumber: string | null; debit: number; credit: number; description: string | null }>>(`/api/accounting/accounts/${account.id}/ledger?page=${page}&size=40`) });
  return (
    <Dialog open onClose={onClose} title={`${account.code} ${account.name}`} size="xl">
      <p className="mb-3 text-sm text-slate">Balance <span className="num font-semibold text-navy">{money(account.balance)}</span> ({titleCase(account.normalBalance)} balance account)</p>
      {rows.isLoading ? <Spinner /> : (
        <div className="overflow-x-auto"><table className="w-full min-w-[640px] text-sm">
          <thead><tr className="border-b border-line"><th className="table-head py-2">Date</th><th className="table-head">Entry</th><th className="table-head">Details</th><th className="table-head text-right">Debit</th><th className="table-head text-right">Credit</th></tr></thead>
          <tbody>{rows.data?.items.map((r) => (
            <tr key={r.id} className="cursor-pointer border-b border-line/60 hover:bg-cloud" onClick={() => setJournal(r.journalId)}>
              <td className="py-2">{date(r.entryDate)}</td><td className="font-medium text-emerald-600">{r.entryNo}</td>
              <td>{r.description || r.memo}<p className="text-xs text-slate">{titleCase(r.sourceType)} {r.sourceNumber}</p></td>
              <td className="num text-right">{Number(r.debit) ? money(r.debit) : ""}</td><td className="num text-right">{Number(r.credit) ? money(r.credit) : ""}</td>
            </tr>))}
          </tbody></table></div>
      )}
      {rows.data && <Pager page={page} size={40} total={rows.data.total} onChange={setPage} />}
      {journal && <JournalDialog id={journal} onClose={() => setJournal(null)} />}
    </Dialog>
  );
}

function AccountDialog({ accounts, onClose }: { accounts: Account[]; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [f, setF] = useState({ code: "", name: "", type: "EXPENSE", parentId: "", description: "" });
  const parents = accounts.filter((a) => !a.postable && a.type === f.type);
  const save = useMutation({
    mutationFn: () => api("POST", "/api/accounting/accounts", { body: { ...f, parentId: f.parentId ? Number(f.parentId) : undefined, description: f.description || undefined } }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ["accounts"] }); toast({ tone: "success", title: "Account added" }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title="Add account" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.code || !f.name} onClick={() => save.mutate()}>Add account</Button></>}>
      <div className="space-y-4">
        <Select label="Type" value={f.type} onChange={(e) => setF({ ...f, type: e.target.value, parentId: "" })}>
          {["ASSET", "LIABILITY", "EQUITY", "REVENUE", "COGS", "EXPENSE"].map((t) => <option key={t} value={t}>{t === "COGS" ? "Cost of sales" : titleCase(t)}</option>)}
        </Select>
        <Select label="Under" value={f.parentId} onChange={(e) => setF({ ...f, parentId: e.target.value })}><option value="">Top level</option>{parents.map((p) => <option key={p.id} value={p.id}>{p.code} {p.name}</option>)}</Select>
        <div className="grid grid-cols-3 gap-3"><Input label="Code" value={f.code} onChange={(e) => setF({ ...f, code: e.target.value })} /><div className="col-span-2"><Input label="Name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} /></div></div>
        <Input label="Description" value={f.description} onChange={(e) => setF({ ...f, description: e.target.value })} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

// ------------------------------------------------------------------ journals

interface JournalRow { id: number; entryNo: string; entryDate: string; entryType: string; sourceType: string; sourceNumber: string | null; memo: string; totalDebit: number; reversalOfId: number | null; postedByName: string | null; postedAt: string; reversed: number }

function Journals() {
  const can = useCan();
  const [q, setQ] = useState("");
  const [source, setSource] = useState("");
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<number | null>(null);
  const [adding, setAdding] = useState(false);
  const term = useDebounced(q, 250);
  const list = useQuery({ queryKey: ["journals", term, source, page], queryFn: () => get<Page<JournalRow>>(`/api/accounting/journals?page=${page}&size=30&q=${encodeURIComponent(term)}&source=${source}`) });
  return (
    <Card>
      <div className="mb-4 flex flex-wrap gap-2">
        <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Entry number, memo or document" />
        <select className="input w-auto" value={source} onChange={(e) => { setSource(e.target.value); setPage(0); }} aria-label="Source">
          <option value="">All sources</option>{["SALE", "PAYMENT", "GRN", "SUPPLIER_INVOICE", "EXPENSE", "ADJUSTMENT", "MANUAL"].map((s) => <option key={s} value={s}>{titleCase(s)}</option>)}
        </select>
        {can("accounting.journal") && <Button className="ml-auto" onClick={() => setAdding(true)}><Plus className="size-4" />Manual journal</Button>}
      </div>
      {list.isLoading ? <Spinner /> : (
        <Table head={<><Th>Entry</Th><Th>Date</Th><Th>Source</Th><Th>Memo</Th><Th right>Amount</Th><Th>By</Th></>}>
          {list.data?.items.map((j) => (
            <tr key={j.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => setOpen(j.id)}>
              <td className="font-semibold text-navy">{j.entryNo}{j.reversed ? <Badge tone="red">Reversed</Badge> : null}{j.reversalOfId ? <Badge tone="gold">Reversal</Badge> : null}</td>
              <td>{date(j.entryDate)}</td><td>{titleCase(j.sourceType)}<p className="text-xs text-slate">{j.sourceNumber}</p></td>
              <td className="max-w-sm truncate text-slate">{j.memo}</td><td className="num text-right font-medium">{money(j.totalDebit)}</td><td className="text-slate">{j.postedByName}</td>
            </tr>
          ))}
        </Table>
      )}
      {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      {open && <JournalDialog id={open} onClose={() => setOpen(null)} />}
      {adding && <ManualJournal onClose={() => setAdding(false)} />}
    </Card>
  );
}

function JournalDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [reason, setReason] = useState("");
  const [reversing, setReversing] = useState(false);
  const j = useQuery({ queryKey: ["journal", id], queryFn: () => get<JournalRow & { lines: { lineNo: number; accountCode: string; accountName: string; debit: number; credit: number; description: string | null; branchName: string; partyName: string | null }[]; reversedBy: { id: number; entryNo: string } | null }>(`/api/accounting/journals/${id}`) });
  const reverse = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/accounting/journals/${id}/reverse`, { idempotencyKey: newKey(), body: { reason } }),
    onSuccess: (r) => { ["journals", "journal", "accounts", "pnl", "bs", "tb"].forEach((k) => qc.invalidateQueries({ queryKey: [k] })); toast({ tone: "success", title: `Reversed by ${r.number}` }); onClose(); },
  });
  const d = j.data;
  return (
    <Dialog open onClose={onClose} title={d ? `${d.entryNo} · ${titleCase(d.entryType)}` : "Journal"} size="xl"
      footer={d && d.sourceType === "MANUAL" && !d.reversedBy && !d.reversalOfId && can("accounting.reverse") && (reversing ? <>
        <Input label="Reason for reversing" value={reason} onChange={(e) => setReason(e.target.value)} />
        <Button variant="danger" className="self-end" loading={reverse.isPending} disabled={reason.length < 3} onClick={() => reverse.mutate()}>Reverse</Button>
      </> : <Button variant="secondary" onClick={() => setReversing(true)}><RotateCcw className="size-4" />Reverse entry</Button>)}>
      {!d ? <Spinner /> : (
        <>
          <p className="mb-1 text-navy">{d.memo}</p>
          <p className="mb-4 text-sm text-slate">{date(d.entryDate)} · {titleCase(d.sourceType)} {d.sourceNumber} · posted by {d.postedByName} {dateTime(d.postedAt)}{d.reversedBy ? ` · reversed by ${d.reversedBy.entryNo}` : ""}</p>
          <div className="overflow-x-auto"><table className="w-full min-w-[600px] text-sm">
            <thead><tr className="border-b border-line"><th className="table-head py-2">Account</th><th className="table-head">Details</th><th className="table-head text-right">Debit</th><th className="table-head text-right">Credit</th></tr></thead>
            <tbody>{d.lines.map((l) => (
              <tr key={l.lineNo} className="border-b border-line/60"><td className="py-2"><span className="mr-2 text-xs text-slate">{l.accountCode}</span>{l.accountName}</td>
                <td className="text-slate">{l.description}{l.partyName && <span className="block text-xs">{l.partyName}</span>}</td>
                <td className="num text-right">{Number(l.debit) ? money(l.debit) : ""}</td><td className="num text-right">{Number(l.credit) ? money(l.credit) : ""}</td></tr>
            ))}</tbody>
          </table></div>
          {reverse.error && <div className="mt-3"><Alert tone="error">{errorMessage(reverse.error)}</Alert></div>}
        </>
      )}
    </Dialog>
  );
}

function ManualJournal({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const accounts = useAccounts();
  const [key] = useState(newKey);
  const [day, setDay] = useState(today());
  const [memo, setMemo] = useState("");
  const [lines, setLines] = useState([{ accountId: "", debit: "", credit: "", description: "" }, { accountId: "", debit: "", credit: "", description: "" }]);
  const postable = (accounts.data ?? []).filter((a) => a.postable && a.active);
  const dr = lines.reduce((s, l) => s + (Number(l.debit) || 0), 0);
  const cr = lines.reduce((s, l) => s + (Number(l.credit) || 0), 0);
  const balanced = Math.round(dr * 100) === Math.round(cr * 100) && dr > 0;
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/accounting/journals", { idempotencyKey: key, body: { date: day, memo, lines: lines.filter((l) => l.accountId).map((l) => ({ accountId: Number(l.accountId), debit: Number(l.debit) || 0, credit: Number(l.credit) || 0, description: l.description || undefined })) } }),
    onSuccess: (r) => { ["journals", "accounts", "pnl", "bs", "tb"].forEach((k) => qc.invalidateQueries({ queryKey: [k] })); toast({ tone: "success", title: `Journal ${r.number} posted` }); onClose(); },
  });
  const upd = (i: number, patch: Partial<(typeof lines)[number]>) => setLines((ls) => ls.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  return (
    <Dialog open onClose={onClose} title="Manual journal" size="xl"
      footer={<><span className={clsx("mr-auto self-center text-sm font-semibold", balanced ? "text-emerald-600" : "text-danger")}>Debits {money(dr)} · Credits {money(cr)}{!balanced && dr + cr > 0 ? ` · off by ${money(Math.abs(dr - cr))}` : ""}</span>
        <Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!balanced || !memo} onClick={() => save.mutate()}>Post journal</Button></>}>
      <div className="mb-4 grid gap-4 sm:grid-cols-[180px_1fr]"><Input label="Date" type="date" value={day} onChange={(e) => setDay(e.target.value)} /><Input label="Memo" value={memo} onChange={(e) => setMemo(e.target.value)} placeholder="What is this entry for?" /></div>
      <div className="space-y-2">
        {lines.map((l, i) => (
          <div key={i} className="grid grid-cols-[1fr_120px_120px_1fr_32px] items-center gap-2">
            <select className="input py-2 text-sm" value={l.accountId} onChange={(e) => upd(i, { accountId: e.target.value })} aria-label={`Account on line ${i + 1}`}>
              <option value="">Account…</option>{postable.map((a) => <option key={a.id} value={a.id}>{a.code} {a.name}</option>)}
            </select>
            <NumInput label={`Debit on line ${i + 1}`} value={l.debit} onChange={(v) => upd(i, { debit: v, credit: v ? "" : l.credit })} />
            <NumInput label={`Credit on line ${i + 1}`} value={l.credit} onChange={(v) => upd(i, { credit: v, debit: v ? "" : l.debit })} />
            <input className="input py-2 text-sm" placeholder="Line description" value={l.description} onChange={(e) => upd(i, { description: e.target.value })} />
            <button type="button" disabled={lines.length <= 2} onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))} className="rounded p-1 text-slate hover:text-danger disabled:opacity-30" aria-label="Remove line"><Trash2 className="size-4" /></button>
          </div>
        ))}
      </div>
      <Button variant="ghost" size="sm" className="mt-2" onClick={() => setLines((ls) => [...ls, { accountId: "", debit: "", credit: "", description: "" }])}><Plus className="size-4" />Add line</Button>
      <p className="mt-3 text-xs text-slate">Receivables, payables, stock and VAT are kept by their own screens and cannot be posted to here.</p>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </Dialog>
  );
}

// ------------------------------------------------------------------ expenses

interface ExpenseRow { id: number; expenseNo: string; expenseDate: string; payee: string | null; description: string; netAmount: number; taxAmount: number; total: number; status: string; reference: string | null; accountCode: string; accountName: string; paidFrom: string | null; createdByName: string | null }

function Expenses() {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [q, setQ] = useState("");
  const [from, setFrom] = useState(monthStart());
  const [to, setTo] = useState(today());
  const [page, setPage] = useState(0);
  const [adding, setAdding] = useState(false);
  const term = useDebounced(q, 250);
  const list = useQuery({ queryKey: ["expenses", term, from, to, page], queryFn: () => get<Page<ExpenseRow>>(`/api/accounting/expenses?page=${page}&size=30&q=${encodeURIComponent(term)}&from=${from}&to=${to}`) });
  const reverse = useMutation({
    mutationFn: (id: number) => api("POST", `/api/accounting/expenses/${id}/reverse`, { idempotencyKey: newKey(), body: { reason: "Entered in error" } }),
    onSuccess: () => { ["expenses", "accounts", "money-accounts", "pnl"].forEach((k) => qc.invalidateQueries({ queryKey: [k] })); toast({ tone: "success", title: "Expense reversed" }); },
    onError: (e) => toast({ tone: "error", title: "Could not reverse", body: errorMessage(e) }),
  });
  const total = (list.data?.items ?? []).filter((e) => e.status === "POSTED").reduce((s, e) => s + Number(e.total), 0);
  return (
    <Card>
      <div className="mb-4 flex flex-wrap items-end gap-2">
        <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Description, payee or number" />
        <input type="date" className="input w-auto" value={from} onChange={(e) => setFrom(e.target.value)} aria-label="From" />
        <input type="date" className="input w-auto" value={to} onChange={(e) => setTo(e.target.value)} aria-label="To" />
        <span className="px-2 text-sm text-slate">Shown: <span className="num font-semibold text-navy">{money(total)}</span></span>
        {can("expenses.create") && <Button className="ml-auto" onClick={() => setAdding(true)}><Receipt className="size-4" />Record expense</Button>}
      </div>
      {list.isLoading ? <Spinner /> : (
        <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No expenses in this period.</p>}
          head={<><Th>Number</Th><Th>Date</Th><Th>Description</Th><Th>Account</Th><Th>Paid from</Th><Th right>Total</Th><Th /></>}>
          {list.data?.items.map((e) => (
            <tr key={e.id} className={clsx(e.status !== "POSTED" && "opacity-50")}>
              <td className="font-semibold text-navy">{e.expenseNo}{e.status !== "POSTED" && <Badge tone="red">{titleCase(e.status)}</Badge>}</td><td>{date(e.expenseDate)}</td>
              <td>{e.description}{e.payee && <p className="text-xs text-slate">{e.payee}{e.reference ? ` · ${e.reference}` : ""}</p>}</td>
              <td className="text-slate">{e.accountCode} {e.accountName}</td><td className="text-slate">{e.paidFrom}</td>
              <td className="num text-right font-semibold">{money(e.total)}{Number(e.taxAmount) > 0 && <p className="text-xs font-normal text-slate">incl. {money(e.taxAmount)} VAT</p>}</td>
              <td className="text-right">{e.status === "POSTED" && can("accounting.reverse") && <Button size="sm" variant="ghost" onClick={() => reverse.mutate(e.id)}>Reverse</Button>}</td>
            </tr>
          ))}
        </Table>
      )}
      {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      {adding && <ExpenseDialog onClose={() => setAdding(false)} />}
    </Card>
  );
}

function ExpenseDialog({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const accounts = useAccounts();
  const money_ = useMoneyAccounts();
  const taxCodes = useQuery({ queryKey: ["tax-codes"], queryFn: () => get<TaxCode[]>("/api/catalog/tax-codes"), staleTime: 300_000 });
  const [key] = useState(newKey);
  const [f, setF] = useState({ date: today(), expenseAccountId: "", description: "", amount: "", taxCodeId: "", moneyAccountId: "", payee: "", reference: "" });
  const expenseAccounts = (accounts.data ?? []).filter((a) => a.postable && a.active && (a.type === "EXPENSE" || a.type === "COGS"));
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/accounting/expenses", { idempotencyKey: key, body: { ...f, expenseAccountId: Number(f.expenseAccountId), amount: Number(f.amount), taxCodeId: f.taxCodeId ? Number(f.taxCodeId) : undefined, moneyAccountId: Number(f.moneyAccountId || money_.data?.find((m) => m.kind === "CASH")?.id), payee: f.payee || undefined, reference: f.reference || undefined } }),
    onSuccess: (r) => { ["expenses", "accounts", "money-accounts", "pnl", "dashboard"].forEach((k) => qc.invalidateQueries({ queryKey: [k] })); toast({ tone: "success", title: `Expense ${r.number} recorded` }); onClose(); },
  });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));
  return (
    <Dialog open onClose={onClose} title="Record an expense" size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.expenseAccountId || !f.description || !(Number(f.amount) > 0)} onClick={() => save.mutate()}>Record expense</Button></>}>
      <div className="grid gap-4 sm:grid-cols-2">
        <Select label="Expense type" value={f.expenseAccountId} onChange={set("expenseAccountId")}><option value="">Choose…</option>{expenseAccounts.map((a) => <option key={a.id} value={a.id}>{a.code} {a.name}</option>)}</Select>
        <Input label="Date" type="date" value={f.date} max={today()} onChange={set("date")} />
        <div className="sm:col-span-2"><Input label="Description" value={f.description} onChange={set("description")} placeholder="e.g. Diesel for generator" /></div>
        <Input label="Amount before VAT (₦)" type="number" min="0" step="0.01" value={f.amount} onChange={set("amount")} />
        <Select label="VAT charged" value={f.taxCodeId} onChange={set("taxCodeId")}><option value="">No VAT</option>{taxCodes.data?.filter((t) => t.kind === "VAT").map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</Select>
        <Select label="Paid from" value={f.moneyAccountId} onChange={set("moneyAccountId")}>{money_.data?.map((m) => <option key={m.id} value={m.id}>{m.name}</option>)}</Select>
        <Input label="Paid to" value={f.payee} onChange={set("payee")} />
        <div className="sm:col-span-2"><Input label="Reference / receipt number" value={f.reference} onChange={set("reference")} /></div>
        {save.error && <div className="sm:col-span-2"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
      </div>
    </Dialog>
  );
}

// ------------------------------------------------------------------ bank & cash

function Banking() {
  const can = useCan();
  const accounts = useMoneyAccounts();
  const [adding, setAdding] = useState(false);
  const total = (accounts.data ?? []).reduce((s, a) => s + Number(a.balance ?? 0), 0);
  return (
    <Card title="Bank and cash accounts" description="Balances from the ledger: every sale, receipt, payment and expense moves money in or out of one of these."
      actions={can("banking.manage") && <Button onClick={() => setAdding(true)}><Plus className="size-4" />Add account</Button>}>
      {accounts.isLoading ? <Spinner /> : (
        <>
          <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
            {accounts.data?.map((a) => (
              <div key={a.id} className="rounded-2xl border border-line p-4">
                <div className="flex items-center justify-between"><span className="flex items-center gap-2 font-semibold text-navy"><Landmark className="size-4 text-emerald" />{a.name}</span>{a.defaultAccount && <Badge tone="green">Default</Badge>}</div>
                <p className="mt-1 text-xs text-slate">{titleCase(a.kind)} · {a.branchName}{a.bankName ? ` · ${a.bankName}` : ""}{a.accountNumber ? ` ${a.accountNumber}` : ""}</p>
                <p className={clsx("num mt-3 font-display text-2xl font-extrabold", Number(a.balance) < 0 ? "text-danger" : "text-navy")}>{a.balance != null ? money(a.balance) : "—"}</p>
                <p className="text-xs text-slate">Ledger {a.glCode}</p>
              </div>
            ))}
          </div>
          <p className="mt-4 text-sm text-slate">Total across accounts: <span className="num font-semibold text-navy">{money(total)}</span></p>
        </>
      )}
      {adding && <MoneyAccountDialog onClose={() => setAdding(false)} />}
    </Card>
  );
}

function MoneyAccountDialog({ onClose }: { onClose: () => void }) {
  const { me } = useUserSession();
  const qc = useQueryClient();
  const [f, setF] = useState({ kind: "BANK", name: "", branchId: String(me?.branches[0]?.id ?? ""), bankName: "", accountNumber: "" });
  const save = useMutation({
    mutationFn: () => api<MoneyAccount>("POST", "/api/accounting/money-accounts", { body: { ...f, branchId: Number(f.branchId), bankName: f.bankName || undefined, accountNumber: f.accountNumber || undefined } }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ["money-accounts"] }); qc.invalidateQueries({ queryKey: ["accounts"] }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title="Add bank or cash account" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!f.name} onClick={() => save.mutate()}>Add</Button></>}>
      <div className="space-y-4">
        <Select label="Kind" value={f.kind} onChange={(e) => setF({ ...f, kind: e.target.value })}><option value="BANK">Bank account</option><option value="CASH">Cash till / safe</option><option value="CARD_TERMINAL">Card terminal (POS)</option></Select>
        <Input label="Name" value={f.name} onChange={(e) => setF({ ...f, name: e.target.value })} placeholder="e.g. GTBank Current" />
        <Select label="Branch" value={f.branchId} onChange={(e) => setF({ ...f, branchId: e.target.value })}>{me?.branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Select>
        {f.kind !== "CASH" && <div className="grid grid-cols-2 gap-3"><Input label="Bank" value={f.bankName} onChange={(e) => setF({ ...f, bankName: e.target.value })} /><Input label="Account number" value={f.accountNumber} onChange={(e) => setF({ ...f, accountNumber: e.target.value })} /></div>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
