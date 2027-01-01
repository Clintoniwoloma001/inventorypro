import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ClipboardCheck } from "lucide-react";
import { useState } from "react";
import { NumInput, Pager, SearchBox, Table, Th, useCan, useToast } from "../../components/kit";
import { PdfButtons } from "../../components/PdfButtons";
import { Alert, Badge, Button, Card, Dialog, Input, Spinner, Stat } from "../../components/ui";
import { errorMessage, get, post, put } from "../../lib/api";
import { date, dateTime, money } from "../../lib/format";
import { reportPdf } from "../../lib/pdf";
import type { Page } from "../../lib/types";

type Status = "COUNTING" | "SUBMITTED" | "APPROVED" | "CANCELLED";
interface CountRow { id: number; stocktakeNo: string; warehouseName: string; countDate: string; status: Status; notes: string | null; createdAt: string; createdByName: string | null; approvedByName: string | null; products: number; counted: number; different: number }
interface CountLine {
  productId: number; sku: string; barcode: string | null; name: string; categoryName: string | null; unitCode: string; allowsFraction: boolean;
  systemQuantity: number; countedQuantity: number | null; varianceQuantity: number | null; varianceValue?: number | null; notes: string | null; quantityNow: number;
}
interface Count extends Omit<CountRow, "products" | "counted" | "different"> {
  warehouseId: number; approvedAt: string | null; lines: CountLine[];
  summary: { products: number; counted: number; matched: number; short: number; over: number; missingValue?: number; extraValue?: number };
}

const STATUS: Record<Status, { label: string; tone: "gold" | "navy" | "green" | "slate" }> = {
  COUNTING: { label: "Counting", tone: "gold" }, SUBMITTED: { label: "Waiting for approval", tone: "navy" }, APPROVED: { label: "Finished", tone: "green" }, CANCELLED: { label: "Cancelled", tone: "slate" },
};
const signed = (v: number) => `${v > 0 ? "+" : ""}${v}`;

