import { useQueryClient } from "@tanstack/react-query";
import { ArrowLeft, CheckCircle2, Upload } from "lucide-react";
import { useRef, useState } from "react";
import { Link } from "react-router-dom";
import { Alert, Badge, Button, Card, Input, PageHeader, Select, Spinner } from "../../components/ui";
import { ApiError, api, errorMessage, upload } from "../../lib/api";
import { date } from "../../lib/format";
import { List, sentence, useH, useHospitalTime } from "./kit";
import { OldBills, OldFiles } from "./OldSystem";

const BASE = "/api/hospital/imports";
export const PREVIOUS: [string, string][] = [["VISIT", "Visits"], ["NOTE", "Clinical notes"], ["DIAGNOSIS", "Diagnoses"], ["PRESCRIPTION", "Prescriptions"], ["DOSE", "Doses given or planned"], ["VITALS", "Vital signs"], ["LAB", "Laboratory"], ["APPOINTMENT", "Appointments"], ["ADMISSION", "Admissions"], ["PROCEDURE", "Procedures"], ["MATERNITY", "Maternity"], ["HISTORY", "Medical history"], ["BILL", "Bills"], ["OTHER", "Other"]];
const kindName = (k: string) => PREVIOUS.find(([x]) => x === k)?.[1] ?? sentence(k);

type Rec = Record<string, unknown>;
interface Ready { source: string; patients: Rec[]; records: Rec[]; notes: string[] }
interface Held { id: number; source: string; fileName: string | null; expectedPatients: number; expectedRecords: number; patientsAdded: number; patientsKnown: number; recordsAdded: number; recordsKnown: number; problems?: { ref: string; about: string; problem: string }[]; problemCount?: number; status: string; complete: boolean; createdByName: string; createdAt: string; held?: { kind: string; entries: number; patients: number }[]; heldPatients?: number }
interface Found { fresh: number; known: number; findings: { ref: string; patientNo: string; fullName: string; finding: string; otherNo: string; otherName: string }[] }

// ------------------------------------------------------------------ reading a sheet

const PATIENT: [string, string, string[]][] = [
  ["patientNo", "Patient number", ["patientnumber", "patientno", "patientid", "hospitalnumber", "hospitalno", "cardno", "cardnumber", "foldernumber", "mrn", "id"]], ["fullName", "Full name", ["fullname", "name", "patientname", "patient"]], ["firstName", "First name", ["firstname", "forename", "givenname"]], ["middleName", "Middle name", ["middlename", "othernames", "othername"]], ["lastName", "Last name", ["lastname", "surname", "familyname"]],
  ["sex", "Sex", ["sex", "gender"]], ["dateOfBirth", "Date of birth", ["dateofbirth", "dob", "birthdate", "birthday"]], ["phone", "Phone", ["phone", "phonenumber", "mobile", "telephone", "phoneno", "contact"]], ["email", "Email", ["email", "emailaddress"]], ["address", "Address", ["address", "homeaddress", "residentialaddress"]], ["state", "State", ["state", "stateofresidence"]],
  ["bloodGroup", "Blood group", ["bloodgroup", "bloodtype"]], ["allergies", "Allergies", ["allergies", "allergy"]], ["nextOfKin", "Next of kin", ["nextofkin", "nextofkinname", "nok"]], ["nextOfKinPhone", "Next of kin's phone", ["nextofkinphone", "nokphone", "nextofkinphonenumber"]], ["nextOfKinRelationship", "Next of kin's relationship", ["nextofkinrelationship", "relationship"]],
  ["insuranceProvider", "Insurance or HMO", ["insurance", "insuranceprovider", "hmo", "hmoname"]], ["insuranceNo", "Insurance number", ["insuranceno", "insurancenumber", "policynumber", "hmonumber", "enrolleeid"]], ["registeredOn", "Date registered", ["registeredon", "dateregistered", "registrationdate", "createdat", "datecreated"]],
];
const HISTORY: [string, string, string[]][] = [
  ["patientRef", "Patient number", ["patientnumber", "patientno", "patientid", "hospitalnumber", "hospitalno", "mrn"]], ["ref", "Record number", ["id", "recordid", "recordnumber", "number", "reference"]], ["happenedAt", "Date", ["date", "datetime", "visitdate", "createdat", "time"]], ["title", "Title", ["title", "test", "testname", "drug", "medicine", "diagnosis", "complaint", "service"]], ["recordedBy", "Recorded by", ["recordedby", "doctor", "clinician", "nurse", "officer", "staff", "user"]], ["state", "Status", ["status"]],
];
const plain = (s: string) => s.toLowerCase().replace(/[^a-z0-9]/g, "");

