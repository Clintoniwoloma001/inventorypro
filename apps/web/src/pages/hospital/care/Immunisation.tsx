import { Plus, Syringe } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../../components/kit";
import { Badge, Button, Card, PageHeader } from "../../../components/ui";
import { date } from "../../../lib/format";
import { FormDialog, ItemPicker, List, Pick, ReasonDialog, useH, useHospitalTime, useStockOptions, valuesFrom, type F, type Stock } from "../kit";
import { PatientPicker, useMyStores, who } from "../clinical/shared";

interface Dose { id: number; vaccine: string; doseLabel: string; dueDays: number | null; lateDays: number; productId: number | null; productName: string | null; source: string | null; status: string }
interface Given { id: number; vaccine: string; doseLabel: string | null; givenOn: string; elsewhere: boolean; place: string | null; batchNo: string | null; bodySite: string | null; nextDueOn: string | null; givenByName: string; voidReason: string | null; notes: string | null }
interface Due { patientId: number; patientName: string; patientNo: string; phone: string | null; dateOfBirth: string | null; vaccine: string; doseLabel: string; dueOn: string; lateOn: string }
interface CardData { patient: { id: number; fullName: string; patientNo: string; dateOfBirth: string | null; sex: string | null }; given: Given[]; due: { scheduleId: number; productId: number | null; vaccine: string; doseLabel: string; dueOn: string | null; state: string }[] }

export function Immunisation() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? (can("immunisation.give") ? "card" : "schedule");
  const [name, setName] = useState<string | undefined>();
  const patient = params.get("patient") ?? "";
  return (
    <>
      <PageHeader title="Immunisation" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t, ...(patient ? { patient } : {}) })} tabs={[{ value: "card", label: "Patient's card", hidden: !can("immunisation.give") }, { value: "due", label: "Due soon", hidden: !can("immunisation.give") }, { value: "schedule", label: "Vaccines we give" }]} />
      {tab === "card" && <><Card><PatientPicker value={patient} name={name} onChange={(id, p) => { setName(p?.fullName); setParams(id ? { tab: "card", patient: id } : { tab: "card" }); }} /></Card>{patient && <div className="mt-6"><VaccineCard key={patient} id={Number(patient)} /></div>}</>}
      {tab === "due" && <DueList onOpen={(p) => { setName(undefined); setParams({ tab: "card", patient: String(p) }); }} />}
      {tab === "schedule" && <Schedule />}
    </>
  );
}

export function VaccineCard({ id }: { id: number }) {
  const q = useH<CardData>(`/immunisation/patients/${id}`);
  const [give, setGive] = useState<CardData["due"][number] | "other" | null>(null), [strike, setStrike] = useState<Given | null>(null);
  const d = q.data;
  return (
    <div className="grid items-start gap-6 lg:grid-cols-2">
      <Card title={d ? `Due for ${d.patient.fullName}` : "Due"} description={d && [d.patient.patientNo, who(d.patient)].filter(Boolean).join(" · ")} actions={<Button size="sm" variant="secondary" onClick={() => setGive("other")}><Plus className="size-4" aria-hidden />Another vaccine</Button>}>
        <List q={q} rows={d?.due} keyOf={(_, i) => i} empty={d && !d.patient.dateOfBirth ? "Add the date of birth to see what is due" : "Nothing is due"} cols={[{ head: "Vaccine", main: true, cell: (x) => <>{x.vaccine}<span className="block text-xs font-normal text-slate">{x.doseLabel}</span></> }, { head: "Due", cell: (x) => x.dueOn ? <>{date(x.dueOn)} {x.state === "LATE" ? <Badge tone="red">Late</Badge> : x.state !== "LATER" ? <Badge tone="gold">Now</Badge> : null}</> : "Any time" }]} actions={(x) => <Button size="sm" onClick={() => setGive(x)}><Syringe className="size-4" aria-hidden />Give</Button>} />
      </Card>
      <Card title="Given">
        <List q={q} rows={d?.given} empty="Nothing recorded" cols={[{ head: "Vaccine", main: true, cell: (x) => <span className={x.voidReason ? "line-through opacity-60" : ""}>{x.vaccine}{x.doseLabel && <span className="block text-xs font-normal text-slate">{x.doseLabel}</span>}</span> }, { head: "Given", cell: (x) => <>{date(x.givenOn)}<span className="block text-xs text-slate">{x.voidReason ? `Crossed out: ${x.voidReason}` : x.elsewhere ? `At ${x.place ?? "another clinic"}` : `${x.givenByName}${x.bodySite ? `, ${x.bodySite}` : ""}`}</span></> }, { head: "Batch", cell: (x) => x.batchNo ?? "—" }, { head: "Next", cell: (x) => (x.nextDueOn ? date(x.nextDueOn) : "—") }]} actions={(x) => !x.voidReason && <Button size="sm" variant="ghost" onClick={() => setStrike(x)}>Cross out</Button>} />
      </Card>
      {give && <GiveForm patientId={id} dose={give === "other" ? undefined : give} onClose={() => setGive(null)} />}
      {strike && <ReasonDialog title={`Cross out ${strike.vaccine}?`} intro="It stays on the record, crossed out. Stock is not put back." submit="Cross out" danger path={`/immunisation/${strike.id}/void`} say="Crossed out" onClose={() => setStrike(null)} />}
    </div>
  );
}

