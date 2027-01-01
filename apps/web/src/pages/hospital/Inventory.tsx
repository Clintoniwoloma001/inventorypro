import clsx from "clsx";
import { Barcode, PackagePlus, Plus, Trash2, Upload } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { ExpiryDate, SearchBox, ShelfExpiry, Tabs, useCan, useDebounced } from "../../components/kit";
import { Alert, Button, Card, Dialog, Input, PageHeader, Select } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { money } from "../../lib/format";
import type { Page } from "../../lib/types";
import { Badge } from "../../components/ui";
import { FormDialog, ItemPicker, List, nameOf, Paged, Pick, query, SUPPLY_TYPES, useH, useSave, useStockOptions, valuesFrom, type F, type Stock, type StockOptions } from "./kit";

import { Labels } from "./Labels";
import { Restock, ToRestock } from "./Restock";

type Work = "opening" | "adjust" | "count" | "transfer";
type Item = Stock;
interface Batch { productId: number; productName: string; unitCode: string; warehouseId: number; warehouseName: string; batchNo: string; quantity: number; expiryDate: string | null; daysLeft: number | null }

export function HospitalInventory() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "stock";
  const [work, setWork] = useState<Work | null>(null);
  const [item, setItem] = useState<Item | "new" | null>(null);
  const o = useStockOptions();
  const manage = can("hospital.stock.manage");
  const [labels, setLabels] = useState<Stock | "all" | null>(null);
  const [restock, setRestock] = useState<Item[] | null>(null);
  const direct = manage && can("purchases.approve", "org.manage");
  return (
    <>
      <PageHeader title="Inventory" actions={<>
        {manage && <Pick label="Stock work" value="" onChange={(v) => setWork(v as Work)} all="Stock work…" options={[["opening", "Enter opening stock"], ["count", "Record a count"], ["adjust", "Write off or correct"], ["transfer", "Move between stores"]]} />}
        {can("hospital.stock.issue") && <Link to="/hospital/dispensing/department"><Button variant="secondary">Issue to a department</Button></Link>}
        <Button variant="secondary" onClick={() => setLabels("all")}><Barcode className="size-4" aria-hidden />Barcode labels</Button>
        {can("products.manage") && <Link to="/hospital/inventory/import"><Button variant="secondary"><Upload className="size-4" aria-hidden />Import a list</Button></Link>}
        {direct && <Button onClick={() => setRestock([])}><PackagePlus className="size-4" aria-hidden />Restock</Button>}
        {can("products.manage") && <Button variant={direct ? "secondary" : "primary"} onClick={() => setItem("new")}><Plus className="size-4" aria-hidden />Add item</Button>}
      </>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "stock", label: "Items" }, { value: "restock", label: "To restock" }, { value: "expiry", label: "Batches and expiry" }, { value: "stores", label: "Stores", hidden: !manage && !can("clinical.settings") }, { value: "categories", label: "Categories", hidden: !can("products.manage") }]} />
      {tab === "restock" ? <ToRestock o={o.data} /> : tab === "expiry" ? <Expiry o={o.data} start={params.get("days") ?? "90"} /> : tab === "stores" ? <Stores o={o.data} /> : tab === "categories" ? <Categories o={o.data} /> : <Items o={o.data} start={params.get("filter") ?? ""} onOpen={can("products.manage") ? setItem : undefined} onLabel={setLabels} onRestock={direct ? (i) => setRestock([i]) : undefined} />}
      {restock && o.data && <Restock o={o.data} start={restock} onClose={() => setRestock(null)} />}
      {work && o.data && <StockWork key={work} kind={work} o={o.data} onClose={() => setWork(null)} />}
      {item && o.data && <ItemForm item={item === "new" ? null : item} o={o.data} onClose={() => setItem(null)} />}
      {labels && o.data && <Labels o={o.data} only={labels === "all" ? undefined : labels} onClose={() => setLabels(null)} />}
    </>
  );
}

