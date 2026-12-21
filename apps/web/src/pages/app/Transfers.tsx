import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ArrowRight, PackageCheck, Send, Truck, Undo2 } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { NumInput, Pager, Table, Th, useCan, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Select, Spinner, Toggle } from "../../components/ui";
import { api, errorMessage, get, post } from "../../lib/api";
import { date, dateTime, money, newKey } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { DocRef, Page, ReorderRow } from "../../lib/types";
import { PdfButtons } from "../../components/PdfButtons";
import { recordPdf } from "../../lib/pdf";

export type TransferStatus = "REQUESTED" | "IN_TRANSIT" | "RECEIVED" | "CANCELLED";

export interface TransferRow {
  id: number; transferNo: string; status: TransferStatus; fromWarehouseId: number; fromName: string; toWarehouseId: number; toName: string;
  toBranchId: number; toBranchName: string; requestedAt: string | null; requestedByName: string | null; dispatchedOn: string | null;
  dispatchedAt: string | null; dispatchedByName: string | null; receivedOn: string | null; receivedAt: string | null; receivedByName: string | null;
  totalValue?: number; receivedValue?: number | null; shortageValue?: number; notes: string | null; receiptNotes: string | null; lineCount: number; units: number;
}

interface TransferLine {
  id: number; lineNo: number; productId: number; name: string; sku: string; barcode: string | null; unitCode: string; allowsFraction: boolean;
  requestedQuantity: number | null; quantity: number; receivedQuantity: number | null; value?: number; receivedValue?: number | null;
}

interface TransferDetail extends TransferRow { requestedBy: number | null; lines: TransferLine[] }

const STATUS: Record<TransferStatus, { label: string; tone: "gold" | "navy" | "green" | "slate" }> = {
  REQUESTED: { label: "Asked for", tone: "gold" },
  IN_TRANSIT: { label: "On the way", tone: "navy" },
  RECEIVED: { label: "Received", tone: "green" },
  CANCELLED: { label: "Withdrawn", tone: "slate" },
};

const n = (v: unknown) => Number(v ?? 0) || 0;
const qty = (v: unknown) => String(Number(v ?? 0));

