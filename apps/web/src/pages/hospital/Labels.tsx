import { Printer } from "lucide-react";
import { useState } from "react";
import { BarcodeView, SearchBox, useCan, useDebounced } from "../../components/kit";
import { Alert, Button, Dialog, Select, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { encodable, type LabelData } from "../../lib/barcode";
import { labelsHtml, type LabelLayout } from "../../lib/documents";
import { printHtml } from "../../lib/print";
import { money } from "../../lib/format";
import type { Page } from "../../lib/types";
import { Pick, query, SUPPLY_TYPES, useH, useSave, type Stock, type StockOptions } from "./kit";

const codeOf = (i: { barcode: string | null; sku: string }) => i.barcode || i.sku;
const label = (i: Stock, price: boolean): LabelData => ({ name: i.name, code: codeOf(i), price: price && Number(i.sellingPrice) > 0 ? money(i.sellingPrice) : undefined, sku: i.barcode ? i.sku : undefined });

/** Barcode stickers for the items of a store or department: one item, a few, or all of them. */
export function Labels({ o, only, onClose }: { o: StockOptions; only?: Stock; onClose: () => void }) {
  const can = useCan();
  const stores = o.stores.filter((s) => s.status === "ACTIVE");
  const [store, setStore] = useState("");
  const [type, setType] = useState("");
  const [q, setQ] = useState("");
  const [layout, setLayout] = useState<LabelLayout>("sheet");
  const [price, setPrice] = useState(true);
  const [copies, setCopies] = useState<Record<number, string>>(only ? { [only.id]: "1" } : {});
  // Chosen items stay chosen while the list is narrowed to find the next one.
  const [known, setKnown] = useState<Record<number, Stock>>(only ? { [only.id]: only } : {});
  const term = useDebounced(q, 250);
  const list = useH<Page<Stock>>(only ? null : `/stock${query({ q: term, warehouseId: store, supplyType: type, filter: store ? "in" : "", size: 200 })}`, { keep: true });
  const make = useSave<void, { assigned: number }>(() => ({ path: "/api/catalog/products/barcodes" }), { say: (r) => (r.assigned ? `${r.assigned} barcode${r.assigned === 1 ? "" : "s"} made` : "Every item already has a barcode"), quiet: true, then: () => void list.refetch() });
  const rows = only ? [only] : (list.data?.items ?? []);
  const set = (items: Stock[], n: (i: Stock) => string) => { setKnown({ ...known, ...Object.fromEntries(items.map((i) => [i.id, i])) }); setCopies({ ...copies, ...Object.fromEntries(items.map((i) => [i.id, n(i)])) }); };
  const chosen = Object.entries(copies).map(([id, n]) => ({ item: rows.find((r) => r.id === Number(id)) ?? known[Number(id)], copies: Math.min(1000, Math.floor(Number(n)) || 0) })).filter((x) => x.item && x.copies > 0 && encodable(codeOf(x.item)));
  const total = chosen.reduce((s, x) => s + x.copies, 0), bare = rows.filter((i) => !i.barcode).length;
  return (
    <Dialog open onClose={onClose} size="lg" title={only ? `Label for ${only.name}` : "Barcode labels"} footer={<>{Object.keys(copies).length > 0 && !only && <Button variant="ghost" onClick={() => setCopies({})}>Clear</Button>}<Button variant="secondary" onClick={onClose}>Close</Button><Button disabled={!total || total > 2000} onClick={() => printHtml(labelsHtml(chosen.map((x) => ({ label: label(x.item, price), copies: x.copies })), layout))}><Printer className="size-4" aria-hidden />Print {total} label{total === 1 ? "" : "s"}</Button></>}>
      <div className="flex flex-col gap-4">
        <div className="grid items-end gap-4 sm:grid-cols-2"><Select label="Paper" value={layout} onChange={(e) => setLayout(e.target.value as LabelLayout)}><option value="sheet">A4 sticker sheet (3 × 8)</option><option value="roll">Label printer roll (50 × 30 mm)</option></Select>
          <label className="flex items-center gap-2 pb-2.5 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={price} onChange={(e) => setPrice(e.target.checked)} />Show the price</label></div>
        {!only && <div className="flex flex-wrap gap-2"><SearchBox value={q} onChange={setQ} placeholder="Name or code" /><Pick label="Store or department" value={store} onChange={setStore} all="Every store and department" options={stores.map((s) => [s.id, s.departmentName && s.departmentName !== s.name ? `${s.name} (${s.departmentName})` : s.name])} /><Pick label="Kind of supply" value={type} onChange={setType} all="All supplies" options={SUPPLY_TYPES} /></div>}
        {bare > 0 && can("products.manage") && !only && <Alert tone="info" title={`${bare} item${bare === 1 ? " has" : "s have"} no barcode`}>Labels use the item code until one is made. <button type="button" className="font-semibold underline" disabled={make.isPending} onClick={() => make.mutate()}>Make barcodes for all items without one</button></Alert>}
        {make.error && <Alert tone="error">{errorMessage(make.error)}</Alert>}
        {total > 2000 && <Alert tone="warning">Print up to 2,000 labels at a time.</Alert>}
        {!only && rows.length > 0 && <div className="flex flex-wrap gap-2"><Button size="sm" variant="secondary" onClick={() => set(rows, () => "1")}>One of each</Button><Button size="sm" variant="secondary" onClick={() => set(rows, (i) => String(Math.max(0, Math.min(1000, Math.floor(Number(i.quantity))))))}>One for every unit in stock</Button></div>}
        {list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : list.isLoading ? <Spinner /> : rows.length === 0 ? <p className="text-sm text-slate">No items match.</p> : (
          <ul className="divide-y divide-line rounded-xl ring-1 ring-line">{rows.map((i) => (
            <li key={i.id} className="flex items-center gap-4 px-4 py-2.5"><div className="min-w-0 flex-1"><p className="truncate font-medium text-navy">{i.name}</p><p className="num text-xs text-slate">{codeOf(i)}{!only && ` · ${Number(i.quantity)} ${i.unitCode} in stock`}</p></div>
              <BarcodeView code={codeOf(i)} className="!h-8 max-w-32 max-sm:hidden" /><input type="number" min={0} max={1000} className="input num w-20 px-2.5 py-1.5 text-right" aria-label={`Labels for ${i.name}`} placeholder="0" value={copies[i.id] ?? ""} onChange={(e) => set([i], () => e.target.value)} /></li>))}</ul>)}
        {(list.data?.total ?? 0) > 200 && <p className="text-xs text-slate">Showing the first 200 of {list.data!.total}. Search or choose a store to see the others.</p>}
      </div>
    </Dialog>
  );
}
