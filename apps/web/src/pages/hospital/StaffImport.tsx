import { useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, Download, Upload } from "lucide-react";
import { useRef, useState } from "react";
import { Link, useNavigate } from "react-router-dom";
import { useCan } from "../../components/kit";
import { Alert, Badge, Button, Card, PageHeader, Select, Spinner } from "../../components/ui";
import { api, errorMessage, upload } from "../../lib/api";
import { useUserSession } from "../../lib/session";
import { List } from "./kit";
import { fromHeadings, guessColumns, type Person, STAFF_FIELDS, toPeople } from "./staffList";

const PATH = "/api/hospital/staff/import", AT_ONCE = 25;
interface Row { state: "NEW" | "ADDED" | "KNOWN" | "PROBLEM"; why?: string; id?: number; no?: string }
interface Answer { people: Row[]; missingDepartments: string[] }
const STATE: Record<Row["state"], ["green" | "slate" | "gold" | "navy", string]> = { NEW: ["navy", "To add"], ADDED: ["green", "Added"], KNOWN: ["slate", "Already here"], PROBLEM: ["gold", "Left out"] };

function blank() {
  const head = ["Staff number", "Full name", "Job title", "Department", "Employment", "Started on", "Phone", "Email", "Sex", "Date of birth", "Address", "Professional licence", "Emergency contact", "Emergency phone", "Relationship"];
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([`\ufeff${head.join(",")}\r\n`], { type: "text/csv" }));
  a.download = "staff-list.csv";
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