/** A date as Nigerian and British hospitals write it, day first; also ISO. Null when it cannot be read for certain. */
export function readDate(v: string): string | null {
  const s = v.trim();
  let m = /^(\d{4})-(\d{1,2})-(\d{1,2})/.exec(s);
  let y: number, mo: number, d: number;
  if (m) [y, mo, d] = [Number(m[1]), Number(m[2]), Number(m[3])];
  else if ((m = /^(\d{1,2})[/.\- ](\d{1,2})[/.\- ](\d{4})/.exec(s))) [d, mo, y] = [Number(m[1]), Number(m[2]), Number(m[3])];
  else if ((m = /^(\d{1,2})[ -]([A-Za-z]{3,9})[ ,-]+(\d{4})/.exec(s))) [d, mo, y] = [Number(m[1]), ["jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"].indexOf(m[2].slice(0, 3).toLowerCase()) + 1, Number(m[3])];
  else return null;
  const t = new Date(Date.UTC(y, mo - 1, d));
  if (mo < 1 || y < 1880 || t.getUTCMonth() !== mo - 1 || t.getUTCDate() !== d) return null;
  return `${y}-${String(mo).padStart(2, "0")}-${String(d).padStart(2, "0")}`;
}

/** Columns nobody matched are not dropped: they are kept, named, with the patient's registration details or the entry. */
function fromSheet(rows: string[][], map: string[], kind: string, source: string): Ready {
  const head = rows[0], notes: string[] = [], out: Rec[] = [];
  let skipped = 0, dates = 0;
  const seen = new Map<string, number>();
  for (const row of rows.slice(1)) {
    const v: Record<string, string> = {}, rest: string[] = [];
    head.forEach((h, i) => { const c = (row[i] ?? "").trim(); if (!c) return; if (map[i]) v[map[i]] = v[map[i]] ? `${v[map[i]]} ${c}` : c; else rest.push(`${h || `Column ${i + 1}`}: ${c}`); });
    const day = (k: string) => { if (!v[k]) return null; const d = readDate(v[k]); if (!d) { dates++; rest.push(`${k === "dateOfBirth" ? "Date of birth" : "Date"} as written: ${v[k]}`); } return d; };
    if (kind === "PATIENTS") {
      const name = v.fullName || [v.firstName, v.middleName, v.lastName].filter(Boolean).join(" ");
      if (!name) { skipped++; continue; }
      const dob = day("dateOfBirth"), on = day("registeredOn"), ref = v.patientNo || `${plain(name)}|${dob ?? ""}|${(v.phone ?? "").replace(/\D/g, "")}`.slice(0, 120);
      if (seen.has(ref)) { notes.push(`${name} has the same number as an earlier row (${ref}), so the row was left out.`); continue; }
      seen.set(ref, 1);
      const allergies = (v.allergies ?? "").split(/[,;\n]/).map((a) => a.trim()).filter((a) => a && !/^(none|nil|no|n\/a|nka|nkda|no known.*)$/i.test(a));
      out.push({ ref, patientNo: v.patientNo ?? null, fullName: name, sex: v.sex ?? null, dateOfBirth: dob, phone: v.phone ?? null, email: v.email ?? null, address: v.address ?? null, state: v.state ?? null, bloodGroup: v.bloodGroup ?? null, allergies, nextOfKin: v.nextOfKin ?? null, nextOfKinPhone: v.nextOfKinPhone ?? null, nextOfKinRelationship: v.nextOfKinRelationship ?? null, insuranceProvider: v.insuranceProvider ?? null, insuranceNo: v.insuranceNo ?? null, registeredOn: on, other: rest.join("\n") || null });
    } else {
      if (!v.patientRef) { skipped++; continue; }
      const on = day("happenedAt");
      // Without a number of its own, a row is known by what it says, so that the same file can be sent twice.
      const base = v.ref || `${v.patientRef}|${v.happenedAt ?? ""}|${hash(row.join("|"))}`.slice(0, 110), n = (seen.get(base) ?? 0) + 1;
      seen.set(base, n);
      out.push({ ref: n > 1 ? `${base}#${n}` : base, patientRef: v.patientRef, kind, happenedAt: on && `${on}T00:00:00`, title: (v.title || kindName(kind)).slice(0, 300), details: [v.title && v.title.length > 300 ? v.title : "", ...rest].filter(Boolean).join("\n") || null, recordedBy: v.recordedBy?.slice(0, 160) ?? null, state: v.state?.slice(0, 60) ?? null });
    }
  }
  if (skipped) notes.unshift(`${skipped} row${skipped === 1 ? " has" : "s have"} no ${kind === "PATIENTS" ? "name" : "patient number"} and will be left out.`);
  if (dates) notes.unshift(`${dates} date${dates === 1 ? "" : "s"} could not be read for certain. ${dates === 1 ? "It is" : "They are"} kept as written, in the details.`);
  return { source, patients: kind === "PATIENTS" ? out : [], records: kind === "PATIENTS" ? [] : out, notes };
}

