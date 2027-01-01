import { useState } from "react";
import { Badge, Button, Card, Dialog } from "../../../components/ui";
import { dateTime } from "../../../lib/format";
import { FormDialog, ReasonDialog, sentence, useH, useSave, type F } from "../kit";
import { Chips, PersonPicker } from "./shared";

interface Member { id: number; kind: string; employeeId: number; fullName: string; jobTitle: string | null; departmentName: string | null; reason: string | null; assignedByName: string; createdAt: string; endedAt: string | null; endedByName: string | null }
interface Team { current: Member[]; past: Member[]; visitDoctor: string | null; wardDoctor: string | null; mayAssign: boolean }

/** Who may open this patient's record, and who gave them the patient. */
export function CareTeam({ patientId, name }: { patientId: number; name: string }) {
  const q = useH<Team>(`/clinical/patients/${patientId}/team`);
  const [giving, setGiving] = useState(false), [ending, setEnding] = useState<Member | null>(null), [past, setPast] = useState(false);
  const t = q.data;
  if (!t) return null;
  const now = [t.visitDoctor && `${t.visitDoctor}, this visit`, t.wardDoctor && `${t.wardDoctor}, on the ward`].filter(Boolean);
  return (
    <Card title="Doctors and nurses" actions={t.mayAssign && <Button size="sm" variant="secondary" onClick={() => setGiving(true)}>Give to a doctor or nurse</Button>}>
      {now.length > 0 && <p className="mb-3 text-sm text-slate">Seeing them now: <b className="text-navy">{now.join("; ")}</b></p>}
      {t.current.length ? (
        <ul className="divide-y divide-line text-sm">
          {t.current.map((m) => (
            <li key={m.id} className="flex flex-wrap items-center gap-x-3 gap-y-1 py-2.5 first:pt-0">
              <span className="min-w-44 flex-1"><b className="text-navy">{m.fullName}</b> <Badge tone={m.kind === "DOCTOR" ? "navy" : "green"}>{sentence(m.kind)}</Badge><span className="block text-xs text-slate">Given by {m.assignedByName}, {dateTime(m.createdAt)}{m.reason && `: ${m.reason}`}</span></span>
              {t.mayAssign && <Button size="sm" variant="ghost" onClick={() => setEnding(m)}>Take off</Button>}
            </li>
          ))}
        </ul>
      ) : !now.length && <p className="text-sm text-slate">Nobody has been given this patient.</p>}
      {t.past.length > 0 && <button className="mt-3 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setPast(true)}>Earlier doctors and nurses ({t.past.length})</button>}
      {giving && <Give patientId={patientId} name={name} onClose={() => setGiving(false)} />}
      {ending && <ReasonDialog title={`Take ${ending.fullName} off this patient?`} intro="What they wrote stays on the record." submit="Take off" path={`/clinical/team/${ending.id}/end`} say="Taken off" onClose={() => setEnding(null)} />}
      <Dialog open={past} onClose={() => setPast(false)} title="Earlier doctors and nurses"><ul className="divide-y divide-line text-sm">{t.past.map((m) => <li key={m.id} className="py-2.5"><b className="text-navy">{m.fullName}</b><span className="block text-xs text-slate">{dateTime(m.createdAt)} to {dateTime(m.endedAt)}, given by {m.assignedByName}, ended by {m.endedByName}</span></li>)}</ul></Dialog>
    </Card>
  );
}

export function Give({ patientId, name, onClose }: { patientId: number; name: string; onClose: () => void }) {
  const [kind, setKind] = useState("DOCTOR"), [who, setWho] = useState(""), [instead, setInstead] = useState("NO"), [reason, setReason] = useState("");
  const save = useSave<void>(() => ({ path: `/clinical/patients/${patientId}/team`, body: { employeeId: Number(who), kind, instead: instead === "YES", reason: reason.trim() || null } }), { say: "Patient given", then: onClose });
  return (
    <Dialog open onClose={onClose} title={`Give ${name} to`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!who} loading={save.isPending} onClick={() => save.mutate()}>Give patient</Button></>}>
      <div className="flex flex-col gap-5">
        <Chips label="Kind" options={[["DOCTOR", "A doctor"], ["NURSE", "A nurse"]]} value={kind} onChange={(k) => { setKind(k ?? "DOCTOR"); setWho(""); }} />
        <PersonPicker key={kind} can={kind === "DOCTOR" ? "clinical.consult" : "clinical.nursing"} label={sentence(kind)} value={who} onChange={setWho} all={kind === "DOCTOR" ? "Choose a doctor" : "Choose a nurse"} />
        <Chips label="Others" options={[["NO", "Add to the others"], ["YES", `Instead of the present ${kind === "DOCTOR" ? "doctor" : "nurse"}`]]} value={instead} onChange={(v) => setInstead(v ?? "NO")} />
        <input className="input" aria-label="Reason" placeholder="Reason (optional)" maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
        <p className="text-sm text-slate">They will see the whole record, including what other doctors wrote. They can only change what they write themselves.</p>
      </div>
    </Dialog>
  );
}

/** An owner or administrator who also treats patients needs a staff record of their own. */
export function WorkHere({ departments, branches, onClose, onDone }: { departments: [number, string][]; branches: [number, string][]; onClose: () => void; onDone: () => void }) {
  const fields: F[] = [{ name: "jobTitle", label: "Job title", required: true, placeholder: "Medical director" }, { name: "departmentId", label: "Department", type: "select", options: departments }, ...(branches.length > 1 ? [{ name: "branchId", label: "Branch", type: "select", options: branches } satisfies F] : [])];
  return <FormDialog title="Work as a doctor here" intro="You get a staff record of your own, so that patients can be booked for you and given to you, and your notes carry your name." fields={fields} submit="Add me" say="You can now see patients" send={() => ({ path: "/staff/self" })} onClose={onClose} onDone={onDone} />;
}
