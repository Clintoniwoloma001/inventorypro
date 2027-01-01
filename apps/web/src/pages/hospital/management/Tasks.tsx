import clsx from "clsx";
import { Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, dateTime } from "../../../lib/format";
import { departmentOptions, Facts, FormDialog, Pick, query, useDepartments, useH, useHospitalTime, useSave, valuesFrom, type F } from "../kit";
import { usePeople } from "../clinical/shared";

interface Task { id: number; title: string; details: string | null; priority: string; assigneeId: number | null; assigneeName: string | null; departmentId: number | null; departmentName: string | null; dueOn: string | null; status: string; createdByName: string; createdAt: string; doneAt: string | null; notes: number; history?: { body: string; system: boolean; byName: string; createdAt: string }[] }
const PRIORITY: [string, string][] = [["LOW", "Low"], ["NORMAL", "Normal"], ["HIGH", "High"], ["URGENT", "Urgent"]];
const STATES: [string, string][] = [["TO_DO", "To do"], ["DOING", "Being done"], ["DONE", "Done"], ["CANCELLED", "Cancelled"]];
const word = (l: [string, string][], v: string) => l.find(([k]) => k === v)?.[1] ?? v;

export function Tasks() {
  const can = useCan();
  const { today } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const view = params.get("view") ?? "MINE";
  const [status, setStatus] = useState("OPEN"), [department, setDepartment] = useState("");
  const q = useH<Task[]>(`/tasks${query({ view, status, departmentId: department })}`, { keep: true });
  const departments = useDepartments();
  const [form, setForm] = useState(false);
  const move = useSave<[Task, string]>(([t, s]) => ({ path: `/tasks/${t.id}/status`, body: { status: s } }), { say: (_, [, s]) => `Marked ${word(STATES, s).toLowerCase()}` });
  return (
    <>
      <PageHeader title="Tasks" actions={<Button onClick={() => setForm(true)}><Plus className="size-4" aria-hidden />New task</Button>} />
      <Tabs value={view} onChange={(v) => setParams({ view: v })} tabs={[{ value: "MINE", label: "For me" }, { value: "GIVEN", label: "I gave out" }, { value: "ALL", label: "Everybody's", hidden: !can("tasks.manage") }]} />
      <Card>
        <div className="mb-4 flex flex-wrap gap-2"><Pick label="Status" value={status} onChange={setStatus} options={[["OPEN", "Not finished"], ...STATES]} all="Any status" />{view === "ALL" && <Pick label="Department" value={department} onChange={setDepartment} all="All departments" options={departmentOptions(departments.data)} />}</div>
        {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !q.data?.length ? <Empty title="No tasks here" /> : (
          <ul className="divide-y divide-line">
            {q.data.map((t) => {
              const open = ["TO_DO", "DOING"].includes(t.status), late = open && !!t.dueOn && t.dueOn < today;
              return (
                <li key={t.id} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3 first:pt-0">
                  <span className="min-w-56 flex-1"><button className={clsx("text-left font-semibold text-navy hover:underline", !open && "line-through opacity-70")} onClick={() => setParams({ view, task: String(t.id) })}>{t.title}</button>{["HIGH", "URGENT"].includes(t.priority) && <span className="ml-2"><Badge tone={t.priority === "URGENT" ? "red" : "gold"}>{word(PRIORITY, t.priority)}</Badge></span>}<span className="block text-xs text-slate">{[t.assigneeName ?? t.departmentName ?? "Nobody yet", `from ${t.createdByName}`, t.notes > 0 && `${t.notes} note${t.notes > 1 ? "s" : ""}`].filter(Boolean).join(" · ")}</span></span>
                  {t.dueOn && <span className={clsx("num text-sm", late ? "font-semibold text-danger" : "text-slate")}>{late ? "Was due " : "Due "}{date(t.dueOn)}</span>}
                  {open ? <span className="flex gap-2">{t.status === "TO_DO" && <Button size="sm" variant="secondary" onClick={() => move.mutate([t, "DOING"])}>Start</Button>}<Button size="sm" onClick={() => move.mutate([t, "DONE"])}>Done</Button></span> : <Badge tone={t.status === "DONE" ? "green" : "slate"}>{word(STATES, t.status)}</Badge>}
                </li>
              );
            })}
          </ul>
        )}
      </Card>
      {form && <TaskForm onClose={() => setForm(false)} />}
      {params.get("task") && <View id={Number(params.get("task"))} onClose={() => setParams({ view })} />}
    </>
  );
}

