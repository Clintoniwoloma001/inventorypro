import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Save, Undo2 } from "lucide-react";
import { useMemo, useState } from "react";
import { Link } from "react-router-dom";
import { NumInput, Pager, SearchBox, Table, Th, WarehouseSelect, useCan, useToast, useWarehouse } from "../../components/kit";
import { Alert, Button, Card, PageHeader, Select, Spinner } from "../../components/ui";
import { ApiError, api, errorMessage, get } from "../../lib/api";
import { newKey } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { type Field, type SheetEdits, type SheetRow, changedLines, currentValue } from "../../lib/stockSheet";

const PAGE = 50;
const LABELS: Record<Field, string> = { shopQuantity: "Quantity in store", shopLevel: "Re-order at (store)", warehouseQuantity: "Quantity in warehouse", warehouseLevel: "Re-order at (warehouse)" };

/** Every product on one sheet: how many the store and the warehouse hold, and when to re-order each. Saved together. */
export function StockSheet() {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const { me } = useUserSession();
  const [shop, , shops] = useWarehouse();
  const stores = can("warehouse.manage") ? me?.storageWarehouses ?? [] : [];
  const [chosen, setChosen] = useState<number | null>(null);
  const warehouse = stores.find((w) => w.id === chosen) ?? stores[0];
  const [edits, setEdits] = useState<SheetEdits>({});
  const [q, setQ] = useState("");
  const [only, setOnly] = useState<"" | "empty" | "nolevel" | "changed">("");
  const [page, setPage] = useState(0);
  const [fillField, setFillField] = useState<Field>("shopLevel");
  const [fillValue, setFillValue] = useState("");
  const [key, setKey] = useState(newKey);
  const places = `${shop?.id ?? ""}:${warehouse?.id ?? ""}`;
  const [seen, setSeen] = useState(places);
  // Quantities belong to one store, so changing the store starts a clean sheet.
  if (seen !== places) { setSeen(places); setEdits({}); setPage(0); }

  const sheet = useQuery({
    queryKey: ["stock-sheet", shop?.id, warehouse?.id], enabled: !!shop, staleTime: Infinity, refetchOnWindowFocus: false,
    queryFn: () => get<{ items: SheetRow[] }>(`/api/inventory/setup?shopId=${shop!.id}${warehouse ? `&warehouseId=${warehouse.id}` : ""}`),
  });
  const rows = useMemo(() => sheet.data?.items ?? [], [sheet.data]);
  const lines = useMemo(() => changedLines(rows, edits), [rows, edits]);
  const changed = new Set(lines.map((l) => l.productId));
  const term = q.trim().toLowerCase();
  const visible = rows.filter((r) => (!term || r.name.toLowerCase().includes(term) || r.sku.toLowerCase().includes(term) || (r.categoryName ?? "").toLowerCase().includes(term))
    && (only === "" || (only === "changed" ? changed.has(r.productId)
      : only === "empty" ? Number(r.shopQuantity) <= 0 && Number(r.warehouseQuantity ?? 0) <= 0
      : !Number(r.shopLevel) || (!!warehouse && !Number(r.warehouseLevel)))));
  const shown = visible.slice(page * PAGE, (page + 1) * PAGE);
  const quantities = can("inventory.adjust");
  const levels = can("products.manage");
  const fields: Field[] = [...(quantities ? ["shopQuantity" as const] : []), ...(levels ? ["shopLevel" as const] : []), ...(warehouse ? ["warehouseQuantity" as const, "warehouseLevel" as const] : [])];
  const set = (id: number, f: Field, v: string) => { setEdits((e) => ({ ...e, [id]: { ...e[id], [f]: v } })); setKey(newKey()); };
  const fill = () => {
    setEdits((e) => {
      const next = { ...e };
      visible.forEach((r) => { if (!(r.tracked && fillField.endsWith("Quantity"))) next[r.productId] = { ...next[r.productId], [fillField]: fillValue }; });
      return next;
    });
    setKey(newKey());
  };
  const save = useMutation({
    mutationFn: () => api<{ stock: number; levels: number }>("POST", "/api/inventory/setup", { idempotencyKey: key, body: { shopId: shop!.id, warehouseId: warehouse?.id, lines: lines.slice(0, 1000) } }),
    onSuccess: async (r) => {
      toast({ tone: "success", title: "Stock sheet saved", body: `${r.stock} quantit${r.stock === 1 ? "y" : "ies"} and the re-order levels of ${r.levels} product${r.levels === 1 ? "" : "s"} changed.` });
      const done = new Set(lines.slice(0, 1000).map((l) => l.productId));
      ["stock", "stock-summary", "warehouse-stock", "warehouse-refill", "adjustments", "movements", "products", "alerts", "reorder"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      await sheet.refetch();
      setEdits((e) => Object.fromEntries(Object.entries(e).filter(([id]) => !done.has(Number(id)))));
      setKey(newKey());
    },
  });
  const stale = save.error instanceof ApiError && save.error.code === "STOCK_CHANGED";

  if (!shop) return <Alert tone="warning">No store is available to your account.</Alert>;
  const cell = (r: SheetRow, f: Field) => {
    const locked = r.tracked && f.endsWith("Quantity");
    const v = edits[r.productId]?.[f];
    const now = currentValue(r, f);
    const level = f.endsWith("Level");
    return (
      <td key={f} className={clsx("text-right", f.startsWith("warehouse") && "bg-cloud/50")}>
        {locked ? <span className="num text-slate" title="Tracked by serial or batch number: receive it through Purchasing">{now}</span> : (
          <NumInput label={`${LABELS[f]}: ${r.name}`} value={v ?? (level && !now ? "" : now)} placeholder={level ? "none" : "0"} step={r.allowsFraction ? "any" : "1"}
            onChange={(x) => set(r.productId, f, x)} className={clsx("ml-auto w-20 sm:w-24", v !== undefined && v !== String(now) && "ring-2 ring-emerald")} />
        )}
      </td>
    );
  };
  return (
    <>
      <PageHeader title="Set stock and re-order levels" description="Every product on one sheet. Type what is on the shelf now and when you want to be told to re-order, then save everything together."
        actions={<>
          <WarehouseSelect />
          {stores.length > 1 ? <Select label="Warehouse" value={warehouse?.id} onChange={(e) => setChosen(Number(e.target.value))}>{stores.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}</Select>
            : warehouse && <span className="rounded-xl bg-white px-3 py-2 text-sm font-medium text-slate ring-1 ring-line">{warehouse.name}</span>}
        </>} />
      <Card>
        <ul className="mb-4 list-disc space-y-1 pl-5 text-sm text-slate">
          <li><strong className="text-navy">Quantity</strong> is the total there now, not an amount to add. Check the cost price first under <Link className="font-semibold text-emerald-600 underline" to="/app/inventory">Inventory</Link>: first stock is valued at it.</li>
          <li><strong className="text-navy">Re-order at</strong> is the quantity at which you are alerted. Empty or 0 means no alert.{shops.length > 1 && " The store level applies to every store."}</li>
        </ul>
        <div className="mb-4 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search products" />
          {([["", "All"], ["empty", "No stock yet"], ["nolevel", "No re-order level"], ["changed", `Changed (${lines.length})`]] as const).map(([v, l]) => (
            <button key={v} onClick={() => { setOnly(v); setPage(0); }} aria-pressed={only === v}
              className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", only === v ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>{l}</button>
          ))}
        </div>
        {fields.length > 0 && visible.length > 0 && (
          <div className="mb-4 flex flex-wrap items-center gap-2 rounded-xl bg-cloud p-3 text-sm">
            <span className="text-slate">Same figure for all {visible.length} products listed:</span>
            <select className="input w-auto py-1.5" aria-label="Column to fill" value={fillField} onChange={(e) => setFillField(e.target.value as Field)}>
              {fields.map((f) => <option key={f} value={f}>{LABELS[f]}</option>)}
            </select>
            <NumInput label="Figure for all" value={fillValue} onChange={setFillValue} className="w-24" />
            <Button size="sm" variant="secondary" disabled={fillValue === "" || !fields.includes(fillField)} onClick={fill}>Fill</Button>
          </div>
        )}
        {sheet.isLoading ? <Spinner /> : sheet.error ? <Alert tone="error">{errorMessage(sheet.error)}</Alert> : (
          <Table empty={shown.length === 0 && <p className="py-10 text-center text-slate">{rows.length ? "No product matches." : "No products yet. Add them under Inventory first."}</p>}
            head={<><Th>Product</Th>{fields.map((f) => <Th key={f} right className="!whitespace-normal align-bottom">{f === "shopQuantity" ? `In ${shop.name}` : f === "warehouseQuantity" ? `In ${warehouse!.name}` : LABELS[f]}</Th>)}</>}>
            {shown.map((r) => (
              <tr key={r.productId}>
                <td className="min-w-44"><p className="font-semibold text-navy">{r.name}</p><p className="text-xs text-slate">{r.sku} · {r.unitCode}{r.categoryName ? ` · ${r.categoryName}` : ""}</p></td>
                {fields.map((f) => cell(r, f))}
              </tr>
            ))}
          </Table>
        )}
        <Pager page={page} size={PAGE} total={visible.length} onChange={setPage} />
      </Card>
      {(lines.length > 0 || save.isError) && (
        <div className="sticky bottom-3 z-10 mt-4 space-y-3 rounded-2xl bg-white p-4 shadow-xl ring-1 ring-line">
          {save.isError && <Alert tone="error">{errorMessage(save.error)}{stale && <> <button className="font-semibold underline" onClick={async () => { await sheet.refetch(); save.reset(); setOnly("changed"); setPage(0); }}>Reload quantities and show my changes</button></>}</Alert>}
          <div className="flex flex-wrap items-center justify-between gap-3">
            <p className="text-sm text-slate"><strong className="text-navy">{lines.length}</strong> product{lines.length === 1 ? "" : "s"} changed, not saved yet{lines.length > 1000 && ". They are saved 1,000 at a time"}</p>
            <div className="flex gap-2">
              <Button variant="secondary" disabled={save.isPending} onClick={() => { setEdits({}); save.reset(); }}><Undo2 className="size-4" />Undo all</Button>
              <Button loading={save.isPending} disabled={lines.length === 0} onClick={() => save.mutate()}><Save className="size-4" />Save all</Button>
            </div>
          </div>
        </div>
      )}
    </>
  );
}