/** Transfers between the warehouse and the shops. The owner sees them all; shop staff see the ones for their shops. */
export function TransfersPanel({ owner }: { owner?: boolean }) {
  const can = useCan();
  const { me } = useUserSession();
  const [params, setParams] = useSearchParams();
  const [status, setStatus] = useState<"" | TransferStatus>("");
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<{ id: number; mode: "view" | "receive" | "send" } | null>(() => {
    const id = Number(params.get("id"));
    return id > 0 ? { id, mode: "view" } : null;
  });
  const list = useQuery({
    queryKey: ["transfers", status, page],
    queryFn: () => get<Page<TransferRow>>(`/api/transfers?status=${status}&page=${page}&size=30`),
  });
  const close = () => {
    setOpen(null);
    if (params.get("id")) { params.delete("id"); setParams(params, { replace: true }); }
  };
  const chips: [string, "" | TransferStatus][] = owner
    ? [["All", ""], ["Requests from shops", "REQUESTED"], ["On the way", "IN_TRANSIT"], ["Received", "RECEIVED"], ["Withdrawn", "CANCELLED"]]
    : [["All", ""], ["To confirm", "IN_TRANSIT"], ["Asked for", "REQUESTED"], ["Received", "RECEIVED"]];

  return (
    <Card title={owner ? "Transfers to shops" : "Deliveries from the warehouse"}
      description={owner ? "Requests from shops, goods on their way, and what each shop confirmed it received."
        : "Goods the owner sends from the warehouse. Count them when they arrive and confirm what you received."}>
      <div className="mb-4 flex flex-wrap gap-2">
        {chips.map(([label, v]) => (
          <button key={label} onClick={() => { setStatus(v); setPage(0); }} aria-pressed={status === v}
            className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", status === v ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>{label}</button>
        ))}
      </div>
      {list.isLoading ? <Spinner /> : (
        <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">{owner ? "No transfers yet. Send goods to the shops from the “Send to shops” tab." : "Nothing here yet."}</p>}
          head={<><Th>Transfer</Th><Th>From → to</Th><Th right>Items</Th><Th>Status</Th><Th>People</Th>{owner && <Th right>Value</Th>}<Th /></>}>
          {list.data?.items.map((t) => {
            const mine = t.status === "REQUESTED" && t.requestedByName === me?.user.name;
            return (
              <tr key={t.id}>
                <td>
                  <button className="font-semibold text-navy hover:underline" onClick={() => setOpen({ id: t.id, mode: "view" })}>{t.transferNo}</button>
                  <p className="text-xs text-slate">{t.dispatchedOn ? `Sent ${date(t.dispatchedOn)}` : t.requestedAt ? `Asked ${dateTime(t.requestedAt)}` : ""}</p>
                </td>
                <td className="whitespace-nowrap"><span className="text-slate">{t.fromName}</span> <ArrowRight className="inline size-3.5 text-slate" aria-hidden /> <span className="font-medium text-navy">{t.toName}</span>
                  <p className="text-xs text-slate">{t.toBranchName}</p></td>
                <td className="num text-right">{t.lineCount} · {qty(t.units)} units</td>
                <td>
                  <Badge tone={STATUS[t.status].tone}>{STATUS[t.status].label}</Badge>
                  {t.status === "RECEIVED" && n(t.shortageValue) > 0 && <p className="mt-1 text-xs font-semibold text-danger">Goods missing: {money(t.shortageValue)}</p>}
                  {t.status === "RECEIVED" && t.shortageValue === undefined && t.receiptNotes && <p className="mt-1 text-xs text-slate">{t.receiptNotes}</p>}
                </td>
                <td className="text-xs text-slate">
                  {t.requestedByName && <p>Asked by {t.requestedByName}</p>}
                  {t.dispatchedByName && <p>Sent by {t.dispatchedByName}</p>}
                  {t.receivedByName && <p>Received by {t.receivedByName}</p>}
                </td>
                {owner && <td className="num text-right">{t.totalValue != null && t.status !== "REQUESTED" ? money(t.totalValue) : "—"}</td>}
                <td className="whitespace-nowrap text-right">
                  {t.status === "IN_TRANSIT" && can("inventory.transfer") && (
                    <Button size="sm" onClick={() => setOpen({ id: t.id, mode: "receive" })}><PackageCheck className="size-4" />Confirm receipt</Button>
                  )}
                  {t.status === "REQUESTED" && owner && <Button size="sm" onClick={() => setOpen({ id: t.id, mode: "send" })}><Send className="size-4" />Send</Button>}
                  {t.status === "REQUESTED" && !owner && mine && <CancelButton id={t.id} label="Withdraw" />}
                </td>
              </tr>
            );
          })}
        </Table>
      )}
      {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
      {open?.mode === "view" && <TransferDialog id={open.id} owner={owner} onClose={close} onAction={(mode) => setOpen({ id: open.id, mode })} />}
      {open?.mode === "receive" && <ReceiveDialog id={open.id} onClose={close} />}
      {open?.mode === "send" && <SendRequestedDialog id={open.id} onClose={close} />}
    </Card>
  );
}

function useTransfer(id: number) {
  return useQuery({ queryKey: ["transfer", id], queryFn: () => get<TransferDetail>(`/api/transfers/${id}`) });
}

function refreshAll(qc: ReturnType<typeof useQueryClient>) {
  ["transfers", "transfer", "warehouse-stock", "warehouse-refill", "stock", "stock-summary", "alerts", "reorder", "products"].forEach((k) => qc.invalidateQueries({ queryKey: [k] }));
}

function CancelButton({ id, label }: { id: number; label: string }) {
  const qc = useQueryClient();
  const toast = useToast();
  const cancel = useMutation({
    mutationFn: () => post<DocRef>(`/api/transfers/${id}/cancel`, { reason: null }),
    onSuccess: (r) => { refreshAll(qc); toast({ tone: "success", title: `${r.number} withdrawn` }); },
    onError: (e) => toast({ tone: "error", title: "Not withdrawn", body: errorMessage(e) }),
  });
  return <Button size="sm" variant="ghost" loading={cancel.isPending} onClick={() => cancel.mutate()}><Undo2 className="size-4" />{label}</Button>;
}

function TransferDialog({ id, owner, onClose, onAction }: { id: number; owner?: boolean; onClose: () => void; onAction: (m: "receive" | "send") => void }) {
  const can = useCan();
  const t = useTransfer(id);
  const d = t.data;
  return (
    <Dialog open onClose={onClose} title={d ? `${d.transferNo}: ${d.fromName} → ${d.toName}` : "Transfer"} size="lg"
      footer={<>
        {d?.status === "IN_TRANSIT" && owner && <span className="mr-auto"><CancelButton id={d.id} label="Call back to the warehouse" /></span>}
        {d?.status === "REQUESTED" && owner && <span className="mr-auto"><CancelButton id={d.id} label="Withdraw request" /></span>}
        {d && <PdfButtons source={() => recordPdf(`/api/documents/transfers/${d.id}`, `transfer-${d.transferNo}.pdf`)} />}
        <Button variant="secondary" onClick={onClose}>Close</Button>
        {d?.status === "IN_TRANSIT" && can("inventory.transfer") && <Button onClick={() => onAction("receive")}><PackageCheck className="size-4" />Confirm receipt</Button>}
        {d?.status === "REQUESTED" && owner && <Button onClick={() => onAction("send")}><Send className="size-4" />Send</Button>}
      </>}>
      {!d ? <Spinner /> : (
        <div className="space-y-4">
          <div className="flex flex-wrap items-center gap-2 text-sm">
            <Badge tone={STATUS[d.status].tone}>{STATUS[d.status].label}</Badge>
            {d.requestedByName && <span className="text-slate">Asked by {d.requestedByName} {d.requestedAt ? dateTime(d.requestedAt) : ""}</span>}
            {d.dispatchedByName && <span className="text-slate">· Sent by {d.dispatchedByName} {d.dispatchedOn ? date(d.dispatchedOn) : ""}</span>}
            {d.receivedByName && <span className="text-slate">· Received by {d.receivedByName} {d.receivedAt ? dateTime(d.receivedAt) : ""}</span>}
          </div>
          {d.notes && <p className="rounded-xl bg-cloud px-3 py-2 text-sm text-navy">{d.notes}</p>}
          {d.status === "RECEIVED" && n(d.shortageValue) > 0 && (
            <Alert tone="error" title={`Goods missing on arrival: ${money(d.shortageValue)} at cost`}>{d.receiptNotes ?? "No reason was given."}</Alert>
          )}
          {d.status === "RECEIVED" && !n(d.shortageValue) && d.receiptNotes && <Alert tone="info">{d.receiptNotes}</Alert>}
          <Table head={<><Th>Product</Th><Th right>Asked for</Th><Th right>Sent</Th><Th right>Received</Th>{d.lines.some((l) => l.value != null) && <Th right>Value sent</Th>}</>}>
            {d.lines.map((l) => {
              const short = l.receivedQuantity != null && n(l.receivedQuantity) < n(l.quantity);
              return (
                <tr key={l.id}>
                  <td><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}</p></td>
                  <td className="num text-right text-slate">{l.requestedQuantity != null ? `${qty(l.requestedQuantity)} ${l.unitCode}` : "—"}</td>
                  <td className="num text-right">{d.status === "REQUESTED" ? "—" : `${qty(l.quantity)} ${l.unitCode}`}</td>
                  <td className={clsx("num text-right font-semibold", short ? "text-danger" : "text-navy")}>{l.receivedQuantity != null ? `${qty(l.receivedQuantity)} ${l.unitCode}` : "—"}</td>
                  {l.value != null && <td className="num text-right">{d.status === "REQUESTED" ? "—" : money(l.value)}</td>}
                </tr>
              );
            })}
          </Table>
        </div>
      )}
    </Dialog>
  );
}

