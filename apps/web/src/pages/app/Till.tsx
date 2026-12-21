import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { LockKeyhole, Wallet } from "lucide-react";
import { useState } from "react";
import { NumInput, useCan, useToast } from "../../components/kit";
import { Alert, Button, Dialog, Field } from "../../components/ui";
import { errorMessage, get, post } from "../../lib/api";
import { dateTime, money } from "../../lib/format";

interface CurrentTill { open: boolean; id?: number; openedAt?: string; openingFloat?: number; autoOpened?: boolean; cashSales?: number; expectedCash?: number }
interface CloseResult { expectedCash: number; countedCash: number; variance: number; cashSales: number; cashReceived: number; paidOut: number; openingFloat: number }

/** Tells the owner (through the activity log) that items left a cart before payment. Never blocks the till. */
export function logVoid(warehouseId: number, cleared: boolean, lines: { productId: number; name: string; quantity: string | number; price: string | number }[]) {
  const items = lines.filter((l) => Number(l.quantity) > 0).map((l) => ({ productId: l.productId, name: l.name, quantity: Number(l.quantity) || 0, unitPrice: Number(l.price) || 0 }));
  if (items.length === 0) return;
  post("/api/sales/voids", { warehouseId, cleared, lines: items }).catch(() => {});
}

/** Records a receipt or invoice printed again after the sale (the owner is told about repeated reprints). */
export function logPrint(saleId: number, kind: "RECEIPT" | "INVOICE") {
  post(`/api/sales/${saleId}/printed`, { kind }).catch(() => {});
}

/** The cashier's till: open it with the float, close it with a blind cash count. */
export function TillBar({ branchId }: { branchId: number }) {
  const can = useCan();
  const qc = useQueryClient();
  const [dialog, setDialog] = useState<"open" | "close" | null>(null);
  const till = useQuery({ queryKey: ["till", branchId], queryFn: () => get<CurrentTill>(`/api/tills/current?branchId=${branchId}`), refetchInterval: 60_000 });
  const t = till.data;
  if (!t) return null;
  return (
    <div className="flex flex-wrap items-center gap-3 rounded-2xl bg-white px-4 py-2.5 text-sm ring-1 ring-line">
      <Wallet className={t.open ? "size-5 text-emerald-600" : "size-5 text-slate"} aria-hidden />
      {t.open ? (
        <span className="min-w-0 flex-1 text-slate">
          <span className="font-semibold text-navy">Till open</span> since {dateTime(t.openedAt)} · float {money(t.openingFloat)}
          {t.autoOpened && <span className="text-[#9a6b00]"> · opened automatically, no float counted</span>}
          {can("sales.view_all") && t.expectedCash != null && <> · cash expected now <span className="num font-semibold text-navy">{money(t.expectedCash)}</span></>}
        </span>
      ) : (
        <span className="min-w-0 flex-1 text-slate"><span className="font-semibold text-navy">No till open.</span> Count the cash in the drawer and open your till before taking cash.</span>
      )}
      {t.open ? <Button size="sm" variant="secondary" onClick={() => setDialog("close")}><LockKeyhole className="size-4" />Close till</Button>
        : <Button size="sm" onClick={() => setDialog("open")}>Open till</Button>}
      {dialog === "open" && <OpenTill branchId={branchId} onClose={() => setDialog(null)} onDone={() => qc.invalidateQueries({ queryKey: ["till", branchId] })} />}
      {dialog === "close" && t.id && <CloseTill id={t.id} onClose={() => { setDialog(null); qc.invalidateQueries({ queryKey: ["till", branchId] }); }} />}
    </div>
  );
}

function OpenTill({ branchId, onClose, onDone }: { branchId: number; onClose: () => void; onDone: () => void }) {
  const [float, setFloat] = useState("");
  const open = useMutation({ mutationFn: () => post("/api/tills", { branchId, openingFloat: Number(float) || 0 }), onSuccess: () => { onDone(); onClose(); } });
  return (
    <Dialog open onClose={onClose} title="Open till" footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={open.isPending} onClick={() => open.mutate()}>Open till</Button></>}>
      <div className="space-y-4">
        {open.isError && <Alert tone="error">{errorMessage(open.error)}</Alert>}
        <p className="text-sm text-slate">Count the cash in the drawer before your first sale. When you close the till you will count it again.</p>
        <Field label="Cash in the drawer now (float)"><NumInput value={float} onChange={setFloat} label="Float" className="w-full text-left" /></Field>
      </div>
    </Dialog>
  );
}

export function CloseTill({ id, onClose, who }: { id: number; onClose: () => void; who?: string }) {
  const toast = useToast();
  const [counted, setCounted] = useState("");
  const [notes, setNotes] = useState("");
  const [result, setResult] = useState<CloseResult | null>(null);
  const close = useMutation({
    mutationFn: () => post<CloseResult>(`/api/tills/${id}/close`, { countedCash: Number(counted) || 0, notes: notes || null }),
    onSuccess: (r) => { setResult(r); if (Number(r.variance) === 0) toast({ tone: "success", title: "Till balanced" }); },
  });
  if (result) {
    const v = Number(result.variance);
    return (
      <Dialog open onClose={onClose} title="Till closed" footer={<Button onClick={onClose}>Done</Button>}>
        <Alert tone={v === 0 ? "success" : v < 0 ? "error" : "warning"} title={v === 0 ? "Balanced" : v < 0 ? `Short by ${money(-v)}` : `Over by ${money(v)}`}>
          {v === 0 ? "The cash counted matches the sales." : "The owner has been told. Add a note if you know why."}
        </Alert>
        <dl className="mt-4 space-y-1.5 text-sm">
          <Row label="Float" value={result.openingFloat} />
          <Row label="Cash sales" value={result.cashSales} />
          <Row label="Cash customer payments" value={result.cashReceived} />
          <Row label="Cash paid out" value={Number(result.paidOut) ? -result.paidOut : 0} />
          <Row label="Expected in the drawer" value={result.expectedCash} strong />
          <Row label="Counted" value={result.countedCash} strong />
        </dl>
      </Dialog>
    );
  }
  return (
    <Dialog open onClose={onClose} title={who ? `Close ${who}'s till` : "Close till"}
      footer={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button loading={close.isPending} disabled={counted === ""} onClick={() => close.mutate()}>Close till</Button></>}>
      <div className="space-y-4">
        {close.isError && <Alert tone="error">{errorMessage(close.error)}</Alert>}
        <p className="text-sm text-slate">Count all the cash in the drawer, including the float, and enter the total. You will see whether it matches after you close.</p>
        <Field label="Cash counted"><NumInput value={counted} onChange={setCounted} label="Cash counted" className="w-full text-left" /></Field>
        <Field label="Note (optional)"><textarea className="input" rows={2} value={notes} onChange={(e) => setNotes(e.target.value)} maxLength={500} /></Field>
      </div>
    </Dialog>
  );
}

function Row({ label, value, strong }: { label: string; value: number; strong?: boolean }) {
  return <div className="flex justify-between gap-3"><dt className="text-slate">{label}</dt><dd className={`num ${strong ? "font-bold text-navy" : ""}`}>{money(value)}</dd></div>;
}
