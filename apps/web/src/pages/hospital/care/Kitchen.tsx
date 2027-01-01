import { Plus, Printer } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../../components/kit";
import { Alert, Badge, Button, Card, Empty, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { date } from "../../../lib/format";
import { FormDialog, List, query, sentence, useH, useHospitalTime, useSave, valuesFrom, type F } from "../kit";
import { Chips } from "../clinical/shared";

const MEALS: [string, string][] = [["BREAKFAST", "Breakfast"], ["LUNCH", "Lunch"], ["DINNER", "Dinner"], ["SNACK", "Snack"]];
interface Tray { admissionId: number; patientId: number; patientName: string; patientNo: string; wardName: string; bedLabel: string | null; diet: string | null; instructions: string | null; nilByMouth: boolean; orderedByName: string | null; allergies: string | null; mealId: number | null; dish: string | null; mealStatus: string | null; note: string | null; byName: string | null }
interface Dish { id: number; name: string; meal: string; diets: string | null; contents: string | null; status: string }

export function Kitchen() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "tray";
  return (
    <>
      <PageHeader title="Kitchen" />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "tray", label: "Meals for patients" }, { value: "menu", label: "Menu" }]} />
      {tab === "tray" ? <Trays manage={can("kitchen.manage")} order={can("kitchen.order")} /> : <Menu manage={can("kitchen.manage")} />}
    </>
  );
}

function Trays({ manage, order }: { manage: boolean; order: boolean }) {
  const { today, local } = useHospitalTime();
  const hour = Number(local(new Date().toISOString()).slice(11, 13));
  const [on, setOn] = useState(today), [meal, setMeal] = useState(hour < 10 ? "BREAKFAST" : hour < 15 ? "LUNCH" : "DINNER");
  const q = useH<Tray[]>(`/kitchen/tray${query({ on, meal })}`, { every: 60_000, keep: true }), menu = useH<Dish[]>("/kitchen/menu");
  const [picked, setPicked] = useState<number[]>([]), [dish, setDish] = useState(""), [diet, setDiet] = useState<Tray | null>(null), [refused, setRefused] = useState<Tray | null>(null);
  const plan = useSave<void>(() => ({ path: "/kitchen/meals", body: { admissionIds: picked, on, meal, menuId: Number(dish) } }), { say: "Meals planned", then: () => setPicked([]) });
  const served = useSave<number[]>((mealIds) => ({ path: "/kitchen/meals/served", body: { mealIds, status: "SERVED" } }), { say: "Marked as served" });
  const rows = q.data ?? [], free = rows.filter((r) => !r.nilByMouth && !["SERVED", "REFUSED"].includes(r.mealStatus ?? "")), planned = rows.filter((r) => r.mealStatus === "PLANNED" && r.mealId);
  const flip = (id: number) => setPicked(picked.includes(id) ? picked.filter((x) => x !== id) : [...picked, id]);
  return (
    <>
      <div className="mb-5 flex flex-wrap items-center gap-3 print:hidden"><input type="date" aria-label="Day" className="input w-auto" value={on} onChange={(e) => { if (e.target.value) { setOn(e.target.value); setPicked([]); } }} /><Chips label="Meal" options={MEALS} value={meal} onChange={(m) => { setMeal(m ?? "LUNCH"); setPicked([]); setDish(""); }} /><Button size="sm" variant="ghost" onClick={() => window.print()}><Printer className="size-4" aria-hidden />Print list</Button></div>
      <Card title={`${sentence(meal)}, ${date(on)}`} description={`${rows.length} on the wards, ${rows.filter((r) => r.nilByMouth).length} must not eat, ${rows.filter((r) => r.mealStatus === "SERVED").length} served`} actions={planned.length > 0 && <Button size="sm" variant="secondary" loading={served.isPending} onClick={() => served.mutate(planned.map((r) => r.mealId!))}>All {planned.length} served</Button>}>
        {manage && rows.length > 0 && <div className="mb-4 flex flex-wrap items-center gap-2 rounded-xl bg-cloud p-3 print:hidden"><label className="flex items-center gap-2 text-sm font-medium"><input type="checkbox" checked={free.length > 0 && free.every((r) => picked.includes(r.admissionId))} onChange={(e) => setPicked(e.target.checked ? free.map((r) => r.admissionId) : [])} />Everybody who can eat</label><select className="input w-auto min-w-48 py-2 text-sm" aria-label="Dish" value={dish} onChange={(e) => setDish(e.target.value)}><option value="">Choose the dish</option>{(menu.data ?? []).filter((d) => d.meal === meal).map((d) => <option key={d.id} value={d.id}>{d.name}{d.diets ? ` (${d.diets})` : ""}</option>)}</select><Button size="sm" disabled={!picked.length || !dish} loading={plan.isPending} onClick={() => plan.mutate()}>Plan for {picked.length}</Button></div>}
        {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !rows.length ? <Empty title="Nobody is on a ward" /> : (
          <ul className="divide-y divide-line">
            {rows.map((r) => (
              <li key={r.admissionId} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3 first:pt-0">
                {manage && <input type="checkbox" className="size-4 print:hidden" aria-label={`Plan for ${r.patientName}`} disabled={!free.includes(r)} checked={picked.includes(r.admissionId)} onChange={() => flip(r.admissionId)} />}
                <span className="min-w-48 flex-1"><b className="text-navy">{r.patientName}</b><span className="block text-xs text-slate">{r.wardName}{r.bedLabel && `, bed ${r.bedLabel}`} · {r.patientNo}</span>{r.allergies && <span className="block text-sm font-semibold text-danger">Allergies: {r.allergies}</span>}</span>
                <span className="min-w-40 text-sm">{r.nilByMouth ? <Badge tone="red">Nothing by mouth</Badge> : <b className="text-navy">{r.diet ?? "Ordinary diet"}</b>}{r.instructions && <span className="block text-slate">{r.instructions}</span>}</span>
                <span className="min-w-32 text-sm">{r.dish ?? "Not planned"}{r.mealStatus && r.mealStatus !== "PLANNED" && <span className="block"><Badge tone={r.mealStatus === "SERVED" ? "green" : "gold"}>{{ SERVED: "Served", REFUSED: "Refused", NOT_GIVEN: "Not given" }[r.mealStatus] ?? sentence(r.mealStatus)}</Badge></span>}{r.note && <span className="block text-xs text-slate">{r.note}</span>}</span>
                <span className="flex gap-2 print:hidden">{r.mealStatus === "PLANNED" && <><Button size="sm" onClick={() => served.mutate([r.mealId!])}>Served</Button><Button size="sm" variant="ghost" onClick={() => setRefused(r)}>Not eaten</Button></>}{order && <Button size="sm" variant="secondary" onClick={() => setDiet(r)}>Diet</Button>}</span>
              </li>
            ))}
          </ul>
        )}
      </Card>
      {diet && <DietForm patientId={diet.patientId} name={diet.patientName} now={diet} onClose={() => setDiet(null)} />}
      {refused && <FormDialog title={`${refused.patientName} did not eat`} fields={[{ name: "status", label: "What happened", type: "select", required: true, options: [["REFUSED", "They refused it"], ["NOT_GIVEN", "It was not given"]] }, { name: "note", label: "Why" }]} initial={{ status: "REFUSED", note: "" }} say="Recorded" send={(b) => ({ path: "/kitchen/meals/served", body: { ...b, mealIds: [refused.mealId] } })} onClose={() => setRefused(null)} />}
    </>
  );
}

