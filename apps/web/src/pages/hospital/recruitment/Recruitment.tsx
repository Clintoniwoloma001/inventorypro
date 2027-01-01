import { useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ArrowLeft, Check, Download, FileText, Plus, Trash2, Upload, X } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { SearchBox, useCan, useDebounced, useToast } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { apiFile, ApiError, errorMessage, upload } from "../../../lib/api";
import { date } from "../../../lib/format";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { Chips } from "../clinical/Chips";
import { Trail } from "../clinical/shared";
import { CopyText } from "../clinical/ShareBooking";
import { bodyFrom, type F, Facts, Fields, FormDialog, H, List, Pick, query, ReasonDialog, useH, useHospitalTime, useSave, valuesFrom, type Values } from "../kit";
import { EMPLOYMENT, KINDS, STAGES, STARTERS, type Stage } from "./words";

interface Want { name: string; kind: "SKILL" | "QUALIFICATION" | "LICENCE"; must: boolean; also: string | null }
interface Job { id: number; slug: string; title: string; departmentId: number | null; branchId: number; departmentName: string | null; branchName: string; employmentType: string; positions: number; location: string | null; pay: string | null; summary: string | null; duties: string | null; benefits: string | null; minYears: number; requirements: Want[]; closesOn: string | null; status: "DRAFT" | "OPEN" | "CLOSED"; applications: number; unread: number; hired: number }
interface Board { careers: string | null; jobs: Job[]; branches: { id: number; name: string }[]; departments: { id: number; name: string }[] }
interface Row { id: number; applicationNo: string; jobId: number; jobTitle: string; fullName: string; email: string | null; phone: string | null; statedYears: number | null; cvYears: number | null; matchPercent: number | null; missingRequired: number | null; readable: boolean; stage: Stage; source: "PUBLIC" | "STAFF"; interviewAt: string | null; erasedAt: string | null; createdAt: string }
interface Detail { items: { name: string; kind: string; must: boolean; found: boolean; where: string | null }[]; minYears: number; years: number | null; yearsFrom: "CV" | "FORM" | null; missingRequired: number }
interface Full extends Row { matchDetail: Detail | null; coverNote: string | null; cvText: string | null; fileName: string | null; fileId: number | null; branchId: number; departmentId: number | null; employmentType: string; employeeId: number | null; interviewPlace: string | null; history: { action: string; fromStatus: string | null; toStatus: string | null; note: string | null; userName: string; createdAt: string }[] }

const stageOf = (s: Stage) => STAGES.find(([k]) => k === s)!;
const StageBadge = ({ s }: { s: Stage }) => <Badge tone={stageOf(s)[2]}>{stageOf(s)[1]}</Badge>;
const years = (n: number) => `${Number(n)} ${Number(n) === 1 ? "year" : "years"}`;
const jobState = (j: Job, today: string) => (j.status === "OPEN" && j.closesOn && j.closesOn < today ? "ENDED" : j.status);
const StateBadge = ({ s }: { s: string }) => <Badge tone={s === "OPEN" ? "green" : s === "DRAFT" ? "gold" : "slate"}>{s === "OPEN" ? "Open" : s === "DRAFT" ? "Not posted" : s === "ENDED" ? "Date passed" : "Closed"}</Badge>;

function Match({ r, big }: { r: Scored; big?: boolean }) {
  if (r.matchPercent == null) return <span className="text-sm text-slate">{r.readable ? "Nothing to compare" : "CV could not be read"}</span>;
  return <span className="flex items-center gap-2.5"><span aria-hidden className={clsx("overflow-hidden rounded-full bg-cloud ring-1 ring-line ring-inset", big ? "h-3 w-40" : "h-2 w-20")}><span className="block h-full rounded-full bg-emerald" style={{ width: `${r.matchPercent}%` }} /></span><b className={clsx("num text-navy", big && "text-2xl")}>{r.matchPercent}%</b></span>;
}
type Scored = { matchPercent: number | null; readable: boolean };

