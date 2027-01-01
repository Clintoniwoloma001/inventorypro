import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ClipboardList, PackagePlus, RefreshCcw, SlidersHorizontal, Trash2 } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { addDays, NumInput, Pager, ProductPicker, SearchBox, ShelfExpiry, Table, Tabs, Th, today, useCan, useDebounced, useToast, useWarehouse, WarehouseSelect } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, Stat, Toggle, statusTone } from "../../components/ui";
import { api, errorMessage, get } from "../../lib/api";
import { date, dateTime, money, newKey, titleCase } from "../../lib/format";
import type { DocRef, Page, Product, ReorderRow, StockRow, Supplier } from "../../lib/types";
import { useUserSession } from "../../lib/session";
import { StockCounts } from "./StockCounts";
import { RefillFromWarehouseDialog, TransfersPanel } from "./Transfers";
import { PdfButtons } from "../../components/PdfButtons";
import { reportPdf } from "../../lib/pdf";
import { Building2, Store, Warehouse as WarehouseIcon } from "lucide-react";

type Tab = "levels" | "counts" | "adjustments" | "movements" | "transfers";
type ReorderWay = "warehouse" | "supplier" | "supplier-warehouse";
type Filter = "" | "low" | "out" | "attention";

const REASONS: { value: string; label: string; sign: 1 | -1 }[] = [
  { value: "DAMAGE", label: "Damaged", sign: -1 },
  { value: "EXPIRED", label: "Expired", sign: -1 },
  { value: "LOSS", label: "Lost / missing", sign: -1 },
  { value: "THEFT", label: "Theft", sign: -1 },
  { value: "INTERNAL_USE", label: "Used in the business", sign: -1 },
  { value: "FOUND", label: "Found / extra stock", sign: 1 },
  { value: "CORRECTION", label: "Count correction", sign: 1 },
];

