import { Plus } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { SearchBox, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date, dateTime, money } from "../../../lib/format";
import { useUserSession } from "../../../lib/session";
import { departmentOptions, Facts, FormDialog, List, Pick, query, sentence, useDepartments, useH, useHospitalTime, valuesFrom, type F } from "../kit";
import { Tile, Tiles } from "../clinical/FrontDesk";
import { usePeople } from "../clinical/shared";
import { useAccountField } from "./money";

interface Asset {
  id: number; assetNo: string; name: string; category: string; branchId: number; branchName: string; departmentId: number | null; departmentName: string | null; location: string | null; custodianId: number | null; custodianName: string | null; serialNo: string | null; maker: string | null; supplierName: string | null;
  boughtOn: string; cost: number; residual: number; lifeMonths: number | null; depreciated: number; depreciatedTo: string | null; worth: number; serviceEveryDays: number | null; nextServiceOn: string | null; warrantyUntil: string | null; notes: string | null; status: string;
  events?: { kind: string; details: string | null; amount: number | null; byName: string; createdAt: string }[];
}
const CATEGORIES: [string, string][] = [["MEDICAL", "Medical equipment"], ["LABORATORY", "Laboratory"], ["FURNITURE", "Furniture"], ["COMPUTER", "Computers"], ["VEHICLE", "Vehicles"], ["BUILDING", "Building"], ["POWER", "Power and generators"], ["OTHER", "Other"]];
const STATES: [string, string][] = [["IN_USE", "In use"], ["STORED", "Stored"], ["REPAIR", "Being repaired"], ["DISPOSED", "Sold or thrown away"], ["LOST", "Lost"]];
const word = (l: [string, string][], v: string) => l.find(([k]) => k === v)?.[1] ?? sentence(v);