/** The shop counts what arrived. Anything short is written off and the owner is told at once. */
export function ReceiveDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const t = useTransfer(id);
  const [got, setGot] = useState<Record<number, string>>({});
  const [notes, setNotes] = useState("");
  const [key] = useState(newKey);
  const d = t.data;
  const lines = d?.lines.map((l) => ({ ...l, got: got[l.id] ?? qty(l.quantity) })) ?? [];
  const short = lines.filter((l) => n(l.got) < n(l.quantity));
  const over = lines.filter((l) => n(l.got) > n(l.quantity));
  const receive = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/transfers/${id}/receive`, {
      idempotencyKey: key, body: { notes: notes || null, lines: lines.map((l) => ({ lineId: l.id, receivedQuantity: n(l.got) })) },
    }),
    onSuccess: (r) => {
      refreshAll(qc);
      toast({ tone: short.length ? "warning" : "success", title: `${r.number} received`, body: short.length ? "The owner has been told what was missing." : "The goods are now in your stock." });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={d ? `Confirm receipt of ${d.transferNo}` : "Confirm receipt"} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={receive.isPending} disabled={!d || over.length > 0 || (short.length > 0 && !notes.trim())} onClick={() => receive.mutate()}>
          <PackageCheck className="size-4" />{short.length ? "Confirm with goods missing" : "Everything arrived"}</Button></>}>
      {!d ? <Spinner /> : (
        <div className="space-y-4">
          <p className="text-sm text-slate">From <span className="font-semibold text-navy">{d.fromName}</span> to <span className="font-semibold text-navy">{d.toName}</span>. Count each item and enter how many actually arrived.</p>
          {receive.isError && <Alert tone="error">{errorMessage(receive.error)}</Alert>}
          <Table head={<><Th>Product</Th><Th right>Sent</Th><Th right>Arrived</Th></>}>
            {lines.map((l) => (
              <tr key={l.id}>
                <td><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}{l.barcode ? ` · ${l.barcode}` : ""}</p></td>
                <td className="num text-right">{qty(l.quantity)} {l.unitCode}</td>
                <td className="px-2"><NumInput label={`How many ${l.name} arrived`} value={l.got} onChange={(v) => setGot((g) => ({ ...g, [l.id]: v }))}
                  className={clsx("ml-auto w-24", n(l.got) < n(l.quantity) && "!ring-danger")} step={l.allowsFraction ? "any" : "1"} /></td>
              </tr>
            ))}
          </Table>
          {over.length > 0 && <Alert tone="error">More than was sent: {over.map((l) => l.name).join(", ")}. Enter what was sent at most.</Alert>}
          {short.length > 0 && (
            <Alert tone="warning" title="Some goods did not arrive">
              {short.map((l) => `${qty(n(l.quantity) - n(l.got))} ${l.unitCode} ${l.name}`).join(", ")} will be recorded as missing and the owner will be alerted.
            </Alert>
          )}
          <Field label={short.length ? "What happened? (needed when goods are missing)" : "Note (optional)"}>
            <textarea className="input" rows={2} maxLength={500} value={notes} onChange={(e) => setNotes(e.target.value)} />
          </Field>
        </div>
      )}
    </Dialog>
  );
}

/** The owner sends what a shop asked for, changing the quantities if needed. */
function SendRequestedDialog({ id, onClose }: { id: number; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const { me } = useUserSession();
  const stores = me?.storageWarehouses ?? [];
  const t = useTransfer(id);
  const [from, setFrom] = useState<number | null>(stores[0]?.id ?? null);
  const [send, setSend] = useState<Record<number, string>>({});
  const [key] = useState(newKey);
  const stock = useQuery({
    queryKey: ["warehouse-stock", from, ""],
    queryFn: () => get<{ items: { productId: number; quantity: number }[] }>(`/api/warehouse/${from}/stock`),
    enabled: from != null,
  });
  const held = new Map((stock.data?.items ?? []).map((i) => [i.productId, n(i.quantity)]));
  const d = t.data;
  const lines = d?.lines.map((l) => ({ ...l, send: send[l.productId] ?? qty(l.requestedQuantity ?? l.quantity) })) ?? [];
  const tooMany = lines.filter((l) => n(l.send) > (held.get(l.productId) ?? 0));
  const go = useMutation({
    mutationFn: () => api<DocRef>("POST", `/api/transfers/${id}/send`, {
      idempotencyKey: key, body: { fromWarehouseId: from, lines: lines.map((l) => ({ productId: l.productId, quantity: n(l.send) })) },
    }),
    onSuccess: (r) => { refreshAll(qc); toast({ tone: "success", title: `${r.number} sent to ${d?.toName}`, body: "The shop will confirm what arrives." }); onClose(); },
  });
  return (
    <Dialog open onClose={onClose} title={d ? `Send ${d.toName} what it asked for` : "Send"} size="lg"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={go.isPending} disabled={!d || from == null || tooMany.length > 0 || lines.every((l) => n(l.send) <= 0)} onClick={() => go.mutate()}><Truck className="size-4" />Send now</Button></>}>
      {!d ? <Spinner /> : (
        <div className="space-y-4">
          {d.notes && <p className="rounded-xl bg-cloud px-3 py-2 text-sm text-navy">“{d.notes}” — {d.requestedByName}</p>}
          {stores.length > 1 && (
            <Select label="Send from" value={from ?? ""} onChange={(e) => setFrom(Number(e.target.value))}>
              {stores.map((w) => <option key={w.id} value={w.id}>{w.name}</option>)}
            </Select>
          )}
          {go.isError && <Alert tone="error">{errorMessage(go.error)}</Alert>}
          <Table head={<><Th>Product</Th><Th right>Asked for</Th><Th right>In the warehouse</Th><Th right>Send</Th></>}>
            {lines.map((l) => (
              <tr key={l.id}>
                <td className="font-medium text-navy">{l.name}</td>
                <td className="num text-right text-slate">{qty(l.requestedQuantity ?? l.quantity)} {l.unitCode}</td>
                <td className={clsx("num text-right", (held.get(l.productId) ?? 0) <= 0 && "text-danger")}>{stock.isLoading ? "…" : `${held.get(l.productId) ?? 0} ${l.unitCode}`}</td>
                <td className="px-2"><NumInput label={`Send ${l.name}`} value={l.send} onChange={(v) => setSend((s) => ({ ...s, [l.productId]: v }))}
                  className={clsx("ml-auto w-24", n(l.send) > (held.get(l.productId) ?? 0) && "!ring-danger")} /></td>
              </tr>
            ))}
          </Table>
          {tooMany.length > 0 && <p className="text-sm text-danger">Not enough in the warehouse for {tooMany.map((l) => l.name).join(", ")}. Send less, or order more from the supplier.</p>}
          <p className="text-xs text-slate">Enter 0 to leave an item out.</p>
        </div>
      )}
    </Dialog>
  );
}

/**
 * Refill one shop from the warehouse: the owner sends straight away (and sees what the warehouse holds); shop managers ask
 * the owner, without seeing the warehouse's stock.
 */
export function RefillFromWarehouseDialog({ open, shopId, shopName, onClose }: { open: boolean; shopId: number; shopName: string; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const can = useCan();
  const { me } = useUserSession();
  const owner = can("warehouse.manage");
  const stores = me?.storageWarehouses ?? [];
  const [all, setAll] = useState(false);
  const [edits, setEdits] = useState<Record<number, { include?: boolean; qty?: string }>>({});
  const [notes, setNotes] = useState("");
  const [key, setKey] = useState(newKey);
  const rows = useQuery({ queryKey: ["reorder", shopId, all], queryFn: () => get<ReorderRow[]>(`/api/inventory/reorder?warehouseId=${shopId}&all=${all}`), enabled: open });
  const lines = (rows.data ?? [])
    .filter((r) => !owner || n(r.inWarehouse) > 0 || all)
    .map((r) => {
      const suggested = Math.max(0, n(r.suggestedQuantity));
      const cap = owner ? Math.min(suggested, n(r.inWarehouse)) : suggested;
      return { ...r, include: edits[r.productId]?.include ?? (!all || n(r.quantity) <= n(r.reorderLevel)), qty: edits[r.productId]?.qty ?? String(cap) };
    });
  const chosen = lines.filter((l) => l.include && n(l.qty) > 0);
  const tooMany = owner ? chosen.filter((l) => n(l.qty) > n(l.inWarehouse)) : [];
  const edit = (id: number, patch: { include?: boolean; qty?: string }) => setEdits((e) => ({ ...e, [id]: { ...e[id], ...patch } }));
  const submit = useMutation({
    mutationFn: () => owner
      ? api<{ transfers: DocRef[] }>("POST", "/api/transfers/dispatch", {
        idempotencyKey: key, body: { fromWarehouseId: stores[0]?.id, notes: notes || null, shops: [{ shopId, lines: chosen.map((l) => ({ productId: l.productId, quantity: n(l.qty) })) }] },
      }).then((r) => r.transfers[0])
      : api<DocRef>("POST", "/api/transfers/requests", {
        idempotencyKey: key, body: { shopId, notes: notes || null, lines: chosen.map((l) => ({ productId: l.productId, quantity: n(l.qty) })) },
      }),
    onSuccess: (r) => {
      refreshAll(qc);
      setKey(newKey());
      setEdits({});
      toast({ tone: "success", title: owner ? `${r.number} sent to ${shopName}` : `${r.number}: request sent to the owner`,
        body: owner ? "The shop will confirm what arrives." : "You will be told when the goods are on their way." });
      onClose();
    },
  });
  return (
    <Dialog open={open} onClose={onClose} title={owner ? `Send stock from the warehouse to ${shopName}` : `Ask the warehouse for stock for ${shopName}`} size="xl"
      footer={<>
        <span className="mr-auto self-center text-sm text-slate">{chosen.length} item{chosen.length === 1 ? "" : "s"}</span>
        <Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={submit.isPending} disabled={chosen.length === 0 || tooMany.length > 0 || (owner && !stores.length)} onClick={() => submit.mutate()}>
          {owner ? <><Truck className="size-4" />Send now</> : <><Send className="size-4" />Send request</>}
        </Button>
      </>}>
      <div className="mb-4 flex flex-wrap items-end gap-4">
        <div className="pb-2"><Toggle checked={all} onChange={(v) => { setAll(v); setEdits({}); }} label="Show all products" /></div>
        <p className="pb-2 text-sm text-slate">{owner ? "Only products the warehouse holds are listed." : "The owner decides what to send; you confirm what arrives."}</p>
      </div>
      {submit.isError && <div className="mb-3"><Alert tone="error">{errorMessage(submit.error)}</Alert></div>}
      {rows.isLoading ? <Spinner /> : lines.length === 0 ? (
        <p className="rounded-xl bg-emerald-50 px-4 py-8 text-center text-emerald-600">
          {owner ? "Nothing at or below its re-order level here is held in the warehouse." : "Nothing is at or below its re-order level."} Turn on “Show all products” to choose anything else.</p>
      ) : (
        <div className="overflow-x-auto rounded-xl ring-1 ring-line">
          <table className="w-full min-w-[720px] text-sm">
            <thead><tr className="border-b border-line bg-cloud/60"><th className="w-10 py-2.5 pl-4" /><th className="table-head">Product</th><th className="table-head text-right">In {shopName}</th>
              <th className="table-head text-right">Re-order at</th><th className="table-head text-right">Already coming</th>{owner && <th className="table-head text-right">In the warehouse</th>}
              <th className="table-head pr-4 text-right">{owner ? "Send" : "Ask for"}</th></tr></thead>
            <tbody>
              {lines.map((l) => (
                <tr key={l.productId} className={clsx("border-b border-line/70 last:border-0", !l.include && "opacity-50")}>
                  <td className="pl-4"><input type="checkbox" checked={l.include} onChange={(e) => edit(l.productId, { include: e.target.checked })} aria-label={`Include ${l.name}`} /></td>
                  <td className="py-2.5"><p className="font-medium text-navy">{l.name}</p><p className="text-xs text-slate">{l.sku}</p></td>
                  <td className={clsx("num text-right font-semibold", n(l.quantity) <= 0 ? "text-danger" : n(l.quantity) <= n(l.reorderLevel) ? "text-[#9a6b00]" : "text-navy")}>{qty(l.quantity)} {l.unitCode}</td>
                  <td className="num text-right text-slate">{n(l.reorderLevel) || "—"}</td>
                  <td className="num text-right text-slate">{n(l.incoming) || "—"}</td>
                  {owner && <td className="num text-right">{qty(l.inWarehouse)}</td>}
                  <td className="pr-4"><NumInput label={`Quantity of ${l.name}`} value={l.qty} onChange={(v) => edit(l.productId, { qty: v })}
                    className={clsx("ml-auto w-24", owner && n(l.qty) > n(l.inWarehouse) && "!ring-danger")} /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {tooMany.length > 0 && <p className="mt-3 text-sm text-danger">Not enough in the warehouse for {tooMany.map((l) => l.name).join(", ")}.</p>}
      <div className="mt-4"><Field label="Note (optional)"><textarea className="input" rows={2} maxLength={500} value={notes} onChange={(e) => setNotes(e.target.value)} /></Field></div>
    </Dialog>
  );
}