export function Stock() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const [warehouse] = useWarehouse();
  const [tab, setTab] = useState<Tab>((params.get("tab") as Tab) || "levels");
  // A link to a tab (for example from a notification) switches to it even when the screen is already open.
  const linkedTab = params.get("tab") as Tab | null;
  const [seenTab, setSeenTab] = useState(linkedTab);
  if (linkedTab !== seenTab) {
    setSeenTab(linkedTab);
    if (linkedTab) setTab(linkedTab);
  }
  const [filter, setFilter] = useState<Filter>((params.get("filter") as Filter) || "");
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const [adjust, setAdjust] = useState<StockRow | "new" | null>(null);
  const [opening, setOpening] = useState(false);
  const [reorder, setReorder] = useState<ReorderWay | "choose" | null>(null);
  const { me } = useUserSession();
  const storage = me?.storageWarehouses ?? [];
  // Three ways to re-order: refill this shop from the warehouse, order from a supplier for this shop, or (the owner) for the warehouse.
  const ways: ReorderWay[] = [
    ...(me?.hasWarehouse && can("inventory.transfer") ? ["warehouse" as const] : []),
    ...(can("purchases.create") ? ["supplier" as const] : []),
    ...(can("warehouse.manage") && storage.length ? ["supplier-warehouse" as const] : []),
  ];
  const startReorder = () => setReorder(ways.length === 1 ? ways[0] : "choose");
  const term = useDebounced(q, 250);
  const wid = warehouse?.id;

  const summary = useQuery({ queryKey: ["stock-summary", wid], queryFn: () => get<{ products: number; outOfStock: number; lowStock: number; value?: number }>(`/api/inventory/summary?warehouseId=${wid}`), enabled: !!wid });
  const levels = useQuery({
    queryKey: ["stock", wid, filter, term, page],
    queryFn: () => get<Page<StockRow>>(`/api/inventory/stock?warehouseId=${wid}&filter=${filter}&q=${encodeURIComponent(term)}&page=${page}&size=30`),
    enabled: !!wid && tab === "levels",
  });
  const chooseFilter = (f: Filter) => { setFilter(f); setPage(0); setParams(f ? { filter: f } : {}); };

  if (!warehouse) return <Alert tone="warning">No store is available to your account.</Alert>;
  return (
    <>
      <PageHeader title="Stock" description="Quantities on hand in each store, every movement in and out, and what needs re-ordering."
        actions={<>
          <WarehouseSelect />
          {ways.length > 0 && <Button variant="secondary" onClick={startReorder}><RefreshCcw className="size-4" />Re-order</Button>}
          <PdfButtons printLabel="Stock list" source={async () => {
            const all = await get<Page<StockRow>>(`/api/inventory/stock?warehouseId=${warehouse.id}&filter=${filter}&q=${encodeURIComponent(term)}&page=0&size=2000`);
            const costs = all.items.some((r) => r.value != null);
            return reportPdf({ kind: "INVENTORY_REPORT", title: `Stock in ${warehouse.name}`,
              subtitle: `${{ "": "All products", attention: "Needs attention", low: "Low stock", out: "Out of stock" }[filter]} · ${all.items.length} products`,
              blocks: [{ type: "table", columns: [{ label: "Product", weight: 6, main: true }, { label: "On hand", align: "RIGHT", weight: 2 }, { label: "Available", align: "RIGHT", weight: 2 },
                { label: "Re-order at", align: "RIGHT", weight: 2 }, ...(costs ? [{ label: "Value", align: "RIGHT" as const, weight: 3 }] : []), { label: "Status", weight: 2 }],
              lines: all.items.map((r) => ({ cells: [`${r.name}\n${r.sku}`, `${Number(r.quantity)} ${r.unitCode}`, String(Number(r.available)), Number(r.reorderLevel) ? String(Number(r.reorderLevel)) : "—",
                ...(costs ? [money(r.value ?? 0)] : []), r.stockStatus === "OK" ? "In stock" : r.stockStatus === "LOW" ? "Low" : "Out"], style: r.stockStatus === "OUT" ? "BOLD" as const : undefined })) }] });
          }} />
          {can("inventory.adjust", "products.manage") && <Link to="/app/stock/sheet"><Button variant="secondary"><ClipboardList className="size-4" />Set stock &amp; levels</Button></Link>}
          {can("inventory.adjust", "inventory.import") && <Button variant="secondary" onClick={() => setOpening(true)}><PackagePlus className="size-4" />Opening stock</Button>}
          {can("inventory.adjust") && <Button onClick={() => setAdjust("new")}><SlidersHorizontal className="size-4" />Adjust stock</Button>}
        </>} />

      <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Stat label="Products tracked" value={summary.data?.products ?? "—"} />
        <button className="text-left" onClick={() => { setTab("levels"); chooseFilter("out"); }}><Stat label="Out of stock" value={summary.data?.outOfStock ?? "—"} tone={summary.data?.outOfStock ? "red" : undefined} hint="Click to see them" /></button>
        <button className="text-left" onClick={() => { setTab("levels"); chooseFilter("low"); }}><Stat label="Low stock" value={summary.data?.lowStock ?? "—"} hint="At or below re-order level" /></button>
        <Stat label="Stock value (at cost)" value={summary.data?.value != null ? money(summary.data.value) : "—"} />
      </div>

      <Tabs value={tab} onChange={(t) => { setTab(t); setPage(0); }} tabs={[
        { value: "levels", label: "Stock levels" },
        { value: "counts", label: "Stock counts (audit)", hidden: !can("inventory.stocktake", "inventory.stocktake_approve") },
        { value: "adjustments", label: "Adjustments", hidden: !can("inventory.adjust", "inventory.movements") },
        { value: "movements", label: "Movements", hidden: !can("inventory.movements") },
        { value: "transfers", label: "From the warehouse", hidden: !me?.hasWarehouse || !can("inventory.transfer", "inventory.view") },
      ]} />

      {tab === "levels" && (
        <Card>
          <div className="mb-4 flex flex-wrap items-center gap-2">
            <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search products" />
            {([["", "All"], ["attention", "Needs attention"], ["low", "Low"], ["out", "Out of stock"]] as [Filter, string][]).map(([v, l]) => (
              <button key={v} onClick={() => chooseFilter(v)} className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", filter === v ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>{l}</button>
            ))}
          </div>
          {levels.isLoading ? <Spinner /> : (
            <Table empty={levels.data?.items.length === 0 && <p className="py-10 text-center text-slate">{filter ? "Nothing here. Stock is in good shape." : "No stocked products yet."}</p>}
              head={<><Th>Product</Th><Th right>On hand</Th><Th right>Available</Th><Th right>On order</Th><Th right>Re-order at</Th><Th right>Value</Th><Th>Status</Th><Th /></>}>
              {levels.data?.items.map((r) => (
                <tr key={r.productId}>
                  <td><p className="font-semibold text-navy">{r.name}</p><p className="text-xs text-slate">{r.sku}{r.categoryName ? ` · ${r.categoryName}` : ""}</p><ShelfExpiry item={r} unit={r.unitCode} /></td>
                  <td className={clsx("num text-right font-semibold", r.stockStatus === "OUT" ? "text-danger" : r.stockStatus === "LOW" ? "text-[#9a6b00]" : "text-navy")}>{Number(r.quantity)} {r.unitCode}</td>
                  <td className="num text-right">{Number(r.available)}</td>
                  <td className="num text-right text-slate">{Number(r.onOrder) || "—"}</td>
                  <td className="num text-right text-slate">{Number(r.reorderLevel) || "—"}</td>
                  <td className="num text-right">{r.value != null ? money(r.value) : "—"}</td>
                  <td><Badge tone={statusTone(r.stockStatus)}>{r.stockStatus === "OK" ? "In stock" : r.stockStatus === "LOW" ? "Low" : "Out"}</Badge></td>
                  <td className="text-right">{can("inventory.adjust") && <Button size="sm" variant="secondary" onClick={() => setAdjust(r)}>Adjust</Button>}</td>
                </tr>
              ))}
            </Table>
          )}
          {levels.data && <Pager page={page} size={30} total={levels.data.total} onChange={setPage} />}
        </Card>
      )}
      {tab === "counts" && <StockCounts key={warehouse.id} warehouseId={warehouse.id} warehouseName={warehouse.name} />}
      {tab === "adjustments" && <AdjustmentList />}
      {tab === "movements" && <MovementList warehouseId={warehouse.id} />}
      {tab === "transfers" && <TransfersPanel />}

      {adjust && <AdjustDialog warehouseId={warehouse.id} warehouseName={warehouse.name} row={adjust === "new" ? null : adjust} onClose={() => setAdjust(null)} />}
      {opening && <OpeningDialog warehouseId={warehouse.id} warehouseName={warehouse.name} onClose={() => setOpening(false)} />}
      {reorder === "choose" && <ReorderChooser ways={ways} shopName={warehouse.name} warehouseName={storage[0]?.name} onChoose={setReorder} onClose={() => setReorder(null)} />}
      <RefillFromWarehouseDialog open={reorder === "warehouse"} shopId={warehouse.id} shopName={warehouse.name} onClose={() => setReorder(null)} />
      <ReorderDialog open={reorder === "supplier"} warehouseId={warehouse.id} title={`Order from suppliers for ${warehouse.name}`} onClose={() => setReorder(null)} />
      {storage[0] && <ReorderDialog open={reorder === "supplier-warehouse"} warehouseId={storage[0].id} title={`Order from suppliers into ${storage[0].name}`} onClose={() => setReorder(null)} />}
    </>
  );
}

