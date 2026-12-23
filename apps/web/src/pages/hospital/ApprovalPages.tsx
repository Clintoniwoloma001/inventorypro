import clsx from "clsx";
import { ArrowLeft, Check, Clock } from "lucide-react";
import { useState } from "react";
import { Link, useNavigate, useParams, useSearchParams } from "react-router-dom";
import { Tabs } from "../../components/kit";
import { Alert, Button, Card, Dialog, Field, PageHeader, Select, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { money } from "../../lib/format";
import type { Page } from "../../lib/types";
import { List, nameOf, Paged, Pick, PROCUREMENT_CATEGORIES, query, sentence, Status, useH, useHospitalTime, useSave, type Col } from "./kit";

interface Request { id: number; documentType: string; documentId: number; documentNo: string; title: string; category: string | null; amount: number; status: string; requesterName: string; departmentName: string | null; stageName: string | null; submittedAt: string; dueAt: string | null; escalatedAt: string | null }
interface Stage { id: number; roundNo: number; sequenceNo: number; name: string; status: string; assigneeType: string; roleName: string | null; userName: string | null; approvalsRequired: number; dueAt: string | null; escalatedAt: string | null; mandatory: boolean }
export interface ApprovalView { request: Request & { roundNo?: number }; stages: Stage[]; waitingFor: { id: number; name: string }[]; can: string[]; history: { id: number; stageName: string | null; roundNo: number; action: string; userName: string; onBehalfOfName: string | null; comment: string | null; createdAt: string }[] }

const DONE: Record<string, string> = { SUBMIT: "Sent for approval", SUBMITTED: "Sent for approval", RESUBMIT: "Sent again", APPROVE: "Approved", REJECT: "Refused", RETURN: "Returned for changes", REQUEST_INFO: "Asked a question", ANSWER: "Answered", SKIP: "Skipped", ESCALATE: "Escalated", DELEGATE: "Handed over", MIGRATE: "Moved to the new workflow", CANCEL: "Cancelled" };
export const documentLink = (r: { documentType: string; documentId: number }) => (r.documentType === "EXPENSE" ? `/hospital/expenses/${r.documentId}` : `/hospital/procurement/${r.documentId}`);

function cols(stamp: (v: unknown) => string): Col<Request>[] {
  return [{ head: "Request", main: true, cell: (r) => <>{r.title}<span className="block text-xs font-normal text-slate">{r.documentNo}</span></> }, { head: "From", cell: (r) => <>{r.requesterName}<span className="block text-xs text-slate">{r.departmentName}</span></> }, { head: "Category", cell: (r) => (r.category ? nameOf(PROCUREMENT_CATEGORIES, r.category) : "Expense") },
    { head: "Amount", right: true, cell: (r) => <b className="text-navy">{money(r.amount)}</b> }, { head: "Stage", cell: (r) => <>{r.stageName ?? <Status value={r.status} />}{r.dueAt && r.stageName && <span className={clsx("block text-xs", Date.parse(r.dueAt) < Date.now() ? "font-semibold text-danger" : "text-slate")}>due {stamp(r.dueAt)}</span>}</> }];
}

export function Approvals() {
  const [params, setParams] = useSearchParams();
  const nav = useNavigate();
  const { stamp } = useHospitalTime();
  const tab = params.get("tab") ?? "inbox";
  const [status, setStatus] = useState("");
  const [page, setPage] = useState(0);
  const inbox = useH<Request[]>("/approvals/inbox", { every: 60_000 });
  const all = useH<Page<Request>>(tab === "all" ? `/approvals${query({ status, page })}` : null);
  const open = (r: Request) => nav(`/hospital/approvals/${r.id}`);
  return (
    <>
      <PageHeader title="Approvals" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "inbox", label: `Waiting for you${inbox.data?.length ? ` (${inbox.data.length})` : ""}` }, { value: "all", label: "All requests" }]} />
      <Card>{tab === "inbox" ? <List q={inbox} rows={inbox.data} onOpen={open} empty="Nothing is waiting for you." cols={cols(stamp)} /> : <><div className="mb-5"><Pick label="Status" value={status} onChange={(v) => { setStatus(v); setPage(0); }} all="Any status" options={[["PENDING", "Waiting"], ["INFO_REQUESTED", "Question asked"], ["RETURNED", "Returned"], ["APPROVED", "Approved"], ["REJECTED", "Refused"], ["CANCELLED", "Cancelled"]]} /></div><Paged q={all} page={page} onPage={setPage} onOpen={open} empty="No requests here." cols={[...cols(stamp), { head: "Status", cell: (r) => <Status value={r.status} /> }]} /></>}</Card>
    </>
  );
}

