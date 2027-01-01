import clsx from "clsx";
import { PackagePlus, Trash2 } from "lucide-react";
import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { ExpiryDate, useCan } from "../../components/kit";
import { Alert, Button, Card, Dialog, Input, Select } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { ItemPicker, List, Pick, query, useH, useHospitalTime, useSave, type StockOptions } from "./kit";

interface Basic { id: number; name: string; unitCode: string; quantity: number; trackBatch: boolean; unitCost?: number; sellingPrice?: number | null; reorderQuantity?: number | null; expiredQuantity?: number; preferredSupplierId?: number | null }
interface Needed extends Basic { sku: string; usable: number; expiredOn: string | null; reorderLevel: number | null; suggested: number | null }
interface Done { number: string; orderId: number; billNo: string | null; writtenOff: string | null }

const why = (n: Needed) => (Number(n.expiredQuantity) > 0 ? "expired" : Number(n.usable) > 0 ? "low" : "out");

/** What to buy, and the one press that puts it on the shelf or asks for it to be bought. */
export function ToRestock({ o }: { o?: StockOptions }) {
  const can = useCan();
  const nav = useNavigate();
  const [store, setStore] = useState("");
  const [only, setOnly] = useState("");
  const [picked, setPicked] = useState<number[]>([]);
  const [open, setOpen] = useState<Needed[] | null>(null);
  const q = useH<Needed[]>(`/stock/restock${query({ warehouseId: store })}`);
  const rows = q.data?.filter((n) => !only || why(n) === only);
  const chosen = q.data?.filter((n) => picked.includes(n.id)) ?? [];
  const direct = can("hospital.stock.manage") && can("purchases.approve", "org.manage");
  const ask = () => nav("/hospital/procurement/new", { state: { lines: chosen.map((n) => ({ item: { id: n.id, name: n.name, unitCode: n.unitCode, quantity: n.quantity }, quantity: n.suggested ? String(Number(n.suggested)) : "", price: Number(n.unitCost) > 0 ? String(Number(n.unitCost)) : "" })) } });
  return (
    <Card title="To restock" description="Expired, running low or out. Press Restock when the new packs are here, or tick items and ask for them to be bought.">
      <div className="mb-5 flex flex-wrap items-center gap-2">
        <Pick label="Show" value={only} onChange={setOnly} all="Everything" options={[["expired", "Expired"], ["low", "Running low"], ["out", "Out of stock"]]} />
        {(o?.stores.length ?? 0) > 1 && <Pick label="Store" value={store} onChange={setStore} all="All stores" options={o!.stores.map((s) => [s.id, s.name])} />}
        {chosen.length > 0 && <div className="ml-auto flex flex-wrap gap-2">{can("requisitions.create") && <Button variant="secondary" onClick={ask}>Ask to buy {chosen.length}</Button>}{direct && <Button onClick={() => setOpen(chosen)}><PackagePlus className="size-4" aria-hidden />Restock {chosen.length}</Button>}</div>}
      </div>
      <List q={q} rows={rows} empty={only ? "Nothing here." : "Nothing needs restocking."} keyOf={(n) => n.id} cols={[
        { head: "Item", main: true, cell: (n) => <label className="flex items-start gap-3"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={picked.includes(n.id)} onChange={() => setPicked(picked.includes(n.id) ? picked.filter((x) => x !== n.id) : [...picked, n.id])} /><span>{n.name}<span className="block text-xs font-normal text-slate">{n.sku}</span></span></label> },
        { head: "Can be used", right: true, cell: (n) => <span className={clsx("font-semibold", Number(n.usable) <= 0 ? "text-danger" : "text-[#9a6b00]")}>{Number(n.usable)} {n.unitCode}</span> },
        { head: "Expired", cell: (n) => (Number(n.expiredQuantity) > 0 ? <span className="text-danger">{Number(n.expiredQuantity)} {n.unitCode}, {date(n.expiredOn!)}</span> : "—") },
        { head: "Suggested", right: true, cell: (n) => (n.suggested ? `${Number(n.suggested)} ${n.unitCode}` : "—") },
        { head: "", right: true, cell: (n) => direct && <Button size="sm" aria-label={`Restock ${n.name}`} onClick={() => setOpen([n])}><PackagePlus className="size-4" aria-hidden />Restock</Button> },
      ]} />
      {open && o && <Restock o={o} start={open} store={store} onClose={() => { setOpen(null); setPicked([]); }} />}
    </Card>
  );
}

interface Line { item: Basic; quantity: string; cost: string; price: string; batch: string; expiry: string }
const text = (v?: number | null) => (Number(v) > 0 ? String(Number(v)) : "");
const line = (item: Basic): Line => ({ item, quantity: text((item as Needed).suggested ?? item.reorderQuantity), cost: text(item.unitCost), price: text(item.sellingPrice), batch: "", expiry: "" });

