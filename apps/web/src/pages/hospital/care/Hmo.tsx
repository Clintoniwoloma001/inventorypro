import { Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { SearchBox, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, money } from "../../../lib/format";
import { Facts, FormDialog, List, Pick, query, ReasonDialog, Status, useH, useHospitalTime, useSave, valuesFrom, type F } from "../kit";
import { PatientPicker } from "../clinical/shared";
import { useAccountField } from "../management/money";

export interface Hmo { id: number; name: string; code: string | null; phone: string | null; email: string | null; payDays: number; status: string; patients: number; prices: number; owed: number; overdue: number }
export interface PriceLine { serviceId: number | null; productId: number | null; kind: string; name: string; usual: number | null; price: number | null; covered: boolean | null; needsAuthorisation: boolean | null }
export interface Cover { id: number; patientId: number; hmoId: number; hmoName: string; patientName: string; patientNo: string; memberNo: string; planName: string | null; validUntil: string | null; status: string; inForce: boolean }
interface Claim { id: number; claimNo: string; hmoId: number; hmoName: string; fromDate: string; toDate: string; total: number; settled: number; refused: number; outstanding: number; status: string; sentOn: string | null; dueOn: string | null; overdue: boolean; bills: number }
interface ClaimView extends Omit<Claim, "bills"> { bills: { billId: number; amount: number; paid: number; refusedReason: string | null; billNo: string; billedOn: string; patientName: string; patientNo: string; memberNo: string | null; authorisation: string | null; balance: number; items: string; active?: boolean }[] }

export const useHmos = (on = true) => useH<Hmo[]>(on ? "/hmo" : null);

export function HmoPage() {
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "list";
  return (
    <>
      <PageHeader title="HMOs" description="Agreed prices, who is covered, and the claims you send." />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "list", label: "HMOs and prices" }, { value: "covers", label: "Patients covered" }, { value: "claims", label: "Claims" }]} />
      {tab === "list" ? <Hmos /> : tab === "covers" ? <Covers /> : <Claims />}
    </>
  );
}

function Hmos() {
  const can = useCan();
  const q = useHmos();
  const [edit, setEdit] = useState<Hmo | "new" | null>(null), [prices, setPrices] = useState<Hmo | null>(null);
  const fields: F[] = [{ name: "name", label: "Name", required: true }, { name: "code", label: "Your number with them" }, { name: "phone", label: "Phone", type: "tel" }, { name: "email", label: "Email for claims", type: "email" }, { name: "payDays", label: "Days they have to pay", type: "number", min: 0, max: 365 }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "We accept it"], ["INACTIVE", "Stopped"]] }];
  return (
    <Card title="HMOs" actions={can("hmo.manage") && <Button size="sm" onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add HMO</Button>}>
      <List q={q} rows={q.data} empty="No HMOs yet" onOpen={setPrices} cols={[{ head: "HMO", main: true, cell: (h) => <>{h.name} {h.status !== "ACTIVE" && <Badge>Stopped</Badge>}<span className="block text-xs font-normal text-slate">{h.prices} prices agreed</span></> }, { head: "Patients", right: true, cell: (h) => h.patients }, { head: "Owes you", right: true, cell: (h) => money(h.owed) }, { head: "Past its date", right: true, cell: (h) => <span className={Number(h.overdue) > 0 ? "font-semibold text-danger" : ""}>{money(h.overdue)}</span> }]} actions={(h) => <span className="inline-flex gap-2"><Button size="sm" variant="secondary" onClick={() => setPrices(h)}>Prices</Button>{can("hmo.manage") && <Button size="sm" variant="ghost" onClick={() => setEdit(h)}>Edit</Button>}</span>} />
      {edit && <FormDialog title={edit === "new" ? "Add an HMO" : `Edit ${edit.name}`} fields={fields} initial={valuesFrom(fields, edit === "new" ? null : edit, { status: "ACTIVE", payDays: "30" })} say="Saved" send={() => ({ method: edit === "new" ? "POST" : "PUT", path: `/hmo${edit === "new" ? "" : `/${edit.id}`}` })} onClose={() => setEdit(null)} />}
      {prices && <Prices hmo={prices} onClose={() => setPrices(null)} />}
    </Card>
  );
}

