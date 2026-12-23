import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Pager, Tabs } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import type { Page } from "../../lib/types";
import { Facts, List, query, useH, useHospitalTime, useSave } from "./kit";

type Kind = "SUPPLIER" | "TRANSFER" | "DEPARTMENT";
interface Receipt {
  type: Kind; id: number; number: string; fromName: string; toName: string; giverName: string; takerName: string | null; createdAt: string;
  confirmed?: boolean; complete: boolean | null; confirmedByName: string | null; confirmedAt: string | null; mine: boolean;
}
interface Full extends Receipt {
  lines: { id: number; name: string; unitCode: string; batchNo: string | null; quantity: number }[];
  shortages: { lineId: number; name: string; unitCode: string; sent: number; received: number }[] | null;
  confirmNotes: string | null;
}
type View = "WAITING" | "CONFIRMED" | "SHORT";

const KINDS: Record<Kind, string> = { SUPPLIER: "From a supplier", TRANSFER: "Between stores", DEPARTMENT: "To a department" };

function State({ r }: { r: Receipt }) {
  if (!r.confirmedAt) return <Badge tone="gold">Not confirmed</Badge>;
  return r.complete ? <Badge tone="green">Confirmed</Badge> : <Badge tone="red">Goods missing</Badge>;
}

export function Receipts() {
  const [params, setParams] = useSearchParams();
  const { stamp } = useHospitalTime();
  const view = (params.get("view") as View) || "WAITING";
  const page = Number(params.get("page") ?? 0);
  const open = /^(SUPPLIER|TRANSFER|DEPARTMENT)-(\d+)$/.exec(params.get("open") ?? "");
  const go = (next: Record<string, string | null>) => {
    const p = new URLSearchParams(params);
    for (const [k, v] of Object.entries(next)) if (v === null) p.delete(k); else p.set(k, v);
    setParams(p, { replace: true });
  };
  const q = useH<Page<Receipt>>(`/receipts${query({ status: view, page })}`, { keep: true });
  return (
    <>
      <PageHeader title="Receipts" description="Whoever receives goods counts them and confirms, so nothing goes missing between the supplier, the store and the department." />
      <Tabs value={view} onChange={(v) => go({ view: v, page: null })} tabs={[{ value: "WAITING", label: "To confirm" }, { value: "CONFIRMED", label: "Confirmed" }, { value: "SHORT", label: "Goods missing" }]} />
      <Card>
        <List q={q} rows={q.data?.items} keyOf={(r) => `${r.type}-${r.id}`} onOpen={(r) => go({ open: `${r.type}-${r.id}` })}
          empty={view === "WAITING" ? "Nothing is waiting to be confirmed" : view === "SHORT" ? "No missing goods have been reported" : "Nothing has been confirmed yet"}
          actions={view === "WAITING" ? (r) => r.mine && <Button size="sm" onClick={() => go({ open: `${r.type}-${r.id}` })}>Confirm</Button> : undefined}
          cols={[
            { head: "Number", main: true, cell: (r) => r.number },
            { head: "Kind", cell: (r) => KINDS[r.type] },
            { head: "From", cell: (r) => r.fromName },
            { head: "To", cell: (r) => r.toName },
            { head: "Recorded by", cell: (r) => r.giverName },
            { head: "When", cell: (r) => stamp(r.createdAt) },
            { head: "Confirmed by", hidden: view === "WAITING", cell: (r) => <>{r.confirmedByName} <State r={r} /></> },
          ]} />
        {q.data && <Pager page={page} size={30} total={q.data.total} onChange={(p) => go({ page: String(p) })} />}
      </Card>
      {open && <ReceiptDialog key={open[0]} type={open[1] as Kind} id={Number(open[2])} onClose={() => go({ open: null })} />}
    </>
  );
}

function ReceiptDialog({ type, id, onClose }: { type: Kind; id: number; onClose: () => void }) {
  const { stamp } = useHospitalTime();
  const path = `/receipts/${type}/${id}`;
  const q = useH<Full>(path);
  const [counted, setCounted] = useState<Record<number, string>>({});
  const [notes, setNotes] = useState("");
  const [missing, setMissing] = useState(false);
  const d = q.data;
  const got = (l: Full["lines"][number]) => (counted[l.id] === undefined ? Number(l.quantity) : Number(counted[l.id]));
  const bad = (l: Full["lines"][number]) => counted[l.id] === "" || !(got(l) >= 0) || got(l) > Number(l.quantity);
  const short = d?.lines.filter((l) => !bad(l) && got(l) < Number(l.quantity)) ?? [];
  const save = useSave<void, Full>(() => ({ path: `${path}/confirm`, body: { lines: missing ? short.map((l) => ({ lineId: l.id, received: got(l) })) : [], notes: notes.trim() || null } }),
    { say: missing ? "Missing goods reported" : "Receipt confirmed", quiet: true, then: onClose });
  const act = d && !d.confirmedAt && d.mine;
  const ready = d && (!missing || (short.length > 0 && !d.lines.some(bad) && notes.trim().length >= 5));
  return (
    <Dialog open onClose={onClose} title={d ? d.number : "Receipt"} size="xl"
      footer={act && (missing
        ? <><Button variant="secondary" onClick={() => setMissing(false)}>Back</Button><Button variant="danger" loading={save.isPending} disabled={!ready} onClick={() => save.mutate()}>Report missing goods</Button></>
        : <><Button variant="secondary" onClick={() => setMissing(true)}>Something is missing</Button><Button loading={save.isPending} onClick={() => save.mutate()}>Everything arrived</Button></>)}>
      {!d ? q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner /> : (
        <div className="flex flex-col gap-5">
          <Facts items={[["From", d.fromName], ["To", d.toName], ["Recorded by", d.giverName], ["Collected by", d.takerName], ["When", stamp(d.createdAt)], ["State", <State key="s" r={d} />],
            ["Confirmed by", d.confirmedByName && `${d.confirmedByName}, ${stamp(d.confirmedAt)}`], ["Notes", d.confirmNotes]]} />
          {act && <p className="text-sm">{missing ? "Enter what you actually counted. Management is told about the difference straight away." : "Count the items first. Your name and the time are kept, and a confirmation can't be changed."}</p>}
          <ul className="flex flex-col divide-y divide-line">
            {d.lines.map((l) => {
              const s = d.shortages?.find((x) => x.lineId === l.id);
              return (
                <li key={l.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
                  <div><p className="font-semibold text-navy">{l.name}</p>{l.batchNo && <p className="text-sm text-slate">Batch {l.batchNo}</p>}</div>
                  {act && missing
                    ? <div className="w-44"><Input label={`Received, of ${Number(l.quantity)} ${l.unitCode}`} type="number" inputMode="decimal" min={0} max={Number(l.quantity)} value={counted[l.id] ?? String(Number(l.quantity))} error={bad(l) ? `Between 0 and ${Number(l.quantity)}` : undefined} onChange={(e) => setCounted({ ...counted, [l.id]: e.target.value })} /></div>
                    : <p className="num font-semibold text-navy">{Number(l.quantity)} {l.unitCode}{s && <span className="block text-sm text-danger">{Number(s.received)} received</span>}</p>}
                </li>
              );
            })}
          </ul>
          {act && missing && <Input label="What happened to the missing items?" value={notes} maxLength={500} onChange={(e) => setNotes(e.target.value)} />}
          {!d.confirmedAt && !d.mine && <Alert tone="info">{type === "DEPARTMENT" ? `Waiting for ${d.toName} to confirm.` : "Waiting for another person who keeps stock to confirm."}</Alert>}
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        </div>
      )}
    </Dialog>
  );
}
