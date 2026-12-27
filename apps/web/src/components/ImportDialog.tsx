import { useMutation, useQuery } from "@tanstack/react-query";
import clsx from "clsx";
import { FileUp, Trash2 } from "lucide-react";
import { useMemo, useState } from "react";
import { api, ApiError, errorMessage, upload, type Realm } from "../lib/api";
import { newKey } from "../lib/format";
import { Pager, useDebounced } from "./kit";
import { Alert, Badge, Button, Dialog, Field, Select } from "./ui";

const FIELDS = [["name", "Product name"], ["quantity", "Quantity"], ["sellingPrice", "Selling price"], ["costPrice", "Cost price"], ["category", "Category"], ["unit", "Unit"], ["sku", "SKU"], ["barcode", "Barcode"], ["reorderLevel", "Re-order level"]] as const;
/** Hosting accepts request bodies up to 4.5 MB. */
const MAX_FILE = 4 * 1024 * 1024;
const PER_PAGE = 50;

interface Grid { columns: string[]; rows: string[][]; truncated: boolean }
interface Checked { row: number; status: "NEW" | "EXISTING" | "ERROR"; message?: string; productName?: string; currentQuantity?: number; newQuantity?: number }
interface Result { created: number; updated: number; stocked: number; skipped: number }

/** Adds products or stock from a file or pasted text. Nothing is saved until the rows have been checked on screen. */
export function ImportDialog({ base, realm = "user", stores, storeId, onClose, onDone }: { base: string; realm?: Realm; stores: { id: number; name: string }[]; storeId?: number; onClose: () => void; onDone: () => void }) {
  const [grid, setGrid] = useState<Grid | null>(null);
  const [pasted, setPasted] = useState("");
  const [store, setStore] = useState(storeId ?? stores[0]?.id);
  const [how, setHow] = useState<"ADD" | "SET">("ADD");
  const [page, setPage] = useState(0);
  const [problems, setProblems] = useState(false);
  const [key, setKey] = useState(newKey);

  const read = useMutation({
    mutationFn: (file?: File) => {
      if (!file) return api<Grid>("POST", `${base}/text`, { realm, body: { text: pasted } });
      if (file.size > MAX_FILE) throw new ApiError(400, "TOO_LARGE", "This file is larger than 4 MB. Split it, or save it as CSV.");
      return upload<Grid>(`${base}/file`, file, "file", realm);
    },
    onSuccess: (g) => { setGrid(g); setPage(0); setProblems(false); setKey(newKey()); },
  });

  const request = useMemo(() => grid && {
    warehouseId: store, quantities: how,
    rows: grid.rows.map((r) => Object.fromEntries(grid.columns.map((c, i) => [c, r[i]]).filter(([c]) => c))),
  }, [grid, store, how]);
  const settled = useDebounced(request, 400);
  const check = useQuery({
    queryKey: ["import-check", base, settled],
    queryFn: () => api<Checked[]>("POST", `${base}/check`, { realm, body: settled }),
    enabled: !!settled && settled.rows.length > 0 && !!store,
    placeholderData: (previous) => previous,
    gcTime: 0,
  });
  const save = useMutation({ mutationFn: () => api<Result>("POST", base, { realm, body: request, idempotencyKey: key }), onSuccess: onDone });

  const change = (g: Grid) => { setGrid(g); setKey(newKey()); };
  const results = grid && check.data?.length === grid.rows.length ? check.data : null;
  const fresh = !!results && settled === request && !check.isFetching;
  const errors = results?.filter((c) => c.status === "ERROR").length ?? 0;
  const good = (results?.length ?? 0) - errors;
  const shown = grid?.rows.map((_, i) => i).filter((i) => !problems || results?.[i]?.status === "ERROR") ?? [];
  const at = Math.min(page, Math.max(0, Math.ceil(shown.length / PER_PAGE) - 1));

  if (save.data) {
    const r = save.data;
    return (
      <Dialog open onClose={onClose} title="Import finished" footer={<Button onClick={onClose}>Done</Button>}>
        <Alert tone="success" title="Saved">{r.created} new product(s), {r.updated} updated, stock changed for {r.stocked}.{r.skipped > 0 && ` ${r.skipped} row(s) with problems were left out.`}</Alert>
      </Dialog>
    );
  }

  if (!grid) {
    return (
      <Dialog open onClose={onClose} title="Import products or stock" size="lg"
        footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!pasted.trim()} loading={read.isPending} onClick={() => read.mutate(undefined)}>Read pasted list</Button></>}>
        <div className="space-y-5">
          <label className="flex cursor-pointer flex-col items-center gap-2 rounded-2xl border-2 border-dashed border-line p-6 text-center hover:bg-cloud focus-within:ring-2 focus-within:ring-navy">
            <FileUp className="size-7 text-slate" aria-hidden />
            <span className="font-semibold text-navy">Choose a CSV, Word, Excel or PDF file</span>
            <span className="text-sm text-slate">Up to 4 MB and 1,000 products. A scanned or photographed PDF cannot be read.</span>
            <input type="file" className="sr-only" accept=".csv,.txt,.docx,.xlsx,.pdf" disabled={read.isPending} onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ""; if (f) read.mutate(f); }} />
          </label>
          <Field label="Or paste a list, for example from WhatsApp" htmlFor="import-text" hint="One product per line, separated by commas: name, quantity, cost price, selling price. With only one price, it is taken as the selling price. Prices can be left out and added later.">
            <textarea id="import-text" className="input min-h-40 font-mono text-sm" value={pasted} onChange={(e) => setPasted(e.target.value)} placeholder={"Rice 50kg, 10, 45000, 52000\nBeans, 5, 30000, 35500"} />
          </Field>
          {read.error && <Alert tone="error">{errorMessage(read.error)}</Alert>}
        </div>
      </Dialog>
    );
  }

  return (
    <Dialog open onClose={onClose} title="Check the list before saving" size="xl"
      footer={<><Button variant="secondary" onClick={() => { setGrid(null); save.reset(); }}>Back</Button>
        <Button loading={save.isPending} disabled={!fresh || good === 0} onClick={() => save.mutate()}>{results ? `Save ${good} row${good === 1 ? "" : "s"}` : "Save"}</Button></>}>
      <div className="space-y-4">
        <div className="grid gap-4 sm:grid-cols-2">
          <Select label="Shop or warehouse" value={store} onChange={(e) => { setStore(Number(e.target.value)); setKey(newKey()); }}>
            {stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}
          </Select>
          <Select label="The quantities are" value={how} onChange={(e) => { setHow(e.target.value as "ADD" | "SET"); setKey(newKey()); }}>
            <option value="ADD">Stock to add to what is there</option>
            <option value="SET">The full count, replacing what is there</option>
          </Select>
        </div>
        {grid.truncated && <Alert tone="warning">Only the first 1,000 rows were read. Import the rest separately.</Alert>}
        {!grid.columns.includes("name") && !grid.columns.includes("barcode") && !grid.columns.includes("sku") && <Alert tone="warning">Choose which column holds the product name.</Alert>}
        <div className="flex flex-wrap items-center gap-2 text-sm">
          {results && <><Badge tone="green">{results.filter((c) => c.status === "NEW").length} new</Badge><Badge tone="navy">{results.filter((c) => c.status === "EXISTING").length} already in stock list</Badge>
            {errors > 0 && <Badge tone="red">{errors} with problems, will be left out</Badge>}</>}
          {(errors > 0 || problems) && <label className="flex items-center gap-2"><input type="checkbox" checked={problems} onChange={(e) => { setProblems(e.target.checked); setPage(0); }} /> Show only problems</label>}
          {(check.isFetching || settled !== request) && <span className="text-slate">Checking…</span>}
        </div>
        <p className="text-sm text-slate">Check that each column heading is right. You can correct any cell. Prices given here replace the current prices of products you already have.</p>
        <div className="overflow-x-auto rounded-xl ring-1 ring-line">
          <table className="w-full text-sm">
            <thead><tr className="bg-cloud">
              <th className="p-2 text-left text-xs text-slate">Row</th>
              {grid.columns.map((c, i) => (
                <th key={i} className="p-2"><select aria-label={`Column ${i + 1} holds`} className="input min-w-40 py-1.5 text-sm" value={c}
                  onChange={(e) => change({ ...grid, columns: grid.columns.map((o, j) => (j === i ? e.target.value : e.target.value && o === e.target.value ? "" : o)) })}>
                  <option value="">Ignore</option>{FIELDS.map(([v, l]) => <option key={v} value={v}>{l}</option>)}
                </select></th>
              ))}
              <th className="p-2 text-left text-xs text-slate">Result</th><th />
            </tr></thead>
            <tbody>
              {shown.slice(at * PER_PAGE, (at + 1) * PER_PAGE).map((i) => {
                const c = results?.[i];
                return (
                  <tr key={i} className={clsx("border-t border-line", c?.status === "ERROR" && "bg-danger/5")}>
                    <td className="num p-2 text-slate">{i + 1}</td>
                    {grid.rows[i].map((v, j) => (
                      <td key={j} className="p-1"><input aria-label={`Row ${i + 1}, column ${j + 1}`} maxLength={300} className={clsx("w-full min-w-24 rounded-lg border border-transparent bg-transparent px-2 py-1.5 hover:border-line focus:border-navy focus:bg-white", !grid.columns[j] && "text-slate line-through")}
                        value={v} onChange={(e) => change({ ...grid, rows: grid.rows.map((r, n) => (n === i ? r.map((x, m) => (m === j ? e.target.value : x)) : r)) })} /></td>
                    ))}
                    <td className="min-w-48 p-2">
                      {c?.status === "ERROR" ? <span className="font-medium text-danger">{c.message}</span> : c && <>
                        <Badge tone={c.status === "NEW" ? "green" : "navy"}>{c.status === "NEW" ? "New" : "Existing"}</Badge>
                        <span className="num ml-2 text-xs text-slate">Stock {Number(c.currentQuantity)} → {Number(c.newQuantity)}</span>
                        {c.message && <p className="text-xs text-[#9a6b00]">{c.message}</p>}
                      </>}
                    </td>
                    <td className="p-1"><Button size="sm" variant="ghost" aria-label={`Remove row ${i + 1}`} onClick={() => change({ ...grid, rows: grid.rows.filter((_, n) => n !== i) })}><Trash2 className="size-4" /></Button></td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
        <Pager page={at} size={PER_PAGE} total={shown.length} onChange={setPage} />
        {check.error && <Alert tone="error">{errorMessage(check.error)}</Alert>}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}