function AdjustmentList() {
  const [page, setPage] = useState(0);
  const list = useQuery({ queryKey: ["adjustments", page], queryFn: () => get<Page<{ id: number; adjustmentNo: string; adjustmentDate: string; reason: string; notes: string | null; totalValue: number; warehouseName: string; createdByName: string | null; lineCount: number }>>(`/api/inventory/adjustments?page=${page}&size=30`) });
  return (
    <Card>
      {list.isLoading ? <Spinner /> : (
        <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No adjustments yet.</p>}
          head={<><Th>Number</Th><Th>Date</Th><Th>Reason</Th><Th>Store</Th><Th right>Lines</Th><Th right>Value</Th><Th>By</Th></>}>
          {list.data?.items.map((a) => (
            <tr key={a.id}>
              <td className="font-semibold text-navy">{a.adjustmentNo}</td><td>{date(a.adjustmentDate)}</td>
              <td><Badge tone={a.reason === "OPENING" || a.reason === "FOUND" ? "green" : a.reason === "CORRECTION" ? "navy" : "red"}>{titleCase(a.reason)}</Badge>{a.notes && <p className="mt-0.5 text-xs text-slate">{a.notes}</p>}</td>
              <td>{a.warehouseName}</td><td className="num text-right">{a.lineCount}</td><td className="num text-right">{money(a.totalValue)}</td><td className="text-slate">{a.createdByName}</td>
            </tr>
          ))}
        </Table>
      )}
      {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
    </Card>
  );
}