const keyOf = (l: PriceLine) => (l.serviceId ? `s${l.serviceId}` : `p${l.productId}`);

function Prices({ hmo, onClose }: { hmo: Hmo; onClose: () => void }) {
  const can = useCan(), edit = can("hmo.manage");
  const [q, setQ] = useState(""), [changed, setChanged] = useState<Record<string, PriceLine>>({});
  const list = useH<{ lines: PriceLine[] }>(`/hmo/${hmo.id}/prices${query({ q: useDebounced(q, 250) })}`, { keep: true });
  const set = (l: PriceLine, p: Partial<PriceLine>) => setChanged({ ...changed, [keyOf(l)]: { ...l, ...changed[keyOf(l)], ...p } });
  const save = useSave<void>(() => ({ method: "PUT", path: `/hmo/${hmo.id}/prices`, body: { lines: Object.values(changed).map((l) => ({ serviceId: l.serviceId, productId: l.productId, price: l.price, covered: l.covered !== false, needsAuthorisation: !!l.needsAuthorisation })) } }), { say: "Prices saved", then: () => setChanged({}) });
  const n = Object.keys(changed).length;
  return (
    <Dialog open onClose={onClose} size="xl" title={`Prices agreed with ${hmo.name}`} footer={edit && <><Button variant="secondary" onClick={onClose}>Close</Button><Button disabled={!n} loading={save.isPending} onClick={() => save.mutate()}>{n ? `Save ${n} change${n > 1 ? "s" : ""}` : "Save"}</Button></>}>
      <p className="mb-3 text-sm text-slate">Where no price is agreed, your usual price is used. Take the tick off for what they do not pay for.</p>
      <div className="mb-3"><SearchBox value={q} onChange={setQ} placeholder="Service, test or item" /></div>
      <List q={list} rows={list.data?.lines} keyOf={keyOf} empty="Nothing matches" cols={[{ head: "Service or item", main: true, cell: (l) => l.name }, { head: "Usual price", right: true, cell: (l) => (l.usual === null ? "—" : money(l.usual)) },
        { head: "Agreed price", right: true, cell: (l) => { const v = changed[keyOf(l)] ?? l; return edit ? <input className="input w-32 py-1.5 text-right" type="number" min={0} aria-label={`Agreed price of ${l.name}`} value={v.price ?? ""} onChange={(e) => set(l, { price: e.target.value === "" ? null : Number(e.target.value) })} /> : v.price === null ? "—" : money(v.price); } },
        { head: "They pay for it", cell: (l) => <input type="checkbox" aria-label={`${l.name} is covered`} disabled={!edit} checked={(changed[keyOf(l)] ?? l).covered !== false} onChange={(e) => set(l, { covered: e.target.checked })} /> }, { head: "Needs a code first", cell: (l) => <input type="checkbox" aria-label={`${l.name} needs authorisation`} disabled={!edit} checked={!!(changed[keyOf(l)] ?? l).needsAuthorisation} onChange={(e) => set(l, { needsAuthorisation: e.target.checked })} /> }]} />
    </Dialog>
  );
}