function Items({ o, start, onOpen, onLabel, onRestock }: { o?: StockOptions; start: string; onRestock?: (i: Item) => void; onOpen?: (i: Item) => void; onLabel: (i: Item) => void }) {
  const [q, setQ] = useState("");
  const [store, setStore] = useState("");
  const [type, setType] = useState("");
  const [filter, setFilter] = useState(start);
  const [page, setPage] = useState(0);
  const term = useDebounced(q, 250);
  const list = useH<Page<Item>>(`/stock${query({ q: term, warehouseId: store, supplyType: type, filter, page })}`, { keep: true });
  const cost = list.data?.items.some((i) => i.value !== undefined);
  const to = (f: (v: string) => void) => (v: string) => { f(v); setPage(0); };
  return (
    <Card>
      <div className="mb-5 flex flex-wrap gap-2"><SearchBox value={q} onChange={to(setQ)} placeholder="Name, code or barcode" />{(o?.stores.length ?? 0) > 1 && <Pick label="Store" value={store} onChange={to(setStore)} all="All stores" options={o!.stores.map((s) => [s.id, s.name])} />}
        <Pick label="Kind of supply" value={type} onChange={to(setType)} all="All supplies" options={SUPPLY_TYPES} /><Pick label="Level" value={filter} onChange={to(setFilter)} all="Any level" options={[["low", "Running low"], ["out", "Out of stock"], ["in", "In stock"]]} /></div>
      <Paged q={list} page={page} onPage={setPage} onOpen={onOpen} empty={term || filter || type ? "No items match." : "No items yet."} cols={[
        { head: "Item", main: true, cell: (i) => <>{i.name}<span className="block text-xs font-normal text-slate">{i.sku}{i.importedFrom && ` · imported from ${i.importedFrom}`}</span></> }, { head: "Category", cell: (i) => i.categoryName ?? "—" },
        { head: "In stock", right: true, cell: (i) => { const n = Number(i.quantity); return <span className={clsx("font-semibold", n <= 0 ? "text-danger" : Number(i.reorderLevel) > 0 && n <= Number(i.reorderLevel) ? "text-[#9a6b00]" : "text-navy")}>{n} {i.unitCode}<span className="block text-xs font-normal">{n <= 0 ? "Out of stock" : Number(i.reorderLevel) > 0 && n <= Number(i.reorderLevel) ? "Running low" : ""}</span>{Number(i.reorderLevel) > 0 && <span className="block text-xs font-normal text-slate">Reorder at {Number(i.reorderLevel)}</span>}</span>; } },
        { head: "Expiry", cell: (i) => <div className="md:min-w-32"><ShelfExpiry item={i} unit={i.unitCode} blank="—" /></div> }, { head: "Value", right: true, hidden: !cost, cell: (i) => money(i.value) },
        { head: "Price", right: true, cell: (i) => (Number(i.sellingPrice) > 0 ? money(i.sellingPrice) : "Not set") }, { head: "", right: true, cell: (i) => <div className="flex flex-col items-end gap-1">{onRestock && <Button size="sm" variant="secondary" aria-label={`Restock ${i.name}`} onClick={(e) => { e.stopPropagation(); onRestock(i); }}><PackagePlus className="size-4" aria-hidden />Restock</Button>}<Button size="sm" variant="ghost" aria-label={`Print a barcode label for ${i.name}`} onClick={(e) => { e.stopPropagation(); onLabel(i); }}><Barcode className="size-4" aria-hidden />Label</Button></div> },
      ]} />
    </Card>
  );
}

