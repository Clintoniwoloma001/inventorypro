import { Activity, Stethoscope } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { NumInput, Tabs, useCan } from "../../../components/kit";
import { Alert, Button, Card, Dialog, PageHeader } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { query, useH, useSave } from "../kit";
import { Give } from "./CareTeam";
import { QueueList } from "./FrontDesk";
import { Chips, PersonPicker, TRIAGE_CHOICES, who, type QueueRow } from "./shared";

export function Queue() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const first = can("clinical.consult") ? "DOCTOR" : can("clinical.nursing") ? "VITALS" : "ALL";
  const stage = params.get("stage") ?? first;
  const [mine, setMine] = useState(can("clinical.consult"));
  const q = useH<QueueRow[]>(`/clinical/queue${query({ stage: stage === "ALL" ? "" : stage, mine: stage === "DOCTOR" && mine })}`, { every: 20_000, keep: true });
  const [taking, setTaking] = useState<QueueRow | null>(null);
  const [giving, setGiving] = useState<QueueRow | null>(null);
  return (
    <>
      <PageHeader title="Waiting patients" />
      <Tabs value={stage} onChange={(s) => setParams({ stage: s })} tabs={[{ value: "VITALS", label: "Vitals" }, { value: "DOCTOR", label: "Doctor" }, { value: "TESTS", label: "Results" }, { value: "ALL", label: "Everybody here" }]} />
      <Card actions={stage === "DOCTOR" && can("clinical.consult") && <label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={mine} onChange={(e) => setMine(e.target.checked)} />Mine and unassigned</label>} title={stage === "VITALS" ? "For vitals" : stage === "DOCTOR" ? "For the doctor" : stage === "TESTS" ? "Waiting for results" : "Everybody here"}>
        <QueueList rows={q.data} loading={q.isLoading} error={q.error} open={(r) => (
          <>
            {can("clinical.assign") && <Button size="sm" variant="ghost" onClick={() => setGiving(r)}>Give to</Button>}
            {can("clinical.nursing", "clinical.consult") && ["FRONT_DESK", "VITALS"].includes(r.stage) && <Button size="sm" variant={can("clinical.consult") ? "secondary" : "primary"} onClick={() => setTaking(r)}><Activity className="size-4" aria-hidden />Take vitals</Button>}
            {can("clinical.consult") && <Link to={`/hospital/clinical/visit/${r.id}`}><Button size="sm"><Stethoscope className="size-4" aria-hidden />{r.stage === "WITH_DOCTOR" ? "Continue" : "See patient"}</Button></Link>}
          </>
        )} />
      </Card>
      {giving && <Give patientId={giving.patientId} name={giving.patientName} onClose={() => setGiving(null)} />}
      {taking && <VitalsDialog patientId={taking.patientId} name={taking.patientName} note={[who(taking), taking.complaint].filter(Boolean).join(" · ")} visit={taking} onClose={() => setTaking(null)} />}
    </>
  );
}

interface Kind { code: string; label: string; unit: string | null; minValue: number | null; maxValue: number | null; refLow: number | null; refHigh: number | null; status: string }

/** Big number boxes, no typing of words. With a visit it also passes the patient on to the doctor. */
export function VitalsDialog({ patientId, name, note, visit, onClose }: { patientId: number; name: string; note?: string; visit?: QueueRow; onClose: () => void }) {
  const types = useH<Kind[]>("/clinical/observation-types");
  const [v, setV] = useState<Record<string, string>>({});
  const [triage, setTriage] = useState<string | null>(visit?.triage ?? null);
  const [doctor, setDoctor] = useState(visit?.clinicianId ? String(visit.clinicianId) : "");
  const [stay, setStay] = useState(false);
  const send = useSave<void>(() => ({ path: `/clinical/visits/${visit!.id}/send`, body: { stage: "DOCTOR", clinicianId: doctor ? Number(doctor) : null, triage } }), { say: `${name} sent to the doctor`, then: onClose });
  const save = useSave<void>(() => ({ path: "/clinical/vitals", body: { patientId, encounterId: visit?.id ?? null, readings: Object.entries(v).filter(([, x]) => x !== "").map(([code, x]) => ({ code, value: Number(x) })) } }), { say: visit ? undefined : "Vitals saved", quiet: true, then: () => (visit && !stay ? send.mutate() : onClose()) });
  const shown = (types.data ?? []).filter((t) => t.status === "ACTIVE" && t.code !== "BMI");
  const any = Object.values(v).some((x) => x !== "");
  const notTheirs = save.error instanceof ApiError && save.error.status === 403;
  return (
    <Dialog open onClose={onClose} size="lg" title={`Vitals, ${name}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button>{visit && <Button variant="secondary" disabled={!any} loading={save.isPending && stay} onClick={() => { setStay(true); save.mutate(); }}>Save only</Button>}<Button disabled={!any} loading={(save.isPending && !stay) || send.isPending} onClick={() => { setStay(false); save.mutate(); }}>{visit ? "Save and send to doctor" : "Save"}</Button></>}>
      <div className="flex flex-col gap-5">
        {note && <p className="text-sm text-slate">{note}</p>}
        <div className="grid grid-cols-2 gap-3 sm:grid-cols-3">
          {shown.map((t, i) => {
            const n = Number(v[t.code]), wrong = !!v[t.code] && ((t.minValue !== null && n < t.minValue) || (t.maxValue !== null && n > t.maxValue));
            return <label key={t.code} className="rounded-xl bg-cloud p-3"><span className="block text-sm font-semibold text-navy">{t.label}</span><span className="mt-1.5 flex items-center gap-2"><NumInput label={t.label} autoFocus={i === 0} className="!py-2.5 text-lg font-bold" value={v[t.code] ?? ""} onChange={(x) => setV({ ...v, [t.code]: x })} /><span className="text-xs text-slate">{t.unit}</span></span>{wrong && <span className="mt-1 block text-xs font-semibold text-danger">Check this number</span>}</label>;
          })}
        </div>
        {visit && <><div><p className="label">How urgent?</p><Chips label="Urgency" options={TRIAGE_CHOICES} value={triage} onChange={setTriage} /></div><div><p className="label">Doctor</p><PersonPicker can="clinical.consult" label="Doctor" value={doctor} onChange={setDoctor} all="Any free doctor" /></div></>}
        {(save.error || send.error) && <Alert tone="error" title={notTheirs ? "This patient is not in your care" : undefined}>{errorMessage(save.error ?? send.error)}</Alert>}
      </div>
    </Dialog>
  );
}
