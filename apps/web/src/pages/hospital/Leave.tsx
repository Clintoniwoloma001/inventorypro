import { Plus } from "lucide-react";
import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, Tabs, useCan } from "../../components/kit";
import { Alert, Button, Card, Dialog, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import type { Page } from "../../lib/types";
import { Attachments, departmentOptions, Facts, FormDialog, List, Paged, Pick, query, ReasonDialog, Status, useDepartments, useH, useHospitalTime, useSave, valuesFrom, type F } from "./kit";

interface Type { id: number; code: string; name: string; daysPerYear: number | null; paid: boolean; requiresAttachment: boolean; status: string }
interface Request { id: number; requestNo: string; employeeId: number; employeeName: string; departmentName: string | null; leaveType: string; requiresAttachment: boolean; fromDate: string; toDate: string; days: number; reason: string | null; status: string; decisionNote: string | null; decidedByName: string | null; attachments: number }
interface Balance { leaveTypeId: number; name: string; daysPerYear: number | null; adjusted: number; used: number; pending: number; remaining: number | null }
const allowed = (b: Balance) => Number(b.daysPerYear ?? 0) + Number(b.adjusted);
type Person = { id: number; fullName: string };

export function Leave() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const boss = can("hospital.leave.approve", "hospital.leave.manage");
  const self = can("hospital.leave.self");
  const tab = params.get("tab") ?? (self ? "mine" : "requests");
  const [asking, setAsking] = useState<"self" | "other" | null>(null);
  return (
    <>
      <PageHeader title="Leave" actions={<>{can("hospital.leave.manage") && <Button variant="secondary" onClick={() => setAsking("other")}>Record for someone</Button>}{self && <Button onClick={() => setAsking("self")}><Plus className="size-4" aria-hidden />Request leave</Button>}</>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "mine", label: "Mine", hidden: !self }, { value: "requests", label: "Requests", hidden: !boss }, { value: "calendar", label: "Calendar", hidden: !boss }, { value: "types", label: "Leave types", hidden: !can("hospital.leave.manage") }]} />
      {tab === "mine" ? <Mine /> : tab === "requests" ? <Requests /> : tab === "calendar" ? <Calendar /> : <Types />}
      {asking && <Ask other={asking === "other"} onClose={() => setAsking(null)} />}
    </>
  );
}

function Ask({ other, onClose }: { other: boolean; onClose: () => void }) {
  const types = useH<Type[]>("/leave/types");
  const people = useH<Page<Person>>(other ? "/staff?status=ACTIVE&size=100" : null);
  const { today } = useHospitalTime();
  if (types.isLoading || people.isLoading) return null;
  const fields: F[] = [
    ...(other ? [{ name: "employeeId", label: "Member of staff", type: "select", required: true, wide: true, options: people.data?.items.map((p) => [p.id, p.fullName]) } as F] : []),
    { name: "leaveTypeId", label: "Type of leave", type: "select", required: true, wide: true, options: types.data?.filter((t) => t.status === "ACTIVE").map((t) => [t.id, `${t.name}${t.paid ? "" : " (unpaid)"}${t.requiresAttachment ? ", needs a document" : ""}`]) },
    { name: "fromDate", label: "First day", type: "date", required: true, min: addDays(today, -30) }, { name: "toDate", label: "Last day", type: "date", required: true, min: addDays(today, -30) }, { name: "reason", label: "Reason", type: "textarea", wide: true },
  ];
  return <FormDialog title={other ? "Record leave" : "Request leave"} intro="Every day between the two dates counts, including weekends. You can add a document after sending." submit={other ? "Record" : "Send request"} say="Leave request sent" fields={fields} onClose={onClose} send={() => ({ path: "/leave" })} />;
}

function cols(person: boolean) {
  return [
    { head: person ? "Name" : "Type", main: true, cell: (r: Request) => person ? <>{r.employeeName}<span className="block text-xs font-normal text-slate">{r.departmentName}</span></> : r.leaveType },
    ...(person ? [{ head: "Type", cell: (r: Request) => r.leaveType }] : []),
    { head: "Dates", cell: (r: Request) => `${date(r.fromDate)} to ${date(r.toDate)}` }, { head: "Days", right: true, cell: (r: Request) => r.days }, { head: "Status", cell: (r: Request) => <Status value={r.status} /> },
  ];
}

function Mine() {
  const { today } = useHospitalTime();
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<Request | null>(null);
  const balances = useH<Balance[]>(`/leave/balances?year=${today.slice(0, 4)}`);
  const q = useH<Page<Request>>(`/leave/mine?page=${page}`);
  if (balances.error) return <Alert tone="info">{errorMessage(balances.error)}</Alert>;
  return (
    <div className="flex flex-col gap-6">
      <Card title={`My balance for ${today.slice(0, 4)}`}><Balances q={balances} /></Card>
      <Card title="My requests"><Paged q={q} page={page} onPage={setPage} onOpen={setOpen} empty="You have not requested leave yet." cols={cols(false)} /></Card>
      {open && <View r={open} mine onClose={() => setOpen(null)} />}
    </div>
  );
}