function Covers() {
  const can = useCan();
  const hmos = useHmos();
  const [hmo, setHmo] = useState("");
  const q = useH<Cover[]>(`/hmo/covers${query({ hmoId: hmo })}`, { keep: true });
  const [edit, setEdit] = useState<Cover | "new" | null>(null);
  return (
    <Card title="Patients covered" actions={can("hmo.manage", "hospital.patients.manage") && <Button size="sm" onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add a patient</Button>}>
      <div className="mb-4"><Pick label="HMO" value={hmo} onChange={setHmo} all="Every HMO" options={(hmos.data ?? []).map((h) => [h.id, h.name])} /></div>
      <List q={q} rows={q.data} empty="No patients here" onOpen={can("hmo.manage", "hospital.patients.manage") ? setEdit : undefined} cols={[{ head: "Patient", main: true, cell: (c) => <>{c.patientName}<span className="num block text-xs font-normal text-slate">{c.patientNo}</span></> }, { head: "HMO", cell: (c) => c.hmoName }, { head: "Member number", cell: (c) => c.memberNo }, { head: "Plan", cell: (c) => c.planName ?? "—" }, { head: "Until", cell: (c) => (c.validUntil ? date(c.validUntil) : "—") }, { head: "Cover", cell: (c) => (c.inForce ? <Badge tone="green">In force</Badge> : <Badge tone="red">Not in force</Badge>) }]} />
      {edit && <CoverForm cover={edit === "new" ? undefined : edit} onClose={() => setEdit(null)} />}
    </Card>
  );
}