function GiveForm({ patientId, dose, onClose }: { patientId: number; dose?: CardData["due"][number]; onClose: () => void }) {
  const { today } = useHospitalTime();
  const stores = useMyStores();
  const [item, setItem] = useState<Stock | null>(null), [store, setStore] = useState("");
  const scheduleId = dose?.scheduleId ?? null, known = dose?.productId ?? null;
  const here = (v: Record<string, string | boolean>) => !v.elsewhere;
  const fields: F[] = [...(dose ? [] : [{ name: "vaccine", label: "Vaccine", required: true }, { name: "doseLabel", label: "Dose", placeholder: "First dose" }] satisfies F[]), { name: "givenOn", label: "Given on", type: "date", required: true, max: today }, { name: "elsewhere", label: "It was given somewhere else", type: "check" }, { name: "place", label: "Where", show: (v) => !!v.elsewhere }, { name: "batchNo", label: "Batch number" }, { name: "bodySite", label: "Where on the body", show: here, placeholder: "Left thigh" }, { name: "nextDueOn", label: "Next dose on", type: "date" }, { name: "notes", label: "Notes", wide: true }];
  return (
    <FormDialog title={dose ? `${dose.vaccine}, ${dose.doseLabel}` : "Record a vaccine"} fields={fields} initial={{ ...valuesFrom(fields, null), givenOn: today }} submit="Save" say="Saved on the card"
      send={(b) => { const from = !b.elsewhere && store; return { path: "/immunisation", body: { ...b, patientId, scheduleId, warehouseId: from ? Number(store) : null, productId: from ? (item?.id ?? known) : null } }; }} onClose={onClose}>
      <div className="rounded-xl bg-cloud p-4"><p className="mb-2 text-sm font-semibold text-navy">Take it from stock</p><div className="flex flex-col gap-2"><Pick label="Store" value={store} onChange={setStore} all="Do not take from stock" options={(stores.data ?? []).map((s) => [s.id, s.name])} />{store && !known && (item ? <p className="text-sm"><b>{item.name}</b> <button type="button" className="font-semibold text-emerald-600 underline" onClick={() => setItem(null)}>change</button></p> : <ItemPicker store={store} inStockOnly exclude={[]} onPick={setItem} placeholder="Find the vaccine in this store" />)}</div></div>
    </FormDialog>
  );
}