export function StaffImport() {
  const { me } = useUserSession();
  const can = useCan();
  const nav = useNavigate();
  const qc = useQueryClient();
  const input = useRef<HTMLInputElement>(null);
  const [file, setFile] = useState("");
  const [sheet, setSheet] = useState<string[][] | null>(null);
  const [map, setMap] = useState<string[]>([]);
  const [branch, setBranch] = useState(String(me!.branches[0]?.id ?? ""));
  const [departments, setDepartments] = useState(true);
  const [r, setReady] = useState<(ReturnType<typeof toPeople> & { rows: Row[]; missing: string[] }) | null>(null);
  const [done, setDone] = useState(false);
  const [busy, setBusy] = useState("");
  const [at, setAt] = useState(0);
  const [error, setError] = useState<unknown>(null);

  const reset = () => { setSheet(null); setReady(null); setDone(false); setError(null); setAt(0); setFile(""); };
  const choose = async (f: File) => {
    reset(); setFile(f.name); setBusy("Reading the file");
    try { const rows = fromHeadings(await upload<string[][]>(`${PATH}/read`, f)); setSheet(rows); setMap(guessColumns(rows[0])); } catch (e) { setError(e); }
    setBusy("");
  };
  const send = (people: Person[], checkOnly: boolean) => api<Answer>("POST", PATH, { body: { branchId: Number(branch), addDepartments: departments, checkOnly, people } });
  const check = async () => {
    setBusy("Checking the list"); setError(null);
    try { const p = toPeople(sheet!, map); if (!p.people.length) throw new Error("No names were found in that column."); const a = await send(p.people, true); setReady({ ...p, rows: a.people, missing: a.missingDepartments }); } catch (e) { setError(e); }
    setBusy("");
  };
  const add = async () => {
    if (!r) return;
    setBusy("Adding them"); setError(null);
    const rows = [...r.rows];
    // Only those still to be added are sent, so after a dropped connection it carries on where it stopped.
    const left = rows.map((x, i) => (x.state === "NEW" ? i : -1)).filter((i) => i >= 0);
    try {
      for (let n = 0; n < left.length; n += AT_ONCE) {
        const part = left.slice(n, n + AT_ONCE), a = await send(part.map((i) => r.people[i]), false);
        part.forEach((i, k) => { rows[i] = a.people[k]; });
        setReady({ ...r, rows: [...rows] });
        setAt(Math.min(left.length, n + AT_ONCE) / left.length);
      }
      setDone(true);
    } catch (e) { setError(e); }
    await qc.invalidateQueries({ queryKey: ["hospital"] });
    setBusy("");
  };
  const count = (s: Row["state"]) => r?.rows.filter((x) => x.state === s).length ?? 0;
  const named = map.some((k) => ["fullName", "firstName", "lastName"].includes(k));
  return (
    <>
      <Link to="/hospital/staff" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Staff</Link>
      <PageHeader title="Import staff" description="From an Excel, CSV or Word list. People already on the register are left as they are." />
      <div className="flex flex-col gap-6">
        <Card title="1. Choose the file">
          <div className="flex flex-wrap items-center gap-3">
            <input ref={input} type="file" className="sr-only" accept=".csv,.xlsx,.docx" aria-label="List of staff" onChange={(e) => { const f = e.target.files?.[0]; if (f) void choose(f); e.target.value = ""; }} />
            <Button variant={file ? "secondary" : "primary"} disabled={!!busy} onClick={() => input.current?.click()}><Upload className="size-4" aria-hidden />{file ? "Choose another" : "Choose a file"}</Button>
            <p className="text-sm text-slate">{file || "Excel (.xlsx), CSV or Word (.docx). In Word, the list should be in a table."}</p>
            {!file && <Button variant="ghost" onClick={blank}><Download className="size-4" aria-hidden />Blank list to fill in</Button>}
          </div>
        </Card>
        {sheet && !r && (
          <Card title="2. Say what the columns are" description={`${(sheet.length - 1).toLocaleString()} rows`}>
            <ul className="divide-y divide-line rounded-xl ring-1 ring-line">{sheet[0].map((h, i) => <li key={i} className="grid items-center gap-2 px-4 py-2.5 text-sm sm:grid-cols-[1fr_1.2fr_1fr]"><b className="text-navy">{h || `Column ${i + 1}`}</b><span className="truncate text-slate">{sheet.slice(1, 4).map((x) => x[i]).filter(Boolean).join(", ") || "Empty"}</span>
              <select className="input py-2" aria-label={`What ${h || `column ${i + 1}`} is`} value={map[i] ?? ""} onChange={(e) => setMap(sheet[0].map((_, n) => (n === i ? e.target.value : map[n] ?? "")))}><option value="">Do not bring in</option>{STAFF_FIELDS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></li>)}</ul>
            <div className="mt-5 grid items-end gap-4 sm:grid-cols-2">
              {me!.branches.length > 1 && <Select label="Site, where the list names none" value={branch} onChange={(e) => setBranch(e.target.value)}>{me!.branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}</Select>}
              <label className="flex items-center gap-2.5 py-2 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={departments} onChange={(e) => setDepartments(e.target.checked)} />Add departments that are not here yet</label>
            </div>
            <div className="mt-5 flex flex-wrap items-center justify-end gap-3">{!named && <p className="text-sm text-slate">Say which column is the name.</p>}<Button disabled={!named || !!busy} onClick={() => void check()}>Check the list</Button></div>
          </Card>
        )}
        {r && (
          <Card title={done ? "Finished" : "3. Check, then add them"} actions={done && <Button variant="secondary" onClick={reset}>Import another list</Button>}>
            <dl className="mb-5 grid grid-cols-3 gap-4">{([[done ? "Added" : "To add", count(done ? "ADDED" : "NEW")], ["Already here", count("KNOWN")], ["Left out", count("PROBLEM") + r.nameless]] as [string, number][]).map(([l, n]) => <div key={l}><dt className="text-sm text-slate">{l}</dt><dd className="num text-2xl font-bold text-navy">{n.toLocaleString()}</dd></div>)}</dl>
            {!done && r.missing.length > 0 && <div className="mb-5"><Alert title={departments ? `${r.missing.length} new ${r.missing.length === 1 ? "department" : "departments"} will be added` : "These departments are not here, so their people are added without one"}>{r.missing.join(", ")}</Alert></div>}
            {r.unsure.length > 0 && <div className="mb-5"><Alert tone="warning" title="Could not be read, so left empty"><ul>{r.unsure.slice(0, 10).map((u) => <li key={u}>{u}</li>)}{r.unsure.length > 10 && <li>and {r.unsure.length - 10} more</li>}</ul></Alert></div>}
            {r.nameless > 0 && <p className="mb-5 text-sm text-slate">{r.nameless} {r.nameless === 1 ? "row has" : "rows have"} no name.</p>}
            {busy ? <div className="mb-5"><div className="mb-2 h-2.5 overflow-hidden rounded-full bg-cloud" role="progressbar" aria-valuenow={Math.round(at * 100)} aria-valuemin={0} aria-valuemax={100} aria-label="Progress"><div className="h-full bg-emerald transition-[width]" style={{ width: `${at * 100}%` }} /></div><p className="text-sm text-slate">{busy}. Keep this page open.</p></div>
              : !done ? <div className="mb-5 flex flex-wrap gap-2"><Button size="lg" disabled={!count("NEW")} onClick={() => void add()}>{error ? "Carry on" : `Add ${count("NEW")} ${count("NEW") === 1 ? "person" : "people"}`}</Button><Button size="lg" variant="ghost" onClick={() => setReady(null)}>Change the columns</Button></div>
              : can("users.manage") && <div className="mb-5"><Button onClick={() => nav("/hospital/staff/accounts")}>Create their accounts</Button></div>}
            <List rows={r.people.map((p, i) => ({ ...p, row: r.rows[i], id: i }))} empty="" cols={[
              { head: "Name", main: true, cell: (p) => <>{p.fullName}{p.employeeNo && <span className="block text-xs font-normal text-slate">{p.employeeNo}</span>}</> }, { head: "Job", cell: (p) => <>{p.jobTitle ?? "—"}<span className="block text-xs text-slate">{p.department}</span></> }, { head: "Contact", cell: (p) => <>{p.phone ?? "—"}<span className="block text-xs text-slate">{p.email}</span></> },
              { head: "Result", cell: (p) => <><Badge tone={STATE[p.row.state][0]}>{STATE[p.row.state][1]}</Badge>{p.row.why && <span className="mt-1 block max-w-xs text-xs">{p.row.why}</span>}</> },
            ]} />
          </Card>
        )}
        {busy && !r && <p className="flex items-center gap-2 text-sm text-slate"><Spinner />{busy}…</p>}
        {error != null && <Alert tone="error">{errorMessage(error)}</Alert>}
      </div>
    </>
  );
}