function Expiry({ o, start }: { o?: StockOptions; start: string }) {
  const [store, setStore] = useState("");
  const [days, setDays] = useState(start);
  const q = useH<Batch[]>(`/stock/batches${query({ warehouseId: store, withinDays: days })}`);
  return (
    <Card>
      <div className="mb-5 flex flex-wrap gap-2"><Pick label="Expiring" value={days} onChange={setDays} all="All batches" options={[["0", "Expired"], ["30", "Within 30 days"], ["90", "Within 90 days"], ["180", "Within 180 days"]]} />{(o?.stores.length ?? 0) > 1 && <Pick label="Store" value={store} onChange={setStore} all="All stores" options={o!.stores.map((s) => [s.id, s.name])} />}</div>
      <List q={q} rows={q.data} empty="No batches expire in this time." keyOf={(b) => `${b.productId}-${b.warehouseId}-${b.batchNo}`} cols={[{ head: "Item", main: true, cell: (b) => b.productName }, { head: "Batch", cell: (b) => b.batchNo }, { head: "Store", cell: (b) => b.warehouseName }, { head: "Quantity", right: true, cell: (b) => `${Number(b.quantity)} ${b.unitCode}` },
        { head: "Expires", cell: (b) => <ExpiryDate on={b.expiryDate} days={b.daysLeft} prefix="" /> }]} />
    </Card>
  );
}

/** Each ward, the laboratory, theatre and pharmacy can hold its own stock, so that what it uses is recorded and counted there. */
function Stores({ o }: { o?: StockOptions }) {
  const departments = useH<{ id: number; name: string }[]>("/departments");
  const [edit, setEdit] = useState<StockOptions["stores"][number] | "new" | null>(null);
  const item = edit === "new" ? null : edit;
  const branches = [...new Map((o?.stores ?? []).map((s) => [s.branchId, s.branchName])).entries()];
  const fields: F[] = [
    { name: "name", label: "Name", required: true, wide: true, placeholder: "Female ward store" }, { name: "departmentId", label: "Department", type: "select", options: departments.data?.map((d) => [d.id, d.name]) ?? [], hint: "Its staff record what they use from this store and count it." },
    ...(item || branches.length < 2 ? [] : [{ name: "branchId", label: "Branch", type: "select", options: branches } satisfies F]), ...(item ? [{ name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "Open"], ["INACTIVE", "Closed"]] } satisfies F] : []),
  ];
  return (
    <Card title="Stores" description="Give each ward, the laboratory, theatre and pharmacy its own store, then move items to it. What is used there is recorded there." actions={<Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add store</Button>}>
      <List rows={o?.stores} empty="No stores yet." onOpen={setEdit} cols={[{ head: "Store", main: true, cell: (s) => s.name }, { head: "Department", cell: (s) => s.departmentName ?? (s.defaultStore ? "Main store" : "Not set") }, { head: "Branch", cell: (s) => s.branchName }, { head: "Status", cell: (s) => <Badge tone={s.status === "ACTIVE" ? "green" : "slate"}>{s.status === "ACTIVE" ? "Open" : "Closed"}</Badge> }]} />
      {edit && departments.data && <FormDialog title={item ? `Edit ${item.name}` : "Add store"} fields={fields} initial={valuesFrom(fields, item)} say="Store saved" onClose={() => setEdit(null)} send={() => (item ? { method: "PUT", path: `/stock/stores/${item.id}` } : { path: "/stock/stores" })} />}
    </Card>
  );
}

function Categories({ o }: { o?: StockOptions }) {
  const save = useSave<{ id: number; type: string }, void>((v) => ({ method: "PUT", path: `/stock/categories/${v.id}/supply-type`, body: { supplyType: v.type } }), { say: "Category saved" });
  const [adding, setAdding] = useState(false);
  return (
    <Card title="Categories" actions={<Button onClick={() => setAdding(true)}><Plus className="size-4" aria-hidden />Add category</Button>}>
      <List rows={o?.categories} empty="No categories yet." cols={[{ head: "Category", main: true, cell: (c) => c.name }, { head: "Kind of supply", cell: (c) => <Pick label={`Kind of supply for ${c.name}`} value={c.supplyType ?? ""} onChange={(type) => type && save.mutate({ id: c.id, type })} options={c.supplyType ? SUPPLY_TYPES : [["", "Choose…"], ...SUPPLY_TYPES]} /> }]} />
      {adding && <FormDialog title="Add category" fields={[{ name: "name", label: "Name", required: true, wide: true }]} say="Category added" onClose={() => setAdding(false)} send={() => ({ path: "/api/products/categories" })} />}
    </Card>
  );
}