export function Recruitment() {
  const [params, setParams] = useSearchParams();
  const q = useH<Board>("/recruitment/jobs");
  const { today } = useHospitalTime();
  const [edit, setEdit] = useState<Job | "new" | null>(null);
  const job = q.data?.jobs.find((j) => String(j.id) === params.get("job"));
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  const form = edit && <JobEditor job={edit === "new" ? undefined : edit} board={q.data} onClose={() => setEdit(null)} onDone={(id) => setParams({ job: String(id) })} />;
  if (job) return <><JobView job={job} onEdit={() => setEdit(job)} back={() => setParams({})} />{form}</>;
  const jobs = q.data.jobs, open = jobs.filter((j) => jobState(j, today) === "OPEN"), sum = (k: "applications" | "unread" | "hired") => jobs.reduce((t, j) => t + Number(j[k]), 0);
  return (
    <>
      <PageHeader title="Recruitment" actions={<Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />New job</Button>} />
      <div className="flex flex-col gap-5">
        <Tiles><Tile label="Open jobs" value={open.length} /><Tile label="New applications" value={sum("unread")} warn={sum("unread") > 0} /><Tile label="All applications" value={sum("applications")} /><Tile label="Hired" value={sum("hired")} /></Tiles>
        {q.data.careers && <Card title="Your jobs page" description="Every open job is on this page. Put the link on your website and social media."><CopyText label="Address" text={q.data.careers} open /></Card>}
        <Card title="Jobs"><List rows={jobs} onOpen={(j) => setParams({ job: String(j.id) })} empty={<Empty title="No jobs yet">Write a job, post it, and applications arrive here ranked by how well each CV fits.</Empty>} cols={[
          { head: "Job", main: true, cell: (j) => <>{j.title}<span className="block text-xs font-normal text-slate">{[j.departmentName, EMPLOYMENT[j.employmentType], j.branchName].filter(Boolean).join(" · ")}</span></> },
          { head: "Status", cell: (j) => <StateBadge s={jobState(j, today)} /> }, { head: "Closes", cell: (j) => (j.closesOn ? date(j.closesOn) : "No date") },
          { head: "Places", right: true, cell: (j) => `${j.hired} of ${j.positions} filled` }, { head: "Applications", right: true, cell: (j) => <>{j.applications}{Number(j.unread) > 0 && <span className="block text-xs text-slate">{j.unread} new</span>}</> }]} /></Card>
      </div>
      {form}
    </>
  );
}

const JOB: (b: Board) => F[] = (b) => [
  { name: "title", label: "Job title", required: true, wide: true },
  { name: "branchId", label: "Branch", type: "select", required: true, options: b.branches.map((x) => [x.id, x.name]) }, { name: "departmentId", label: "Department", type: "select", options: b.departments.map((x) => [x.id, x.name]) },
  { name: "employmentType", label: "Kind of work", type: "select", required: true, options: Object.entries(EMPLOYMENT) }, { name: "positions", label: "How many people", type: "number", required: true, min: 1, max: 500, step: 1 },
  { name: "pay", label: "Pay", placeholder: "₦250,000 a month" }, { name: "closesOn", label: "Last day to apply", type: "date" },
  { name: "location", label: "Place, if not the branch" }, { name: "minYears", label: "Years of experience needed", type: "number", required: true, min: 0, max: 40, step: 1 },
  { name: "summary", label: "About the job", type: "textarea", required: true, wide: true }, { name: "duties", label: "What they will do", type: "textarea", wide: true, hint: "One on each line." }, { name: "benefits", label: "What you offer", type: "textarea", wide: true },
];

