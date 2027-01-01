import { useState } from "react";
import { useCan } from "../../../components/kit";
import { Alert, Button, Dialog, Field, Input } from "../../../components/ui";
import { ApiError, errorMessage } from "../../../lib/api";
import { query, useH, useHospitalTime, useSave, Combobox } from "../kit";
import { DayAndTime, type Day, type Slot, type Times } from "./DayAndTime";
import { PatientPicker, type Person } from "./shared";

export interface Doctor {
  id: number; employeeId: number; displayName: string; designation: string | null; bio: string | null; specialtyId: number; specialtyName: string; publicBooking: boolean; slotMinutes: number; maxPerDay: number; followRoster: boolean; employeeStatus: string;
  sessions: { weekday: number; startTime: string; endTime: string; breakStart: string | null; breakEnd: string | null; maxPatients: number | null }[]; day: { date: string; capacity: number; booked: number; free: Slot[]; closed: string | null };
}
export interface Appointment {
  id: number; bookingRef: string; patientId: number | null; patientNo: string | null; patientName: string | null; fullName: string; phone: string; email: string | null; dateOfBirth: string | null; sex: string | null; claimedMrn: string | null; returningPatient: boolean; complaint: string | null; doctorId: number; doctorName: string; specialtyName: string; typeId: number; typeName: string;
  appointmentDate: string; startsAt: string; endsAt: string; status: string; source: "PUBLIC" | "STAFF"; urgent: boolean; exceptionReason: string | null; exceptionByName: string | null; statusReason: string | null; encounterId: number | null; link: string; movedToId: number | null;
  history?: { action: string; fromStatus: string | null; toStatus: string | null; note: string | null; userName: string; createdAt: string }[];
}
export interface Setup { specialties: { id: number; name: string; description: string | null; departmentId: number | null; status: string }[]; types: { id: number; name: string; encounterKind: string; publicBooking: boolean; status: string }[]; staff: { id: number; fullName: string; jobTitle: string | null }[] }

export const useDoctors = (date?: string) => useH<Doctor[]>(`/appointments/doctors${query({ date })}`);
export const useSetup = () => useH<Setup>("/appointments/setup");

/** Books, or moves an appointment that exists. Beyond the daily limit only with permission and a reason. */
export function BookDialog({ move, patient, doctorId, onClose, onDone, title }: { move?: Appointment; patient?: Person; doctorId?: number; onClose: () => void; onDone?: (a: Appointment) => void; title?: string }) {
  const can = useCan();
  const { today } = useHospitalTime();
  const doctors = useDoctors(), setup = useSetup();
  const [doctor, setDoctor] = useState(String(move?.doctorId ?? doctorId ?? ""));
  const [from, setFrom] = useState(today);
  const [slot, setSlot] = useState<Slot | null>(null);
  const [day, setDay] = useState<Day | null>(null);
  const [beyond, setBeyond] = useState("");
  const [why, setWhy] = useState("");
  const [pid, setPid] = useState(patient ? String(patient.id) : "");
  const [f, setF] = useState({ fullName: "", phone: "", email: "", complaint: "", reason: "", typeId: "", urgent: false });
  const times = useH<Times>(doctor ? `/appointments/doctors/${doctor}/times${query({ from })}` : null, { keep: true });
  const types = (setup.data?.types ?? []).filter((t) => t.status === "ACTIVE");
  const type = f.typeId || String(types[0]?.id ?? "");
  const exception = !slot && !!beyond && !!day;
  const startsAt = slot?.startsAt ?? (exception ? beyond : null);
  const save = useSave<void, Appointment>(() => move ? { path: `/appointments/${move.id}/move`, body: { startsAt, doctorId: Number(doctor), reason: f.reason || null, exceptionReason: exception ? why : null } }
    : { path: "/appointments", body: { patientId: pid ? Number(pid) : null, fullName: pid ? null : f.fullName, phone: pid ? null : f.phone, email: f.email || null, doctorId: Number(doctor), typeId: Number(type), startsAt, complaint: f.complaint || null, urgent: f.urgent, exceptionReason: exception ? why : null } }, { say: move ? "Appointment moved" : "Appointment booked", quiet: true, then: (a) => { onDone?.(a); onClose(); } });
  const ready = !!startsAt && !!doctor && (!exception || why.trim().length >= 5) && (move ? true : !!type && (!!pid || (f.fullName.trim() && f.phone.trim())));
  return (
    <Dialog open onClose={onClose} size="lg" title={title ?? (move ? `Move ${move.fullName}'s appointment` : "Book an appointment")} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!ready} onClick={() => save.mutate()}>{move ? "Move" : "Book"}{slot && ` for ${slot.label}`}</Button></>}>
      <div className="flex flex-col gap-5">
        {!move && !patient && <div><p className="label">Patient</p><PatientPicker value={pid} onChange={(id) => setPid(id)} />{!pid && <div className="mt-3 grid gap-3 sm:grid-cols-2"><Input label="Or a new caller's name" value={f.fullName} onChange={(e) => setF({ ...f, fullName: e.target.value })} /><Input label="Phone" type="tel" value={f.phone} onChange={(e) => setF({ ...f, phone: e.target.value })} /></div>}</div>}
        <div className="grid gap-4 sm:grid-cols-2">
          <div><p className="label">Doctor</p><Combobox wide label="Doctor" all="Choose a doctor" value={doctor} options={(doctors.data ?? []).filter((d) => d.employeeStatus === "ACTIVE").map((d) => ({ id: d.id, label: d.displayName, note: d.specialtyName }))} onChange={(v) => { setDoctor(v); setSlot(null); }} /></div>
          {!move && <div><label className="label" htmlFor="bk-type">Kind</label><select id="bk-type" className="input" value={type} onChange={(e) => setF({ ...f, typeId: e.target.value })}>{types.map((t) => <option key={t.id} value={t.id}>{t.name}</option>)}</select></div>}
        </div>
        {doctor && <DayAndTime times={times.data} loading={times.isLoading} from={from} onFrom={setFrom} today={today} value={slot} onChange={(s, d) => { setSlot(s); setDay(d); setBeyond(""); }} />}
        {day?.full && can("appointments.exceptions") && (
          <div className="grid gap-3 rounded-xl bg-gold-50 p-4 sm:grid-cols-2">
            <Input label="Book beyond the limit, at" type="time" onChange={(e) => setBeyond(e.target.value ? new Date(`${day.date}T${e.target.value}:00`).toISOString() : "")} />
            <Input label="Reason" value={why} hint="Kept with your name and the time." onChange={(e) => setWhy(e.target.value)} />
          </div>
        )}
        {!move ? <><Field label="What is the problem? (optional)" htmlFor="bk-c"><textarea id="bk-c" rows={2} maxLength={500} className="input" value={f.complaint} onChange={(e) => setF({ ...f, complaint: e.target.value })} /></Field>
          <label className="flex items-center gap-2.5 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={f.urgent} onChange={(e) => setF({ ...f, urgent: e.target.checked })} />Urgent</label></>
          : <Input label="Reason (optional)" value={f.reason} hint="The patient is told the new time." onChange={(e) => setF({ ...f, reason: e.target.value })} />}
        {save.error && <Alert tone="error">{save.error instanceof ApiError && save.error.code === "DAY_FULL" ? save.error.message : errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