interface Movement {
  id: number; movementType: string; movementDate: string; productName: string; sku: string; unitCode: string; warehouseName: string;
  quantity: number; value: number; unitCost: number; balanceQuantity: number; sourceType: string; sourceId: number; sourceNumber: string | null; notes: string | null; createdAt: string; createdByName: string | null;
}

function sourceLink(m: Movement) {
  if (m.sourceType === "SALE") return `/app/sales/${m.sourceId}`;
  if (m.sourceType === "TRANSFER") return `/app/stock?tab=transfers&id=${m.sourceId}`;
  return null;
}

export function MovementList({ warehouseId }: { warehouseId: number }) {
  const [page, setPage] = useState(0);
  const [type, setType] = useState("");
  const list = useQuery({ queryKey: ["movements", warehouseId, type, page], queryFn: () => get<Page<Movement>>(`/api/inventory/movements?warehouseId=${warehouseId}&type=${type}&page=${page}&size=40`) });
  return (
    <Card>
      <div className="mb-4">
        <select className="input w-auto" value={type} onChange={(e) => { setType(e.target.value); setPage(0); }} aria-label="Movement type">
          <option value="">All movements</option>
          {["OPENING", "PURCHASE_RECEIPT", "SALE", "SALE_CANCEL", "TRANSFER_IN", "TRANSFER_OUT", "ADJUSTMENT_IN", "ADJUSTMENT_OUT", "DAMAGE"].map((t) => <option key={t} value={t}>{titleCase(t)}</option>)}
        </select>
      </div>
      {list.isLoading ? <Spinner /> : (
        <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No movements.</p>}
          head={<><Th>When</Th><Th>Product</Th><Th>Type</Th><Th>Document</Th><Th right>In / out</Th><Th right>Balance</Th><Th right>Unit cost</Th><Th>By</Th></>}>
          {list.data?.items.map((m) => {
            const link = sourceLink(m);
            return (
              <tr key={m.id}>
                <td className="whitespace-nowrap text-slate">{dateTime(m.createdAt)}</td>
                <td><p className="font-medium text-navy">{m.productName}</p><p className="text-xs text-slate">{m.sku}</p></td>
                <td><Badge tone={Number(m.quantity) >= 0 ? "green" : "red"}>{titleCase(m.movementType)}</Badge></td>
                <td>{link ? <Link to={link} className="font-medium text-emerald-600 hover:underline">{m.sourceNumber}</Link> : m.sourceNumber}</td>
                <td className={clsx("num text-right font-semibold", Number(m.quantity) >= 0 ? "text-emerald-600" : "text-danger")}>{Number(m.quantity) > 0 ? "+" : ""}{Number(m.quantity)} {m.unitCode}</td>
                <td className="num text-right">{Number(m.balanceQuantity)}</td>
                <td className="num text-right text-slate">{money(m.unitCost)}</td>
                <td className="text-slate">{m.createdByName}</td>
              </tr>
            );
          })}
        </Table>
      )}
      {list.data && <Pager page={page} size={40} total={list.data.total} onChange={setPage} />}
    </Card>
  );
}

// ------------------------------------------------------------------ adjustments and opening stock

interface AdjLine {
  productId: number; name: string; unitCode: string; onHand: number; sign: 1 | -1; quantity: string; unitCost: string;
}