function Balances({ q }: { q: ReturnType<typeof useH<Balance[]>> }) {
  if (q.isLoading) return <Spinner />;
  return (
    <ul className="grid gap-x-8 gap-y-4 sm:grid-cols-2">
      {q.data?.map((b) => (
        <li key={b.leaveTypeId}>
          <div className="flex justify-between gap-3 text-sm"><span className="font-semibold text-navy">{b.name}</span><span className="num text-slate">{b.remaining === null ? `${Number(b.used)} taken` : <><b className="text-navy">{Number(b.remaining)}</b> of {allowed(b)} left</>}</span></div>
          {allowed(b) > 0 && <div className="mt-1.5 flex h-2 overflow-hidden rounded-full bg-cloud"><span className="bg-emerald" style={{ width: `${(Number(b.used) / allowed(b)) * 100}%` }} /><span className="bg-gold" style={{ width: `${(Number(b.pending) / allowed(b)) * 100}%` }} /></div>}
          {Number(b.pending) > 0 && <p className="mt-1 text-xs text-slate">{Number(b.pending)} waiting for approval</p>}
        </li>
      ))}
    </ul>
  );
}

function View({ r, mine, onClose }: { r: Request; mine?: boolean; onClose: () => void }) {
  const can = useCan();
  const [step, setStep] = useState<"refuse" | "cancel" | null>(null);
  const decide = useSave<void>(() => ({ path: `/leave/${r.id}/decision`, body: { approve: true } }), { say: "Leave approved", then: onClose });
  const balances = useH<Balance[]>(mine ? null : `/leave/balances?employeeId=${r.employeeId}&year=${r.fromDate.slice(0, 4)}`);
  if (step) return <ReasonDialog title={step === "refuse" ? "Refuse this leave?" : "Cancel this leave?"} submit={step === "refuse" ? "Refuse" : "Cancel leave"} danger path={`/leave/${r.id}/${step === "refuse" ? "decision" : "cancel"}`} extra={step === "refuse" ? { approve: false } : {}} field={step === "refuse" ? "note" : "reason"} say={step === "refuse" ? "Leave refused" : "Leave cancelled"} onClose={onClose} />;
  const open = ["PENDING", "APPROVED"].includes(r.status);
  return (
    <Dialog open onClose={onClose} title={`${r.leaveType}, ${r.requestNo}`} size="lg" footer={<>
      {open && (mine || can("hospital.leave.manage")) && <Button variant="ghost" className="mr-auto text-danger" onClick={() => setStep("cancel")}>Cancel leave</Button>}
      {!mine && r.status === "PENDING" && <><Button variant="secondary" onClick={() => setStep("refuse")}>Refuse</Button><Button loading={decide.isPending} onClick={() => decide.mutate()}>Approve</Button></>}
    </>}>
      <div className="flex flex-col gap-6">
        <Facts items={[["Name", r.employeeName], ["Status", <Status key="s" value={r.status} />], ["Dates", `${date(r.fromDate)} to ${date(r.toDate)}`], ["Days", r.days], ["Reason", r.reason], ["Decided by", r.decidedByName], ["Note", r.decisionNote]]} />
        {!mine && <div><h3 className="mb-3 text-sm font-bold">Balance</h3><Balances q={balances} /></div>}
        {r.requiresAttachment && r.attachments === 0 && r.status === "PENDING" && <Alert tone="warning">This type of leave needs a supporting document.</Alert>}
        <Attachments type="LEAVE" id={r.id} canAdd={open && (!!mine || can("hospital.leave.manage"))} title="Supporting documents" />
      </div>
    </Dialog>
  );
}

function Requests() {
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState("");
  const [dep, setDep] = useState("");
  const [open, setOpen] = useState<Request | null>(null);
  const departments = useDepartments();
  const q = useH<Page<Request>>(`/leave${query({ status, departmentId: dep, page })}`);
  return (
    <Card>
      <div className="mb-5 flex flex-wrap gap-2"><Pick label="Status" value={status} onChange={(v) => { setStatus(v); setPage(0); }} all="All requests" options={[["PENDING", "Waiting"], ["APPROVED", "Approved"], ["REJECTED", "Refused"], ["CANCELLED", "Cancelled"]]} /><Pick label="Department" value={dep} onChange={(v) => { setDep(v); setPage(0); }} all="All departments" options={departmentOptions(departments.data)} /></div>
      <Paged q={q} page={page} onPage={setPage} onOpen={setOpen} empty="No leave requests here." cols={cols(true)} />
      {open && <View r={open} onClose={() => setOpen(null)} />}
    </Card>
  );
}