export function Assets() {
  const can = useCan();
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const [f, setF] = useState({ category: "", status: "", departmentId: "", serviceDue: params.get("due") === "1" }), [q, setQ] = useState("");
  const list = useH<{ assets: Asset[]; count: number; cost: number; worth: number; serviceDue: number; depreciatedTo: string | null }>(`/assets${query({ ...f, q: useDebounced(q, 250) })}`, { keep: true });
  const departments = useDepartments(), people = usePeople();
  const account = useAccountField("Paid from", (v) => v.how === "PAID");
  const [adding, setAdding] = useState(false), [wear, setWear] = useState(false);
  const d = list.data;
  const fields: F[] = [
    { name: "name", label: "What is it?", required: true, placeholder: "Ultrasound machine" }, { name: "category", label: "Kind", type: "select", required: true, options: CATEGORIES },
    ...(me!.branches.length > 1 ? [{ name: "branchId", label: "Branch", type: "select", required: true, options: me!.branches.map((b) => [b.id, b.name]) } satisfies F] : []),
    { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) }, { name: "location", label: "Room or place" }, { name: "custodianId", label: "Who looks after it", type: "select", options: (people.data ?? []).map((p) => [p.id, p.fullName]) },
    { name: "serialNo", label: "Serial number" }, { name: "maker", label: "Maker and model" }, { name: "supplierName", label: "Bought from" }, { name: "boughtOn", label: "Bought on", type: "date", required: true, max: today }, { name: "cost", label: "Cost", type: "number", min: 0, required: true },
    { name: "how", label: "In the accounts", type: "select", required: true, options: [["PAID", "We are paying for it now"], ["OWNED", "We already owned it, add it to the accounts"], ["RECORDED", "It is already in the accounts"]] }, ...account,
    { name: "lifeMonths", label: "Months it will last", type: "number", min: 1, hint: "Used to lower its value each month." }, { name: "residual", label: "Worth at the end", type: "number", min: 0 }, { name: "alreadyDepreciated", label: "Value already used up", type: "number", min: 0, show: (v) => v.how !== "PAID" },
    { name: "serviceEveryDays", label: "Service every, days", type: "number", min: 1 }, { name: "nextServiceOn", label: "Next service", type: "date" }, { name: "warrantyUntil", label: "Warranty until", type: "date" }, { name: "notes", label: "Notes", type: "textarea", wide: true },
  ];
  return (
    <>
      <PageHeader title="Assets" description="Equipment, furniture, vehicles and everything else the hospital owns." actions={can("assets.manage") && <><Button variant="secondary" onClick={() => setWear(true)}>Lower values for the month</Button><Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Add asset</Button></>} />
      {d && <Tiles><Tile label="Assets" value={d.count} /><Tile label="What they cost" value={money(d.cost)} /><Tile label="Worth now" value={money(d.worth)} note={d.depreciatedTo ? `to ${date(d.depreciatedTo)}` : undefined} /><Tile label="Service due in 14 days" value={d.serviceDue} warn={d.serviceDue > 0} /></Tiles>}
      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2"><SearchBox value={q} onChange={setQ} placeholder="Name, number or serial" /><Pick label="Kind" value={f.category} onChange={(category) => setF({ ...f, category })} all="Every kind" options={CATEGORIES} /><Pick label="Status" value={f.status} onChange={(status) => setF({ ...f, status })} all="Any status" options={STATES} /><Pick label="Department" value={f.departmentId} onChange={(departmentId) => setF({ ...f, departmentId })} all="All departments" options={departmentOptions(departments.data)} /><label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={f.serviceDue} onChange={(e) => setF({ ...f, serviceDue: e.target.checked })} />Service due</label></div>
        <List q={list} rows={d?.assets} empty="No assets match" onOpen={(a) => setParams({ id: String(a.id) })} cols={[
          { head: "Asset", main: true, cell: (a) => <>{a.name}<span className="block text-xs font-normal text-slate">{[a.assetNo, word(CATEGORIES, a.category), a.serialNo].filter(Boolean).join(" · ")}</span></> }, { head: "Where", cell: (a) => [a.departmentName, a.location].filter(Boolean).join(", ") || a.branchName }, { head: "Looked after by", cell: (a) => a.custodianName ?? "—" },
          { head: "Cost", right: true, cell: (a) => money(a.cost) }, { head: "Worth now", right: true, cell: (a) => money(a.worth) }, { head: "Next service", cell: (a) => (a.nextServiceOn ? <span className={a.nextServiceOn <= today ? "font-semibold text-danger" : ""}>{date(a.nextServiceOn)}</span> : "—") }, { head: "Status", cell: (a) => <Badge tone={a.status === "IN_USE" ? "green" : a.status === "REPAIR" ? "gold" : a.status === "LOST" ? "red" : "slate"}>{word(STATES, a.status)}</Badge> },
        ]} />
      </Card>
      {adding && <FormDialog size="xl" title="Add an asset" fields={fields} initial={{ ...valuesFrom(fields, null), branchId: String(me!.branches[0]?.id ?? ""), boughtOn: today, how: "OWNED" }} submit="Add asset" say="Asset added" send={(b) => ({ path: "/assets", body: { ...b, branchId: b.branchId ?? me!.branches[0].id } })} onClose={() => setAdding(false)} />}
      {wear && <FormDialog title="Lower values for the month" intro="Each asset with a lifetime loses one month of value, posted to the accounts. A month is only ever done once." fields={[{ name: "month", label: "Any day of the month", type: "date", required: true }]} initial={{ month: today }} submit="Post" say="Values brought up to date" send={() => ({ path: "/assets/depreciate" })} onClose={() => setWear(false)} />}
      {params.get("id") && <View id={Number(params.get("id"))} onClose={() => setParams({})} />}
    </>
  );
}

const EVENTS: Record<string, string> = { ADDED: "Added", MOVED: "Moved", SERVICED: "Serviced", SERVICE: "Serviced", STATUS: "Status changed", EDITED: "Details changed", DEPRECIATED: "Value lowered", DISPOSED: "Sold or thrown away", LOST: "Lost" };