function JobEditor({ job, board, onClose, onDone }: { job?: Job; board: Board; onClose: () => void; onDone: (id: number) => void }) {
  const fields = JOB(board);
  const [v, setV] = useState<Values>(() => valuesFrom(fields, job, { employmentType: "FULL_TIME", positions: "1", minYears: "0", branchId: String(board.branches[0]?.id ?? "") }));
  const [needs, setNeeds] = useState<Want[]>(job?.requirements ?? []);
  const change = (i: number, x: Partial<Want>) => setNeeds(needs.map((n, k) => (k === i ? { ...n, ...x } : n)));
  const save = useSave<void, number>(() => ({ method: job ? "PUT" : "POST", path: `/recruitment/jobs${job ? `/${job.id}` : ""}`, body: { ...bodyFrom(fields, v), requirements: needs.filter((n) => n.name.trim()).map((n) => ({ ...n, name: n.name.trim(), also: n.also?.trim() || null })) } }), { say: "Saved", quiet: true, then: (id) => { onDone(job?.id ?? id); onClose(); } });
  return (
    <Dialog open onClose={onClose} size="xl" title={job ? `Change ${job.title}` : "New job"} footer={<><Button type="button" variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form="job" loading={save.isPending}>Save</Button></>}>
      <form id="job" className="flex flex-col gap-6" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {!job && <div><p className="label">Start from</p><Chips label="Start from" value={String(v.title ?? "")} options={STARTERS.map((s) => [s.title, s.title] as const)} onChange={(t) => { setV({ ...v, title: t }); setNeeds(STARTERS.find((s) => s.title === t)!.needs.map(([name, kind, must, also]) => ({ name, kind, must, also: also ?? null }))); }} /></div>}
        <Fields fields={fields} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />
        <section><h3 className="font-bold text-navy">What each CV is checked for</h3><p className="mb-3 mt-1 text-sm text-slate">A must-have counts three times as much as a helpful one. Ask only for what the work needs, never age, sex, religion, tribe or marital status.</p>
          <ul className="flex flex-col gap-3">{needs.map((n, i) => <li key={i} className="grid gap-3 rounded-xl p-3 ring-1 ring-line sm:grid-cols-[1fr_200px_auto]">
            <input className="input" aria-label="Need" placeholder="Registered nurse" maxLength={120} value={n.name} onChange={(e) => change(i, { name: e.target.value })} />
            <select className="input" aria-label="Kind" value={n.kind} onChange={(e) => change(i, { kind: e.target.value as Want["kind"] })}>{KINDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select>
            <div className="flex items-center gap-3"><label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={n.must} onChange={(e) => change(i, { must: e.target.checked })} />Must have</label><Button type="button" variant="ghost" aria-label={`Remove ${n.name || "need"}`} onClick={() => setNeeds(needs.filter((_, k) => k !== i))}><Trash2 className="size-4" /></Button></div>
            <input className="input sm:col-span-3" aria-label="Other words for it" placeholder="Other words a CV may use for it, separated by commas" maxLength={300} value={n.also ?? ""} onChange={(e) => change(i, { also: e.target.value })} /></li>)}</ul>
          <Button type="button" variant="secondary" size="sm" className="mt-3" onClick={() => setNeeds([...needs, { name: "", kind: "SKILL", must: true, also: null }])}><Plus className="size-4" aria-hidden />Add a need</Button></section>
        {job && Number(job.applications) > 0 && <Alert tone="info">When the needs or years change, everybody who has applied is compared again.</Alert>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

function JobView({ job, back, onEdit }: { job: Job; back: () => void; onEdit: () => void }) {
  const { today, stamp } = useHospitalTime();
  const [stage, setStage] = useState(""), [text, setText] = useState(""), [open, setOpen] = useState<number | null>(null), [cvs, setCvs] = useState(false);
  const q = useH<Row[]>(`/recruitment/applications${query({ jobId: job.id, q: useDebounced(text, 300) })}`, { keep: true });
  const status = useSave<string>((s) => ({ path: `/recruitment/jobs/${job.id}/status`, body: { status: s } }), { say: "Saved" });
  const state = jobState(job, today), url = `${location.origin}/jobs/${job.slug}`;
  const rows = (q.data ?? []).filter((r) => !stage || r.stage === stage), count = (s: Stage) => (q.data ?? []).filter((r) => r.stage === s).length;
  return (
    <>
      <button type="button" onClick={back} className="mb-2 inline-flex min-h-10 items-center gap-1.5 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />All jobs</button>
      <PageHeader title={job.title} description={[job.departmentName, EMPLOYMENT[job.employmentType], job.branchName, job.closesOn && `closes ${date(job.closesOn)}`].filter(Boolean).join(" · ")} actions={<><Button variant="secondary" onClick={onEdit}>Change</Button><Button variant="secondary" onClick={() => setCvs(true)}><Upload className="size-4" aria-hidden />Add CVs</Button>{job.status === "OPEN" ? <Button variant="secondary" loading={status.isPending} onClick={() => status.mutate("CLOSED")}>Close the job</Button> : <Button loading={status.isPending} onClick={() => status.mutate("OPEN")}>{job.status === "DRAFT" ? "Post this job" : "Open again"}</Button>}</>} />
      <div className="flex flex-col gap-5">
        {state === "OPEN" ? <Card title="Share this job"><div className="flex flex-col gap-4"><CopyText label="Address to apply" text={url} open /><div className="flex flex-wrap gap-2">{([["WhatsApp", `https://wa.me/?text=${encodeURIComponent(`We are hiring: ${job.title}. Apply here: ${url}`)}`], ["LinkedIn", `https://www.linkedin.com/sharing/share-offsite/?url=${encodeURIComponent(url)}`], ["Facebook", `https://www.facebook.com/sharer/sharer.php?u=${encodeURIComponent(url)}`], ["X", `https://twitter.com/intent/tweet?text=${encodeURIComponent(`We are hiring: ${job.title}. Apply here: ${url}`)}`]] as const).map(([l, href]) => <a key={l} href={href} target="_blank" rel="noopener noreferrer" className="inline-flex min-h-10 items-center rounded-xl bg-white px-4 text-sm font-semibold text-navy ring-1 ring-line hover:bg-cloud">{l}</a>)}</div></div></Card>
          : <Alert tone="info">{state === "DRAFT" ? "Nobody outside can see this job until you post it." : state === "ENDED" ? "The last day to apply has passed, so the job is off your page. Change the date to take more applications." : "This job is closed and off your page."}</Alert>}
        <Card title="Applicants" description="Ranked by how much of what you asked for is found in each CV. It is a guide: read the CV before you decide.">
          <div className="mb-4 flex flex-col gap-3"><SearchBox value={text} onChange={setText} placeholder="Search names and words in CVs" /><Chips label="Stage" wrap={false} value={stage} options={[["", `All ${q.data?.length ?? ""}`] as const, ...STAGES.filter(([k]) => count(k)).map(([k, l]) => [k, `${l} ${count(k)}`] as const)]} onChange={setStage} /></div>
          <List q={q} rows={rows} onOpen={(r) => setOpen(r.id)} empty={text || stage ? "Nobody matches" : "No applications yet"} cols={[
            { head: "Applicant", main: true, cell: (r) => <>{r.fullName}<span className="num block text-xs font-normal text-slate">{r.applicationNo}</span></> }, { head: "Match", cell: (r) => <Match r={r} /> },
            { head: "Must-haves", cell: (r) => (r.missingRequired == null ? "—" : r.missingRequired ? `${r.missingRequired} not found` : "All found") }, { head: "Experience", cell: (r) => (r.cvYears ?? r.statedYears) == null ? "Not stated" : years((r.cvYears ?? r.statedYears)!) },
            { head: "Stage", cell: (r) => <><StageBadge s={r.stage} />{r.stage === "INTERVIEW" && r.interviewAt && <span className="num mt-1 block text-xs text-slate">{stamp(r.interviewAt)}</span>}</> }, { head: "Applied", cell: (r) => stamp(r.createdAt) }]} />
        </Card>
      </div>
      {open && <Applicant id={open} onClose={() => setOpen(null)} />}
      {cvs && <AddCvs job={job} onClose={() => setCvs(false)} />}
    </>
  );
}

/** CVs that came by email or by hand, several at once. */
function AddCvs({ job, onClose }: { job: Job; onClose: () => void }) {
  const qc = useQueryClient();
  const [done, setDone] = useState<{ name: string; ok?: string; error?: string }[]>([]), [left, setLeft] = useState(0);
  const send = async (files: File[]) => {
    setLeft(files.length);
    for (const f of files) {
      let r: { name: string; ok?: string; error?: string };
      if (f.size > 4_000_000) r = { name: f.name, error: "Larger than 4 MB" };
      else try { const a = await upload<Row>(`${H}/recruitment/jobs/${job.id}/cvs`, f); r = { name: f.name, ok: a.matchPercent == null ? `${a.fullName}, could not be read` : `${a.fullName}, ${a.matchPercent}% match` }; } catch (e) { r = { name: f.name, error: errorMessage(e) }; }
      setDone((d) => [...d, r]); setLeft((n) => n - 1);
    }
    await qc.invalidateQueries({ queryKey: ["hospital"] });
  };
  return (
    <Dialog open onClose={onClose} size="lg" title={`Add CVs for ${job.title}`} footer={<Button onClick={onClose} disabled={left > 0}>Done</Button>}>
      <div className="flex flex-col gap-4">
        <label className={clsx("flex cursor-pointer flex-col items-center gap-2 rounded-xl border-2 border-dashed border-line p-8 text-center hover:border-emerald focus-within:border-emerald", left > 0 && "pointer-events-none opacity-60")}><Upload className="size-7 text-emerald" aria-hidden /><b className="text-navy">Choose CVs</b><span className="text-sm text-slate">PDF or Word (.docx), up to 4 MB each. Names and contacts are read from each CV.</span><input type="file" multiple accept=".pdf,.docx" className="sr-only" disabled={left > 0} onChange={(e) => { const f = [...(e.target.files ?? [])]; e.target.value = ""; if (f.length) void send(f); }} /></label>
        {left > 0 && <p role="status" className="text-sm">Reading, {left} left</p>}
        {done.length > 0 && <ul className="divide-y divide-line text-sm">{done.map((d, i) => <li key={i} className="flex flex-wrap justify-between gap-x-4 py-2"><span className="min-w-0 truncate font-medium">{d.name}</span><span className={d.error ? "text-danger" : "text-slate"}>{d.error ?? d.ok}</span></li>)}</ul>}
      </div>
    </Dialog>
  );
}

function Applicant({ id, onClose }: { id: number; onClose: () => void }) {
  const q = useH<Full>(`/recruitment/applications/${id}`);
  const { stamp, today } = useHospitalTime();
  const can = useCan(), toast = useToast();
  const [act, setAct] = useState<"move" | "hire" | "note" | "erase" | null>(null), [busy, setBusy] = useState(false), [text, setText] = useState(false);
  const a = q.data, d = a?.matchDetail;
  const file = async () => {
    setBusy(true);
    try {
      const f = await apiFile("GET", `${H}/recruitment/applications/${id}/cv`), u = URL.createObjectURL(f.blob), l = document.createElement("a");
      l.href = u; l.download = f.filename ?? a?.fileName ?? "cv"; l.click(); setTimeout(() => URL.revokeObjectURL(u), 30_000);
    } catch (e) { toast({ tone: "error", title: errorMessage(e) }); }
    setBusy(false);
  };
  const over = a && ["HIRED", "REJECTED", "WITHDRAWN"].includes(a.stage);
  return (
    <>
      <Dialog open={!act} onClose={onClose} size="xl" title={a?.fullName ?? "Applicant"} footer={a && !a.erasedAt && <><Button variant="ghost" onClick={() => setAct("note")}>Add a note</Button>{over && <Button variant="secondary" onClick={() => setAct("erase")}>Remove their details</Button>}{a.stage !== "HIRED" && <Button variant="secondary" onClick={() => setAct("move")}>Move to a stage</Button>}{!over && can("hospital.staff.manage") && <Button onClick={() => setAct("hire")}>Hire</Button>}</>}>
        {q.isLoading ? <Spinner /> : !a ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
          <div className="flex flex-col gap-6">
            <div className="flex flex-wrap items-center gap-x-6 gap-y-3"><Match r={{ matchPercent: a.matchPercent, readable: !!a.cvText }} big /><StageBadge s={a.stage} />{a.fileId && <Button size="sm" variant="secondary" loading={busy} onClick={() => void file()}><Download className="size-4" aria-hidden />Download the CV</Button>}{a.employeeId && <Link className="text-sm font-semibold text-emerald-600 hover:underline" to={`/hospital/staff/${a.employeeId}`}>Open their staff record</Link>}</div>
            {!a.cvText && !a.erasedAt && <Alert tone="warning">This CV is a picture or has no text, so it could not be compared. Download it and read it.</Alert>}
            <Facts items={[["Job", a.jobTitle], ["Reference", a.applicationNo], ["Email", a.email ?? "—"], ["Phone", a.phone ?? "—"], ["Applied", stamp(a.createdAt)], ["Came by", a.source === "PUBLIC" ? "Your jobs page" : "Added by staff"], ...(a.interviewAt ? [["Interview", `${stamp(a.interviewAt)}${a.interviewPlace ? `, ${a.interviewPlace}` : ""}`] as [string, string]] : [])]} />
            {d && <section><h3 className="mb-2 font-bold text-navy">What the CV shows</h3><ul className="flex flex-col divide-y divide-line">{[...d.items].sort((x, y) => Number(y.must) - Number(x.must)).map((i) => <li key={i.name} className="flex gap-3 py-2.5">{i.found ? <Check className="mt-0.5 size-5 shrink-0 text-emerald" aria-label="Found" /> : <X className="mt-0.5 size-5 shrink-0 text-slate" aria-label="Not found" />}<div className="min-w-0"><p><b className="text-navy">{i.name}</b> <span className="text-sm text-slate">{i.must ? "must have" : "helpful"}</span></p><p className="break-words text-sm text-slate">{i.found ? i.where && `“${i.where}”` : "Not found in the CV. Ask them about it."}</p></div></li>)}
              {d.minYears > 0 && <li className="flex gap-3 py-2.5">{d.years != null && d.years >= d.minYears ? <Check className="mt-0.5 size-5 shrink-0 text-emerald" aria-label="Enough" /> : <X className="mt-0.5 size-5 shrink-0 text-slate" aria-label="Not enough" />}<div><b className="text-navy">{years(d.minYears)} of experience</b><p className="text-sm text-slate">{d.years == null ? "Not stated" : `${years(d.years)}, ${d.yearsFrom === "FORM" ? "as the applicant said" : "worked out from the dates of all jobs in the CV"}`}</p></div></li>}</ul></section>}
            {a.coverNote && <section><h3 className="mb-1 font-bold text-navy">Why they want the job</h3><p className="whitespace-pre-line">{a.coverNote}</p></section>}
            {a.cvText && <section><button type="button" aria-expanded={text} onClick={() => setText(!text)} className="inline-flex min-h-10 items-center gap-2 font-semibold text-emerald-600"><FileText className="size-4" aria-hidden />{text ? "Hide the text of the CV" : "Read the text of the CV"}</button>{text && <p className="mt-2 max-h-96 overflow-y-auto whitespace-pre-line rounded-xl bg-cloud p-4 text-sm">{a.cvText}</p>}</section>}
            <section><h3 className="mb-2 font-bold text-navy">History</h3><Trail rows={a.history as never} /></section>
          </div>
        )}
      </Dialog>
      {a && act === "move" && <Move a={a} onClose={() => setAct(null)} />}
      {a && act === "note" && <ReasonDialog title="Add a note" submit="Save" label="Note" field="text" path={`/recruitment/applications/${id}/notes`} say="Note saved" onClose={() => setAct(null)} />}
      {a && act === "hire" && <Hire a={a} today={today} onClose={() => setAct(null)} />}
      {a && act === "erase" && <Erase a={a} onClose={() => setAct(null)} />}
    </>
  );
}

function Hire({ a, today, onClose }: { a: Full; today: string; onClose: () => void }) {
  const b = useH<Board>("/recruitment/jobs").data!;
  const fields: F[] = [{ name: "fullName", label: "Full name", required: true }, { name: "jobTitle", label: "Job title" }, { name: "branchId", label: "Branch", type: "select", required: true, options: b.branches.map((x) => [x.id, x.name]) }, { name: "departmentId", label: "Department", type: "select", options: b.departments.map((x) => [x.id, x.name]) }, { name: "employmentType", label: "Kind of work", type: "select", required: true, options: Object.entries(EMPLOYMENT) }, { name: "startsOn", label: "First day", type: "date", required: true }];
  return <FormDialog title={`Hire ${a.fullName}`} intro="They go on the staff register with their phone and email. Create their sign-in there when they start." fields={fields} initial={valuesFrom(fields, { ...a, jobTitle: a.jobTitle, startsOn: today })} submit="Hire" say={`${a.fullName} is on the staff register`} send={(body) => ({ path: `/recruitment/applications/${a.id}/hire`, body })} onClose={onClose} />;
}

function Erase({ a, onClose }: { a: Full; onClose: () => void }) {
  const save = useSave(() => ({ path: `/recruitment/applications/${a.id}/erase` }), { say: "Details removed", then: onClose });
  return <Dialog open onClose={onClose} title={`Remove the details of ${a.fullName}?`} footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button variant="danger" loading={save.isPending} onClick={() => save.mutate()}>Remove for good</Button></>}><p>Their name, contacts and CV are deleted and cannot be brought back. That somebody applied, and your decision, stay.</p></Dialog>;
}

const WORDS: Partial<Record<Stage, string>> = {
  SHORTLISTED: "Thank you for applying. We have read your application and would like to take it further. We will contact you soon about the next step.", INTERVIEW: "Thank you for applying. We would like to invite you to an interview. Please reply to the hospital if you cannot come at this time.",
  OFFERED: "We are pleased to offer you this job. We will contact you with the details.", REJECTED: "Thank you for applying and for the time you gave to it. We will not be taking your application further this time. We wish you well.",
};
function Move({ a, onClose }: { a: Full; onClose: () => void }) {
  const [v, setV] = useState({ stage: (a.stage === "NEW" ? "SHORTLISTED" : a.stage === "SHORTLISTED" ? "INTERVIEW" : "OFFERED") as Stage, note: "", at: "", place: "", tell: false });
  const [message, setMessage] = useState<string | null>(null);
  const said = message ?? WORDS[v.stage] ?? "";
  const save = useSave<void>(() => ({ path: `/recruitment/applications/${a.id}/stage`, body: { stage: v.stage, note: v.note.trim() || null, interviewAt: v.stage === "INTERVIEW" && v.at ? new Date(v.at).toISOString() : null, interviewPlace: v.place.trim() || null, tell: v.tell, message: v.tell ? said : null } }), { say: v.tell ? "Moved, and the email is on its way" : "Moved", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="lg" title={`Move ${a.fullName}`} footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button loading={save.isPending} disabled={v.stage === "INTERVIEW" && !v.at} onClick={() => save.mutate()}>{v.tell ? "Move and send the email" : "Move"}</Button></>}>
      <div className="flex flex-col gap-4">
        <Pick label="Stage" value={v.stage} onChange={(s) => { setV({ ...v, stage: s as Stage }); setMessage(null); }} options={STAGES.filter(([k]) => k !== "HIRED").map(([k, l]) => [k, l])} />
        {v.stage === "INTERVIEW" && <div className="grid gap-4 sm:grid-cols-2"><Input label="Day and time" type="datetime-local" value={v.at} onChange={(e) => setV({ ...v, at: e.target.value })} /><Input label="Where (optional)" maxLength={200} value={v.place} onChange={(e) => setV({ ...v, place: e.target.value })} /></div>}
        <Field label="Note for your team (optional)" htmlFor="mn"><textarea id="mn" rows={2} maxLength={1000} className="input" value={v.note} onChange={(e) => setV({ ...v, note: e.target.value })} /></Field>
        {a.email ? <label className="flex items-center gap-2.5 font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={v.tell} onChange={(e) => setV({ ...v, tell: e.target.checked })} />Email {a.email}</label> : <p className="text-sm text-slate">There is no email address, so tell them by phone.</p>}
        {v.tell && <Field label="Email" htmlFor="mm" hint={v.stage === "INTERVIEW" ? "The day, time and place are added." : undefined}><textarea id="mm" rows={5} maxLength={4000} className="input" value={said} onChange={(e) => setMessage(e.target.value)} /></Field>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