function DueList({ onOpen }: { onOpen: (patient: number) => void }) {
  const { today } = useHospitalTime();
  const [days, setDays] = useState("14");
  const q = useH<Due[]>(`/immunisation/due?days=${days}`, { keep: true });
  return <Card title="Due soon" description="Children and adults who have started their vaccines here."><div className="mb-4"><Pick label="Within" value={days} onChange={setDays} options={[["7", "Within 7 days"], ["14", "Within 14 days"], ["30", "Within 30 days"]]} /></div><List q={q} rows={q.data} keyOf={(_, i) => i} empty="Nobody is due" onOpen={(r) => onOpen(r.patientId)} cols={[{ head: "Patient", main: true, cell: (r) => <>{r.patientName}<span className="num block text-xs font-normal text-slate">{r.patientNo}</span></> }, { head: "Vaccine", cell: (r) => `${r.vaccine}, ${r.doseLabel}` }, { head: "Due", cell: (r) => <>{date(r.dueOn)} {r.lateOn < today && <Badge tone="red">Late</Badge>}</> }, { head: "Phone", cell: (r) => (r.phone ? <a className="text-emerald-600 underline" href={`tel:${r.phone}`} onClick={(e) => e.stopPropagation()}>{r.phone}</a> : "—") }]} /></Card>;
}

const age = (d: number | null) => (d === null ? "Any age" : d === 0 ? "At birth" : d < 98 ? `${Math.round(d / 7)} weeks` : d < 730 ? `${Math.round(d / 30.4)} months` : `${Math.round(d / 365.25)} years`);

function Schedule() {
  const can = useCan(), manage = can("immunisation.manage");
  const q = useH<Dose[]>(`/immunisation/schedule${manage ? "?all=true" : ""}`);
  const options = useStockOptions();
  const [edit, setEdit] = useState<Dose | "new" | null>(null), [item, setItem] = useState<{ id: number; name: string } | null>(null);
  const fields: F[] = [{ name: "vaccine", label: "Vaccine", required: true }, { name: "doseLabel", label: "Dose", required: true, placeholder: "First dose" }, { name: "dueDays", label: "Due at, days after birth", type: "number", min: 0, step: 1, hint: "6 weeks is 42. Leave it empty for adults." }, { name: "lateDays", label: "Late after, days", type: "number", min: 0, step: 1 }, { name: "source", label: "From which schedule", placeholder: "National schedule, 2026" }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "We give it"], ["INACTIVE", "Stopped"]] }];
  const open = (d: Dose | "new") => { setItem(d !== "new" && d.productId ? { id: d.productId, name: d.productName! } : null); setEdit(d); };
  return (
    <Card title="Vaccines we give" description="Enter them from the schedule your hospital follows. What is due for each child is worked out from this list." actions={manage && <Button size="sm" onClick={() => open("new")}><Plus className="size-4" aria-hidden />Add dose</Button>}>
      <List q={q} rows={q.data} empty="No vaccines entered yet" onOpen={manage ? open : undefined} cols={[{ head: "Vaccine", main: true, cell: (d) => d.vaccine }, { head: "Dose", cell: (d) => d.doseLabel }, { head: "Due", cell: (d) => age(d.dueDays) }, { head: "Stock item", cell: (d) => d.productName ?? "—" }, { head: "From", cell: (d) => d.source ?? "—" }, { head: "Status", cell: (d) => (d.status === "ACTIVE" ? <Badge tone="green">We give it</Badge> : <Badge>Stopped</Badge>) }]} />
      {edit && <FormDialog title={edit === "new" ? "Add a dose" : `Edit ${edit.vaccine}`} fields={fields} initial={valuesFrom(fields, edit === "new" ? null : edit, { status: "ACTIVE", lateDays: "28" })} say="Saved" send={(b) => ({ method: edit === "new" ? "POST" : "PUT", path: `/immunisation/schedule${edit === "new" ? "" : `/${edit.id}`}`, body: { ...b, productId: item?.id ?? null } })} onClose={() => setEdit(null)}>{options.data && <div><p className="label">Stock item</p>{item ? <p className="text-sm"><b>{item.name}</b> <button type="button" className="font-semibold text-emerald-600 underline" onClick={() => setItem(null)}>change</button></p> : <ItemPicker exclude={[]} onPick={setItem} />}</div>}</FormDialog>}
    </Card>
  );
}