export function AdjustDialog({ warehouseId, warehouseName, row, onClose }: { warehouseId: number; warehouseName: string; row: StockRow | null; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [reason, setReason] = useState("DAMAGE");
  const [notes, setNotes] = useState("");
  const [day, setDay] = useState(today());
  const [key] = useState(newKey);
  const sign = REASONS.find((r) => r.value === reason)!.sign;
  const [lines, setLines] = useState<AdjLine[]>(() => row ? [{ productId: row.productId, name: row.name, unitCode: row.unitCode, onHand: Number(row.quantity), sign: -1, quantity: "", unitCost: "" }] : []);
  const add = (p: Product) => setLines((l) => l.some((x) => x.productId === p.id) ? l : [...l, { productId: p.id, name: p.name, unitCode: p.unitCode, onHand: Number(p.available), sign, quantity: "", unitCost: "" }]);
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/inventory/adjustments", {
      idempotencyKey: key,
      body: {
        warehouseId, reason, notes: notes || undefined, date: day,
        lines: lines.map((l) => ({ productId: l.productId, quantity: l.sign * Number(l.quantity), unitCost: l.sign > 0 && l.unitCost ? Number(l.unitCost) : undefined })),
      },
    }),
    onSuccess: (r) => {
      ["stock", "stock-summary", "adjustments", "movements", "products", "alerts"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `Stock adjusted · ${r.number}` });
      onClose();
    },
  });
  const valid = lines.length > 0 && lines.every((l) => Number(l.quantity) > 0);
  return (
    <Dialog open onClose={onClose} title={`Adjust stock · ${warehouseName}`} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!valid} onClick={() => save.mutate()}>Post adjustment</Button></>}>
      <div className="grid gap-4 sm:grid-cols-3">
        <Select label="Reason" value={reason} onChange={(e) => { const r = REASONS.find((x) => x.value === e.target.value)!; setReason(r.value); setLines((ls) => ls.map((l) => ({ ...l, sign: r.sign }))); }}>
          {REASONS.map((r) => <option key={r.value} value={r.value}>{r.label}</option>)}
        </Select>
        <Input label="Date" type="date" value={day} onChange={(e) => setDay(e.target.value)} max={today()} />
        <Input label="Notes" value={notes} onChange={(e) => setNotes(e.target.value)} placeholder="What happened?" />
      </div>
      <div className="mt-4"><ProductPicker onPick={add} warehouseId={warehouseId} placeholder="Add a product to adjust" /></div>
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
      <ul className="mt-3 divide-y divide-line rounded-xl ring-1 ring-line">
        {lines.length === 0 && <li className="px-4 py-6 text-center text-sm text-slate">Add the products whose count is changing.</li>}
        {lines.map((l, i) => (
          <li key={l.productId} className="flex flex-wrap items-center gap-3 px-4 py-3">
            <div className="min-w-40 flex-1"><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.onHand} {l.unitCode} on hand</p></div>
            <div className="flex overflow-hidden rounded-lg ring-1 ring-line">
              {([-1, 1] as const).map((s) => (
                <button key={s} type="button" onClick={() => setLines((ls) => ls.map((x, j) => j === i ? { ...x, sign: s } : x))}
                  className={clsx("px-3 py-1.5 text-sm font-semibold", l.sign === s ? (s < 0 ? "bg-danger text-white" : "bg-emerald text-white") : "bg-white text-slate")}>{s < 0 ? "Remove" : "Add"}</button>
              ))}
            </div>
            <NumInput label={`Quantity of ${l.name}`} value={l.quantity} onChange={(v) => setLines((ls) => ls.map((x, j) => j === i ? { ...x, quantity: v } : x))} className="w-24" />
            {l.sign > 0 && <NumInput label={`Unit cost of ${l.name}`} value={l.unitCost} onChange={(v) => setLines((ls) => ls.map((x, j) => j === i ? { ...x, unitCost: v } : x))} className="w-28" />}
            <span className="num w-24 text-right text-sm text-slate">→ {Math.max(0, l.onHand + l.sign * (Number(l.quantity) || 0))}</span>
            <button type="button" onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))} className="rounded-lg p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.name}`}><Trash2 className="size-4" /></button>
          </li>
        ))}
      </ul>
      <p className="mt-3 text-xs text-slate">Removals are costed at the average cost and posted to stock losses; additions use the cost you enter (or the average cost) and are posted as stock gains.</p>
    </Dialog>
  );
}

