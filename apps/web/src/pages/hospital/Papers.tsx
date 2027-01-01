import { useQueryClient } from "@tanstack/react-query";
import { Mail, MessageCircle, Printer } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { addDays, SearchBox, Tabs, useCan, useDebounced, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Input, PageHeader, Spinner } from "../../components/ui";
import { api, errorMessage } from "../../lib/api";
import { money } from "../../lib/format";
import { Setup, useWhatsAppSettings } from "../app/WhatsApp";
import { DateRange, H, Pick, query, saveFile, useH, useHospitalTime, useSave } from "./kit";

type Channel = "EMAIL" | "WHATSAPP";
interface Paper { kind: string; id: number; documentNo: string; patientId: number; title: string; readyAt: string; amount: number | null; patientNo: string; patientName: string; phone: string | null; email: string | null; messages: { channel: Channel; to: string; at: string; by: string; opens: number; status: string }[] | null }
interface Sent { kind: string; id: number; messageId?: number; status: string; to?: string; error?: string; link?: string }

const KINDS: [string, string][] = [["LAB", "Laboratory results"], ["SCAN", "Scan results"], ["RECEIPT", "Receipts"], ["INVOICE", "Invoices"]];
const one: Record<string, string> = { LAB: "Laboratory result", SCAN: "Scan result", RECEIPT: "Receipt", INVOICE: "Invoice" };
const keyOf = (p: { kind: string; id: number }) => `${p.kind}${p.id}`;

export function Papers() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "send";
  return (
    <>
      <PageHeader title="Send to patients" description="Results and receipts as a PDF with the hospital's name and logo, by email or WhatsApp." />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={[{ value: "send", label: "Ready to send" }, { value: "whatsapp", label: "WhatsApp set-up", hidden: !can("org.manage") }]} />
      {tab === "whatsapp" ? <WhatsAppSetup /> : <PaperList />}
    </>
  );
}

function WhatsAppSetup() {
  const q = useWhatsAppSettings(true, `${H}/patient-messages/whatsapp`);
  return q.data ? <Setup settings={q.data} root={`${H}/patient-messages/whatsapp`} /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner />;
}