export function ApprovalDetail() {
  const { id } = useParams();
  const q = useH<ApprovalView>(`/approvals/${id}`);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const r = q.data.request;
  return (
    <>
      <Link to="/hospital/approvals" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Approvals</Link>
      <PageHeader title={r.title} description={<span className="flex flex-wrap items-center gap-2"><Status value={r.status} />{r.documentNo} · {r.requesterName} · <b className="num text-navy">{money(r.amount)}</b></span>} actions={<Link to={documentLink(r)}><Button variant="secondary">See the full {r.documentType === "EXPENSE" ? "expense" : "requisition"}</Button></Link>} />
      <ApprovalPanel a={q.data} />
    </>
  );
}

const ACTS: Record<string, { button: string; title: string; note?: string; needs: boolean; done: string }> = {
  APPROVE: { button: "Approve", title: "Approve this request?", needs: false, done: "Approved" }, REJECT: { button: "Refuse", title: "Refuse this request?", needs: true, done: "Refused" }, RETURN: { button: "Return for changes", title: "Return it for changes?", needs: true, done: "Returned" },
  REQUEST_INFO: { button: "Ask a question", title: "Ask the requester a question", needs: true, done: "Question sent" }, SKIP: { button: "Skip this stage", title: "Skip this optional stage?", needs: true, done: "Skipped" }, ESCALATE: { button: "Escalate", title: "Escalate this request?", needs: true, done: "Escalated" },
  DELEGATE: { button: "Hand over", title: "Hand this over to somebody else", needs: true, done: "Handed over" }, ANSWER: { button: "Answer the question", title: "Answer the question", needs: true, done: "Answer sent" },
  MIGRATE: { button: "Move to the current workflow", title: "Move to the current workflow?", note: "The request starts again at the first stage of the workflow that is active now. Its history is kept.", needs: true, done: "Moved" },
};