export function OpeningDialog({ warehouseId, warehouseName, onClose }: { warehouseId: number; warehouseName: string; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [key] = useState(newKey);
  const [lines, setLines] = useState<{ productId: number; name: string; unitCode: string; quantity: string; unitCost: string }[]>([]);
  const save = useMutation({
    mutationFn: () => api<DocRef>("POST", "/api/inventory/opening", { idempotencyKey: key, body: { warehouseId, lines: lines.map((l) => ({ productId: l.productId, quantity: Number(l.quantity), unitCost: Number(l.unitCost) })) } }),
    onSuccess: (r) => {
      ["stock", "stock-summary", "adjustments", "movements", "products"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `Opening stock recorded · ${r.number}` });
      onClose();
    },
  });
  const valid = lines.length > 0 && lines.every((l) => Number(l.quantity) > 0 && l.unitCost !== "");
  return (
    <Dialog open onClose={onClose} title={`Opening stock · ${warehouseName}`} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} disabled={!valid} onClick={() => save.mutate()}>Record opening stock</Button></>}>
      <p className="mb-3 text-sm text-slate">Enter what you already had before using InventryPro. It is valued at the cost you give and balanced against opening equity.</p>
      <ProductPicker warehouseId={warehouseId} onPick={(p) => setLines((l) => l.some((x) => x.productId === p.id) ? l : [...l, { productId: p.id, name: p.name, unitCode: p.unitCode, quantity: "", unitCost: String(p.purchasePrice ?? "") }])} />
      {save.error && <div className="mt-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
      <ul className="mt-3 divide-y divide-line rounded-xl ring-1 ring-line">
        {lines.length === 0 && <li className="px-4 py-6 text-center text-sm text-slate">Add products to set their opening quantity.</li>}
        {lines.map((l, i) => (
          <li key={l.productId} className="flex flex-wrap items-center gap-3 px-4 py-3">
            <p className="min-w-40 flex-1 font-medium text-navy">{l.name}</p>
            <label className="flex items-center gap-2 text-sm text-slate">Qty <NumInput label={`Quantity of ${l.name}`} value={l.quantity} onChange={(v) => setLines((ls) => ls.map((x, j) => j === i ? { ...x, quantity: v } : x))} className="w-24" /> {l.unitCode}</label>
            <label className="flex items-center gap-2 text-sm text-slate">Cost ₦<NumInput label={`Cost of ${l.name}`} value={l.unitCost} onChange={(v) => setLines((ls) => ls.map((x, j) => j === i ? { ...x, unitCost: v } : x))} className="w-28" /></label>
            <button type="button" onClick={() => setLines((ls) => ls.filter((_, j) => j !== i))} className="rounded-lg p-1.5 text-slate hover:text-danger" aria-label={`Remove ${l.name}`}><Trash2 className="size-4" /></button>
          </li>
        ))}
      </ul>
    </Dialog>
  );
}

// ------------------------------------------------------------------ re-order

interface ReorderLine extends ReorderRow {
  include: boolean;
  qty: string;
  price: string;
  supplier: string;
}