function hash(s: string) {
  let a = 0xdeadbeef, b = 0x41c6ce57;
  for (let i = 0; i < s.length; i++) { const c = s.charCodeAt(i); a = Math.imul(a ^ c, 2654435761); b = Math.imul(b ^ c, 1597334677); }
  return (a >>> 0).toString(36) + (b >>> 0).toString(36);
}

/** Parts small enough for the server: by count, and by size because one note can be long. */
function parts<T>(list: T[], most: number, bytes = 1_500_000): T[][] {
  const out: T[][] = [];
  let now: T[] = [], size = 0;
  for (const x of list) {
    const n = JSON.stringify(x).length * 2;
    if (now.length && (now.length >= most || size + n > bytes)) { out.push(now); now = []; size = 0; }
    now.push(x);
    size += n;
  }
  if (now.length) out.push(now);
  return out;
}

/** A part is saved whole or not at all and is never saved twice, so after a dropped connection it is simply sent again. */
async function send(path: string, body: unknown) {
  for (let i = 1; ; i++) {
    try { return await api<Rec>("POST", path, { body }); } catch (e) {
      if (i >= 4 || (e instanceof ApiError && e.status >= 400 && e.status < 500 && e.status !== 408 && e.status !== 429)) throw e;
      await new Promise((r) => setTimeout(r, 1500 * i));
    }
  }
}

// ------------------------------------------------------------------ the page