/** Goods already bought and here. They go in as new batches; expired packs come off in the same press. */
export function Restock({ o, start, store: at, onClose }: { o: StockOptions; start: Basic[]; store?: string; onClose: () => void }) {
  const can = useCan();
  const { today } = useHospitalTime();
  const stores = o.stores.filter((s) => s.status === "ACTIVE");
  const suppliers = useH<{ id: number; name: string }[]>("/suppliers");
  const [store, setStore] = useState(at || String(stores.find((s) => s.defaultStore)?.id ?? stores[0]?.id ?? ""));
  const [supplier, setSupplier] = useState(start.length === 1 && start[0].preferredSupplierId ? String(start[0].preferredSupplierId) : "");
  const [named, setNamed] = useState("");
  const [invoice, setInvoice] = useState("");
  const [remove, setRemove] = useState(true);
  const [lines, setLines] = useState<Line[]>(start.map(line));
  const fresh = supplier === "new" || suppliers.data?.length === 0;
  const change = (i: number, c: Partial<Line>) => setLines(lines.map((l, n) => (n === i ? { ...l, ...c } : l)));
  const expired = lines.filter((l) => Number(l.item.expiredQuantity) > 0);
  const total = lines.reduce((s, l) => s + (Number(l.quantity) || 0) * (Number(l.cost) || 0), 0);
  const ready = lines.length > 0 && lines.every((l) => Number(l.quantity) > 0 && l.cost !== "" && (!l.item.trackBatch || (l.batch.trim() && l.expiry))) && (fresh ? named.trim().length > 1 : !!supplier);
  const save = useSave<void, Done>(() => ({
    path: "/stock/restock",
    body: { warehouseId: Number(store), supplierId: fresh ? null : Number(supplier), supplierName: fresh ? named.trim() : null, invoiceNo: invoice.trim() || null, removeExpired: remove && expired.length > 0, notes: null,
      lines: lines.map((l) => ({ productId: l.item.id, quantity: Number(l.quantity), unitCost: Number(l.cost), sellingPrice: can("products.manage") && Number(l.price) > 0 && Number(l.price) !== Number(l.item.sellingPrice) ? Number(l.price) : null, batchNo: l.batch.trim() || null, expiryDate: l.expiry || null })) },
  }), { say: (r) => `Restocked, ${r.number}${r.writtenOff ? ". Expired stock written off" : ""}`, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title="Restock" size="xl" footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!ready} onClick={() => save.mutate()}>Add to stock</Button></>}>
      <div className="flex flex-col gap-4">
        <p className="text-sm text-slate">For goods you have bought and have in hand. Copy the batch number and expiry date from the pack.</p>
        <div className="grid gap-4 sm:grid-cols-2">
          {fresh ? <Input label="Supplier" placeholder="Name of the supplier" value={named} onChange={(e) => setNamed(e.target.value)} /> : <Select label="Supplier" value={supplier} onChange={(e) => setSupplier(e.target.value)}><option value="">Choose…</option>{suppliers.data?.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}{can("suppliers.manage") && <option value="new">New supplier…</option>}</Select>}
          <Input label="Supplier's invoice number (optional)" value={invoice} onChange={(e) => setInvoice(e.target.value)} />
          {stores.length > 1 && <Select label="Store" value={store} onChange={(e) => setStore(e.target.value)}>{stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select>}
        </div>
        <ItemPicker store={store} exclude={[]} onPick={(i) => setLines([...lines, line(i)])} placeholder="Add an item by name, code or barcode" />
        {lines.map((l, i) => (
          <div key={i} className="rounded-xl p-3 ring-1 ring-line">
            <div className="mb-2 flex justify-between gap-2 text-sm"><span><b className="text-navy">{l.item.name}</b><span className="num text-slate"> · {Number(l.item.quantity)} {l.item.unitCode} in stock{Number(l.item.expiredQuantity) > 0 && `, ${Number(l.item.expiredQuantity)} of it expired`}</span></span><button aria-label={`Remove ${l.item.name}`} className="text-slate hover:text-danger" onClick={() => setLines(lines.filter((_, n) => n !== i))}><Trash2 className="size-4" /></button></div>
            <div className="grid grid-cols-2 gap-3 sm:grid-cols-5">
              <Input label={`Quantity (${l.item.unitCode})`} type="number" min={0} value={l.quantity} onChange={(e) => change(i, { quantity: e.target.value })} />
              <Input label="Cost of one (₦)" type="number" min={0} value={l.cost} onChange={(e) => change(i, { cost: e.target.value })} />
              {can("products.manage") && <Input label="Price to patients (₦)" type="number" min={0} value={l.price} onChange={(e) => change(i, { price: e.target.value })} />}
              {l.item.trackBatch && <><Input label="Batch" value={l.batch} onChange={(e) => change(i, { batch: e.target.value })} /><Input label="Expiry" type="date" min={today} value={l.expiry} onChange={(e) => change(i, { expiry: e.target.value })} /></>}
            </div>
            {l.expiry && l.expiry > today && <p className="mt-2 text-xs"><ExpiryDate on={l.expiry} days={Math.round((Date.parse(l.expiry) - Date.parse(today)) / 86_400_000)} /></p>}
          </div>
        ))}
        {expired.length > 0 && <label className="flex items-start gap-3 rounded-xl bg-cloud p-3 text-sm"><input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={remove} onChange={() => setRemove(!remove)} /><span>Write off the expired packs in this store too. Take them off the shelf for disposal.</span></label>}
        {total > 0 && <p className="num text-right font-bold text-navy">Total {money(total)}</p>}
        <p className="text-sm text-slate">{invoice.trim() ? "The total is added to what you owe this supplier. Record the payment under Suppliers." : "With an invoice number, the total is added to what you owe this supplier."}</p>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