/** Products at or below their re-order level, or the one product given, turned into purchase orders, one per supplier. */
export function ReorderDialog({ open, warehouseId, onClose, title, only }: { open: boolean; warehouseId: number; onClose: () => void; title?: string; only?: { productId: number } }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [all, setAll] = useState(!!only);
  const [find, setFind] = useState("");
  const [expected, setExpected] = useState(addDays(today(), 7));
  const [approve, setApprove] = useState(can("purchases.approve"));
  const [edits, setEdits] = useState<Record<number, Partial<ReorderLine>>>({});
  const [created, setCreated] = useState<DocRef[] | null>(null);
  const [key, setKey] = useState(newKey);
  const rows = useQuery({ queryKey: ["reorder", warehouseId, all], queryFn: () => get<ReorderRow[]>(`/api/inventory/reorder?warehouseId=${warehouseId}&all=${all}`), enabled: open });
  const suppliers = useQuery({ queryKey: ["suppliers", "all"], queryFn: () => get<Page<Supplier>>("/api/suppliers?size=200&status=ACTIVE"), enabled: open });
  const lines: ReorderLine[] = (rows.data ?? []).filter((r) => !only || r.productId === only.productId).map((r) => ({
    ...r, include: !!only || !all || r.due, qty: String(r.suggestedQuantity), price: String(r.unitPrice), supplier: r.supplierId ? String(r.supplierId) : "", ...edits[r.productId],
  }));
  const chosen = lines.filter((l) => l.include);
  const term = find.trim().toLowerCase();
  const visible = lines.filter((l) => !term || l.name.toLowerCase().includes(term) || l.sku.toLowerCase().includes(term));
  const missingSupplier = chosen.some((l) => !l.supplier);
  const total = chosen.reduce((s, l) => s + (Number(l.qty) || 0) * (Number(l.price) || 0), 0);
  const edit = (id: number, patch: Partial<ReorderLine>) => setEdits((e) => ({ ...e, [id]: { ...e[id], ...patch } }));

  const save = useMutation({
    mutationFn: () => api<{ orders: DocRef[] }>("POST", "/api/purchases/orders/reorder", {
      idempotencyKey: key,
      body: { warehouseId, expectedDate: expected, approve, lines: chosen.map((l) => ({ productId: l.productId, supplierId: Number(l.supplier), quantity: Number(l.qty), unitPrice: Number(l.price) })) },
    }),
    onSuccess: (r) => {
      setCreated(r.orders);
      setEdits({});
      setKey(newKey());
      ["purchase-orders", "reorder", "stock", "warehouse-stock", "alerts"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `${r.orders.length} purchase order${r.orders.length === 1 ? "" : "s"} raised` });
    },
  });
  const close = () => { setCreated(null); onClose(); };

  return (
    <Dialog open={open} onClose={close} title={title ?? "Re-order stock"} size="xl"
      footer={created ? <Button onClick={close}>Done</Button> : <>
        <span className="mr-auto self-center text-sm text-slate">{chosen.length} item{chosen.length === 1 ? "" : "s"} · <span className="num font-semibold text-navy">{money(total)}</span> before VAT</span>
        <Button variant="secondary" onClick={close}>Cancel</Button>
        <Button loading={save.isPending} disabled={chosen.length === 0 || missingSupplier || chosen.some((l) => !(Number(l.qty) > 0))} onClick={() => save.mutate()}>
          <ClipboardList className="size-4" />Raise purchase orders
        </Button>
      </>}>
      {created ? (
        <div className="space-y-3">
          <Alert tone="success" title="Purchase orders raised">{approve ? "They are approved and ready to send to suppliers." : "They are saved as drafts awaiting approval."}</Alert>
          <ul className="divide-y divide-line rounded-xl ring-1 ring-line">
            {created.map((o) => <li key={o.id} className="flex items-center justify-between px-4 py-3"><span className="font-semibold text-navy">{o.number}</span><Link to={`/app/purchasing/${o.id}`} onClick={close} className="font-semibold text-emerald-600 hover:underline">Open →</Link></li>)}
          </ul>
        </div>
      ) : (
        <>
          <div className="mb-4 flex flex-wrap items-end gap-4">
            <div className="w-44"><Input label="Expected delivery" type="date" value={expected} onChange={(e) => setExpected(e.target.value)} min={today()} /></div>
            {!only && <div className="pb-2"><Toggle checked={all} onChange={(v) => { setAll(v); setEdits({}); setFind(""); }} label="Show all products" /></div>}
            {can("purchases.approve") && <div className="pb-2"><Toggle checked={approve} onChange={setApprove} label="Approve now" /></div>}
          </div>
          {save.error && <div className="mb-3"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
          {all && !only && <div className="mb-4"><SearchBox value={find} onChange={setFind} placeholder="Find a product to order" /></div>}
          {rows.isLoading ? <Spinner /> : lines.length === 0 ? (
            <p className="rounded-xl bg-emerald-50 px-4 py-8 text-center text-emerald-600">Nothing is at or below its re-order level. Turn on "Show all products" to order anything else.</p>
          ) : (
            <div className="overflow-x-auto rounded-xl ring-1 ring-line">
              <table className="w-full min-w-[820px] text-sm">
                <thead><tr className="border-b border-line bg-cloud/60"><th className="w-10 py-2.5 pl-4" /><th className="table-head">Product</th><th className="table-head text-right">On hand</th><th className="table-head text-right">On order</th><th className="table-head">Supplier</th><th className="table-head text-right">Quantity</th><th className="table-head text-right">Unit price</th><th className="table-head pr-4 text-right">Amount</th></tr></thead>
                <tbody>
                  {visible.map((l) => (
                    <tr key={l.productId} className={clsx("border-b border-line/70 last:border-0", !l.include && "opacity-50")}>
                      <td className="pl-4"><input type="checkbox" checked={l.include} onChange={(e) => edit(l.productId, { include: e.target.checked })} aria-label={`Order ${l.name}`} /></td>
                      <td className="py-2.5"><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku} · re-order at {Number(l.reorderLevel)}</p></td>
                      <td className={clsx("num text-right font-semibold", Number(l.quantity) <= 0 ? "text-danger" : "text-[#9a6b00]")}>{Number(l.quantity)} {l.unitCode}</td>
                      <td className="num text-right text-slate">{Number(l.onOrder) || "—"}</td>
                      <td className="px-2">
                        <select className={clsx("input py-1.5 text-sm", l.include && !l.supplier && "input-error")} value={l.supplier} onChange={(e) => edit(l.productId, { supplier: e.target.value })} aria-label={`Supplier for ${l.name}`}>
                          <option value="">Choose supplier…</option>
                          {suppliers.data?.items.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
                        </select>
                      </td>
                      <td className="px-2"><NumInput label={`Quantity of ${l.name}`} value={l.qty} onChange={(v) => edit(l.productId, { qty: v })} className="ml-auto w-24" /></td>
                      <td className="px-2"><NumInput label={`Price of ${l.name}`} value={l.price} onChange={(v) => edit(l.productId, { price: v })} className="ml-auto w-28" /></td>
                      <td className="num pr-4 text-right font-medium">{money((Number(l.qty) || 0) * (Number(l.price) || 0))}</td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>
          )}
          {suppliers.data?.items.length === 0 && <p className="mt-3 text-sm text-danger">Add a supplier first under <Link to="/app/suppliers?new=1" className="font-semibold underline" onClick={close}>Suppliers</Link>.</p>}
          {missingSupplier && chosen.length > 0 && <p className="mt-3 text-sm text-danger">Choose a supplier for every ticked item. Set a preferred supplier on the product to fill this in automatically next time.</p>}
        </>
      )}
    </Dialog>
  );
}

/** Re-ordering three ways. Ordering into the warehouse is the owner's alone. */
function ReorderChooser({ ways, shopName, warehouseName, onChoose, onClose }: {
  ways: ReorderWay[]; shopName: string; warehouseName?: string; onChoose: (w: ReorderWay) => void; onClose: () => void;
}) {
  const can = useCan();
  const options: { way: ReorderWay; icon: typeof Store; title: string; body: string }[] = [
    { way: "warehouse", icon: WarehouseIcon, title: "Refill from the warehouse",
      body: can("warehouse.manage") ? `Send goods the warehouse holds to ${shopName}. The shop confirms what arrives.`
        : `Ask the owner to send goods from the warehouse to ${shopName}. You confirm what arrives.` },
    { way: "supplier", icon: Store, title: "Order from a supplier for this shop", body: `Purchase orders delivered straight to ${shopName}.` },
    { way: "supplier-warehouse", icon: Building2, title: "Order from a supplier for the warehouse",
      body: `Purchase orders delivered to ${warehouseName ?? "the warehouse"}, based on the warehouse re-order levels. Only you see this.` },
  ];
  return (
    <Dialog open onClose={onClose} title="How do you want to re-order?">
      <div className="space-y-2">
        {options.filter((o) => ways.includes(o.way)).map((o) => (
          <button key={o.way} onClick={() => onChoose(o.way)} className="flex w-full items-start gap-3 rounded-xl p-4 text-left ring-1 ring-line transition hover:bg-cloud hover:ring-navy/30">
            <o.icon className="mt-0.5 size-5 shrink-0 text-emerald-600" aria-hidden />
            <span><span className="block font-semibold text-navy">{o.title}</span><span className="text-sm text-slate">{o.body}</span></span>
          </button>
        ))}
      </div>
    </Dialog>
  );
}