function ItemForm({ item, o, onClose }: { item: Item | null; o: StockOptions; onClose: () => void }) {
  const suppliers = useH<{ id: number; name: string }[]>("/suppliers");
  const fields: F[] = [
    { name: "name", label: "Name", required: true, wide: true, placeholder: "Paracetamol 500 mg" }, { name: "categoryId", label: "Category", type: "select", required: true, options: o.categories.filter((c) => c.active).map((c) => [c.id, `${c.name}${c.supplyType && nameOf(SUPPLY_TYPES, c.supplyType) !== c.name ? ` (${nameOf(SUPPLY_TYPES, c.supplyType)})` : ""}`]) },
    { name: "unitId", label: "Counted in", type: "select", required: true, options: o.units.map((u) => [u.id, u.name]) }, { name: "unitCost", label: "Cost of one (₦)", type: "number", min: 0, required: true }, { name: "sellingPrice", label: "Price to patients (₦)", type: "number", min: 0, hint: "Charged when it is dispensed. The same as the cost if empty." }, { name: "reorderLevel", label: "Warn when stock falls to", type: "number", min: 0 }, { name: "reorderQuantity", label: "Quantity to reorder", type: "number", min: 0 },
    { name: "preferredSupplierId", label: "Usual supplier", type: "select", options: suppliers.data?.map((s) => [s.id, s.name]) ?? [] }, { name: "brand", label: "Brand" }, { name: "barcode", label: "Barcode", hint: "Scan the one on the pack, or leave empty to have one made." }, { name: "sku", label: "Code", hint: "Given automatically if empty." },
    { name: "trackBatch", label: "Track batches and expiry", type: "check", wide: true, hint: "Needed for drugs and reagents. It cannot change once there is stock." }, { name: "description", label: "Notes", type: "textarea", wide: true },
  ];
  if (suppliers.isLoading) return null;
  return <FormDialog title={item ? `Edit ${item.name}` : "Add item"} fields={fields} initial={valuesFrom(fields, item, { trackBatch: true })} say="Item saved" onClose={onClose} send={() => (item ? { method: "PUT", path: `/stock/items/${item.id}` } : { path: "/stock/items" })} />;
}

const WORK: Record<Work, { title: string; intro: string; submit: string }> = {
  opening: { title: "Opening stock", intro: "What the store already holds when you start.", submit: "Add to stock" }, count: { title: "Record a count", intro: "Enter what you found on the shelf. Differences are recorded; items you leave out stay as they are.", submit: "Save count" },
  adjust: { title: "Write off or correct", intro: "The reason and your name are kept in the audit trail.", submit: "Save" }, transfer: { title: "Move between stores", intro: "", submit: "Move items" },
};