export function DietForm({ patientId, name, now, onClose }: { patientId: number; name: string; now?: { diet: string | null; instructions: string | null; nilByMouth: boolean }; onClose: () => void }) {
  const fields: F[] = [{ name: "diet", label: "Diet", required: true, placeholder: "Diabetic, soft, low salt" }, { name: "nilByMouth", label: "Nothing by mouth", type: "check" }, { name: "instructions", label: "Instructions to the kitchen", type: "textarea", wide: true }];
  return <FormDialog title={`Diet of ${name}`} intro="The kitchen sees it at once. The earlier order stays on the record." fields={fields} initial={valuesFrom(fields, now)} submit="Save diet" say="Diet saved" send={(b) => ({ path: "/kitchen/diets", body: { ...b, patientId } })} onClose={onClose} />;
}

function Menu({ manage }: { manage: boolean }) {
  const q = useH<Dish[]>(`/kitchen/menu${manage ? "?all=true" : ""}`);
  const [edit, setEdit] = useState<Dish | "new" | null>(null);
  const fields: F[] = [{ name: "name", label: "Dish", required: true }, { name: "meal", label: "Meal", type: "select", required: true, options: MEALS }, { name: "diets", label: "Right for these diets", placeholder: "Diabetic, soft" }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "On the menu"], ["INACTIVE", "Taken off"]] }, { name: "contents", label: "What is in it", type: "textarea", wide: true, hint: "Helps to spot allergies." }];
  return (
    <Card title="Menu" actions={manage && <Button size="sm" onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add dish</Button>}>
      <List q={q} rows={q.data} empty="No dishes yet" onOpen={manage ? setEdit : undefined} cols={[{ head: "Dish", main: true, cell: (d) => d.name }, { head: "Meal", cell: (d) => sentence(d.meal) }, { head: "Diets", cell: (d) => d.diets ?? "—" }, { head: "What is in it", cell: (d) => d.contents ?? "—" }, { head: "Status", cell: (d) => (d.status === "ACTIVE" ? <Badge tone="green">On the menu</Badge> : <Badge>Taken off</Badge>) }]} />
      {edit && <FormDialog title={edit === "new" ? "Add a dish" : `Edit ${edit.name}`} fields={fields} initial={valuesFrom(fields, edit === "new" ? null : edit, { status: "ACTIVE", meal: "LUNCH" })} say="Saved" send={() => ({ method: edit === "new" ? "POST" : "PUT", path: `/kitchen/menu${edit === "new" ? "" : `/${edit.id}`}` })} onClose={() => setEdit(null)} />}
    </Card>
  );
}