export function CoverForm({ cover, patient, onClose }: { cover?: Cover; patient?: { id: number; fullName: string }; onClose: () => void }) {
  const hmos = useHmos();
  const [who, setWho] = useState(String(cover?.patientId ?? patient?.id ?? ""));
  const fields: F[] = [{ name: "hmoId", label: "HMO", type: "select", required: true, options: (hmos.data ?? []).filter((h) => h.status === "ACTIVE" || h.id === cover?.hmoId).map((h) => [h.id, h.name]) }, { name: "memberNo", label: "Member number", required: true }, { name: "planName", label: "Plan" }, { name: "validUntil", label: "Valid until", type: "date" }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Covered"], ["ENDED", "Ended"]] }];
  return <FormDialog title={cover || patient ? `Cover of ${cover?.patientName ?? patient!.fullName}` : "Cover of a patient"} fields={fields} initial={valuesFrom(fields, cover, { status: "ACTIVE" })} say="Cover saved" send={() => ({ method: "PUT", path: `/hmo/covers/${who}` })} onClose={onClose}>{!cover && !patient && <PatientPicker value={who} onChange={setWho} />}</FormDialog>;
}

function Claims() {
  const can = useCan();
  const { today } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const hmos = useHmos();
  const [f, setF] = useState({ hmoId: "", status: params.get("status") ?? "" });
  const q = useH<Claim[]>(`/hmo/claims${query(f)}`, { keep: true });
  const [adding, setAdding] = useState(false);
  const fields: F[] = [{ name: "hmoId", label: "HMO", type: "select", required: true, options: (hmos.data ?? []).map((h) => [h.id, h.name]), wide: true }, { name: "from", label: "Bills from", type: "date", required: true }, { name: "to", label: "To", type: "date", required: true, max: today }];
  return (
    <Card title="Claims" actions={can("hmo.manage") && <Button size="sm" onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Make a claim</Button>}>
      <div className="mb-4 flex flex-wrap gap-2"><Pick label="HMO" value={f.hmoId} onChange={(hmoId) => setF({ ...f, hmoId })} all="Every HMO" options={(hmos.data ?? []).map((h) => [h.id, h.name])} /><Pick label="Status" value={f.status} onChange={(status) => setF({ ...f, status })} all="Any status" options={[["DRAFT", "Not sent"], ["SENT", "Sent, not settled"], ["SETTLED", "Settled"], ["CANCELLED", "Cancelled"]]} /></div>
      <List q={q} rows={q.data} empty="No claims" onOpen={(c) => setParams({ tab: "claims", claim: String(c.id) })} cols={[{ head: "Claim", main: true, cell: (c) => <>{c.hmoName}<span className="block text-xs font-normal text-slate">{c.claimNo} · {date(c.fromDate)} to {date(c.toDate)} · {c.bills} bills</span></> }, { head: "Claimed", right: true, cell: (c) => money(c.total) }, { head: "Paid", right: true, cell: (c) => money(c.settled) }, { head: "Refused", right: true, cell: (c) => money(c.refused) }, { head: "Left", right: true, cell: (c) => money(c.outstanding) }, { head: "Status", cell: (c) => <ClaimStatus c={c} /> }]} />
      {adding && <FormDialog title="Make a claim" intro="Gathers every bill this HMO still owes for those days that is not on another claim." fields={fields} initial={{ hmoId: "", from: `${today.slice(0, 7)}-01`, to: today }} submit="Make claim" say="Claim made" send={() => ({ path: "/hmo/claims" })} onClose={() => setAdding(false)} onDone={(r: { id: number }) => setParams({ tab: "claims", claim: String(r.id) })} />}
      {params.get("claim") && <ClaimDialog id={Number(params.get("claim"))} onClose={() => setParams({ tab: "claims" })} />}
    </Card>
  );
}

const ClaimStatus = ({ c }: { c: Pick<Claim, "status" | "overdue" | "dueOn"> }) => (c.overdue ? <Badge tone="red">Late, due {date(c.dueOn)}</Badge> : c.status === "DRAFT" ? <Badge tone="gold">Not sent</Badge> : c.status === "SENT" ? <Badge tone="navy">Sent</Badge> : c.status === "SETTLED" ? <Badge tone="green">Settled</Badge> : <Status value={c.status} />);

function ClaimDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { today } = useHospitalTime();
  const q = useH<ClaimView>(`/hmo/claims/${id}`), c = q.data;
  const [step, setStep] = useState<"send" | "settle" | "cancel" | null>(null);
  const csv = () => {
    const cell = (v: unknown) => `"${String(v ?? "").replace(/"/g, '""').replace(/^[=+\-@]/, "'$&")}"`;
    const text = [["Bill", "Date", "Patient", "Hospital number", "Member number", "Authorisation", "Services", "Amount"], ...c!.bills.map((b) => [b.billNo, b.billedOn, b.patientName, b.patientNo, b.memberNo, b.authorisation, b.items, b.amount])].map((r) => r.map(cell).join(",")).join("\r\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob(["\ufeff" + text], { type: "text/csv" }));
    a.download = `${c!.claimNo}.csv`;
    a.click();
  };
  return (
    <Dialog open onClose={onClose} size="xl" title={c ? `${c.claimNo}, ${c.hmoName}` : "Claim"} footer={c && <><Button variant="secondary" onClick={csv}>Download list</Button>{can("hmo.manage") && ["DRAFT", "SENT"].includes(c.status) && <Button variant="secondary" onClick={() => setStep("cancel")}>Cancel claim</Button>}{can("hmo.manage") && c.status === "DRAFT" && <Button onClick={() => setStep("send")}>Mark as sent</Button>}{can("hmo.manage") && c.status === "SENT" && <Button onClick={() => setStep("settle")}>Record their answer</Button>}</>}>
      {!c ? q.isLoading ? <Spinner /> : <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          <Facts items={[["Period", `${date(c.fromDate)} to ${date(c.toDate)}`], ["Status", <ClaimStatus key="s" c={c} />], ["Claimed", money(c.total)], ["Paid", money(c.settled)], ["Refused", money(c.refused)], ["Sent", c.sentOn && date(c.sentOn)], ["Due", c.dueOn && date(c.dueOn)]]} />
          <List rows={c.bills} keyOf={(b) => b.billId} empty="No bills" cols={[{ head: "Patient", main: true, cell: (b) => <>{b.patientName}<span className="block text-xs font-normal text-slate">{[b.patientNo, b.memberNo, b.authorisation && `code ${b.authorisation}`].filter(Boolean).join(" · ")}</span></> }, { head: "Bill", cell: (b) => <>{b.billNo}<span className="block text-xs text-slate">{date(b.billedOn)}</span></> }, { head: "For", cell: (b) => b.items }, { head: "Claimed", right: true, cell: (b) => money(b.amount) }, { head: "Paid", right: true, cell: (b) => <>{money(b.paid)}{b.refusedReason && <span className="block text-xs text-danger">{b.refusedReason}</span>}</> }]} />
        </div>
      )}
      {step === "send" && <FormDialog title="Mark this claim as sent" intro="Send the list to the HMO the way you agreed with them. This starts their days to pay." fields={[{ name: "on", label: "Sent on", type: "date", required: true, max: today }]} initial={{ on: today }} submit="Mark as sent" say="Claim sent" send={() => ({ path: `/hmo/claims/${id}/sent` })} onClose={() => setStep(null)} />}
      {step === "cancel" && <ReasonDialog title="Cancel this claim?" intro="Its bills can then go on another claim." submit="Cancel claim" danger path={`/hmo/claims/${id}/cancel`} say="Claim cancelled" onClose={() => setStep(null)} />}
      {step === "settle" && c && <Settle c={c} onClose={() => setStep(null)} />}
    </Dialog>
  );
}