/** Audits of one store or warehouse: count what is there, see what is missing or extra, and correct the records. */
export function StockCounts({ warehouseId, warehouseName }: { warehouseId: number; warehouseName: string }) {
  const can = useCan();
  const qc = useQueryClient();
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [notes, setNotes] = useState("");
  const list = useQuery({ queryKey: ["stock-counts", warehouseId, page], queryFn: () => get<Page<CountRow>>(`/api/inventory/counts?warehouseId=${warehouseId}&page=${page}&size=20`) });
  const running = list.data?.items.find((c) => c.status === "COUNTING" || c.status === "SUBMITTED");
  const start = useMutation({
    mutationFn: () => post<Count>("/api/inventory/counts", { warehouseId, notes: notes || undefined }),
    onSuccess: (c) => { qc.setQueryData(["stock-count", c.id], c); qc.invalidateQueries({ queryKey: ["stock-counts"] }); setNotes(""); setOpenId(c.id); },
  });
  return (
    <>
      {can("inventory.stocktake") && (
        <Card title={`Audit ${warehouseName}`} className="mb-5" description="Count what is really there. The app compares it with the records, shows what is missing or extra, and corrects the stock when you finish.">
          {start.isError && <div className="mb-3"><Alert tone="error">{errorMessage(start.error)}</Alert></div>}
          {running ? <Button onClick={() => setOpenId(running.id)}><ClipboardCheck className="size-4" />Continue {running.stocktakeNo}</Button> : (
            <div className="grid gap-3 sm:grid-cols-[minmax(0,1fr)_auto] sm:items-end">
              <Input label="Note (optional)" value={notes} maxLength={500} onChange={(e) => setNotes(e.target.value)} placeholder="e.g. End of month count" />
              <Button loading={start.isPending} disabled={list.isLoading} onClick={() => start.mutate()}><ClipboardCheck className="size-4" />Start a count</Button>
            </div>
          )}
        </Card>
      )}
      <Card title="Past and open counts">
        {list.isLoading ? <Spinner /> : list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No counts yet.</p>}
            head={<><Th>Count</Th><Th>Status</Th><Th right>Counted</Th><Th right>Differences</Th><Th>By</Th><Th /></>}>
            {list.data?.items.map((c) => (
              <tr key={c.id}>
                <td><p className="font-semibold text-navy">{c.stocktakeNo}</p><p className="text-xs text-slate">{date(c.countDate)}{c.notes ? ` · ${c.notes}` : ""}</p></td>
                <td><Badge tone={STATUS[c.status].tone}>{STATUS[c.status].label}</Badge></td>
                <td className="num text-right">{c.counted} / {c.products}</td>
                <td className={clsx("num text-right", c.different > 0 && "font-semibold text-danger")}>{c.different}</td>
                <td className="text-slate">{c.createdByName}{c.approvedByName && c.approvedByName !== c.createdByName && <p className="text-xs">approved by {c.approvedByName}</p>}</td>
                <td className="text-right"><Button size="sm" variant="secondary" onClick={() => setOpenId(c.id)}>Open</Button></td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={20} total={list.data.total} onChange={setPage} />}
      </Card>
      {openId && <CountView id={openId} onClose={() => setOpenId(null)} />}
    </>
  );
}

function CountView({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const qc = useQueryClient();
  const toast = useToast();
  const [typed, setTyped] = useState<Record<number, string>>({});
  const [q, setQ] = useState("");
  const [only, setOnly] = useState<"" | "todo" | "different">("");
  const [page, setPage] = useState(0);
  const [confirm, setConfirm] = useState<"approve" | "cancel" | null>(null);
  const query = useQuery({ queryKey: ["stock-count", id], queryFn: () => get<Count>(`/api/inventory/counts/${id}`) });
  const c = query.data;
  const approver = can("inventory.stocktake_approve");
  const editable = !!c && can("inventory.stocktake") && (c.status === "COUNTING" || (c.status === "SUBMITTED" && approver));
  const pending = Object.entries(typed).filter(([, v]) => v === "" || Number(v) >= 0).map(([p, v]) => ({ productId: Number(p), quantity: v === "" ? null : Number(v), notes: c?.lines.find((l) => l.productId === Number(p))?.notes ?? undefined }));
  const put500 = async () => {
    let last: Count | undefined;
    for (let i = 0; i < pending.length; i += 500) last = await put<Count>(`/api/inventory/counts/${id}/lines`, { lines: pending.slice(i, i + 500) });
    if (last) { qc.setQueryData(["stock-count", id], last); setTyped({}); }
  };
  const save = useMutation({ mutationFn: put500, onSuccess: () => { qc.invalidateQueries({ queryKey: ["stock-counts"] }); toast({ tone: "success", title: "Count saved" }); } });
  const act = useMutation({
    mutationFn: async (what: "submit" | "approve" | "cancel") => { if (what !== "cancel") await put500(); return post<Count>(`/api/inventory/counts/${id}/${what}`); },
    onSuccess: (r, what) => {
      qc.setQueryData(["stock-count", id], r);
      ["stock-counts", "stock", "stock-summary", "stock-sheet", "warehouse-stock", "adjustments", "movements", "products", "alerts"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
      setConfirm(null);
      toast({ tone: "success", title: what === "approve" ? "Count finished and stock corrected" : what === "submit" ? "Count sent for approval" : "Count cancelled" });
    },
    onError: () => setConfirm(null),
  });
  const term = q.trim().toLowerCase();
  const rows = (c?.lines ?? []).filter((l) => (!term || l.name.toLowerCase().includes(term) || l.sku.toLowerCase().includes(term) || l.barcode === q.trim())
    && (only === "" || (only === "todo" ? l.countedQuantity == null : !!Number(l.varianceQuantity))));
  const s = c?.summary;
  const error = save.error ?? act.error;
  return (
    <Dialog open onClose={onClose} title={c ? `${c.stocktakeNo} · ${c.warehouseName}` : "Stock count"} size="xl"
      footer={c && (confirm ? <>
        <p className="mr-auto max-w-xl text-sm text-slate">{confirm === "cancel" ? "Cancel this count? Nothing is corrected and it cannot be reopened."
          : `The stock will be corrected to what was counted. ${s!.products - s!.counted > 0 ? "Products without a count stay as they are. " : ""}This cannot be undone.`}</p>
        <Button variant="secondary" onClick={() => setConfirm(null)}>Back</Button>
        <Button loading={act.isPending} onClick={() => act.mutate(confirm)}>{confirm === "cancel" ? "Cancel the count" : "Correct the stock"}</Button>
      </> : <>
        {editable && <Button variant="ghost" onClick={() => setConfirm("cancel")}>Cancel count</Button>}
        {editable && <Button variant="secondary" loading={save.isPending} disabled={pending.length === 0} onClick={() => save.mutate()}>Save and continue later</Button>}
        {editable && !approver && <Button loading={act.isPending} disabled={!s?.counted && pending.length === 0} onClick={() => act.mutate("submit")}>Send for approval</Button>}
        {(c.status === "COUNTING" || c.status === "SUBMITTED") && approver && <Button disabled={save.isPending || (!s?.counted && pending.length === 0)} onClick={async () => { if (pending.length) await save.mutateAsync().catch(() => null); setConfirm("approve"); }}>Finish and correct stock</Button>}
        {!editable && <Button variant="secondary" onClick={onClose}>Close</Button>}
      </>)}>
      {query.isLoading ? <Spinner /> : query.error ? <Alert tone="error">{errorMessage(query.error)}</Alert> : c && s && (
        <div className="space-y-4">
          {error && <Alert tone="error">{errorMessage(error)}</Alert>}
          <div className="flex flex-wrap items-center justify-between gap-2 text-sm text-slate">
            <span><Badge tone={STATUS[c.status].tone}>{STATUS[c.status].label}</Badge> Started {dateTime(c.createdAt)}{c.createdByName ? ` by ${c.createdByName}` : ""}{c.approvedAt ? ` · finished ${dateTime(c.approvedAt)}${c.approvedByName ? ` by ${c.approvedByName}` : ""}` : ""}</span>
            <PdfButtons printLabel={editable ? "Count sheet" : "Audit report"} source={() => countPdf(c)} />
          </div>
          <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
            <Stat label="Counted" value={`${s.counted} / ${s.products}`} />
            <Stat label="Correct" value={s.matched} tone="green" />
            <Stat label="Short (missing)" value={s.short} tone={s.short ? "red" : undefined} hint={s.missingValue != null ? `${money(s.missingValue)} at cost` : undefined} />
            <Stat label="Over (extra)" value={s.over} hint={s.extraValue != null ? `${money(s.extraValue)} at cost` : undefined} />
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search by name, SKU or barcode" />
            {([["", "All"], ["todo", "Not counted"], ["different", "Differences"]] as const).map(([v, l]) => (
              <button key={v} type="button" onClick={() => { setOnly(v); setPage(0); }} aria-pressed={only === v}
                className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", only === v ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>{l}</button>
            ))}
          </div>
          <Table empty={rows.length === 0 && <p className="py-10 text-center text-slate">Nothing here.</p>}
            head={<><Th>Product</Th><Th right>In the records</Th><Th right>Counted</Th><Th right>Difference</Th>{s.missingValue != null && <Th right>Value</Th>}</>}>
            {rows.slice(page * 50, (page + 1) * 50).map((l) => {
              const entry = typed[l.productId];
              const record = Number(l.countedQuantity == null || entry !== undefined ? l.quantityNow : l.systemQuantity);
              const count = entry !== undefined ? (entry === "" ? null : Number(entry)) : l.countedQuantity == null ? null : Number(l.countedQuantity);
              const diff = count == null ? null : Math.round((count - record) * 10000) / 10000;
              return (
                <tr key={l.productId}>
                  <td className="min-w-44"><p className="font-semibold text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}{l.notes ? ` · ${l.notes}` : ""}</p></td>
                  <td className="num text-right text-slate">{record} {l.unitCode}</td>
                  <td className="text-right">{editable ? <NumInput label={`Counted: ${l.name}`} className="ml-auto w-24" step={l.allowsFraction ? "any" : "1"} placeholder="—" value={entry ?? (l.countedQuantity == null ? "" : Number(l.countedQuantity))}
                    onChange={(v) => setTyped((t) => ({ ...t, [l.productId]: v }))} /> : <span className="num">{count ?? "Not counted"}</span>}</td>
                  <td className={clsx("num text-right font-semibold", !diff ? "text-slate" : diff < 0 ? "text-danger" : "text-emerald-600")}>{diff == null ? "—" : diff === 0 ? "Correct" : signed(diff)}</td>
                  {s.missingValue != null && <td className="num text-right text-slate">{entry === undefined && Number(l.varianceValue) ? money(l.varianceValue) : "—"}</td>}
                </tr>
              );
            })}
          </Table>
          <Pager page={page} size={50} total={rows.length} onChange={setPage} />
          {editable && <p className="text-xs text-slate">You can keep selling and moving goods during a count: each product is compared with the records at the moment you save its count.</p>}
        </div>
      )}
    </Dialog>
  );
}

/** While counting: a sheet to write on. Afterwards: the audit report. */
function countPdf(c: Count) {
  const open = c.status === "COUNTING" || c.status === "SUBMITTED";
  const s = c.summary;
  const costs = s.missingValue != null;
  return reportPdf({
    kind: "INVENTORY_REPORT", title: open ? `Count sheet: ${c.warehouseName}` : `Stock audit: ${c.warehouseName}`,
    subtitle: `${c.stocktakeNo} · ${date(c.countDate)} · ${s.counted} of ${s.products} counted · ${s.matched} correct · ${s.short} short · ${s.over} over${costs ? ` · ${money(s.missingValue)} missing` : ""}`,
    blocks: [{ type: "table", columns: [{ label: "Product", weight: 6, main: true }, { label: "Records", align: "RIGHT", weight: 2 }, { label: "Counted", align: "RIGHT", weight: 2 }, { label: "Difference", align: "RIGHT", weight: 2 }, ...(costs ? [{ label: "Value", align: "RIGHT" as const, weight: 3 }] : [])],
      lines: c.lines.map((l) => ({ cells: [`${l.name}\n${l.sku}`, `${Number(l.countedQuantity == null ? l.quantityNow : l.systemQuantity)} ${l.unitCode}`, l.countedQuantity == null ? (open ? "______" : "Not counted") : String(Number(l.countedQuantity)),
        l.varianceQuantity == null ? "—" : signed(Number(l.varianceQuantity)), ...(costs ? [Number(l.varianceValue) ? money(l.varianceValue) : "—"] : [])], style: Number(l.varianceQuantity) ? "BOLD" as const : undefined })) }],
  });
}