export function PatientImport() {
  const qc = useQueryClient();
  const { stamp } = useHospitalTime();
  const past = useH<Held[]>("/imports");
  const input = useRef<HTMLInputElement>(null);
  const [file, setFile] = useState("");
  const [source, setSource] = useState("");
  const [sheet, setSheet] = useState<string[][] | null>(null);
  const [kind, setKind] = useState("PATIENTS");
  const [map, setMap] = useState<string[]>([]);
  const [ready, setReady] = useState<Ready | null>(null);
  const [found, setFound] = useState<Found | null>(null);
  const [busy, setBusy] = useState("");
  const [done, setDone] = useState(0);
  const [error, setError] = useState<unknown>(null);
  const [result, setResult] = useState<Held | null>(null);

  const fields = kind === "PATIENTS" ? PATIENT : HISTORY;
  const guess = (head: string[], k: string) => { const used = new Set<string>(); return head.map((h) => { const f = (k === "PATIENTS" ? PATIENT : HISTORY).find(([key, , names]) => names.includes(plain(h)) && !used.has(key)); if (f) used.add(f[0]); return f?.[0] ?? ""; }); };
  const reset = () => { setSheet(null); setReady(null); setFound(null); setResult(null); setError(null); setDone(0); setFile(""); };

  const choose = async (f: File) => {
    reset();
    setFile(f.name);
    setBusy("Reading the file");
    try {
      if (/\.json$/i.test(f.name)) {
        const j = JSON.parse(await f.text()) as { format?: string; source?: string; patients?: Rec[]; records?: Rec[] };
        if (j.format !== "hospital-os-transfer" || !Array.isArray(j.patients) || !Array.isArray(j.records)) throw new Error("This is not a Hospital OS transfer file.");
        const r = { source: j.source ?? "", patients: j.patients, records: j.records, notes: [] };
        setSource(r.source);
        await look(r);
      } else {
        const rows = await upload<string[][]>(`${BASE}/read`, f);
        setSheet(rows);
        setMap(guess(rows[0], kind));
      }
    } catch (e) { setError(e instanceof SyntaxError ? new Error("This file is damaged or not a transfer file.") : e); }
    setBusy("");
  };

  const look = async (r: Ready) => {
    setBusy("Checking against the patients already here");
    setError(null);
    try {
      let all: Found = { fresh: 0, known: 0, findings: [] };
      for (const p of parts(r.patients.map((x) => ({ ref: x.ref, patientNo: x.patientNo, fullName: x.fullName, dateOfBirth: x.dateOfBirth, phone: x.phone })), 5000)) { const c = await api<Found>("POST", `${BASE}/check`, { body: { source: r.source, patients: p } }); all = { fresh: all.fresh + c.fresh, known: all.known + c.known, findings: [...all.findings, ...c.findings] }; }
      setFound(all);
      setReady(r);
    } catch (e) { setError(e); }
    setBusy("");
  };

  const bring = async () => {
    if (!ready) return;
    setError(null);
    setBusy("Bringing them in");
    try {
      const people = parts(ready.patients, 100), history = parts(ready.records, 500), all = people.length + history.length + 1;
      const start = await api<Held>("POST", BASE, { body: { source: ready.source, fileName: file, patients: ready.patients.length, records: ready.records.length } });
      let n = 0;
      for (const p of people) { await send(`${BASE}/${start.id}/parts`, { patients: p }); setDone(++n / all); }
      for (const h of history) { await send(`${BASE}/${start.id}/parts`, { records: h }); setDone(++n / all); }
      setResult(await api<Held>("POST", `${BASE}/${start.id}/finish`));
      await qc.invalidateQueries({ queryKey: ["hospital"] });
    } catch (e) { setError(e); }
    setBusy("");
  };

  const byKind = [...(ready?.records ?? []).reduce((m, r) => m.set(String(r.kind), (m.get(String(r.kind)) ?? 0) + 1), new Map<string, number>()).entries()];
  const needed = kind === "PATIENTS" ? map.includes("fullName") || map.includes("firstName") || map.includes("lastName") : map.includes("patientRef");
  return (
    <>
      <Link to="/hospital/patients" className="mb-3 inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy"><ArrowLeft className="size-4" aria-hidden />Patients</Link>
      <PageHeader title="Bring in patients" description="From the system you used before. Patients keep their numbers, and their history opens in their chart. Sending the same file again adds only what is new." />
      <div className="flex flex-col gap-6">
        {result ? <Outcome r={result} sent={byKind} onAgain={reset} /> : (
          <Card title="1. Choose the file">
            <div className="flex flex-wrap items-center gap-3">
              <input ref={input} type="file" className="sr-only" accept=".json,.csv,.xlsx" aria-label="File of patients" onChange={(e) => { const f = e.target.files?.[0]; if (f) void choose(f); e.target.value = ""; }} />
              <Button variant={file ? "secondary" : "primary"} disabled={!!busy} onClick={() => input.current?.click()}><Upload className="size-4" aria-hidden />{file ? "Choose another" : "Choose a file"}</Button>
              <p className="text-sm text-slate">{file || "Excel (.xlsx), CSV or a Hospital OS transfer file. Send patients first, then one file for each kind of history."}</p>
            </div>
          </Card>
        )}
        {sheet && !ready && !result && (
          <Card title="2. Say what the columns are" description={`${(sheet.length - 1).toLocaleString()} rows`}>
            <div className="mb-5 grid gap-4 sm:grid-cols-2"><Input label="Name of the system they come from" placeholder="Our old EMR" value={source} onChange={(e) => setSource(e.target.value)} hint="Use the same name each time." />
              <Select label="What is in this file" value={kind} onChange={(e) => { setKind(e.target.value); setMap(guess(sheet[0], e.target.value)); }}><option value="PATIENTS">Patients</option>{PREVIOUS.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</Select></div>
            <ul className="divide-y divide-line rounded-xl ring-1 ring-line">{sheet[0].map((h, i) => <li key={i} className="grid items-center gap-2 px-4 py-2.5 text-sm sm:grid-cols-[1fr_1.2fr_1fr]"><b className="text-navy">{h || `Column ${i + 1}`}</b><span className="truncate text-slate">{sheet.slice(1, 4).map((r) => r[i]).filter(Boolean).join(", ") || "Empty"}</span>
              <select className="input py-2" aria-label={`What ${h || `column ${i + 1}`} is`} value={map[i] ?? ""} onChange={(e) => setMap(sheet[0].map((_, n) => (n === i ? e.target.value : map[n] ?? "")))}><option value="">Keep in the details</option>{fields.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select></li>)}</ul>
            <div className="mt-5 flex flex-wrap items-center justify-end gap-3">{!needed && <p className="text-sm text-slate">Say which column is the {kind === "PATIENTS" ? "name" : "patient number"}.</p>}<Button disabled={!needed || source.trim().length < 2 || !!busy} onClick={() => void look(fromSheet(sheet, map, kind, source.trim()))}>Check the file</Button></div>
          </Card>
        )}
        {ready && found && !result && (
          <Card title={sheet ? "3. Check, then bring them in" : "2. Check, then bring them in"}>
            <dl className="mb-5 grid grid-cols-2 gap-4 sm:grid-cols-4">{([["Patients in the file", ready.patients.length], ["New here", found.fresh], ["Already here", found.known], ["History entries", ready.records.length]] as [string, number][]).map(([l, n]) => <div key={l}><dt className="text-sm text-slate">{l}</dt><dd className="num text-2xl font-bold text-navy">{n.toLocaleString()}</dd></div>)}</dl>
            {byKind.length > 0 && <p className="mb-5 text-sm">{byKind.map(([k, n]) => `${kindName(k)}: ${n.toLocaleString()}`).join(" · ")}</p>}
            {ready.notes.length > 0 && <div className="mb-5"><Alert tone="warning" title="Worth knowing"><ul className="list-disc pl-4">{ready.notes.slice(0, 10).map((n) => <li key={n}>{n}</li>)}{ready.notes.length > 10 && <li>and {ready.notes.length - 10} more</li>}</ul></Alert></div>}
            {found.findings.length > 0 && <div className="mb-5"><Alert tone="warning" title={`${found.findings.length} may already be here under another record`}>They are added as separate patients. Nobody is joined by the computer: compare them afterwards under Patients, Find duplicates.<ul className="mt-2">{found.findings.slice(0, 8).map((f) => <li key={f.ref}>{f.fullName} ({f.patientNo || "no number"}): {f.finding === "NUMBER_TAKEN" ? "that number belongs to" : "looks like"} {f.otherName} ({f.otherNo})</li>)}{found.findings.length > 8 && <li>and {found.findings.length - 8} more</li>}</ul></Alert></div>}
            {busy ? <div><div className="mb-2 h-2.5 overflow-hidden rounded-full bg-cloud" role="progressbar" aria-valuenow={Math.round(done * 100)} aria-valuemin={0} aria-valuemax={100} aria-label="Progress"><div className="h-full bg-emerald transition-[width]" style={{ width: `${done * 100}%` }} /></div><p className="text-sm text-slate">{busy}. Keep this page open; if it stops, choose the same file again and it carries on.</p></div>
              : <Button size="lg" onClick={() => void bring()}>{error ? "Carry on" : "Bring them in"}</Button>}
          </Card>
        )}
        {busy && !ready && <p className="flex items-center gap-2 text-sm text-slate"><Spinner />{busy}…</p>}
        {error != null && <Alert tone="error">{error instanceof Error && !(error instanceof ApiError) ? error.message : errorMessage(error)}</Alert>}
        <OldBills />
        <OldFiles sources={[...new Set(past.data?.map((i) => i.source) ?? [])]} />
        <Card title="Brought in before"><List q={past} rows={past.data} empty="Nothing has been brought in yet." cols={[
          { head: "From", main: true, cell: (i) => <>{i.source}<span className="block text-xs font-normal text-slate">{i.fileName}</span></> }, { head: "When", cell: (i) => stamp(i.createdAt) }, { head: "By", cell: (i) => i.createdByName }, { head: "Patients", right: true, cell: (i) => `${i.patientsAdded} new, ${i.patientsKnown} known` }, { head: "History", right: true, cell: (i) => `${i.recordsAdded.toLocaleString()} new` },
          { head: "Result", cell: (i) => <Badge tone={i.status === "OPEN" ? "gold" : i.complete ? "green" : "red"}>{i.status === "OPEN" ? "Not finished" : i.complete ? "All in" : "Some left out"}</Badge> }]} /></Card>
      </div>
    </>
  );
}

function Outcome({ r, sent, onAgain }: { r: Held; sent: [string, number][]; onAgain: () => void }) {
  return (
    <Card title={r.complete ? "Everything in the file is in" : "Finished, with some left out"} actions={<Button variant="secondary" onClick={onAgain}>Bring in another file</Button>}>
      <p className="mb-4 flex items-center gap-2 text-sm">{r.complete && <CheckCircle2 className="size-5 text-emerald" aria-hidden />}{r.patientsAdded.toLocaleString()} patients added, {r.patientsKnown.toLocaleString()} already here. {(r.heldPatients ?? 0).toLocaleString()} patients from {r.source} are now held.</p>
      {sent.length > 0 && <List rows={sent} empty="" keyOf={([k]) => k} cols={[{ head: "History", main: true, cell: ([k]) => kindName(k) }, { head: "In the file", right: true, cell: ([, n]) => n.toLocaleString() }, { head: "Held here", right: true, cell: ([k]) => (r.held?.find((h) => h.kind === k)?.entries ?? 0).toLocaleString() }]} />}
      {!!r.problems?.length && <div className="mt-5"><Alert tone="warning" title={`${r.problems.length} to look at`}><ul>{r.problems.slice(0, 30).map((p, i) => <li key={i}>{p.about || p.ref}: {p.problem}</li>)}</ul></Alert></div>}
    </Card>
  );
}

// ------------------------------------------------------------------ on the chart

interface Before { id: number; source: string; kind: string; versionNo: number; happenedAt: string | null; title: string; details: string | null; recordedBy: string | null; state: string | null; amount: number | null; balance: number | null }

/** What the previous system held, under its own name. It reads like the rest of the chart and can never be changed. */
export function PreviousRecords({ id }: { id: number }) {
  const [kind, setKind] = useState("");
  const [page, setPage] = useState(0);
  const kinds = useH<{ source: string; kind: string; entries: number }[]>(`/imports/patients/${id}/kinds`);
  const q = useH<{ items: Before[]; total: number }>(`/imports/patients/${id}?page=${page}&size=30${kind ? `&kind=${kind}` : ""}`, { keep: true });
  const from = [...new Set(kinds.data?.map((k) => k.source) ?? [])].join(" and ");
  return (
    <Card title={from ? `From ${from}` : "Before Hospital OS"} description="Brought in as it was recorded there. It cannot be changed here.">
      <div className="mb-5 flex flex-wrap gap-2" role="group" aria-label="Kind of record">{[["", "Everything"] as [string, string], ...PREVIOUS.filter(([k]) => kinds.data?.some((x) => x.kind === k))].map(([k, l]) => <button key={k} type="button" aria-pressed={kind === k} onClick={() => { setKind(k); setPage(0); }} className={`rounded-full px-3.5 py-1.5 text-sm font-semibold ring-1 ${kind === k ? "bg-navy text-white ring-navy" : "bg-white text-navy ring-line hover:bg-cloud"}`}>{l}{k && ` ${kinds.data!.filter((x) => x.kind === k).reduce((s, x) => s + Number(x.entries), 0)}`}</button>)}</div>
      {q.isLoading ? <Spinner /> : q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : !q.data?.items.length ? <p className="text-sm text-slate">Nothing was brought in for this patient.</p> : <ol className="flex flex-col divide-y divide-line">{q.data.items.map((r) => (
        <li key={r.id} className="py-4 text-sm first:pt-0"><p className="text-xs text-slate">{r.happenedAt ? <span className="num">{date(r.happenedAt)}, {r.happenedAt.slice(11, 16)}</span> : "No date"} · {kindName(r.kind)}{r.recordedBy && ` · ${r.recordedBy}`}{r.versionNo > 1 && ` · changed there ${r.versionNo - 1} time${r.versionNo > 2 ? "s" : ""}`}</p>
          <p className="font-semibold text-navy">{r.title}{r.state && <span className="ml-2 font-normal text-slate">{sentence(r.state)}</span>}</p>{r.details && <p className="mt-0.5 whitespace-pre-wrap">{r.details}</p>}</li>))}</ol>}
      {(q.data?.total ?? 0) > 30 && <div className="mt-4 flex items-center justify-end gap-3 text-sm"><Button size="sm" variant="secondary" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</Button><span className="num">{page * 30 + 1}–{Math.min(q.data!.total, (page + 1) * 30)} of {q.data!.total}</span><Button size="sm" variant="secondary" disabled={(page + 1) * 30 >= q.data!.total} onClick={() => setPage(page + 1)}>Older</Button></div>}
    </Card>
  );
}

interface Earlier { visit: Before | null; plan: Before | null; note: Before | null; medicines: Before[]; doses: Before[] }
const when = (r: Before) => [r.happenedAt && date(r.happenedAt), r.recordedBy].filter(Boolean).join(" · ");

/** So that nobody takes "nothing here" for "nothing before": the last visit, plan, medicines and doses from before the change of system. */
export function EarlierCare({ id, onMore }: { id: number; onMore?: () => void }) {
  const q = useH<Earlier>(`/imports/patients/${id}/summary`);
  const e = q.data, any = e && (e.visit ?? e.plan ?? e.note ?? e.medicines[0] ?? e.doses[0]);
  if (!e || !any) return null;
  const note = (title: string, r: Before | null) => r && <section><h3 className="text-sm font-bold text-navy">{title}</h3><p className="num text-xs text-slate">{when(r)}</p>{r.details && <p className="mt-1 line-clamp-[10] whitespace-pre-wrap text-sm">{r.details}</p>}</section>;
  const list = (title: string, rows: Before[]) => rows.length > 0 && <section><h3 className="mb-1 text-sm font-bold text-navy">{title}</h3><ul className="flex flex-col gap-2 text-sm">{rows.map((r) => <li key={r.id}><span className="font-semibold text-navy">{r.title}</span><span className="num block text-xs text-slate">{when(r)}</span>{r.details && <span className="block text-slate">{r.details.split("\n").slice(0, 4).join(" · ")}</span>}</li>)}</ul></section>;
  return (
    <Card title={`Care before, in ${any.source}`} actions={onMore && <Button size="sm" variant="secondary" onClick={onMore}>All earlier records</Button>}>
      <div className="flex flex-col gap-5">
        {e.visit && <section><h3 className="text-sm font-bold text-navy">Last visit</h3><p className="num text-sm">{when(e.visit)}</p>{e.visit.details && <p className="text-sm text-slate">{e.visit.details.split("\n")[0]}</p>}</section>}
        {note("Latest treatment plan", e.plan)}
        {note("Latest note", e.note)}
        {list("Last prescribed", e.medicines)}
        {list("Last doses given", e.doses)}
      </div>
      {e.medicines.length > 0 && <p className="mt-4 text-xs text-slate">Ask the patient what they still take.</p>}
    </Card>
  );
}
