import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ClipboardList, PackagePlus, RefreshCcw, SlidersHorizontal, Truck, Warehouse as WarehouseIcon } from "lucide-react";
import { useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { NumInput, SearchBox, Table, Tabs, Th, useDebounced, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, Stat, Toggle } from "../../components/ui";
import { api, errorMessage, get, post, put } from "../../lib/api";
import { date, money, newKey } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { DocRef } from "../../lib/types";
import { AdjustDialog, MovementList, OpeningDialog, ReorderDialog } from "./Stock";
import { StockCounts } from "./StockCounts";
import { useBranches } from "./Team";
import { TransfersPanel } from "./Transfers";
import { PdfButtons } from "../../components/PdfButtons";
import { reportPdf } from "../../lib/pdf";

interface StockItem {
  productId: number; sku: string; name: string; unitCode: string; quantity: number; value: number; reorderLevel: number; reorderQuantity: number;
  shopReorderLevel: number; inShops: number; inTransit: number; onOrder: number; lastReceivedOn: string | null; status: "OK" | "LOW" | "OUT" | "NONE";
}
interface StockResponse { items: StockItem[]; summary: { products: number; held?: number; units: number; value: number; low: number; out: number } }
interface RefillRow {
  shopId: number; shopName: string; branchId: number; branchName: string; productId: number; sku: string; name: string; unitCode: string; allowsFraction: boolean;
  reorderLevel: number; reorderQuantity: number; shopQuantity: number; warehouseQuantity: number; incoming: number; requested: number; suggestedQuantity: number;
}

type Tab = "stock" | "send" | "transfers" | "counts" | "movements";
const n = (v: unknown) => Number(v ?? 0) || 0;
const qty = (v: unknown) => String(Number(v ?? 0));

/** The owner's warehouse: stock not yet in the shops, its own reorder levels, sending goods to shops, and transfers. */
export function Warehouse() {
  const { me } = useUserSession();
  const [params, setParams] = useSearchParams();
  const stores = me?.storageWarehouses ?? [];
  const [chosen, setChosen] = useState<number | null>(null);
  const current = stores.find((w) => w.id === chosen) ?? stores[0];
  const [tab, setTab] = useState<Tab>((params.get("tab") as Tab) || "stock");
  const [dialog, setDialog] = useState<"new" | "opening" | "order" | "adjust" | null>(null);
  const stock = useQuery({ queryKey: ["warehouse-stock", current?.id, ""], queryFn: () => get<StockResponse>(`/api/warehouse/${current!.id}/stock`), enabled: !!current });
  const choose = (t: Tab) => { setTab(t); setParams(t === "stock" ? {} : { tab: t }, { replace: true }); };

  if (!current) return <><PageHeader title="Warehouse" description="Stock kept for your shops, which only you can see." /><NewWarehouse first /></>;
  const s = stock.data?.summary;
  return (
    <>
      <PageHeader title="Warehouse" description="Stock kept for your shops. Only you see it: shops ask it for stock and confirm what arrives."
        actions={<>
          {stores.length > 1 ? (
            <select className="input w-auto" aria-label="Warehouse" value={current.id} onChange={(e) => setChosen(Number(e.target.value))}>
              {stores.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}
            </select>
          ) : <span className="rounded-xl bg-white px-3 py-2 text-sm font-medium text-slate ring-1 ring-line">{current.name}</span>}
          <Button variant="secondary" onClick={() => setDialog("order")}><RefreshCcw className="size-4" />Order from supplier</Button>
          <Link to="/app/stock/sheet"><Button variant="secondary"><ClipboardList className="size-4" />Set stock &amp; levels</Button></Link>
          <Button variant="secondary" onClick={() => setDialog("opening")}><PackagePlus className="size-4" />Opening stock</Button>
          <Button variant="secondary" onClick={() => setDialog("adjust")}><SlidersHorizontal className="size-4" />Adjust</Button>
          <PdfButtons printLabel="Stock list" source={async () => {
            const all = await get<StockResponse>(`/api/warehouse/${current.id}/stock`);
            return reportPdf({ kind: "INVENTORY_REPORT", title: `Stock in ${current.name}`, subtitle: `${all.summary.products} products · ${qty(all.summary.units)} units · ${money(all.summary.value)} at cost`,
              blocks: [{ type: "table", columns: [{ label: "Product", weight: 6, main: true }, { label: "In warehouse", align: "RIGHT", weight: 2 }, { label: "Re-order at", align: "RIGHT", weight: 2 },
                { label: "In shops", align: "RIGHT", weight: 2 }, { label: "On the way", align: "RIGHT", weight: 2 }, { label: "On order", align: "RIGHT", weight: 2 }, { label: "Value", align: "RIGHT", weight: 3 }],
              lines: all.items.map((r) => ({ cells: [`${r.name}\n${r.sku}`, `${qty(r.quantity)} ${r.unitCode}`, n(r.reorderLevel) ? qty(r.reorderLevel) : "—", qty(r.inShops), n(r.inTransit) ? qty(r.inTransit) : "—",
                n(r.onOrder) ? qty(r.onOrder) : "—", money(r.value)], style: r.status === "OUT" ? "BOLD" as const : undefined })) }] });
          }} />
          <Button variant="ghost" onClick={() => setDialog("new")}><WarehouseIcon className="size-4" />Add warehouse</Button>
        </>} />

      <div className="mb-6 grid gap-4 sm:grid-cols-2 lg:grid-cols-4">
        <Stat label="Products in the warehouse" value={s?.products ?? "—"} hint={s ? `${qty(s.held)} in stock now · ${qty(s.units)} units` : undefined} />
        <button className="text-left" onClick={() => choose("stock")}><Stat label="Low in the warehouse" value={s?.low ?? "—"} tone={s?.low ? "gold" : undefined} hint="At or below the warehouse re-order level" /></button>
        <button className="text-left" onClick={() => choose("stock")}><Stat label="Finished" value={s?.out ?? "—"} tone={s?.out ? "red" : undefined} hint="Order more from the supplier" /></button>
        <Stat label="Value (at cost)" value={s ? money(s.value) : "—"} />
      </div>

      <Tabs value={tab} onChange={choose} tabs={[
        { value: "stock", label: "Stock in the warehouse" },
        { value: "send", label: "Send to shops" },
        { value: "transfers", label: "Transfers" },
        { value: "counts", label: "Audit (stock count)" },
        { value: "movements", label: "All movements" },
      ]} />
      {tab === "stock" && <StockTab warehouseId={current.id} />}
      {tab === "send" && <SendTab warehouseId={current.id} onSent={() => choose("transfers")} />}
      {tab === "transfers" && <TransfersPanel owner />}
      {tab === "counts" && <StockCounts key={current.id} warehouseId={current.id} warehouseName={current.name} />}
      {tab === "movements" && <MovementList warehouseId={current.id} />}

      {dialog === "new" && <Dialog open onClose={() => setDialog(null)} title="Add a warehouse"><NewWarehouse onDone={() => setDialog(null)} /></Dialog>}
      {dialog === "opening" && <OpeningDialog warehouseId={current.id} warehouseName={current.name} onClose={() => setDialog(null)} />}
      {dialog === "adjust" && <AdjustDialog warehouseId={current.id} warehouseName={current.name} row={null} onClose={() => setDialog(null)} />}
      <ReorderDialog open={dialog === "order"} warehouseId={current.id} title={`Order from suppliers into ${current.name}`} onClose={() => setDialog(null)} />
    </>
  );
}

function NewWarehouse({ first, onDone }: { first?: boolean; onDone?: () => void }) {
  const branches = useBranches();
  const { reload } = useUserSession();
  const qc = useQueryClient();
  const [name, setName] = useState("Central Warehouse");
  const [code, setCode] = useState("WAREHOUSE");
  const [branch, setBranch] = useState<string>("");
  const active = branches.data?.filter((b) => b.status === "ACTIVE") ?? [];
  const branchId = branch || String(active.find((b) => b.headOffice)?.id ?? active[0]?.id ?? "");
  const save = useMutation({
    mutationFn: () => post("/api/warehouses", { branchId: Number(branchId), code, name, status: "ACTIVE", kind: "WAREHOUSE" }),
    onSuccess: async () => { await qc.invalidateQueries({ queryKey: ["branches"] }); await reload(); onDone?.(); },
  });
  const body = (
    <div className="space-y-4">
      {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      <p className="text-sm text-slate">A warehouse holds stock for your shops. Its stock is not sold from and is not shown to staff. Goods move from it to the shops by transfer, and each shop confirms what arrives.</p>
      <Input label="Name" value={name} onChange={(e) => setName(e.target.value)} />
      <Input label="Code" value={code} onChange={(e) => setCode(e.target.value.toUpperCase().replace(/[^A-Z0-9-]/g, ""))} hint="2 to 20 capital letters, digits or hyphens" />
      <Select label="Where it is (branch)" value={branchId} onChange={(e) => setBranch(e.target.value)}>
        {active.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
      </Select>
      <div className="flex justify-end gap-2">
        {onDone && <Button variant="secondary" onClick={onDone}>Cancel</Button>}
        <Button loading={save.isPending} disabled={!name || code.length < 2 || !branchId} onClick={() => save.mutate()}><WarehouseIcon className="size-4" />Create warehouse</Button>
      </div>
    </div>
  );
  return first ? <Card title="Set up your warehouse" className="max-w-xl">{body}</Card> : body;
}

function StockTab({ warehouseId }: { warehouseId: number }) {
  const [q, setQ] = useState("");
  const [only, setOnly] = useState<"" | "LOW" | "OUT">("");
  const [level, setLevel] = useState<StockItem | null>(null);
  const [order, setOrder] = useState<StockItem | null>(null);
  const term = useDebounced(q, 250);
  const stock = useQuery({ queryKey: ["warehouse-stock", warehouseId, term], queryFn: () => get<StockResponse>(`/api/warehouse/${warehouseId}/stock?q=${encodeURIComponent(term)}`) });
  const rows = (stock.data?.items ?? []).filter((r) => !only || r.status === only || (only === "LOW" && r.status === "OUT"));
  return (
    <Card>
      <div className="mb-4 flex flex-wrap items-center gap-2">
        <SearchBox value={q} onChange={setQ} placeholder="Search products" />
        {([["", "All"], ["LOW", "Low or finished"], ["OUT", "Finished"]] as const).map(([v, l]) => (
          <button key={v} onClick={() => setOnly(v)} aria-pressed={only === v}
            className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", only === v ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>{l}</button>
        ))}
      </div>
      {stock.isLoading ? <Spinner /> : (
        <Table empty={rows.length === 0 && <p className="py-10 text-center text-slate">{only ? "Nothing here." : term ? "No product matches this search." : "No products yet. Every product you add under Inventory appears here by itself."}</p>}
          head={<><Th>Product</Th><Th right>In the warehouse</Th><Th right>Re-order at</Th><Th right>In the shops</Th><Th right>On the way to shops</Th><Th right>On order</Th><Th right>Value</Th><Th>Status</Th><Th /></>}>
          {rows.map((r) => (
            <tr key={r.productId}>
              <td className="min-w-44"><p className="font-semibold text-navy">{r.name}</p><p className="text-xs text-slate">{r.sku}{r.lastReceivedOn ? ` · last in ${date(r.lastReceivedOn)}` : ""}</p></td>
              <td className={clsx("num text-right font-semibold", r.status === "OUT" ? "text-danger" : r.status === "LOW" ? "text-[#9a6b00]" : "text-navy")}>{qty(r.quantity)} {r.unitCode}</td>
              <td className="num text-right text-slate">{n(r.reorderLevel) ? `${qty(r.reorderLevel)}${n(r.reorderQuantity) ? ` (buy ${qty(r.reorderQuantity)})` : ""}` : "Not set"}</td>
              <td className="num text-right">{qty(r.inShops)}</td>
              <td className="num text-right text-slate">{n(r.inTransit) || "—"}</td>
              <td className="num text-right text-slate">{n(r.onOrder) || "—"}</td>
              <td className="num text-right">{money(r.value)}</td>
              <td className="whitespace-nowrap"><Badge tone={r.status === "OUT" ? "red" : r.status === "LOW" ? "gold" : r.status === "NONE" ? "slate" : "green"}>{r.status === "NONE" ? "Not stocked yet" : r.status === "OUT" ? "Finished" : r.status === "LOW" ? "Low" : "In stock"}</Badge></td>
              <td className="whitespace-nowrap text-right"><Button size="sm" onClick={() => setOrder(r)}>Order</Button> <Button size="sm" variant="secondary" onClick={() => setLevel(r)}>Re-order level</Button></td>
            </tr>
          ))}
        </Table>
      )}
      {level && <LevelDialog item={level} onClose={() => setLevel(null)} />}
      {order && <ReorderDialog open warehouseId={warehouseId} only={order} title={`Order ${order.name} into the warehouse`} onClose={() => setOrder(null)} />}
    </Card>
  );
}

function LevelDialog({ item, onClose }: { item: StockItem; onClose: () => void }) {
  const qc = useQueryClient();
  const [level, setLevel] = useState(n(item.reorderLevel) ? qty(item.reorderLevel) : "");
  const [buy, setBuy] = useState(n(item.reorderQuantity) ? qty(item.reorderQuantity) : "");
  const save = useMutation({
    mutationFn: () => put(`/api/warehouse/levels/${item.productId}`, { level: level === "" ? null : Number(level), quantity: buy === "" ? null : Number(buy) }),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ["warehouse-stock"] }); qc.invalidateQueries({ queryKey: ["alerts"] }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={`Warehouse re-order level: ${item.name}`}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}>
      <div className="space-y-4">
        {save.isError && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        <p className="text-sm text-slate">You are alerted when the warehouse falls to this level. The shops keep their own re-order level ({qty(item.shopReorderLevel)} {item.unitCode}).</p>
        <Input label={`Re-order when the warehouse has (${item.unitCode})`} type="number" min="0" step="any" value={level} onChange={(e) => setLevel(e.target.value)} hint="Leave blank for no alert" />
        <Input label={`Usual amount to buy (${item.unitCode})`} type="number" min="0" step="any" value={buy} onChange={(e) => setBuy(e.target.value)} />
      </div>
    </Dialog>
  );
}

/** One row per product, one column per chosen shop: how many to send to each. One transfer per shop is created. */
function SendTab({ warehouseId, onSent }: { warehouseId: number; onSent: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const branches = useBranches();
  const [onlyNeeded, setOnlyNeeded] = useState(true);
  const [picked, setPicked] = useState<Set<number> | null>(null);
  const [sendQty, setSendQty] = useState<Record<string, string>>({});
  const [notes, setNotes] = useState("");
  const [key, setKey] = useState(newKey);
  const [sent, setSent] = useState<DocRef[] | null>(null);
  const refill = useQuery({ queryKey: ["warehouse-refill", warehouseId], queryFn: () => get<RefillRow[]>(`/api/warehouse/${warehouseId}/refill?all=true`) });
  const shops = useMemo(() => (branches.data ?? []).filter((b) => b.status === "ACTIVE")
    .flatMap((b) => b.warehouses.filter((w) => w.kind === "SHOP" && w.status === "ACTIVE").map((w) => ({ id: w.id, name: w.name, branch: b.name }))), [branches.data]);
  const rows = useMemo(() => refill.data ?? [], [refill.data]);
  const cell = useMemo(() => new Map(rows.map((r) => [`${r.productId}:${r.shopId}`, r])), [rows]);
  const needs = (r?: RefillRow) => !!r && n(r.reorderLevel) > 0 && n(r.shopQuantity) <= n(r.reorderLevel);
  const shopsNeeding = new Set(rows.filter(needs).map((r) => r.shopId));
  const chosenShops = shops.filter((s) => (picked ? picked.has(s.id) : shopsNeeding.size ? shopsNeeding.has(s.id) : true));
  const products = useMemo(() => {
    const m = new Map<number, RefillRow>();
    rows.forEach((r) => { if (!m.has(r.productId)) m.set(r.productId, r); });
    return [...m.values()];
  }, [rows]);
  const visible = products.filter((p) => !onlyNeeded || chosenShops.some((s) => needs(cell.get(`${p.productId}:${s.id}`))));
  const amount = (productId: number, shopId: number) => {
    const k = `${productId}:${shopId}`;
    if (sendQty[k] !== undefined) return sendQty[k];
    const r = cell.get(k);
    return r && needs(r) ? qty(Math.min(n(r.suggestedQuantity), n(r.warehouseQuantity))) : "";
  };
  const plan = chosenShops.map((s) => ({
    shopId: s.id, lines: visible.map((p) => ({ productId: p.productId, quantity: n(amount(p.productId, s.id)) })).filter((l) => l.quantity > 0),
  })).filter((s) => s.lines.length > 0);
  const over = visible.filter((p) => chosenShops.reduce((t, s) => t + n(amount(p.productId, s.id)), 0) > n(p.warehouseQuantity));
  const units = plan.reduce((t, s) => t + s.lines.reduce((u, l) => u + l.quantity, 0), 0);
  const toggleShop = (id: number) => setPicked((p) => {
    const next = new Set(p ?? chosenShops.map((s) => s.id));
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  const send = useMutation({
    mutationFn: () => api<{ transfers: DocRef[] }>("POST", "/api/transfers/dispatch", { idempotencyKey: key, body: { fromWarehouseId: warehouseId, notes: notes || null, shops: plan } }),
    onSuccess: (r) => {
      setSent(r.transfers);
      setSendQty({});
      setKey(newKey());
      ["warehouse-stock", "warehouse-refill", "transfers", "alerts", "products", "reorder"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      toast({ tone: "success", title: `${r.transfers.length} transfer${r.transfers.length === 1 ? "" : "s"} sent`, body: "Each shop will confirm what arrives." });
    },
  });

  if (sent) {
    return (
      <Card>
        <Alert tone="success" title="Goods sent">Each shop has been told. The stock is on its way until the shop confirms what arrived.</Alert>
        <ul className="mt-4 divide-y divide-line rounded-xl ring-1 ring-line">{sent.map((t) => <li key={t.id} className="px-4 py-3 font-semibold text-navy">{t.number}</li>)}</ul>
        <div className="mt-4 flex gap-2"><Button onClick={onSent}>See transfers</Button><Button variant="secondary" onClick={() => setSent(null)}>Send more</Button></div>
      </Card>
    );
  }
  return (
    <Card title="Send to shops" description="Shops at or below their re-order level are filled in for you, up to what the warehouse holds. Choose the shops and change any quantity.">
      <div className="mb-4 space-y-3">
        <div className="flex flex-wrap items-center gap-2">
          <span className="text-sm font-semibold text-slate">Shops:</span>
          {shops.map((s) => {
            const on = chosenShops.some((c) => c.id === s.id);
            return (
              <button key={s.id} onClick={() => toggleShop(s.id)} aria-pressed={on}
                className={clsx("rounded-xl px-3 py-1.5 text-sm font-semibold ring-1", on ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>
                {s.name}{shopsNeeding.has(s.id) && <span className={clsx("ml-1.5 rounded-full px-1.5 text-[11px]", on ? "bg-white/20" : "bg-gold-50 text-[#9a6b00]")}>needs stock</span>}
              </button>
            );
          })}
        </div>
        <Toggle checked={onlyNeeded} onChange={setOnlyNeeded} label="Only products a chosen shop needs" />
      </div>
      {send.isError && <div className="mb-3"><Alert tone="error">{errorMessage(send.error)}</Alert></div>}
      {refill.isLoading || branches.isLoading ? <Spinner /> : visible.length === 0 || chosenShops.length === 0 ? (
        <p className="rounded-xl bg-emerald-50 px-4 py-8 text-center text-emerald-600">
          {chosenShops.length === 0 ? "Choose at least one shop." : onlyNeeded ? "No chosen shop is at or below its re-order level for anything the warehouse holds. Turn off the switch to send anything." : "The warehouse is empty."}
        </p>
      ) : (
        <div className="overflow-x-auto rounded-xl ring-1 ring-line">
          <table className="w-full text-sm" style={{ minWidth: 360 + chosenShops.length * 170 }}>
            <thead><tr className="border-b border-line bg-cloud/60">
              <th className="table-head py-2.5 pl-4">Product</th><th className="table-head text-right">In the warehouse</th>
              {chosenShops.map((s) => <th key={s.id} className="table-head text-right">{s.name}<span className="block font-normal normal-case text-slate">{s.branch}</span></th>)}
              <th className="table-head pr-4 text-right">Left after</th>
            </tr></thead>
            <tbody>
              {visible.map((p) => {
                const total = chosenShops.reduce((t, s) => t + n(amount(p.productId, s.id)), 0);
                const left = n(p.warehouseQuantity) - total;
                return (
                  <tr key={p.productId} className="border-b border-line/70 last:border-0">
                    <td className="py-2.5 pl-4"><p className="font-medium text-navy">{p.name}</p><p className="text-xs text-slate">{p.sku}</p></td>
                    <td className="num text-right font-semibold">{qty(p.warehouseQuantity)} {p.unitCode}</td>
                    {chosenShops.map((s) => {
                      const r = cell.get(`${p.productId}:${s.id}`);
                      return (
                        <td key={s.id} className="px-2 py-2 text-right">
                          <NumInput label={`Send ${p.name} to ${s.name}`} value={amount(p.productId, s.id)} onChange={(v) => setSendQty((q) => ({ ...q, [`${p.productId}:${s.id}`]: v }))}
                            className="ml-auto w-24" step={p.allowsFraction ? "any" : "1"} />
                          <p className={clsx("mt-0.5 text-[11px]", needs(r) ? "font-semibold text-[#9a6b00]" : "text-slate")}>
                            {r ? `has ${qty(r.shopQuantity)}${n(r.reorderLevel) ? ` · re-order at ${qty(r.reorderLevel)}` : ""}${n(r.incoming) ? ` · ${qty(r.incoming)} coming` : ""}${n(r.requested) ? ` · asked ${qty(r.requested)}` : ""}` : ""}
                          </p>
                        </td>
                      );
                    })}
                    <td className={clsx("num pr-4 text-right font-semibold", left < 0 ? "text-danger" : "text-navy")}>{qty(left)}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      {over.length > 0 && <p className="mt-3 text-sm text-danger">Not enough in the warehouse for {over.map((p) => p.name).join(", ")}.</p>}
      <div className="mt-4 grid gap-3 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-end">
        <Input label="Note for the shops (optional)" value={notes} onChange={(e) => setNotes(e.target.value)} maxLength={500} />
        <Button size="lg" loading={send.isPending} disabled={plan.length === 0 || over.length > 0} onClick={() => send.mutate()}>
          <Truck className="size-5" />Send {qty(units)} unit{units === 1 ? "" : "s"} to {plan.length} shop{plan.length === 1 ? "" : "s"}
        </Button>
      </div>
    </Card>
  );
}