function View({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { me } = useUserSession();
  const { today } = useHospitalTime();
  const q = useH<Asset>(`/assets/${id}`);
  const departments = useDepartments(), people = usePeople();
  const account = useAccountField("Money went into", (v) => Number(v.proceeds) > 0);
  const [step, setStep] = useState<"edit" | "move" | "service" | "status" | "dispose" | null>(null);
  const a = q.data, live = a && !["DISPOSED", "LOST"].includes(a.status), close = () => setStep(null);
  const edit: F[] = [{ name: "name", label: "What is it?", required: true }, { name: "category", label: "Kind", type: "select", required: true, options: CATEGORIES }, { name: "serialNo", label: "Serial number" }, { name: "maker", label: "Maker and model" }, { name: "supplierName", label: "Bought from" }, { name: "serviceEveryDays", label: "Service every, days", type: "number", min: 1 }, { name: "nextServiceOn", label: "Next service", type: "date" }, { name: "warrantyUntil", label: "Warranty until", type: "date" }, { name: "notes", label: "Notes", type: "textarea", wide: true }];
  const move: F[] = [{ name: "branchId", label: "Branch", type: "select", required: true, options: me!.branches.map((b) => [b.id, b.name]) }, { name: "departmentId", label: "Department", type: "select", options: departmentOptions(departments.data) }, { name: "location", label: "Room or place" }, { name: "custodianId", label: "Who looks after it", type: "select", options: (people.data ?? []).map((p) => [p.id, p.fullName]) }, { name: "reason", label: "Why", wide: true }];
  const service: F[] = [{ name: "on", label: "Date", type: "date", required: true, max: today }, { name: "nextServiceOn", label: "Next service", type: "date" }, { name: "cost", label: "Cost", type: "number", min: 0, hint: "Kept with the asset. Pay it through Expenses." }, { name: "details", label: "What was done", type: "textarea", required: true, wide: true }];
  const dispose: F[] = [{ name: "lost", label: "It is lost or stolen", type: "check", wide: true }, { name: "on", label: "Date", type: "date", required: true, max: today }, { name: "proceeds", label: "Money received", type: "number", min: 0, show: (v) => !v.lost }, ...account, { name: "reason", label: "Why", type: "textarea", required: true, wide: true }];
  return (
    <Dialog open onClose={onClose} size="xl" title={a?.name ?? "Asset"} footer={a && live && can("assets.manage") && <><Button variant="secondary" onClick={() => setStep("edit")}>Edit</Button><Button variant="secondary" onClick={() => setStep("move")}>Move</Button><Button variant="secondary" onClick={() => setStep("status")}>Change status</Button><Button variant="danger" onClick={() => setStep("dispose")}>Remove from use</Button><Button onClick={() => setStep("service")}>Record service</Button></>}>
      {q.isLoading ? <Spinner /> : !a ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-6">
          <Facts items={[["Number", a.assetNo], ["Status", word(STATES, a.status)], ["Where", [a.branchName, a.departmentName, a.location].filter(Boolean).join(", ")], ["Looked after by", a.custodianName], ["Serial number", a.serialNo], ["Maker and model", a.maker], ["Bought", `${date(a.boughtOn)}${a.supplierName ? `, from ${a.supplierName}` : ""}`], ["Cost", money(a.cost)], ["Worth now", money(a.worth)], ["Lasts", a.lifeMonths && `${a.lifeMonths} months`], ["Next service", a.nextServiceOn && date(a.nextServiceOn)], ["Warranty until", a.warrantyUntil && date(a.warrantyUntil)], ["Notes", a.notes]]} />
          <List rows={a.events} keyOf={(_, i) => i} empty="Nothing recorded" cols={[{ head: "What", main: true, cell: (e) => <>{EVENTS[e.kind] ?? sentence(e.kind)}{e.details && <span className="block text-xs font-normal text-slate">{e.details}</span>}</> }, { head: "Amount", right: true, cell: (e) => (e.amount === null ? "" : money(e.amount)) }, { head: "When", cell: (e) => dateTime(e.createdAt) }, { head: "By", cell: (e) => e.byName }]} />
        </div>
      )}
      {a && step === "edit" && <FormDialog title={`Edit ${a.name}`} fields={edit} initial={valuesFrom(edit, a)} say="Saved" send={() => ({ method: "PUT", path: `/assets/${id}` })} onClose={close} />}
      {a && step === "move" && <FormDialog title={`Move ${a.name}`} fields={move} initial={{ ...valuesFrom(move, a), reason: "" }} submit="Move" say="Moved" send={() => ({ path: `/assets/${id}/move` })} onClose={close} />}
      {a && step === "service" && <FormDialog title={`Service of ${a.name}`} fields={service} initial={{ on: today, nextServiceOn: "", cost: "", details: "" }} submit="Record" say="Service recorded" send={() => ({ path: `/assets/${id}/service` })} onClose={close} />}
      {a && step === "status" && <FormDialog title={`Status of ${a.name}`} fields={[{ name: "status", label: "It is", type: "select", required: true, options: STATES.slice(0, 3) }, { name: "reason", label: "Why", required: true }]} initial={{ status: a.status, reason: "" }} say="Status changed" send={() => ({ path: `/assets/${id}/status` })} onClose={close} />}
      {a && step === "dispose" && <FormDialog title={`Remove ${a.name} from use`} intro={`It is worth ${money(a.worth)} now. The gain or loss goes to the accounts.`} fields={dispose} initial={{ lost: false, on: today, proceeds: "", moneyAccountId: "", reason: "" }} submit="Remove from use" say="Recorded" send={() => ({ path: `/assets/${id}/dispose` })} onClose={close} />}
    </Dialog>
  );
}
