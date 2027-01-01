import { useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, Upload } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { Alert, Button, Card, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { useCan } from "../../components/kit";
import { api, ApiError, errorMessage, upload } from "../../lib/api";
import { date, money } from "../../lib/format";
import { List, useH, useStockOptions } from "./kit";
import { unzip } from "./zip";
import { fileParts, guessItems, ITEM_FIELDS, toItems, type OldItem } from "./oldList";

const BASE = "/api/hospital/imports";

interface Bills { source: string; found: number; foundTotal: number; estimates: number; estimatesTotal: number; unclear: number; brought: number; broughtTotal: number; owed: number; remaining: number; remainingTotal: number; firstAt: string; lastAt: string; added?: number }

/** Old bills sit in patients' history until somebody puts them in the accounts, because that changes what the reports say. */
export function OldBills() {
  const can = useCan();
  const qc = useQueryClient();
  const q = useH<Bills[]>("/imports/bills");
  const [busy, setBusy] = useState<Bills | null>(null);
  const [error, setError] = useState<unknown>(null);
  if (!q.data?.length) return null;
  const bring = async (b: Bills) => {
    setBusy(b);
    setError(null);
    try {
      let now = b;
      while (now.remaining > 0) {
        now = await api<Bills>("POST", `${BASE}/bills`, { body: { source: b.source } });
        setBusy(now);
        if (!now.added) break;
      }
      await qc.invalidateQueries({ queryKey: ["hospital"] });
    } catch (e) { setError(e); }
    setBusy(null);
  };
  return (
    <Card title="Old bills in the accounts" description="Each bill keeps its number and date, counts in reports and dashboards, and stays marked as imported.">
      <ul className="flex flex-col gap-6">{q.data.map((row) => {
        const b = busy?.source === row.source ? busy : row;
        return (
          <li key={row.source}>
            <p className="mb-3 font-semibold text-navy">{b.source} <span className="num font-normal text-slate">{date(b.firstAt)} to {date(b.lastAt)}</span></p>
            <dl className="mb-4 grid grid-cols-2 gap-4 sm:grid-cols-4">{([["In the accounts", b.brought, b.broughtTotal], ["Still to bring in", b.remaining, b.remainingTotal], ["Estimates, left as history", b.estimates, b.estimatesTotal]] as [string, number, number][]).map(([l, n, v]) => <div key={l}><dt className="text-sm text-slate">{l}</dt><dd className="num text-lg font-bold text-navy">{Number(n).toLocaleString()}</dd><dd className="num text-sm text-slate">{money(v)}</dd></div>)}
              <div><dt className="text-sm text-slate">Still owed on them</dt><dd className="num text-lg font-bold text-navy">{money(b.owed)}</dd></div></dl>
            {b.unclear > 0 && <p className="mb-3 text-sm text-slate">{b.unclear} without a clear date or amount stay in the patients' history.</p>}
            {b.remaining > 0 && can("patient_billing.adjust") && <Button loading={!!busy} onClick={() => void bring(row)}>Put {Number(b.remaining).toLocaleString()} bills in the accounts</Button>}
          </li>
        );
      })}</ul>
      {error != null && <div className="mt-4"><Alert tone="error">{errorMessage(error)} Press the button again to carry on; nothing goes in twice.</Alert></div>}
    </Card>
  );
}

interface Waiting { name: string; open: () => Promise<File>; from: string; patientRef: string; ref: string; title: string; on: string | null }

/** Files go four at a time: each waits on the server, and a slow line gives one file only a little of itself. */
const LANES = 4;

/** Results, scans and letters. Many at once: each is sent on its own, and one already here is passed over. More can be added while it works. */
export function OldFiles({ sources }: { sources: string[] }) {
  const qc = useQueryClient();
  const input = useRef<HTMLInputElement>(null);
  const [source, setSource] = useState("");
  const [state, setState] = useState<{ all: number; done: number; added: number; here: number; failed: [string, string][]; busy: boolean } | null>(null);
  const work = useRef({ all: 0, done: 0, added: 0, here: 0, failed: [] as [string, string][], queue: [] as Waiting[], seen: new Set<string>(), lanes: 0, opening: 0 });
  const busy = !!state?.busy;
  useEffect(() => {
    if (!busy) return;
    const stay = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener("beforeunload", stay);
    return () => window.removeEventListener("beforeunload", stay);
  }, [busy]);
  const from = source || sources[0];
  if (!from) return null;
  const show = () => { const w = work.current; setState({ all: w.all, done: w.done, added: w.added, here: w.here, failed: [...w.failed], busy: w.lanes + w.opening > 0 }); };
  const sendOne = async (one: Waiting) => {
    const f = await one.open();
    if (f.size > 4 * 1024 * 1024) throw new ApiError(413, "TOO_LARGE", "Larger than 4 MB");
    for (let go = 1; ; go++) {
      try { return await upload<{ added: boolean }>(`${BASE}/files`, f, "file", "user", { source: one.from, patientRef: one.patientRef, ref: one.ref, title: one.title, ...(one.on ? { on: one.on } : {}) }); } catch (e) {
        if (go === 3 || !(e instanceof ApiError) || (e.status !== 0 && e.status < 500)) throw e;
        await new Promise((r) => setTimeout(r, go * 3000));
      }
    }
  };
  const lane = async () => {
    const w = work.current;
    for (let one = w.queue.shift(); one; one = w.queue.shift()) {
      try { if ((await sendOne(one)).added) w.added++; else w.here++; } catch (e) { w.failed.push([one.name, errorMessage(e)]); w.seen.delete(`${one.from} ${one.ref}`); }
      w.done++;
      show();
    }
    w.lanes--;
    show();
    if (!w.lanes && !w.opening) await qc.invalidateQueries({ queryKey: ["hospital"] });
  };
  const send = async (list: File[]) => {
    const w = work.current;
    if (!w.lanes && !w.opening) Object.assign(w, { all: 0, done: 0, added: 0, here: 0, failed: [], seen: new Set<string>() });
    w.opening++;
    show();
    const all: { name: string; open: () => Promise<File> }[] = [];
    for (const f of list) {
      if (!/\.zip$/i.test(f.name)) { all.push({ name: f.name, open: () => Promise.resolve(f) }); continue; }
      try { const z = await unzip(f); all.push(...z.files); w.failed.push(...z.failed); } catch (e) { w.failed.push([f.name, e instanceof Error ? e.message : "It could not be opened"]); }
    }
    let have = new Set<string>();
    try { have = new Set(await api<string[]>("GET", `${BASE}/files?source=${encodeURIComponent(from)}`)); } catch { /* each file is checked again by the server */ }
    for (const one of all) {
      const p = fileParts(one.name);
      w.all++;
      if (!p) { w.done++; w.failed.push([one.name, "The name does not start with a patient number and two underscores"]); } else if (have.has(p.ref) || w.seen.has(`${from} ${p.ref}`)) { w.done++; w.here++; } else { w.seen.add(`${from} ${p.ref}`); w.queue.push({ ...one, ...p, from }); }
    }
    w.opening--;
    while (w.lanes < LANES && w.queue.length) { w.lanes++; void lane(); }
    show();
  };
  return (
    <Card title="Results, scans and letters" description="They open under Documents in each patient's chart.">
      <div className="flex flex-wrap items-end gap-3">
        {sources.length > 1 && <Select label="From" value={from} onChange={(e) => setSource(e.target.value)}>{sources.map((x) => <option key={x}>{x}</option>)}</Select>}
        <input ref={input} type="file" multiple className="sr-only" accept=".pdf,.png,.jpg,.jpeg,.webp,.zip" aria-label="Files for patients" onChange={(e) => { const l = [...(e.target.files ?? [])]; if (l.length) void send(l); e.target.value = ""; }} />
        <Button variant="secondary" onClick={() => input.current?.click()}><Upload className="size-4" aria-hidden />{busy ? "Add more files" : "Choose files"}</Button>
        <p className="text-sm text-slate">PDFs and pictures of up to 4 MB each, or a zip of them. Name each with the patient number first: <b>P-00012__Blood test.pdf</b></p>
      </div>
      {state && <div className="mt-4" role="status"><div className="mb-2 h-2.5 overflow-hidden rounded-full bg-cloud"><div className="h-full bg-emerald transition-[width]" style={{ width: `${(state.done / Math.max(1, state.all)) * 100}%` }} /></div>
        <p className="num text-sm">{state.done} of {state.all}. {state.added} added, {state.here} already here{state.failed.length > 0 && `, ${state.failed.length} not added`}.{busy && " Keep this page open."}</p>
        {state.failed.length > 0 && <ul className="mt-2 max-h-60 overflow-y-auto text-sm text-slate">{state.failed.map(([n, why]) => <li key={n}><b className="text-navy">{n}</b>: {why}</li>)}</ul>}</div>}
    </Card>
  );
}

interface Result { added: number; known: number; unpriced: number; undated: number; expired: number; stocked: number; items: { name: string; result: string; quantity?: number; expiryDate?: string }[] }

export function ItemImport() {
  const qc = useQueryClient();
  const o = useStockOptions();
  const input = useRef<HTMLInputElement>(null);
  const [name, setName] = useState("");
  const [rows, setRows] = useState<string[][] | null>(null);
  const [map, setMap] = useState<string[]>([]);
  const [source, setSource] = useState("");
  const [store, setStore] = useState("");
  const [found, setFound] = useState<{ r: Result; items: OldItem[]; notes: string[] } | null>(null);
  const [done, setDone] = useState<Result | null>(null);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const place = store || String(o.data?.stores[0]?.id ?? "");
  const run = async (f: () => Promise<void>) => { setBusy(true); setError(null); try { await f(); } catch (e) { setError(e); } setBusy(false); };
  const post = async (items: OldItem[], checkOnly: boolean) => {
    const sum: Result = { added: 0, known: 0, unpriced: 0, undated: 0, expired: 0, stocked: 0, items: [] };
    for (let i = 0; i < items.length; i += 50) {
      const r = await api<Result>("POST", `${BASE}/items`, { body: { source: source.trim(), warehouseId: Number(place) || null, checkOnly, items: items.slice(i, i + 50) } });
      (["added", "known", "unpriced", "undated", "expired", "stocked"] as const).forEach((k) => { sum[k] += r[k]; });
      sum.items.push(...r.items);
    }
    return sum;
  };
  const choose = (f: File) => run(async () => { setFound(null); setDone(null); setName(f.name); const r = await upload<string[][]>(`${BASE}/items/read`, f); setRows(r); setMap(guessItems(r[0])); });
  const check = () => run(async () => { const { items, notes } = toItems(rows!, map); setFound({ r: await post(items, true), items, notes }); });
  const add = () => run(async () => { setDone(await post(found!.items, false)); setRows(null); setFound(null); await qc.invalidateQueries({ queryKey: ["hospital"] }); });
  const facts = (r: Result) => <dl className="mb-5 grid grid-cols-2 gap-4 sm:grid-cols-4">{([["Items", r.added], ["Already here", r.known], ["With a quantity", r.stocked], ["Without a price", r.unpriced]] as [string, number][]).map(([l, n]) => <div key={l}><dt className="text-sm text-slate">{l}</dt><dd className="num text-xl font-bold text-navy">{n.toLocaleString()}</dd></div>)}</dl>;
  return (
    <>
      <Link to="/hospital/inventory" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Inventory</Link>
      <PageHeader title="Import a stock list" description="Medicines and supplies from a sheet or the system you used before. Items already here are left as they are." />
      <div className="flex flex-col gap-6">
        {done && <Card title="Finished">{facts(done)}<Link to="/hospital/inventory"><Button>Open the inventory</Button></Link></Card>}
        <Card title="1. Choose the file">
          <div className="flex flex-wrap items-center gap-3"><input ref={input} type="file" className="sr-only" accept=".csv,.xlsx" aria-label="Stock list" onChange={(e) => { const f = e.target.files?.[0]; if (f) void choose(f); e.target.value = ""; }} />
            <Button variant={rows ? "secondary" : "primary"} disabled={busy} onClick={() => input.current?.click()}><Upload className="size-4" aria-hidden />{rows ? "Choose another" : "Choose a file"}</Button><p className="text-sm text-slate">{rows ? name : "Excel (.xlsx) or CSV, with the headings in the first row."}</p></div>
        </Card>
        {rows && !found && <Card title="2. Say what the columns are" description={`${rows.length - 1} rows`}>
          <div className="mb-5 grid gap-4 sm:grid-cols-2"><Input label="Where the list comes from" placeholder="Our old system" value={source} onChange={(e) => setSource(e.target.value)} /><Select label="Store that holds the quantities" value={place} onChange={(e) => setStore(e.target.value)}>{o.data?.stores.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select></div>
          <ul className="divide-y divide-line rounded-xl ring-1 ring-line">{rows[0].map((h, i) => <li key={i} className="grid items-center gap-2 px-4 py-2.5 text-sm sm:grid-cols-[1fr_1.2fr_1fr]"><b className="text-navy">{h || `Column ${i + 1}`}</b><span className="truncate text-slate">{[...new Set(rows.slice(1).map((r) => r[i]).filter(Boolean))].slice(0, 3).join(", ")}</span>
            <select className="input py-2" aria-label={`What ${h || `column ${i + 1}`} is`} value={map[i] ?? ""} onChange={(e) => setMap(rows[0].map((_, n) => (n === i ? e.target.value : map[n] ?? "")))}><option value="">Keep as a note</option>{ITEM_FIELDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></li>)}</ul>
          <div className="mt-5 flex justify-end"><Button loading={busy} disabled={!map.includes("name") || source.trim().length < 2} onClick={() => void check()}>Check the list</Button></div>
        </Card>}
        {found && <Card title="3. Check, then add them">
          {facts(found.r)}
          {(found.notes.length > 0 || found.r.undated > 0 || found.r.expired > 0 || found.r.unpriced > 0) && <div className="mb-5"><Alert tone="warning" title="Worth knowing"><ul className="list-disc pl-4">
            {found.r.unpriced > 0 && <li>{found.r.unpriced} have no selling price. They cannot be charged to a patient until somebody enters one.</li>}
            {found.r.expired > 0 && <li>{found.r.expired} in stock {found.r.expired === 1 ? "has" : "have"} expired. {found.r.expired === 1 ? "It comes" : "They come"} in marked as expired and cannot be given out.</li>}
            {found.r.undated > 0 && <li>{found.r.undated} in stock {found.r.undated === 1 ? "has" : "have"} no expiry date. Check the packs and enter it.</li>}
            {found.notes.slice(0, 20).map((n) => <li key={n}>{n}</li>)}</ul></Alert></div>}
          <div className="mb-5 max-h-96 overflow-y-auto"><List rows={found.r.items} empty="" keyOf={(i) => i.name} cols={[{ head: "Item", main: true, cell: (i) => i.name }, { head: "Quantity", right: true, cell: (i) => (i.quantity ? Number(i.quantity) : "—") }, { head: "Expiry", cell: (i) => (i.expiryDate ? date(i.expiryDate) : "—") }, { head: "", cell: (i) => (i.result === "KNOWN" ? "Already here" : "New") }]} /></div>
          <div className="flex flex-wrap gap-3"><Button loading={busy} disabled={!found.r.added} onClick={() => void add()}>Add {found.r.added} items</Button><Button variant="secondary" disabled={busy} onClick={() => setFound(null)}>Change the columns</Button></div>
        </Card>}
        {busy && !rows && <Spinner />}
        {error != null && <Alert tone="error">{errorMessage(error)}</Alert>}
      </div>
    </>
  );
}