/** The same list serves the front desk for everybody and a patient's own page for one person. */
export function PaperList({ patientId }: { patientId?: number }) {
  const { today, stamp } = useHospitalTime();
  const toast = useToast(), qc = useQueryClient();
  const [kind, setKind] = useState(""), [q, setQ] = useState(""), [unsent, setUnsent] = useState(!patientId), [range, setRange] = useState<[string, string]>([addDays(today, -6), today]);
  const list = useH<Paper[]>(`/patient-messages${query({ kind, q: useDebounced(q, 250), unsent, patientId, ...(patientId ? {} : { from: range[0], to: range[1] }) })}`, { keep: true });
  const [picked, setPicked] = useState<string[]>([]), [busy, setBusy] = useState<string | null>(null), [results, setResults] = useState<{ sent: Sent[]; papers: Paper[]; channel: Channel } | null>(null), [single, setSingle] = useState<[Paper, Channel] | null>(null);
  const rows = list.data ?? [], chosen = rows.filter((p) => picked.includes(keyOf(p)));
  const send = async (papers: Paper[], channel: Channel, other?: string) => {
    setSingle(null);
    const out: Sent[] = [];
    setBusy(`0 of ${papers.length}`);
    try {
      for (let i = 0; i < papers.length; i += 10) {
        out.push(...(await api<Sent[]>("POST", `${H}/patient-messages/send`, { body: { items: papers.slice(i, i + 10).map((p) => ({ kind: p.kind, id: p.id })), channel, ...(other ? { [channel === "EMAIL" ? "email" : "phone"]: other } : {}) } })));
        setBusy(`${out.length} of ${papers.length}`);
      }
    } catch (e) {
      toast({ tone: "error", title: "Sending stopped", body: errorMessage(e) });
    }
    setBusy(null);
    setPicked([]);
    qc.invalidateQueries({ queryKey: ["hospital"] });
    if (out.length) setResults({ sent: out, papers, channel });
  };
  return (
    <Card title={patientId ? "Results and receipts to send" : undefined}>
      <div className="mb-4 flex flex-wrap items-center gap-2">
        {!patientId && <><SearchBox value={q} onChange={setQ} placeholder="Patient, number or phone" /><DateRange from={range[0]} to={range[1]} max={today} onChange={(a, b) => { setRange([a, b]); setPicked([]); }} /></>}
        <Pick label="Kind" value={kind} onChange={(k) => { setKind(k); setPicked([]); }} all="Everything" options={KINDS} /><label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={unsent} onChange={(e) => setUnsent(e.target.checked)} />Not sent yet</label>
      </div>
      {rows.length > 0 && <div className="sticky top-2 z-10 mb-3 flex flex-wrap items-center gap-2 rounded-xl bg-cloud p-3 ring-1 ring-line">
        <label className="flex flex-1 items-center gap-2 text-sm font-medium"><input type="checkbox" checked={rows.every((p) => picked.includes(keyOf(p)))} onChange={(e) => setPicked(e.target.checked ? rows.map(keyOf) : [])} />{busy ? `Sending, ${busy}` : chosen.length ? `${chosen.length} chosen` : `All ${rows.length}`}</label>
        <Button size="sm" disabled={!chosen.length || !!busy} onClick={() => send(chosen, "EMAIL")}><Mail className="size-4" aria-hidden />Email</Button><Button size="sm" disabled={!chosen.length || !!busy} onClick={() => send(chosen, "WHATSAPP")}><MessageCircle className="size-4" aria-hidden />WhatsApp</Button>
      </div>}
      {list.isLoading ? <Spinner /> : list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : !rows.length ? <Empty title={unsent ? "Everything has been sent" : "Nothing here"} /> : (
        <ul className="divide-y divide-line">
          {rows.map((p) => (
            <li key={keyOf(p)} className="flex flex-wrap items-center gap-x-4 gap-y-2 py-3">
              <input type="checkbox" className="size-4" aria-label={`Choose ${one[p.kind]} of ${p.patientName}`} checked={picked.includes(keyOf(p))} onChange={() => setPicked(picked.includes(keyOf(p)) ? picked.filter((x) => x !== keyOf(p)) : [...picked, keyOf(p)])} />
              <span className="min-w-52 flex-1"><b className="text-navy">{p.patientName}</b><span className="block text-sm">{one[p.kind]}{p.title !== one[p.kind] && `: ${p.title}`}{p.amount !== null && `, ${money(p.amount)}`}</span><span className="block text-xs text-slate">{p.documentNo} · {stamp(p.readyAt)}</span></span>
              <span className="min-w-44 text-xs text-slate">{p.messages?.length ? p.messages.slice(0, 2).map((m, i) => <span key={i} className="block"><Badge tone={m.status === "FAILED" ? "red" : ["SENT", "DELIVERED", "OPENED"].includes(m.status) ? "green" : "gold"}>{m.channel === "EMAIL" ? "Email" : "WhatsApp"} {m.status === "FAILED" ? "failed" : m.status === "READY" ? "not sent yet" : m.status === "QUEUED" ? "on its way" : "sent"}</Badge> {stamp(m.at)}{m.opens > 0 && ", opened"}</span>) : <>{p.email ?? "No email"}<span className="block">{p.phone ?? "No phone"}</span></>}</span>
              <span className="flex gap-1"><Button size="sm" variant="ghost" aria-label={`Open ${p.documentNo}`} onClick={() => saveFile(`${H}/patient-messages/${p.kind}/${p.id}/pdf`, `${p.documentNo}.pdf`).catch((e) => toast({ tone: "error", title: errorMessage(e) }))}><Printer className="size-4" aria-hidden />PDF</Button><Button size="sm" variant="secondary" disabled={!!busy} onClick={() => setSingle([p, "EMAIL"])}>Email</Button><Button size="sm" variant="secondary" disabled={!!busy} onClick={() => setSingle([p, "WHATSAPP"])}>WhatsApp</Button></span>
            </li>
          ))}
        </ul>
      )}
      {single && <SendOne paper={single[0]} channel={single[1]} onSend={(other) => send([single[0]], single[1], other)} onClose={() => setSingle(null)} />}
      {results && <Outcome {...results} onClose={() => setResults(null)} />}
    </Card>
  );
}