function TaskForm({ task, onClose }: { task?: Task; onClose: () => void }) {
  const people = usePeople(), departments = useDepartments();
  const fields: F[] = [{ name: "title", label: "What is to be done?", required: true, wide: true }, { name: "assigneeId", label: "Who does it", type: "select", options: (people.data ?? []).map((p) => [p.id, p.fullName]), hint: "Or leave it to a whole department." }, { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) }, { name: "dueOn", label: "By", type: "date" }, { name: "priority", label: "How urgent", type: "select", required: true, options: PRIORITY }, { name: "details", label: "Details", type: "textarea", wide: true }];
  return <FormDialog title={task ? "Change task" : "New task"} fields={fields} initial={valuesFrom(fields, task, { priority: "NORMAL" })} submit={task ? "Save" : "Give task"} say={task ? "Saved" : "Task given"} send={() => ({ method: task ? "PUT" : "POST", path: task ? `/tasks/${task.id}` : "/tasks" })} onClose={onClose} />;
}

function View({ id, onClose }: { id: number; onClose: () => void }) {
  const q = useH<Task>(`/tasks/${id}`), t = q.data;
  const [text, setText] = useState(""), [editing, setEditing] = useState(false);
  const say = useSave<void>(() => ({ path: `/tasks/${id}/notes`, body: { body: text.trim() } }), { then: () => setText("") });
  const move = useSave<string>((status) => ({ path: `/tasks/${id}/status`, body: { status } }), { say: (_, s) => `Marked ${word(STATES, s).toLowerCase()}` });
  return (
    <Dialog open onClose={onClose} size="lg" title={t?.title ?? "Task"} footer={t && <><Button variant="secondary" onClick={() => setEditing(true)}>Change</Button>{t.status === "DONE" || t.status === "CANCELLED" ? <Button onClick={() => move.mutate("TO_DO")}>Open again</Button> : <><Button variant="secondary" onClick={() => move.mutate("CANCELLED")}>Cancel task</Button><Button loading={move.isPending} onClick={() => move.mutate("DONE")}>Done</Button></>}</>}>
      {!t ? q.isLoading ? <Spinner /> : <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          {t.details && <p className="whitespace-pre-wrap text-sm">{t.details}</p>}
          <Facts items={[["Who does it", t.assigneeName ?? t.departmentName], ["From", t.createdByName], ["By", t.dueOn && date(t.dueOn)], ["How urgent", word(PRIORITY, t.priority)], ["Status", word(STATES, t.status)]]} />
          <ul className="flex flex-col gap-2 text-sm">{t.history?.map((h, i) => <li key={i} className={clsx(h.system ? "text-slate" : "rounded-xl bg-cloud px-3 py-2")}><span className={clsx(!h.system && "block whitespace-pre-wrap text-navy")}>{h.body}</span>{h.system ? ", " : ""}<span className="text-xs text-slate">{h.byName}, {dateTime(h.createdAt)}</span></li>)}</ul>
          <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); if (text.trim()) say.mutate(); }}><input className="input flex-1" aria-label="Add a note" placeholder="Add a note" maxLength={2000} value={text} onChange={(e) => setText(e.target.value)} /><Button type="submit" variant="secondary" loading={say.isPending}>Add</Button></form>
        </div>
      )}
      {editing && t && <TaskForm task={t} onClose={() => setEditing(false)} />}
    </Dialog>
  );
}
