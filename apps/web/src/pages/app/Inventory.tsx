import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Barcode, Download, FolderPlus, ImageDown, Pencil, Plus, Printer, Tags, Upload, Wand2 } from "lucide-react";
import { useMemo, useState } from "react";
import { useSearchParams } from "react-router-dom";
import { ImportDialog } from "../../components/ImportDialog";
import { BarcodeView, Pager, SearchBox, Table, Th, useCan, useDebounced, useToast, useWarehouse } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner, Toggle, statusTone } from "../../components/ui";
import { api, errorMessage, get, post, put } from "../../lib/api";
import { downloadLabelPng, downloadLabelSvg, encodable, labelSvg, type LabelData } from "../../lib/barcode";
import { labelsHtml, type LabelLayout } from "../../lib/documents";
import { money, titleCase } from "../../lib/format";
import { printHtml } from "../../lib/print";
import type { Category, Page, Product, Supplier, TaxCode, Unit } from "../../lib/types";

const SIZE = 25;

export function useCatalogRefs() {
  const categories = useQuery({ queryKey: ["categories"], queryFn: () => get<Category[]>("/api/catalog/categories"), staleTime: 60_000 });
  const units = useQuery({ queryKey: ["units"], queryFn: () => get<Unit[]>("/api/catalog/units"), staleTime: 300_000 });
  const taxCodes = useQuery({ queryKey: ["tax-codes"], queryFn: () => get<TaxCode[]>("/api/catalog/tax-codes"), staleTime: 300_000 });
  return { categories: categories.data ?? [], units: units.data ?? [], taxCodes: taxCodes.data ?? [] };
}

export function toLabel(p: Pick<Product, "name" | "barcode" | "sku" | "sellingPrice">, withPrice: boolean): LabelData {
  return { name: p.name, code: p.barcode || p.sku, sku: p.sku, price: withPrice && Number(p.sellingPrice) > 0 ? money(p.sellingPrice) : undefined };
}