/** What the HMO paid and refused, bill by bill. A refused part either falls to the patient or is given up. */
function Settle({ c, onClose }: { c: ClaimView; onClose: () => void }) {
  const open = c.bills.filter((b) => b.active !== false && Number(b.balance) > 0);
  const [v, setV] = useState(() => Object.fromEntries(open.map((b) => [b.billId, { on: true, paid: String(b.balance), why: "", patient: false }])));
  const [ref, setRef] = useState(""), [account, setAccount] = useState("");
  const accounts = useAccountField()[0]?.options ?? [];
  const set = (id: number, p: Partial<(typeof v)[number]>) => setV({ ...v, [id]: { ...v[id], ...p } });
  const rows = open.filter((b) => v[b.billId].on), paid = rows.reduce((a, b) => a + Number(v[b.billId].paid || 0), 0);
  const short = (b: (typeof open)[number]) => Number(v[b.billId].paid || 0) < Number(b.balance);
  const save = useSave<void>(() => ({ path: `/hmo/claims/${c.id}/settle`, body: { reference: ref || null, moneyAccountId: account ? Number(account) : null, bills: rows.map((b) => ({ billId: b.billId, paid: Number(v[b.billId].paid || 0), refusedReason: short(b) ? v[b.billId].why || null : null, patientPays: v[b.billId].patient })) } }), { say: "Answer recorded", quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} size="xl" title={`What ${c.hmoName} answered`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!rows.length} loading={save.isPending} onClick={() => save.mutate()}>Record {money(paid)} received</Button></>}>
      <div className="flex flex-col gap-4">
        <div className="flex flex-wrap gap-3"><input className="input w-auto flex-1" aria-label="Bank reference" placeholder="Bank reference" value={ref} onChange={(e) => setRef(e.target.value)} />{accounts.length > 0 && <Pick label="Into account" value={account} onChange={setAccount} all="Usual bank account" options={accounts} />}</div>
        <ul className="divide-y divide-line">{open.map((b) => { const x = v[b.billId]; return (
          <li key={b.billId} className="flex flex-wrap items-center gap-3 py-3 text-sm"><input type="checkbox" aria-label={`Answer for ${b.patientName}`} checked={x.on} onChange={(e) => set(b.billId, { on: e.target.checked })} /><span className="min-w-44 flex-1"><b className="text-navy">{b.patientName}</b><span className="block text-xs text-slate">{b.billNo}, {money(b.balance)} claimed</span></span>
            <input className="input w-32 py-1.5 text-right" type="number" min={0} max={Number(b.balance)} disabled={!x.on} aria-label={`Paid for ${b.patientName}`} value={x.paid} onChange={(e) => set(b.billId, { paid: e.target.value })} />
            {x.on && short(b) && <span className="flex w-full flex-wrap items-center gap-3 pl-7"><input className="input flex-1 py-1.5" aria-label="Why refused" placeholder="Why they refused the rest" value={x.why} onChange={(e) => set(b.billId, { why: e.target.value })} /><label className="flex items-center gap-2"><input type="checkbox" checked={x.patient} onChange={(e) => set(b.billId, { patient: e.target.checked })} />The patient pays the rest</label></span>}</li>
        ); })}</ul>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
