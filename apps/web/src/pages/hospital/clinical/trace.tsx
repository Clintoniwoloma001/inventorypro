import { ExpiryDate } from "../../../components/kit";
import { Dialog, Alert, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { Facts, Status, useH, useHospitalTime } from "../kit";
import { Trail, type EventRow } from "./shared";

interface Trace {
  medicineName: string; unitCode: string; quantity: number; status: string; orderNo: string; orderedAt: string; clinicianName: string; patientName: string; patientNo: string; dispensed: number; administered: number; wasted: number; returned: number; awaitingInspection: number; remaining: number; outstanding: number;
  supplied: { id: number; dispenseNo: string; createdAt: string; givenByName: string; receivedByName: string | null; fromWardStock: boolean; warehouseName: string; productName: string; batchNo: string | null; expiryDate: string | null; quantity: number; earlyRefill: boolean; earlyReason: string | null; movements: string | null }[];
  given: { id: number; outcome: string; quantity: number | null; dose: number | null; doseUnit: string; givenAt: string; nurseName: string; reason: string | null; response: string | null; adverseReaction: string | null; wardName: string | null; batches: string | null }[];
  losses: { id: number; lossNo: string; kind: string; quantity: number; reason: string; status: string; reportedByName: string; decidedByName: string | null; createdAt: string }[]; history: EventRow[];
}

/** One medicine from the doctor's order to the last tablet: who handled it, from which shelf and batch, and where the rest is. */
export function TraceDialog({ lineId, onClose }: { lineId: number; onClose: () => void }) {
  const { stamp } = useHospitalTime();
  const q = useH<Trace>(`/clinical/prescription-lines/${lineId}/trace`);
  const t = q.data, u = t?.unitCode ?? "", n = (v: number) => `${Number(v)} ${u}`;
  const part = (title: string, body: React.ReactNode) => <section><h3 className="mb-2 text-sm font-bold">{title}</h3>{body}</section>;
  return (
    <Dialog open onClose={onClose} size="xl" title={t ? `${t.medicineName}, ${t.patientName}` : "Medicine"}>
      {q.isLoading ? <Spinner /> : !t ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-6">
          <ol className="grid grid-cols-2 gap-px overflow-hidden rounded-xl bg-line ring-1 ring-line sm:grid-cols-4">
            {([["Prescribed", t.quantity], ["Left the store", Number(t.dispensed) - Number(t.returned)], ["Given to the patient", t.administered], ["Still on the ward", t.remaining]] as const).map(([l, v]) => <li key={l} className="bg-white p-3"><span className="block text-xs text-slate">{l}</span><b className="num text-lg text-navy">{n(v)}</b></li>)}
          </ol>
          <Facts items={[["Prescription", `${t.orderNo}, ${t.clinicianName}, ${stamp(t.orderedAt)}`], ["Status", <Status key="s" value={t.status} />], ["Not dispensed yet", Number(t.outstanding) > 0 && n(t.outstanding)], ["Returned to the shelf", Number(t.returned) > 0 && n(t.returned)], ["Lost or destroyed", Number(t.wasted) > 0 && n(t.wasted)], ["Waiting for inspection", Number(t.awaitingInspection) > 0 && n(t.awaitingInspection)]]} />
          {part("Taken from stock", t.supplied.length ? <ul className="flex flex-col gap-2 text-sm">{t.supplied.map((s) => <li key={s.id} className="rounded-xl bg-cloud px-3.5 py-2.5"><b className="text-navy">{n(s.quantity)} {s.productName}</b> from {s.warehouseName}{s.fromWardStock && " (ward stock)"}{s.batchNo && `, batch ${s.batchNo}`}{s.expiryDate && <>, <ExpiryDate on={s.expiryDate} prefix="expires" /></>}<span className="block text-xs text-slate">{s.dispenseNo} · by {s.givenByName}{s.receivedByName && `, collected by ${s.receivedByName}`} · {stamp(s.createdAt)}{s.movements && ` · stock movement ${s.movements}`}</span>{s.earlyRefill && <span className="block text-xs font-semibold text-danger">Before its date: {s.earlyReason}</span>}</li>)}</ul> : <p className="text-sm text-slate">Nothing dispensed yet. No stock has moved.</p>)}
          {part("Given", t.given.length ? <ul className="flex flex-col gap-2 text-sm">{t.given.map((g) => <li key={g.id} className="flex flex-wrap items-center gap-x-3 gap-y-1"><Status value={g.outcome} /><span className="num">{stamp(g.givenAt)}</span><span>{g.dose !== null && `${Number(g.dose)} ${g.doseUnit}, `}{g.nurseName}{g.wardName && `, ${g.wardName}`}{g.batches && `, batch ${g.batches}`}</span>{(g.reason || g.response || g.adverseReaction) && <span className="w-full text-slate">{[g.reason, g.response, g.adverseReaction && `Reaction: ${g.adverseReaction}`].filter(Boolean).join(". ")}</span>}</li>)}</ul> : <p className="text-sm text-slate">No dose recorded. Recording one does not take stock again.</p>)}
          {t.losses.length > 0 && part("Returned, wasted or damaged", <ul className="flex flex-col gap-2 text-sm">{t.losses.map((l) => <li key={l.id}><b className="text-navy">{n(l.quantity)}</b> <Status value={l.status} /> {l.reason}<span className="block text-xs text-slate">{l.lossNo} · {l.reportedByName}{l.decidedByName && `, checked by ${l.decidedByName}`} · {stamp(l.createdAt)}</span></li>)}</ul>)}
          {part("Every step", <Trail rows={t.history} />)}
        </div>
      )}
    </Dialog>
  );
}