export function Inventory() {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const [category, setCategory] = useState("");
  const [status, setStatus] = useState("ACTIVE");
  const [low, setLow] = useState(params.get("filter") === "low");
  const [page, setPage] = useState(0);
  const [selected, setSelected] = useState<Record<number, Product>>({});
  const [editing, setEditing] = useState<Product | "new" | null>(params.get("new") ? "new" : null);
  const [labelFor, setLabelFor] = useState<Product | null>(null);
  const [bulk, setBulk] = useState(false);
  const [cats, setCats] = useState(false);
  const [importing, setImporting] = useState(false);
  const [store, , stores] = useWarehouse();
  const term = useDebounced(q, 250);
  const refs = useCatalogRefs();
  const manage = can("products.manage");
  const cost = can("products.view_cost");

  const list = useQuery({
    queryKey: ["products", term, category, status, low, page],
    queryFn: () => get<Page<Product>>(`/api/catalog/products?page=${page}&size=${SIZE}&q=${encodeURIComponent(term)}&categoryId=${category}&status=${status}${low ? "&stock=low" : ""}`),
  });
  const missing = useMutation({
    mutationFn: () => post<{ assigned: number }>("/api/catalog/products/barcodes"),
    onSuccess: (r) => {
      qc.invalidateQueries({ queryKey: ["products"] });
      toast({ tone: "success", title: r.assigned ? "Barcodes generated" : "Nothing to do", body: r.assigned ? `${r.assigned} product(s) now have a barcode.` : "Every product already has a barcode." });
    },
    onError: (e) => toast({ tone: "error", title: "Could not generate barcodes", body: errorMessage(e) }),
  });

  const items = list.data?.items ?? [];
  const chosen = Object.values(selected);
  const allOnPage = items.length > 0 && items.every((p) => selected[p.id]);
  const toggleAll = () => setSelected((s) => {
    const next = { ...s };
    items.forEach((p) => (allOnPage ? delete next[p.id] : (next[p.id] = p)));
    return next;
  });

  return (
    <>
      <PageHeader title="Inventory" description="Your products, prices and barcodes. Every product gets a scannable barcode you can download or print as a label."
        actions={<>
          {manage && <Button variant="secondary" onClick={() => setCats(true)}><FolderPlus className="size-4" />Categories</Button>}
          {manage && <Button variant="secondary" onClick={() => missing.mutate()} loading={missing.isPending}><Wand2 className="size-4" />Fill missing barcodes</Button>}
          {manage && <Button variant="secondary" onClick={() => setImporting(true)}><Upload className="size-4" />Import list</Button>}
          {manage && <Button onClick={() => setEditing("new")}><Plus className="size-4" />Add product</Button>}
        </>} />

      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search name, SKU, barcode or brand" />
          <select className="input w-auto" value={category} onChange={(e) => { setCategory(e.target.value); setPage(0); }} aria-label="Category">
            <option value="">All categories</option>
            {refs.categories.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
          </select>
          <select className="input w-auto" value={status} onChange={(e) => { setStatus(e.target.value); setPage(0); }} aria-label="Status">
            <option value="ACTIVE">Active</option><option value="INACTIVE">Inactive</option><option value="">All</option>
          </select>
          <label className="flex items-center gap-2 rounded-xl px-3 py-2 text-sm font-medium ring-1 ring-line">
            <input type="checkbox" checked={low} onChange={(e) => { setLow(e.target.checked); setPage(0); setParams({}); }} /> Low stock only
          </label>
          {chosen.length > 0 && (
            <Button variant="navy" onClick={() => setBulk(true)}><Printer className="size-4" />Print {chosen.length} label set{chosen.length === 1 ? "" : "s"}</Button>
          )}
        </div>

        {list.isLoading ? <Spinner /> : (
          <Table empty={items.length === 0 && <p className="py-10 text-center text-slate">{term || low ? "No products match." : "No products yet. Add your first product to start selling."}</p>}
            head={<>
              <Th className="w-8"><input type="checkbox" aria-label="Select all on this page" checked={allOnPage} onChange={toggleAll} /></Th>
              <Th>Product</Th><Th>Barcode</Th><Th>Category</Th><Th right>Price</Th>{cost && <Th right>Cost</Th>}<Th right>On hand</Th><Th>Status</Th><Th />
            </>}>
            {items.map((p) => {
              const lowStock = p.stocked && Number(p.reorderLevel) > 0 && Number(p.onHand) <= Number(p.reorderLevel);
              return (
                <tr key={p.id} className="hover:bg-cloud/60">
                  <td><input type="checkbox" aria-label={`Select ${p.name}`} checked={!!selected[p.id]}
                    onChange={() => setSelected((s) => { const n = { ...s }; if (n[p.id]) delete n[p.id]; else n[p.id] = p; return n; })} /></td>
                  <td><p className="font-semibold text-navy">{p.name}</p><p className="text-xs text-slate">{p.sku}{p.brand ? ` · ${p.brand}` : ""}</p></td>
                  <td>
                    {p.barcode ? (
                      <button onClick={() => setLabelFor(p)} className="group flex items-center gap-2 text-left" title="Show label">
                        <span className="w-24"><BarcodeView code={p.barcode} className="!h-7" /></span>
                        <span className="num text-xs text-slate group-hover:text-emerald-600">{p.barcode}</span>
                      </button>
                    ) : <Badge tone="gold">No barcode</Badge>}
                  </td>
                  <td className="text-slate">{p.categoryName ?? "—"}</td>
                  <td className="num text-right font-medium">{Number(p.sellingPrice) > 0 ? money(p.sellingPrice) : <Badge tone="gold"><span className="whitespace-nowrap">Not set</span></Badge>}{p.wholesalePrice ? <span className="block text-xs text-slate">Wholesale {money(p.wholesalePrice)}</span> : null}</td>
                  {cost && <td className="num text-right text-slate">{Number(p.purchasePrice) > 0 ? money(p.purchasePrice) : "Not set"}</td>}
                  <td className={clsx("num text-right font-semibold", !p.stocked ? "text-slate" : Number(p.onHand) <= 0 ? "text-danger" : lowStock ? "text-[#9a6b00]" : "text-navy")}>
                    {p.stocked ? `${Number(p.onHand)} ${p.unitCode}` : "Service"}
                  </td>
                  <td><Badge tone={statusTone(p.status)}>{titleCase(p.status)}</Badge></td>
                  <td>
                    <div className="flex justify-end gap-1">
                      <Button size="sm" variant="secondary" onClick={() => setLabelFor(p)}><Barcode className="size-4" />Label</Button>
                      {manage && <Button size="sm" variant="ghost" onClick={() => setEditing(p)} aria-label={`Edit ${p.name}`}><Pencil className="size-4" /></Button>}
                    </div>
                  </td>
                </tr>
              );
            })}
          </Table>
        )}
        {list.data && <Pager page={page} size={SIZE} total={list.data.total} onChange={setPage} />}
      </Card>

      {importing && <ImportDialog base="/api/catalog/import" stores={stores} storeId={store?.id} onClose={() => setImporting(false)} onDone={() => qc.invalidateQueries()} />}
      {editing && <ProductDialog product={editing === "new" ? null : editing} onClose={() => { setEditing(null); if (params.get("new")) setParams({}); }}
        onSaved={(p, created) => { setEditing(null); qc.invalidateQueries({ queryKey: ["products"] }); if (created) setLabelFor(p); }} />}
      <LabelDialog product={labelFor} onClose={() => setLabelFor(null)} />
      <BulkLabels open={bulk} products={chosen} onClose={() => setBulk(false)} onDone={() => setSelected({})} />
      <CategoriesDialog open={cats} onClose={() => setCats(false)} />
    </>
  );
}

// ------------------------------------------------------------------ product form

interface ProductFormState {
  name: string; sku: string; barcode: string; description: string; categoryId: string; brand: string; baseUnitId: string;
  purchasePrice: string; sellingPrice: string; wholesalePrice: string; reorderLevel: string; reorderQuantity: string;
  taxCodeId: string; preferredSupplierId: string; stocked: boolean; openingQuantity: string; openingUnitCost: string;
  minPrice: string; warehouseReorderLevel: string; warehouseReorderQuantity: string;
}

function ProductDialog({ product, onClose, onSaved }: { product: Product | null; onClose: () => void; onSaved: (p: Product, created: boolean) => void }) {
  const refs = useCatalogRefs();
  const can = useCan();
  const toast = useToast();
  const suppliers = useQuery({ queryKey: ["suppliers", "all"], queryFn: () => get<Page<Supplier>>("/api/suppliers?size=200&status=ACTIVE"), enabled: can("suppliers.view", "purchases.view") });
  const [f, setF] = useState<ProductFormState>(() => ({
    name: product?.name ?? "", sku: product?.sku ?? "", barcode: product?.barcode ?? "", description: product?.description ?? "",
    categoryId: product?.categoryId ? String(product.categoryId) : "", brand: product?.brand ?? "", baseUnitId: product ? String(product.baseUnitId) : "",
    purchasePrice: Number(product?.purchasePrice) > 0 ? String(product!.purchasePrice) : "", sellingPrice: Number(product?.sellingPrice) > 0 ? String(product!.sellingPrice) : "",
    wholesalePrice: product?.wholesalePrice != null ? String(product.wholesalePrice) : "", reorderLevel: product ? String(Number(product.reorderLevel)) : "",
    reorderQuantity: product ? String(Number(product.reorderQuantity)) : "", taxCodeId: product?.taxCodeId ? String(product.taxCodeId) : "",
    preferredSupplierId: product?.preferredSupplierId ? String(product.preferredSupplierId) : "", stocked: product?.stocked ?? true,
    openingQuantity: "", openingUnitCost: "",
    minPrice: product?.minPrice != null ? String(Number(product.minPrice)) : "",
    warehouseReorderLevel: product?.warehouseReorderLevel != null ? String(Number(product.warehouseReorderLevel)) : "",
    warehouseReorderQuantity: product?.warehouseReorderQuantity != null ? String(Number(product.warehouseReorderQuantity)) : "",
  }));
  const owner = can("warehouse.manage");
  const [errors, setErrors] = useState<Record<string, string>>({});
  const set = (k: keyof ProductFormState) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));
  const unitId = f.baseUnitId || String(refs.units.find((u) => u.code === "PCS")?.id ?? refs.units[0]?.id ?? "");
  const margin = Number(f.sellingPrice) > 0 && Number(f.purchasePrice) > 0 ? ((Number(f.sellingPrice) - Number(f.purchasePrice)) / Number(f.sellingPrice)) * 100 : null;

  const save = useMutation({
    mutationFn: () => {
      const n = (v: string) => (v === "" ? undefined : Number(v));
      const body = {
        name: f.name, sku: f.sku || undefined, barcode: f.barcode || undefined, description: f.description || undefined, brand: f.brand || undefined,
        categoryId: n(f.categoryId), baseUnitId: Number(unitId), purchasePrice: n(f.purchasePrice) ?? 0, sellingPrice: n(f.sellingPrice) ?? 0,
        wholesalePrice: n(f.wholesalePrice), reorderLevel: n(f.reorderLevel) ?? 0, reorderQuantity: n(f.reorderQuantity) ?? 0, taxCodeId: n(f.taxCodeId),
        preferredSupplierId: n(f.preferredSupplierId), stocked: f.stocked, minPrice: n(f.minPrice),
        warehouseReorderLevel: n(f.warehouseReorderLevel), warehouseReorderQuantity: n(f.warehouseReorderQuantity),
        openingQuantity: product ? undefined : n(f.openingQuantity), openingUnitCost: product ? undefined : n(f.openingUnitCost),
      };
      return product ? put<Product>(`/api/catalog/products/${product.id}`, body) : post<Product>("/api/catalog/products", body);
    },
    onSuccess: (p) => {
      toast({ tone: "success", title: product ? "Product updated" : "Product added", body: product ? p.name : `${p.name} · barcode ${p.barcode ?? p.sku}` });
      onSaved(p, !product);
    },
    onError: (e) => setErrors((e as { fields?: Record<string, string> }).fields ?? {}),
  });
  const status = useMutation({
    mutationFn: (s: string) => post<Product>(`/api/catalog/products/${product!.id}/status`, { status: s }),
    onSuccess: (p) => onSaved(p, false),
  });

  return (
    <Dialog open onClose={onClose} title={product ? `Edit ${product.name}` : "Add product"} size="lg"
      footer={<>
        {product && <Button variant="ghost" className="mr-auto" loading={status.isPending} onClick={() => status.mutate(product.status === "ACTIVE" ? "INACTIVE" : "ACTIVE")}>
          {product.status === "ACTIVE" ? "Deactivate" : "Reactivate"}</Button>}
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={save.isPending} onClick={() => save.mutate()} disabled={!f.name}>{product ? "Save changes" : "Add product"}</Button>
      </>}>
      <form className="grid gap-4 sm:grid-cols-2" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {save.error && <div className="sm:col-span-2"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
        <div className="sm:col-span-2"><Input label="Product name" value={f.name} onChange={set("name")} error={errors.name} required autoFocus /></div>
        <Input label="SKU" value={f.sku} onChange={set("sku")} hint={product ? undefined : "Leave blank to number it automatically"} error={errors.sku} />
        <Input label="Barcode" value={f.barcode} onChange={set("barcode")} error={errors.barcode ?? (f.barcode && !encodable(f.barcode) ? "Use letters, digits and common symbols only" : undefined)}
          hint={product ? "Clear it and save to keep the current one" : "Scan the maker's barcode, or leave blank to generate one"} />
        <Select label="Category" value={f.categoryId} onChange={set("categoryId")}>
          <option value="">No category</option>{refs.categories.map((c) => <option key={c.id} value={c.id}>{c.name}</option>)}
        </Select>
        <Input label="Brand" value={f.brand} onChange={set("brand")} />
        <Select label="Unit" value={unitId} onChange={set("baseUnitId")} hint={product && Number(product.onHand) !== 0 ? "Cannot change once the item has stock history" : undefined}>
          {refs.units.map((u) => <option key={u.id} value={u.id}>{u.name} ({u.code})</option>)}
        </Select>
        <Select label="VAT" value={f.taxCodeId} onChange={set("taxCodeId")}>
          <option value="">Business default</option>{refs.taxCodes.filter((t) => t.kind === "VAT").map((t) => <option key={t.id} value={t.id}>{t.name}{Number(t.rate) ? ` (${Number(t.rate)}%)` : ""}</option>)}
        </Select>
        <Input label="Cost price (₦)" type="number" min="0" step="0.01" value={f.purchasePrice} onChange={set("purchasePrice")} error={errors.purchasePrice} />
        <Input label="Selling price (₦)" type="number" min="0" step="0.01" value={f.sellingPrice} onChange={set("sellingPrice")} error={errors.sellingPrice}
          hint={margin != null ? `Margin ${margin.toFixed(1)}%` : f.sellingPrice ? undefined : "Leave blank and staff enter the price at each sale"} />
        <Input label="Wholesale price (₦)" type="number" min="0" step="0.01" value={f.wholesalePrice} onChange={set("wholesalePrice")} hint="Charged to wholesale customers" />
        <Input label="Lowest price (₦)" type="number" min="0" step="0.01" value={f.minPrice} onChange={set("minPrice")} error={errors.minPrice}
          hint="Staff may bargain down to this. Leave blank for no limit (selling below cost always alerts you)." />
        <Select label="Preferred supplier" value={f.preferredSupplierId} onChange={set("preferredSupplierId")} hint="Used for re-order suggestions">
          <option value="">None</option>{suppliers.data?.items.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
        </Select>
        <Input label="Re-order level" type="number" min="0" step="any" value={f.reorderLevel} onChange={set("reorderLevel")} hint="Alert when stock falls to this" />
        <Input label="Re-order quantity" type="number" min="0" step="any" value={f.reorderQuantity} onChange={set("reorderQuantity")} hint="Usual amount to buy" />
        {owner && (
          <>
            <Input label="Warehouse re-order level" type="number" min="0" step="any" value={f.warehouseReorderLevel} onChange={set("warehouseReorderLevel")}
              hint="Alert you when the warehouse falls to this" />
            <Input label="Warehouse re-order quantity" type="number" min="0" step="any" value={f.warehouseReorderQuantity} onChange={set("warehouseReorderQuantity")}
              hint="Usual amount to buy into the warehouse" />
          </>
        )}
        <div className="sm:col-span-2"><Toggle checked={f.stocked} onChange={(v) => setF((s) => ({ ...s, stocked: v }))} label="Track stock" description="Turn off for services and items you do not count." /></div>
        {!product && f.stocked && can("inventory.adjust", "inventory.import") && (
          <div className="grid gap-4 rounded-xl bg-cloud p-4 sm:col-span-2 sm:grid-cols-2">
            <p className="text-sm font-semibold text-navy sm:col-span-2">Opening stock (optional)</p>
            <Input label="Quantity on hand now" type="number" min="0" step="any" value={f.openingQuantity} onChange={set("openingQuantity")} />
            <Input label="Cost per unit (₦)" type="number" min="0" step="0.01" value={f.openingUnitCost} onChange={set("openingUnitCost")} placeholder={f.purchasePrice || "Cost price"} />
          </div>
        )}
        <div className="sm:col-span-2">
          <Field label="Description" htmlFor="pdesc"><textarea id="pdesc" className="input min-h-20" value={f.description} onChange={set("description")} /></Field>
        </div>
        <button type="submit" className="hidden" />
      </form>
    </Dialog>
  );
}

// ------------------------------------------------------------------ labels

export function LabelDialog({ product, onClose }: { product: Product | null; onClose: () => void }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [withPrice, setWithPrice] = useState(true);
  const [copies, setCopies] = useState("1");
  const [layout, setLayout] = useState<LabelLayout>("sheet");
  const [current, setCurrent] = useState<Product | null>(null);
  const p = current && product && current.id === product.id ? current : product;
  const label = p && (p.barcode || p.sku) ? toLabel(p, withPrice) : null;
  const src = useMemo(() => (label ? `data:image/svg+xml;charset=utf-8,${encodeURIComponent(labelSvg(label))}` : null), [label?.name, label?.code, label?.price]); // eslint-disable-line react-hooks/exhaustive-deps
  const generate = useMutation({
    mutationFn: () => post<Product>(`/api/catalog/products/${p!.id}/barcode`),
    onSuccess: (r) => {
      setCurrent(r);
      qc.invalidateQueries({ queryKey: ["products"] });
      toast({ tone: "success", title: "Barcode generated", body: r.barcode ?? undefined });
    },
    onError: (e) => toast({ tone: "error", title: "Could not generate a barcode", body: errorMessage(e) }),
  });

  return (
    <Dialog open={!!product} onClose={() => { setCurrent(null); onClose(); }} title={p ? `Barcode label · ${p.name}` : "Barcode label"} size="lg"
      footer={label && <>
        <Button variant="secondary" onClick={() => downloadLabelSvg(label)}><Download className="size-4" />SVG</Button>
        <Button variant="secondary" onClick={() => downloadLabelPng(label).catch((e) => toast({ tone: "error", title: "Download failed", body: (e as Error).message }))}><ImageDown className="size-4" />Download PNG</Button>
        <Button variant="navy" onClick={() => printHtml(labelsHtml([{ label, copies: Number(copies) || 1 }], layout))}><Printer className="size-4" />Print {Number(copies) > 1 ? `${copies} labels` : "label"}</Button>
      </>}>
      {p && (
        <div className="grid gap-5 sm:grid-cols-[1fr_220px]">
          <div className="flex items-center justify-center rounded-xl bg-cloud p-6">
            {src ? <img src={src} alt={`Label for ${p.name} with barcode ${label!.code}`} className="w-full max-w-sm rounded-md bg-white shadow-md ring-1 ring-line" /> : <p className="text-slate">No code to print.</p>}
          </div>
          <div className="space-y-4">
            <div>
              <p className="label">Code on the label</p>
              <p className="num font-mono text-lg font-bold text-navy">{label?.code}</p>
              {!p.barcode && <p className="text-xs text-slate">This product has no barcode yet, so its SKU is used.</p>}
              {!p.barcode && can("products.manage") && <Button size="sm" className="mt-2" onClick={() => generate.mutate()} loading={generate.isPending}><Tags className="size-4" />Generate barcode</Button>}
            </div>
            <Toggle checked={withPrice} onChange={setWithPrice} label="Show price" />
            <Input label="Copies" type="number" min="1" max="500" value={copies} onChange={(e) => setCopies(e.target.value)} />
            <Select label="Paper" value={layout} onChange={(e) => setLayout(e.target.value as LabelLayout)}>
              <option value="sheet">A4 sticker sheet (3 × 8)</option>
              <option value="roll">Label printer roll (50 × 30 mm)</option>
            </Select>
            <p className="text-xs text-slate">Downloads are 50 × 30 mm at 300 dpi with the item name above the bars, ready to paste on the item. Scanning it at the till adds the item to the sale.</p>
          </div>
        </div>
      )}
    </Dialog>
  );
}

function BulkLabels({ open, products, onClose, onDone }: { open: boolean; products: Product[]; onClose: () => void; onDone: () => void }) {
  const [withPrice, setWithPrice] = useState(true);
  const [layout, setLayout] = useState<LabelLayout>("sheet");
  const [copies, setCopies] = useState<Record<number, string>>({});
  const usable = products.filter((p) => p.barcode || p.sku);
  const total = usable.reduce((s, p) => s + (Number(copies[p.id] ?? 1) || 0), 0);
  return (
    <Dialog open={open} onClose={onClose} title="Print barcode labels" size="lg"
      footer={<>
        <Button variant="secondary" onClick={() => setCopies(Object.fromEntries(usable.map((p) => [p.id, String(Math.max(1, Math.floor(Number(p.onHand) || 1)))])))}>One per item in stock</Button>
        <Button variant="navy" disabled={total === 0} onClick={() => { printHtml(labelsHtml(usable.map((p) => ({ label: toLabel(p, withPrice), copies: Number(copies[p.id] ?? 1) || 0 })).filter((x) => x.copies > 0), layout)); onDone(); onClose(); }}>
          <Printer className="size-4" />Print {total} label{total === 1 ? "" : "s"}
        </Button>
      </>}>
      <div className="mb-4 grid gap-4 sm:grid-cols-2">
        <Select label="Paper" value={layout} onChange={(e) => setLayout(e.target.value as LabelLayout)}>
          <option value="sheet">A4 sticker sheet (3 × 8)</option><option value="roll">Label printer roll (50 × 30 mm)</option>
        </Select>
        <div className="flex items-end pb-2"><Toggle checked={withPrice} onChange={setWithPrice} label="Show prices" /></div>
      </div>
      <ul className="divide-y divide-line rounded-xl ring-1 ring-line">
        {usable.map((p) => (
          <li key={p.id} className="flex items-center justify-between gap-3 px-4 py-2.5">
            <div className="min-w-0"><p className="truncate font-medium text-navy">{p.name}</p><p className="num text-xs text-slate">{p.barcode || p.sku}</p></div>
            <input type="number" min="0" className="input num w-24 px-2.5 py-1.5 text-right" aria-label={`Copies of ${p.name}`} value={copies[p.id] ?? "1"}
              onChange={(e) => setCopies((c) => ({ ...c, [p.id]: e.target.value }))} />
          </li>
        ))}
      </ul>
    </Dialog>
  );
}

function CategoriesDialog({ open, onClose }: { open: boolean; onClose: () => void }) {
  const qc = useQueryClient();
  const refs = useCatalogRefs();
  const [name, setName] = useState("");
  const [prefix, setPrefix] = useState("");
  const add = useMutation({
    mutationFn: () => api("POST", "/api/catalog/categories", { body: { name, skuPrefix: prefix || undefined } }),
    onSuccess: () => { setName(""); setPrefix(""); qc.invalidateQueries({ queryKey: ["categories"] }); },
  });
  return (
    <Dialog open={open} onClose={onClose} title="Product categories">
      <form className="flex items-end gap-2" onSubmit={(e) => { e.preventDefault(); if (name) add.mutate(); }}>
        <div className="flex-1"><Input label="New category" value={name} onChange={(e) => setName(e.target.value)} /></div>
        <div className="w-24"><Input label="SKU prefix" value={prefix} onChange={(e) => setPrefix(e.target.value.toUpperCase())} maxLength={10} /></div>
        <Button type="submit" loading={add.isPending} disabled={!name}>Add</Button>
      </form>
      {add.error && <p className="mt-2 text-sm text-danger">{errorMessage(add.error)}</p>}
      <ul className="mt-4 divide-y divide-line">
        {refs.categories.map((c) => <li key={c.id} className="flex justify-between py-2"><span className="font-medium">{c.name}</span><span className="text-sm text-slate">{c.products ?? 0} products</span></li>)}
      </ul>
    </Dialog>
  );
}
