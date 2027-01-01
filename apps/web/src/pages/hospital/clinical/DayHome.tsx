import { useState } from "react";
import { Link } from "react-router-dom";
import { useFeature } from "../../../components/kit";
import { Alert, Button, Dialog, Field } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { useH, useSave } from "../kit";
import { Tile, Tiles } from "./FrontDesk";

interface Home {
  queue?: Record<"desk" | "vitals" | "doctor" | "tests" | "emergency", number>; appointments?: Record<"expected" | "arrived" | "missed" | "needTime", number>; doctor?: Record<"waiting" | "open" | "seen" | "inpatients" | "results" | "questions", number>; nurse?: Record<"patients" | "dueSoon" | "late" | "handovers", number>;
  pharmacy?: Record<"waiting" | "part" | "questions" | "unavailable" | "returns" | "expiring", number>; lab?: Record<"collect" | "working" | "verify" | "released", number>; services?: { waiting: number };
}

/** What waits for this person today, by what their role does. */
export function DayHome() {
  const clinical = useFeature("HOSPITAL_CLINICAL");
  const q = useH<Home>(clinical ? "/clinical/home" : null, { every: 30_000 });
  const h = q.data, t: React.ReactNode[] = [];
  if (!h) return null;
  const add = (k: string, label: string, value: number, to: string, note?: string, warn?: boolean) => t.push(<Tile key={k} label={label} value={Number(value)} to={to} note={note} warn={warn} />);
  if (h.doctor) {
    add("dw", "Patients waiting for you", h.doctor.waiting, "/hospital/clinical/queue?stage=DOCTOR", `${h.doctor.seen} seen today`);
    add("dr", "Results to read", h.doctor.results, "/hospital/clinical/results", undefined, Number(h.doctor.results) > 0);
    if (Number(h.doctor.questions)) add("dq", "Pharmacy questions", h.doctor.questions, "/hospital/clinical/results", undefined, true);
  }
  if (h.nurse) {
    add("nl", "Late doses", h.nurse.late, "/hospital/clinical/ward", `${h.nurse.dueSoon} due within the hour`, Number(h.nurse.late) > 0);
    add("np", "Patients on your ward", h.nurse.patients, "/hospital/clinical/ward?tab=patients");
    if (Number(h.nurse.handovers)) add("nh", "Handovers to accept", h.nurse.handovers, "/hospital/clinical/handover", undefined, true);
  }
  if (h.queue && !h.doctor) {
    add("qv", "For vitals", h.queue.vitals, "/hospital/clinical/queue?stage=VITALS");
    if (!h.nurse) add("qd", "For a doctor", h.queue.doctor, "/hospital/clinical/queue?stage=DOCTOR", Number(h.queue.emergency) ? `${h.queue.emergency} emergency` : undefined);
  }
  if (h.appointments && !h.nurse) {
    add("ap", "Still to arrive", h.appointments.expected, h.doctor ? "/hospital/appointments" : "/hospital/front-desk", `${h.appointments.arrived} came`);
    if (Number(h.appointments.needTime)) add("an", "Need a new time", h.appointments.needTime, "/hospital/appointments?view=NEEDS", undefined, true);
  }
  if (h.pharmacy) {
    add("pw", "Medicines to dispense", h.pharmacy.waiting, "/hospital/pharmacy", `${h.pharmacy.part} partly given`);
    add("pr", "Returns to inspect", h.pharmacy.returns, "/hospital/pharmacy?view=RETURNS");
    add("pe", "Batches near expiry", h.pharmacy.expiring, "/hospital/inventory");
  }
  if (h.lab) {
    add("lc", "To collect", h.lab.collect, "/hospital/lab?view=COLLECT");
    add("lw", "On the bench", h.lab.working, "/hospital/lab?view=WORK");
    add("lv", "To verify", h.lab.verify, "/hospital/lab?view=VERIFY", `${h.lab.released} released today`);
  }
  if (h.services) add("sv", "Scans and services", h.services.waiting, "/hospital/clinical/services");
  return t.length ? <Tiles>{t.slice(0, 6)}</Tiles> : null;
}

/** Shown when clocking out is refused. An emergency is never held back by software. */
export function ReportRequired({ error, onClose, retry }: { error: ApiError; onClose: () => void; retry: () => void }) {
  const [urgent, setUrgent] = useState(false);
  const [why, setWhy] = useState("");
  const owed = (error.details as { reports?: { warehouseId: number; storeName: string; reportDate: string }[] } | undefined)?.reports ?? [];
  const leave = useSave<void, unknown>(() => ({ path: "/accountability/emergency-exit", body: { reason: why } }), { quiet: true, then: () => { onClose(); retry(); } });
  return (
    <Dialog open onClose={onClose} title="END-OF-DAY REPORT REQUIRED" footer={urgent ? <><Button variant="secondary" onClick={() => setUrgent(false)}>Back</Button><Button variant="danger" disabled={why.trim().length < 5} loading={leave.isPending} onClick={() => leave.mutate()}>Leave now and clock out</Button></> : <><Button variant="ghost" className="mr-auto" onClick={() => setUrgent(true)}>I must leave in an emergency</Button><Link to="/hospital/accountability?tab=mine"><Button>Complete the report</Button></Link></>}>
      <div className="flex flex-col gap-4">
        <p>You have outstanding departmental accountability records. Please complete and submit your end-of-day report before clocking out.</p>
        <ul className="text-sm">{owed.map((r) => <li key={`${r.warehouseId}${r.reportDate}`}><b className="text-navy">{r.storeName}</b>, {date(r.reportDate)}</li>)}</ul>
        {urgent && <Field label="What is the emergency?" htmlFor="em" hint="The report is still owed by tomorrow, and a supervisor reviews this."><textarea id="em" rows={2} className="input" value={why} onChange={(e) => setWhy(e.target.value)} /></Field>}
        {leave.error && <Alert tone="error">{errorMessage(leave.error)}</Alert>}
      </div>
    </Dialog>
  );
}