/** The chain, who it waits for, what the reader may do, and everything that has happened. */
export function ApprovalPanel({ a }: { a: ApprovalView }) {
  const { stamp } = useHospitalTime();
  const [act, setAct] = useState<string | null>(null);
  const last = Math.max(...a.stages.map((s) => s.roundNo), 1);
  const stages = a.stages.filter((s) => s.roundNo === last);
  const question = [...a.history].reverse().find((h) => h.action === "REQUEST_INFO");
  const main = a.can.filter((c) => ["APPROVE", "REJECT", "RETURN", "ANSWER"].includes(c));
  const rest = a.can.filter((c) => !main.includes(c));
  return (
    <div className="grid items-start gap-6 lg:grid-cols-[1.4fr_1fr]">
      <Card title="Approval" description={a.waitingFor.length > 0 ? `Waiting for ${a.waitingFor.map((w) => w.name).join(", ")}` : undefined}>
        <ol className="flex flex-col">
          {stages.map((s, i) => {
            const done = ["APPROVED", "SKIPPED"].includes(s.status), now = s.status === "ACTIVE";
            return (
              <li key={s.id} className="relative flex gap-4 pb-6 last:pb-0">
                {i < stages.length - 1 && <span className={clsx("absolute left-[15px] top-8 h-[calc(100%-2rem)] w-0.5", done ? "bg-emerald" : "bg-line")} aria-hidden />}
                <span className={clsx("num z-10 flex size-8 shrink-0 items-center justify-center rounded-full text-sm font-bold", done ? "bg-emerald text-white" : now ? "bg-navy text-white" : s.status === "REJECTED" ? "bg-danger text-white" : "bg-cloud text-slate ring-1 ring-line")}>{done ? <Check className="size-4" aria-hidden /> : i + 1}</span>
                <div className="min-w-0 pt-1"><p className="font-semibold text-navy">{s.name}</p><p className="text-sm text-slate">{s.assigneeType === "DEPARTMENT_HEAD" ? "Head of the department" : s.userName ?? s.roleName}{s.approvalsRequired > 1 && `, ${s.approvalsRequired} approvals`}</p>
                  <p className="mt-1 flex flex-wrap items-center gap-2 text-xs text-slate"><Status value={now ? "PENDING" : s.status} />{now && s.dueAt && <span className="flex items-center gap-1"><Clock className="size-3.5" aria-hidden />due {stamp(s.dueAt)}</span>}{s.escalatedAt && <span className="font-semibold text-danger">Escalated</span>}</p></div>
              </li>
            );
          })}
        </ol>
        {a.can.includes("ANSWER") && question && <div className="mt-5"><Alert tone="warning" title={`${question.userName} asked`}>{question.comment}</Alert></div>}
        {a.can.length > 0 && <div className="mt-6 flex flex-wrap gap-2 border-t border-line pt-5">{main.map((c) => <Button key={c} variant={c === "APPROVE" || c === "ANSWER" ? "primary" : c === "REJECT" ? "danger" : "secondary"} onClick={() => setAct(c)}>{ACTS[c].button}</Button>)}{rest.map((c) => ACTS[c] && <Button key={c} variant="ghost" onClick={() => setAct(c)}>{ACTS[c].button}</Button>)}</div>}
      </Card>
      <Card title="History"><ol className="flex flex-col gap-4 text-sm">{[...a.history].reverse().map((h) => <li key={h.id} className="border-l-2 border-line pl-3"><p className="font-semibold text-navy">{DONE[h.action] ?? sentence(h.action)}{h.stageName && <span className="font-normal text-slate"> at {h.stageName}</span>}</p><p className="text-slate">{h.userName}{h.onBehalfOfName && ` for ${h.onBehalfOfName}`}, {stamp(h.createdAt)}</p>{h.comment && <p className="mt-1">{h.comment}</p>}</li>)}</ol></Card>
      {act && <Act id={a.request.id} act={act} onClose={() => setAct(null)} />}
    </div>
  );
}

function Act({ id, act, onClose }: { id: number; act: string; onClose: () => void }) {
  const a = ACTS[act];
  const [text, setText] = useState("");
  const [to, setTo] = useState("");
  const people = useH<{ id: number; name: string }[]>(act === "DELEGATE" ? "/approvals/colleagues" : null);
  const save = useSave<void, void>(() => act === "DELEGATE" ? { path: `/approvals/${id}/delegate`, body: { toUserId: Number(to), reason: text } } : act === "ANSWER" ? { path: `/approvals/${id}/answer`, body: { text } } : act === "MIGRATE" ? { path: `/approvals/${id}/migrate`, body: { reason: text } }
    : { path: `/approvals/${id}/actions`, body: { action: act, comment: text.trim() || null } }, { say: a.done, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={a.title} footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button variant={act === "REJECT" ? "danger" : "primary"} loading={save.isPending} disabled={(a.needs && text.trim().length < 3) || (act === "DELEGATE" && !to)} onClick={() => save.mutate()}>{a.button}</Button></>}>
      <div className="flex flex-col gap-4">{a.note && <p className="text-sm text-slate">{a.note}</p>}
        {act === "DELEGATE" && <Select label="Hand over to" value={to} onChange={(e) => setTo(e.target.value)}><option value="">Choose…</option>{people.data?.map((p) => <option key={p.id} value={p.id}>{p.name}</option>)}</Select>}
        <Field label={act === "REQUEST_INFO" ? "Question" : act === "ANSWER" ? "Answer" : a.needs ? "Reason" : "Comment (optional)"} htmlFor="act-text"><textarea id="act-text" rows={3} maxLength={1000} className="input" value={text} onChange={(e) => setText(e.target.value)} /></Field>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}