function SendOne({ paper, channel, onSend, onClose }: { paper: Paper; channel: Channel; onSend: (other?: string) => void; onClose: () => void }) {
  const known = (channel === "EMAIL" ? paper.email : paper.phone) ?? "";
  const [to, setTo] = useState(known);
  return (
    <Dialog open onClose={onClose} title={`${one[paper.kind]} of ${paper.patientName}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!to.trim()} onClick={() => onSend(to.trim() === known ? undefined : to.trim())}>{channel === "EMAIL" ? "Send email" : "Send on WhatsApp"}</Button></>}>
      <Input label={channel === "EMAIL" ? "Email address" : "WhatsApp number"} type={channel === "EMAIL" ? "email" : "tel"} value={to} onChange={(e) => setTo(e.target.value)} hint={to.trim() !== known && known ? "This is not the one on the patient's record." : undefined} />
    </Dialog>
  );
}

/** What happened to each one. Without a WhatsApp gateway the person presses Send on their own WhatsApp, one patient at a time. */
function Outcome({ sent, papers, channel, onClose }: { sent: Sent[]; papers: Paper[]; channel: Channel; onClose: () => void }) {
  const [opened, setOpened] = useState<number[]>([]);
  const done = useSave<number>((id) => ({ path: `/patient-messages/${id}/sent` }));
  const ok = sent.filter((s) => ["QUEUED", "SENT"].includes(s.status)).length, links = sent.filter((s) => s.link), bad = sent.filter((s) => s.status === "FAILED");
  const name = (s: Sent) => papers.find((p) => keyOf(p) === keyOf(s));
  return (
    <Dialog open onClose={onClose} title={links.length ? "Send each one from your WhatsApp" : channel === "EMAIL" ? "Emails" : "WhatsApp messages"} footer={<Button onClick={onClose}>Close</Button>}>
      <div className="flex flex-col gap-4">
        {ok > 0 && <Alert tone="success">{ok} {channel === "EMAIL" ? (ok === 1 ? "email is" : "emails are") + " on the way." : "sent."}</Alert>}
        {links.length > 0 && <><p className="text-sm text-slate">Each button opens WhatsApp with the message ready. The patient's link asks for their date of birth or phone number before it opens the document.</p><ul className="divide-y divide-line">{links.map((s) => <li key={keyOf(s)} className="flex items-center justify-between gap-3 py-2.5 text-sm"><span><b className="text-navy">{name(s)?.patientName}</b><span className="block text-xs text-slate">{one[s.kind]}, {s.to}</span></span>{opened.includes(s.messageId!) ? <Badge tone="green">Opened</Badge> : <a className="inline-flex min-h-10 items-center gap-1.5 rounded-xl bg-emerald px-3.5 text-sm font-semibold text-white" href={s.link} target="_blank" rel="noopener noreferrer" onClick={() => { setOpened([...opened, s.messageId!]); done.mutate(s.messageId!); }}><MessageCircle className="size-4" aria-hidden />Open WhatsApp</a>}</li>)}</ul></>}
        {bad.length > 0 && <Alert tone="error" title={`${bad.length} not sent`}><ul>{bad.map((s) => <li key={keyOf(s)}>{s.error ?? name(s)?.patientName}</li>)}</ul></Alert>}
      </div>
    </Dialog>
  );
}