function Calendar() {
  const { today } = useHospitalTime();
  const [month, setMonth] = useState(today.slice(0, 7));
  const last = `${month}-${String(new Date(Number(month.slice(0, 4)), Number(month.slice(5)), 0).getDate()).padStart(2, "0")}`;
  const q = useH<Page<Request>>(`/leave${query({ from: `${month}-01`, to: last, size: 100 })}`);
  const cells = useMemo(() => { const lead = (new Date(`${month}-01T12:00:00`).getDay() + 6) % 7; return [...Array<null>(lead).fill(null), ...Array.from({ length: Number(last.slice(8)) }, (_, i) => `${month}-${String(i + 1).padStart(2, "0")}`)]; }, [month, last]);
  const away = q.data?.items.filter((r) => ["APPROVED", "PENDING"].includes(r.status)) ?? [];
  return (
    <Card title="Who is away" actions={<input type="month" className="input w-auto" aria-label="Month" value={month} onChange={(e) => e.target.value && setMonth(e.target.value)} />}>
      {q.isLoading ? <Spinner /> : (
        <div className="-mx-5 overflow-x-auto px-5 sm:-mx-6 sm:px-6">
          <div className="grid min-w-[640px] grid-cols-7 gap-px overflow-hidden rounded-xl bg-line ring-1 ring-line">
            {["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"].map((d) => <div key={d} className="bg-cloud px-2 py-1.5 text-xs font-semibold text-slate">{d}</div>)}
            {cells.map((d, i) => {
              const here = d ? away.filter((r) => r.fromDate <= d && r.toDate >= d) : [];
              return <div key={i} className="min-h-24 bg-white p-1.5">{d && <><span className={d === today ? "num inline-flex size-6 items-center justify-center rounded-full bg-emerald text-xs font-bold text-white" : "num text-xs text-slate"}>{Number(d.slice(8))}</span>
                {here.slice(0, 3).map((r) => <p key={r.id} title={`${r.employeeName}, ${r.leaveType}${r.status === "PENDING" ? ", not approved yet" : ""}`} className={r.status === "PENDING" ? "mt-1 truncate rounded border border-dashed border-slate/50 px-1.5 text-xs text-slate" : "mt-1 truncate rounded bg-emerald-50 px-1.5 text-xs font-medium text-emerald-600"}>{r.employeeName}</p>)}{here.length > 3 && <p className="mt-1 text-xs text-slate">{here.length - 3} more</p>}</>}</div>;
            })}
          </div>
          <p className="mt-3 text-xs text-slate">Dashed names are still waiting for approval.</p>
        </div>
      )}
    </Card>
  );
}

const TYPE_FIELDS: F[] = [{ name: "name", label: "Name", required: true }, { name: "code", label: "Short code", required: true }, { name: "daysPerYear", label: "Days a year", type: "number", min: 0, max: 366, hint: "Empty means no limit." }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "In use"], ["INACTIVE", "Not in use"]] }, { name: "paid", label: "Paid leave", type: "check" }, { name: "requiresAttachment", label: "Needs a document", type: "check" }];

function Types() {
  const q = useH<Type[]>("/leave/types");
  const people = useH<Page<Person>>("/staff?status=ACTIVE&size=100");
  const { today } = useHospitalTime();
  const [edit, setEdit] = useState<Type | "new" | null>(null);
  const [adjust, setAdjust] = useState(false);
  return (
    <Card title="Leave types" actions={<div className="flex gap-2"><Button variant="secondary" onClick={() => setAdjust(true)}>Adjust a balance</Button><Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add type</Button></div>}>
      <List q={q} rows={q.data} onOpen={setEdit} empty="No leave types yet." cols={[{ head: "Type", main: true, cell: (t) => t.name }, { head: "Days a year", right: true, cell: (t) => t.daysPerYear ?? "No limit" }, { head: "Paid", cell: (t) => (t.paid ? "Yes" : "No") }, { head: "Document", cell: (t) => (t.requiresAttachment ? "Needed" : "—") }, { head: "Status", cell: (t) => <Status value={t.status} /> }]} />
      {edit && <FormDialog title={edit === "new" ? "Add leave type" : `Edit ${edit.name}`} fields={TYPE_FIELDS} initial={valuesFrom(TYPE_FIELDS, edit === "new" ? null : edit, { status: "ACTIVE", paid: true })} say="Leave type saved" onClose={() => setEdit(null)} send={() => (edit === "new" ? { path: "/leave/types" } : { method: "PUT", path: `/leave/types/${edit.id}` })} />}
      {adjust && <FormDialog title="Adjust a balance" intro="Adds or takes away days, for example days carried over from last year." fields={[{ name: "employeeId", label: "Member of staff", type: "select", required: true, wide: true, options: people.data?.items.map((p) => [p.id, p.fullName]) }, { name: "leaveTypeId", label: "Leave type", type: "select", required: true, options: q.data?.map((t) => [t.id, t.name]) }, { name: "year", label: "Year", type: "number", required: true }, { name: "days", label: "Days", type: "number", required: true, step: 1, hint: "Use a minus sign to take days away." }, { name: "reason", label: "Reason", required: true, wide: true }]} initial={{ employeeId: "", leaveTypeId: "", year: today.slice(0, 4), days: "", reason: "" }} say="Balance adjusted" onClose={() => setAdjust(false)} send={() => ({ path: "/leave/adjustments" })} />}
    </Card>
  );
}
