import clsx from "clsx";
import { ArrowDown, ArrowLeft, ArrowUp, Check, ChevronRight, Plus, Trash2 } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { useQuery } from "@tanstack/react-query";
import { useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { api, errorMessage, get, type Realm } from "../../lib/api";
import { date, money } from "../../lib/format";
import { nameOf, PROCUREMENT_CATEGORIES, Status } from "./kit";
import { useMutation, useQueryClient } from "@tanstack/react-query";

interface Named { id: number; name: string }
export interface Stage {
  id?: number; name: string; assigneeType: string; roleId: number | null; roleName?: string | null; userId: number | null; userName?: string | null; sameDepartment: boolean; departmentId: number | null; aboveAmount: number | null; upToAmount: number | null; mandatory: boolean; approvalsRequired: number; onReject: string;
  escalateAfterHours: number | null; escalateRoleId: number | null; escalateUserId: number | null; allowDelegation: boolean; active: boolean;
}
interface Version { id: number; versionNo: number; status: string; distinctApprovers: boolean; notes: string | null; activatedByName: string | null; activatedAt: string | null; retiredAt: string | null; stages: Stage[] }
interface Workflow { id: number; name: string; documentType: string; categories: string[]; status: string; pending: number; versions: Version[] }
interface Board { workflows: Workflow[]; roles: Named[]; users: Named[]; departments: Named[]; categories: string[] }
interface Band { from: number | null; to: number | null; stages: string[] }

const naira = (v: number | string) => new Intl.NumberFormat("en-NG", { style: "currency", currency: "NGN", maximumFractionDigits: 2, minimumFractionDigits: 0 }).format(Number(v));

export function amounts(s: Pick<Stage, "aboveAmount" | "upToAmount">) {
  const a = s.aboveAmount === null ? null : Number(s.aboveAmount), b = s.upToAmount === null ? null : Number(s.upToAmount);
  return !a && b === null ? "Every amount" : b === null ? `Above ${naira(a!)}` : !a ? `Up to ${naira(b)}` : `Above ${naira(a)}, up to ${naira(b)}`;
}

function who(s: Stage, b: Board) {
  if (s.assigneeType === "DEPARTMENT_HEAD") return "Head of the requesting department";
  if (s.assigneeType === "USER") return b.users.find((u) => u.id === s.userId)?.name ?? s.userName ?? "Nobody chosen";
  const role = b.roles.find((r) => r.id === s.roleId)?.name ?? s.roleName ?? "No role chosen";
  return `${s.approvalsRequired > 1 ? `${s.approvalsRequired} people: ` : ""}${role}${s.sameDepartment ? " in the same department" : s.departmentId ? ` in ${b.departments.find((d) => d.id === s.departmentId)?.name}` : ""}`;
}

/** One screen for hospital administrators and, for any hospital, for InventryPro. Only the address it talks to differs. */
export function WorkflowBuilder({ root, realm = "user" }: { root: string; realm?: Realm }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [open, setOpen] = useState<number | null>(null);
  const [adding, setAdding] = useState(false);
  const q = useQuery({ queryKey: ["hospital", "workflows", root], queryFn: () => get<Board>(root, realm) });
  const refresh = () => qc.invalidateQueries({ queryKey: ["hospital"] });
  const starter = useMutation({ mutationFn: (type: string) => api<{ id: number }>("POST", `${root}/starter?type=${type}`, { realm }), onSuccess: (r) => { refresh(); setOpen(r.id); toast({ tone: "success", title: "Workflow created", body: "Check the people and amounts, then activate it." }); }, onError: (e) => toast({ tone: "error", title: "Not created", body: errorMessage(e) }) });
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const b = q.data;
  const w = b.workflows.find((x) => x.id === open);
  if (w) return <Editor key={`${w.id}/${w.versions[0]?.id}`} w={w} b={b} root={root} realm={realm} onBack={() => setOpen(null)} refresh={refresh} />;
  const missing = [["REQUISITION", "purchases"], ["EXPENSE", "expenses"]].filter(([t]) => !b.workflows.some((x) => x.documentType === t));
  return (
    <div className="flex flex-col gap-6">
      {missing.length > 0 && <Card title="Start from a ready-made workflow" description="Department head, then review, then administrator and owner for larger amounts. You can change all of it."><div className="flex flex-wrap gap-2">{missing.map(([t, l]) => <Button key={t} variant="secondary" loading={starter.isPending && starter.variables === t} onClick={() => starter.mutate(t)}>Approvals for {l}</Button>)}</div></Card>}
      <div className="flex justify-end"><Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />New workflow</Button></div>
      {b.workflows.length === 0 ? <Card><Empty title="No approval workflows yet" /></Card> : b.workflows.map((x) => {
        const v = x.versions.find((y) => y.status === "ACTIVE") ?? x.versions[0];
        const draft = x.versions.find((y) => y.status === "DRAFT");
        return (
          <Card key={x.id} title={x.name} description={`${x.documentType === "EXPENSE" ? "Expenses" : x.categories.length ? x.categories.map((c) => nameOf(PROCUREMENT_CATEGORIES, c)).join(", ") : "All purchases"}. ${x.pending} waiting.`} actions={<><Status value={x.status} />{draft && x.status === "ACTIVE" && <Badge tone="gold">Changes not active</Badge>}<Button size="sm" variant="secondary" onClick={() => setOpen(x.id)}>Open</Button></>}>
            <Chain stages={v?.stages ?? []} b={b} />
          </Card>
        );
      })}
      {adding && <Details b={b} root={root} realm={realm} onClose={() => setAdding(false)} onDone={(id) => { refresh(); setOpen(id); }} />}
    </div>
  );
}

function Chain({ stages, b, route }: { stages: Stage[]; b: Board; route?: string[] }) {
  const on = stages.filter((s) => s.active);
  return (
    <ol className="flex flex-col gap-2 md:flex-row md:flex-wrap md:items-stretch">
      {on.map((s, i) => {
        const skipped = route && !route.includes(s.name);
        return (
          <li key={i} className="flex items-center gap-2">
            <div className={clsx("w-full rounded-xl px-4 py-3 text-sm ring-1 md:w-52", skipped ? "bg-cloud text-slate ring-line opacity-60" : route ? "bg-emerald-50 ring-emerald/40" : "bg-white ring-line")}>
              <p className="font-semibold text-navy">{i + 1}. {s.name}</p><p className="mt-0.5 text-xs">{who(s, b)}</p><p className="num mt-1.5 text-xs text-slate">{amounts(s)}{!s.mandatory && ", optional"}</p>
            </div>
            {i < on.length - 1 && <ChevronRight className="hidden size-4 shrink-0 text-slate md:block" aria-hidden />}
          </li>
        );
      })}
    </ol>
  );
}

function Details({ w, b, root, realm, onClose, onDone }: { w?: Workflow; b: Board; root: string; realm: Realm; onClose: () => void; onDone: (id: number) => void }) {
  const [name, setName] = useState(w?.name ?? "");
  const [type, setType] = useState(w?.documentType ?? "REQUISITION");
  const [cats, setCats] = useState<string[]>(w?.categories ?? []);
  const save = useMutation({ mutationFn: () => api<{ id: number } | undefined>(w ? "PUT" : "POST", w ? `${root}/${w.id}` : root, { realm, body: { name, documentType: type, categories: type === "EXPENSE" ? [] : cats } }), onSuccess: (r) => { onDone(r?.id ?? w!.id); onClose(); } });
  return (
    <Dialog open onClose={onClose} title={w ? "What this workflow covers" : "New workflow"} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!name.trim()} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="flex flex-col gap-4"><Input label="Name" value={name} onChange={(e) => setName(e.target.value)} />
        <Select label="For" value={type} disabled={!!w} onChange={(e) => setType(e.target.value)}><option value="REQUISITION">Purchases</option><option value="EXPENSE">Expenses</option></Select>
        {type === "REQUISITION" && <fieldset><legend className="label">Categories</legend><p className="mb-2 text-sm text-slate">Choose none to cover every category without a workflow of its own.</p><div className="grid gap-2 sm:grid-cols-2">{b.categories.map((c) => <label key={c} className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={cats.includes(c)} onChange={() => setCats((x) => (x.includes(c) ? x.filter((y) => y !== c) : [...x, c]))} />{nameOf(PROCUREMENT_CATEGORIES, c)}</label>)}</div></fieldset>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

const blank = (): Stage => ({ name: "", assigneeType: "ROLE", roleId: null, userId: null, sameDepartment: false, departmentId: null, aboveAmount: null, upToAmount: null, mandatory: true, approvalsRequired: 1, onReject: "REJECT", escalateAfterHours: null, escalateRoleId: null, escalateUserId: null, allowDelegation: true, active: true });

function Editor({ w, b, root, realm, onBack, refresh }: { w: Workflow; b: Board; root: string; realm: Realm; onBack: () => void; refresh: () => void }) {
  const toast = useToast();
  const draft = w.versions.find((v) => v.status === "DRAFT"), live = w.versions.find((v) => v.status === "ACTIVE");
  const v = draft ?? live ?? w.versions[0];
  const [stages, setStages] = useState<Stage[]>(v?.stages.length ? v.stages : [blank()]);
  const [distinct, setDistinct] = useState(v?.distinctApprovers ?? true);
  const [notes, setNotes] = useState(draft?.notes ?? "");
  const [dirty, setDirty] = useState(false);
  const [open, setOpen] = useState<number | null>(null);
  const [step, setStep] = useState<"activate" | "stop" | "details" | "leave" | null>(null);
  const check = useQuery({ queryKey: ["hospital", "workflow-check", root, v?.id, w.versions], enabled: !!v, queryFn: () => get<{ problems: string[]; bands: Band[] }>(`${root}/versions/${v!.id}/check`, realm) });
  const change = (s: Stage[]) => { setStages(s); setDirty(true); };
  const edit = (i: number, c: Partial<Stage>) => change(stages.map((s, n) => (n === i ? { ...s, ...c } : s)));
  const move = (i: number, d: number) => { const s = [...stages]; [s[i], s[i + d]] = [s[i + d], s[i]]; change(s); setOpen(null); };
  const say = (title: string) => () => { toast({ tone: "success", title }); setStep(null); setDirty(false); refresh(); };
  const save = useMutation({ mutationFn: () => api("PUT", `${root}/${w.id}/draft`, { realm, body: { distinctApprovers: distinct, notes: notes || null, stages: stages.map((s) => ({ ...s, id: undefined, roleName: undefined, userName: undefined })) } }), onSuccess: say("Draft saved") });
  const activate = useMutation({ mutationFn: () => api("POST", `${root}/${w.id}/activate`, { realm }), onSuccess: say("Workflow is active") });
  const stop = useMutation({ mutationFn: () => api("POST", `${root}/${w.id}/deactivate`, { realm }), onSuccess: say("Workflow stopped") });
  const past = w.versions.filter((x) => x.status !== "DRAFT");
  return (
    <div className="flex flex-col gap-6">
      <div className="flex flex-wrap items-center gap-3"><button className="inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy" onClick={() => (dirty ? setStep("leave") : onBack())}><ArrowLeft className="size-4" aria-hidden />Workflows</button>
        <h2 className="text-xl font-extrabold">{w.name}</h2><Status value={w.status} />{draft && <Badge tone="gold">Draft of version {draft.versionNo}</Badge>}
        <div className="flex flex-wrap gap-2 sm:ml-auto"><Button variant="ghost" onClick={() => setStep("details")}>Name and categories</Button>{w.status === "ACTIVE" && <Button variant="ghost" className="text-danger" onClick={() => setStep("stop")}>Stop using</Button>}<Button variant="secondary" loading={save.isPending} disabled={!dirty} onClick={() => save.mutate()}>Save draft</Button>{(draft || w.status !== "ACTIVE") && <Button disabled={dirty || !!check.data?.problems.length} onClick={() => setStep("activate")}>Activate</Button>}</div></div>
      {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      {!dirty && !!check.data?.problems.length && <Alert tone="warning" title="Fix these before activating"><ul className="list-disc pl-5">{check.data.problems.map((p) => <li key={p}>{p}</li>)}</ul></Alert>}
      <div className="grid items-start gap-6 lg:grid-cols-[1.6fr_1fr]">
        <Card title="Stages" description="A request goes through these in order. Open one to change it.">
          <ol className="flex flex-col gap-3">
            {stages.map((s, i) => (
              <li key={i} className={clsx("rounded-xl ring-1", s.active ? "ring-line" : "bg-cloud ring-line")}>
                <div className="flex items-center gap-3 p-3">
                  <span className="num flex size-7 shrink-0 items-center justify-center rounded-full bg-navy text-xs font-bold text-white">{i + 1}</span>
                  <button className="min-w-0 flex-1 text-left" aria-expanded={open === i} onClick={() => setOpen(open === i ? null : i)}><span className="block font-semibold text-navy">{s.name || "New stage"}{!s.active && <span className="font-normal text-slate"> (off)</span>}</span><span className="block text-xs text-slate">{who(s, b)} · {amounts(s)}</span></button>
                  <button className="p-1.5 text-slate hover:text-navy disabled:opacity-30" disabled={i === 0} aria-label={`Move ${s.name} up`} onClick={() => move(i, -1)}><ArrowUp className="size-4" /></button><button className="p-1.5 text-slate hover:text-navy disabled:opacity-30" disabled={i === stages.length - 1} aria-label={`Move ${s.name} down`} onClick={() => move(i, 1)}><ArrowDown className="size-4" /></button>
                  <button className="p-1.5 text-slate hover:text-danger disabled:opacity-30" disabled={stages.length === 1} aria-label={`Remove ${s.name}`} onClick={() => { change(stages.filter((_, n) => n !== i)); setOpen(null); }}><Trash2 className="size-4" /></button>
                </div>
                {open === i && <StageFields s={s} b={b} first={i === 0} onChange={(c) => edit(i, c)} />}
              </li>
            ))}
          </ol>
          <Button className="mt-4" variant="secondary" disabled={stages.length >= 15} onClick={() => { change([...stages, blank()]); setOpen(stages.length); }}><Plus className="size-4" aria-hidden />Add stage</Button>
          <label className="mt-5 flex items-start gap-2.5 border-t border-line pt-4 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={distinct} onChange={(e) => { setDistinct(e.target.checked); setDirty(true); }} /><span><b>Different people at every stage</b><span className="block text-slate">Someone who approved an earlier stage cannot approve a later one.</span></span></label>
          <div className="mt-4"><Input label="Notes on this version (optional)" value={notes} onChange={(e) => { setNotes(e.target.value); setDirty(true); }} /></div>
        </Card>
        <div className="flex flex-col gap-6">
          <Card title="Who approves what">{dirty ? <p className="text-sm text-slate">Save the draft to see the ranges.</p> : <ul className="flex flex-col gap-3 text-sm">{check.data?.bands.map((x, i) => <li key={i}><p className="num font-semibold text-navy">{amounts({ aboveAmount: x.from, upToAmount: x.to })}</p><p className={x.stages.length ? "text-slate" : "font-semibold text-danger"}>{x.stages.length ? x.stages.join(", then ") : "Nobody approves this range"}</p></li>)}</ul>}</Card>
          {v && <Simulator v={v} w={w} b={b} root={root} realm={realm} dirty={dirty} />}
          <Card title="Versions">{past.length === 0 ? <p className="text-sm text-slate">None activated yet.</p> : <ul className="divide-y divide-line text-sm">{past.map((x) => <li key={x.id} className="py-2.5"><details><summary className="cursor-pointer"><b>Version {x.versionNo}</b> <Status value={x.status} /> <span className="text-slate">{x.activatedAt && `${date(x.activatedAt)}, ${x.activatedByName}`}</span></summary><ol className="mt-2 list-decimal pl-5 text-slate">{x.stages.map((s, i) => <li key={i}>{s.name}: {who(s, b)}, {amounts(s).toLowerCase()}</li>)}</ol></details></li>)}</ul>}</Card>
        </div>
      </div>
      {step === "details" && <Details w={w} b={b} root={root} realm={realm} onClose={() => setStep(null)} onDone={refresh} />}
      <Dialog open={step === "leave"} onClose={() => setStep(null)} title="Leave without saving?" footer={<><Button variant="secondary" onClick={() => setStep(null)}>Keep editing</Button><Button variant="danger" onClick={onBack}>Leave</Button></>}><p>Your changes to {w.name} are not saved.</p></Dialog>
      <Dialog open={step === "activate"} onClose={() => setStep(null)} title={`Activate ${w.name}?`} footer={<><Button variant="secondary" onClick={() => setStep(null)}>Back</Button><Button loading={activate.isPending} onClick={() => activate.mutate()}>Activate</Button></>}><p>New requests follow this version from now on. Requests already in approval finish on the version they started with.</p>{activate.error && <div className="mt-4"><Alert tone="error">{errorMessage(activate.error)}</Alert></div>}</Dialog>
      <Dialog open={step === "stop"} onClose={() => setStep(null)} title={`Stop using ${w.name}?`} footer={<><Button variant="secondary" onClick={() => setStep(null)}>Back</Button><Button variant="danger" loading={stop.isPending} onClick={() => stop.mutate()}>Stop using</Button></>}><p>New {w.documentType === "EXPENSE" ? "expense requests" : "requisitions"} it covered cannot be sent for approval until another workflow covers them. {w.pending} already in approval will finish.</p>{stop.error && <div className="mt-4"><Alert tone="error">{errorMessage(stop.error)}</Alert></div>}</Dialog>
    </div>
  );
}

function StageFields({ s, b, first, onChange }: { s: Stage; b: Board; first: boolean; onChange: (c: Partial<Stage>) => void }) {
  const num = (v: string) => (v === "" ? null : Number(v));
  const check = (k: "mandatory" | "allowDelegation" | "active" | "sameDepartment", text: string) => <label className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={s[k]} onChange={(e) => onChange({ [k]: e.target.checked })} />{text}</label>;
  const opts = (l: Named[]) => <><option value="">Choose…</option>{l.map((x) => <option key={x.id} value={x.id}>{x.name}</option>)}</>;
  return (
    <div className="grid gap-4 border-t border-line p-4 sm:grid-cols-2">
      <Input label="Stage name" value={s.name} onChange={(e) => onChange({ name: e.target.value })} />
      <Select label="Approved by" value={s.assigneeType} onChange={(e) => onChange({ assigneeType: e.target.value, approvalsRequired: 1 })}><option value="ROLE">Anyone with a role</option><option value="USER">One person</option><option value="DEPARTMENT_HEAD">Head of the requesting department</option></Select>
      {s.assigneeType === "ROLE" && <><Select label="Role" value={s.roleId ?? ""} onChange={(e) => onChange({ roleId: num(e.target.value) })}>{opts(b.roles)}</Select><Input label="How many must approve" type="number" min={1} max={10} value={s.approvalsRequired} onChange={(e) => onChange({ approvalsRequired: Number(e.target.value) })} />
        <Select label="In department (optional)" value={s.departmentId ?? ""} disabled={s.sameDepartment} onChange={(e) => onChange({ departmentId: num(e.target.value) })}><option value="">Any</option>{b.departments.map((d) => <option key={d.id} value={d.id}>{d.name}</option>)}</Select><div className="self-end pb-3">{check("sameDepartment", "Same department as the requester")}</div></>}
      {s.assigneeType === "USER" && <Select label="Person" value={s.userId ?? ""} onChange={(e) => onChange({ userId: num(e.target.value) })}>{opts(b.users)}</Select>}
      <Input label="Only above (₦, optional)" type="number" min={0} value={s.aboveAmount ?? ""} hint="Exactly this amount does not need the stage." onChange={(e) => onChange({ aboveAmount: num(e.target.value) })} /><Input label="Up to (₦, optional)" type="number" min={0} value={s.upToAmount ?? ""} hint="Exactly this amount does." onChange={(e) => onChange({ upToAmount: num(e.target.value) })} />
      <Select label="If refused" value={s.onReject} onChange={(e) => onChange({ onReject: e.target.value })}><option value="REJECT">The request ends</option><option value="RETURN">Back to the requester</option>{!first && <option value="PREVIOUS_STAGE">Back to the stage before</option>}</Select>
      <Input label="Escalate after (hours, optional)" type="number" min={1} max={2160} value={s.escalateAfterHours ?? ""} onChange={(e) => onChange({ escalateAfterHours: num(e.target.value) })} />
      {s.escalateAfterHours !== null && <Select label="Escalate to" value={s.escalateRoleId ? `r${s.escalateRoleId}` : s.escalateUserId ? `u${s.escalateUserId}` : ""} onChange={(e) => onChange({ escalateRoleId: e.target.value[0] === "r" ? Number(e.target.value.slice(1)) : null, escalateUserId: e.target.value[0] === "u" ? Number(e.target.value.slice(1)) : null })}><option value="">Choose…</option><optgroup label="Roles">{b.roles.map((r) => <option key={r.id} value={`r${r.id}`}>{r.name}</option>)}</optgroup><optgroup label="People">{b.users.map((u) => <option key={u.id} value={`u${u.id}`}>{u.name}</option>)}</optgroup></Select>}
      <div className="flex flex-col gap-2 sm:col-span-2">{check("mandatory", "Must be approved (cannot be skipped)")}{check("allowDelegation", "Can be handed over to a colleague")}{check("active", "Stage is on")}</div>
    </div>
  );
}

function Simulator({ v, w, b, root, realm, dirty }: { v: Version; w: Workflow; b: Board; root: string; realm: Realm; dirty: boolean }) {
  const [amount, setAmount] = useState("150000");
  const [category, setCategory] = useState(w.categories[0] ?? "ROUTINE");
  const run = useMutation({ mutationFn: () => get<{ covers: boolean; route: Stage[]; approved: boolean }>(`${root}/versions/${v.id}/simulate?amount=${encodeURIComponent(amount)}&category=${category}`, realm) });
  return (
    <Card title="Try an amount">
      <div className="flex flex-col gap-4"><Input label="Amount (₦)" type="number" min={1} value={amount} onChange={(e) => { setAmount(e.target.value); run.reset(); }} />{w.documentType === "REQUISITION" && <Select label="Category" value={category} onChange={(e) => { setCategory(e.target.value); run.reset(); }}>{b.categories.map((c) => <option key={c} value={c}>{nameOf(PROCUREMENT_CATEGORIES, c)}</option>)}</Select>}
        <Button variant="secondary" loading={run.isPending} disabled={!(Number(amount) > 0) || dirty} onClick={() => run.mutate()}>{dirty ? "Save the draft first" : "Show who approves"}</Button>
        {run.error && <Alert tone="error">{errorMessage(run.error)}</Alert>}
        {run.data && (!run.data.covers ? <Alert tone="info">This workflow does not cover {nameOf(PROCUREMENT_CATEGORIES, category).toLowerCase()} purchases.</Alert> : run.data.route.length === 0 ? <Alert tone="error">Nobody would approve {money(amount)}.</Alert>
          : <ol className="flex flex-col gap-3 text-sm" aria-label={`Route for ${money(amount)}`}>{run.data.route.map((s, i) => <li key={i} className="flex gap-3"><span className="num flex size-6 shrink-0 items-center justify-center rounded-full bg-emerald text-xs font-bold text-white">{i + 1}</span><span><b className="text-navy">{s.name}</b><span className="block text-slate">{who(s, b)}</span></span></li>)}<li className="flex items-center gap-3 font-semibold text-emerald-600"><Check className="size-6" aria-hidden />Approved</li></ol>)}</div>
    </Card>
  );
}

export function ProcurementApprovals() {
  return <><Link to="/hospital/settings" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Settings</Link><PageHeader title="Approval workflows" description="Who approves purchases and expenses, and above what amounts." /><WorkflowBuilder root="/api/hospital/workflows" /></>;
}