function StockWork({ kind, o, onClose }: { kind: Work; o: StockOptions; onClose: () => void }) {
  const stores = o.stores.filter((s) => s.status === "ACTIVE");
  const [store, setStore] = useState(String(stores.find((s) => s.defaultStore)?.id ?? stores[0]?.id ?? ""));
  const [to, setTo] = useState("");
  const [reason, setReason] = useState("DAMAGE");
  const [add, setAdd] = useState(false);
  const [notes, setNotes] = useState("");
  const [lines, setLines] = useState<{ item: Stock; quantity: string; cost: string; batch: string; expiry: string }[]>([]);
  const w = WORK[kind];
  const up = kind === "opening" || reason === "FOUND" || (reason === "CORRECTION" && add);
  const path = { opening: "/stock/opening", count: "/stock/counts", adjust: "/stock/adjustments", transfer: "/stock/transfers" }[kind];
  const save = useSave<void>(() => {
    const l = lines.map((x) => ({ productId: x.item.id, quantity: Number(x.quantity), unitCost: x.cost ? Number(x.cost) : null, batchNo: x.batch || null, expiryDate: x.expiry || null }));
    return { path, body: kind === "transfer" ? { fromWarehouseId: Number(store), toWarehouseId: Number(to), lines: l, notes: notes || null } : { warehouseId: Number(store), lines: l, notes: notes || null, ...(kind === "adjust" ? { reason, add: up } : {}) } };
  }, { say: (r) => `Saved, ${r.number}`, quiet: true, then: onClose });
  const change = (i: number, c: object) => setLines(lines.map((l, n) => (n === i ? { ...l, ...c } : l)));
  return (
    <Dialog open onClose={onClose} title={w.title} size="xl" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!lines.length || lines.some((l) => l.quantity === "") || (kind === "transfer" && !to) || (kind === "adjust" && notes.trim().length < 3)} onClick={() => save.mutate()}>{w.submit}</Button></>}>
      <div className="flex flex-col gap-4">
        {w.intro && <p className="text-sm text-slate">{w.intro}</p>}
        <div className="grid gap-4 sm:grid-cols-2">
          <Select label={kind === "transfer" ? "From" : "Store"} value={store} onChange={(e) => { setStore(e.target.value); setLines([]); }}>{stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select>
          {kind === "transfer" && <Select label="To" value={to} onChange={(e) => setTo(e.target.value)}><option value="">Choose…</option>{stores.filter((s) => String(s.id) !== store).map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select>}
          {kind === "adjust" && <Select label="What happened" value={reason} onChange={(e) => setReason(e.target.value)}>{[["DAMAGE", "Damaged"], ["EXPIRED", "Expired"], ["LOSS", "Lost"], ["THEFT", "Stolen"], ["FOUND", "Found"], ["CORRECTION", "Correction"]].map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select>}
          {kind === "adjust" && reason === "CORRECTION" && <Select label="Correction" value={String(add)} onChange={(e) => setAdd(e.target.value === "true")}><option value="false">Take away from stock</option><option value="true">Add to stock</option></Select>}
        </div>
        {kind === "transfer" && stores.length < 2 && <Alert tone="info">There is only one store. Add another under Settings, then Branches.</Alert>}
        <ItemPicker store={kind === "opening" ? undefined : store} inStockOnly={kind === "transfer"} exclude={kind === "count" ? [] : lines.map((l) => l.item.id)} onPick={(item) => setLines([...lines, { item, quantity: "", cost: "", batch: "", expiry: "" }])} />
        {lines.map((l, i) => (
          <div key={i} className="rounded-xl p-3 ring-1 ring-line"><div className="mb-2 flex justify-between gap-2 text-sm"><span><b className="text-navy">{l.item.name}</b>{kind !== "opening" && kind !== "count" && <span className="num text-slate"> · {Number(l.item.quantity)} {l.item.unitCode} in store</span>}</span><button aria-label={`Remove ${l.item.name}`} className="text-slate hover:text-danger" onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-4"><Input label={`${kind === "count" ? "Found" : "Quantity"} (${l.item.unitCode})`} type="number" min={0} value={l.quantity} onChange={(e) => change(i, { quantity: e.target.value })} />
              {l.item.trackBatch && <Input label="Batch" value={l.batch} onChange={(e) => change(i, { batch: e.target.value })} />}{l.item.trackBatch && (up || kind === "count") && <Input label="Expiry" type="date" value={l.expiry} onChange={(e) => change(i, { expiry: e.target.value })} />}
              {kind === "opening" && <Input label="Cost of one (₦)" type="number" min={0} placeholder={l.item.unitCost !== undefined ? String(Number(l.item.unitCost)) : ""} value={l.cost} onChange={(e) => change(i, { cost: e.target.value })} />}</div></div>
        ))}
        <Input label={kind === "adjust" ? "Explain what happened" : "Notes (optional)"} value={notes} onChange={(e) => setNotes(e.target.value)} />
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
