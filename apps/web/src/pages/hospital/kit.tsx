import { keepPreviousData, useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ChevronDown, Download, Paperclip, Plus, Trash2, Upload, X } from "lucide-react";
import { useId, useRef, useState, type ReactNode } from "react";
import { Pager, type Shelf, ShelfExpiry, Table, Th, useToast } from "../../components/kit";
import { Alert, Badge, Button, Dialog, Empty, Field, Spinner, statusTone } from "../../components/ui";
import { ApiError, api, apiFile, errorMessage, get, upload } from "../../lib/api";
import { date, newKey, titleCase } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";

export const H = "/api/hospital";

export type Rec = Record<string, unknown> & { id: number };

export function query(params: Record<string, unknown>) {
  const p = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== undefined && v !== null && v !== "" && v !== false) p.set(k, String(v));
  const s = p.toString();
  return s ? `?${s}` : "";
}

/** Reads from the hospital API. Every key starts with "hospital", so one save refreshes whatever it touched. */
export function useH<T>(path: string | null, opts: { every?: number; keep?: boolean } = {}) {
  return useQuery({ queryKey: ["hospital", path], queryFn: () => get<T>(H + path), enabled: path !== null, refetchInterval: opts.every, placeholderData: opts.keep ? keepPreviousData : undefined });
}

/** Saves, says so, and refreshes. A repeated tap carries the same key, so nothing is recorded twice. */
export function useSave<V = void, R = { id: number; number?: string }>(send: (v: V) => { method?: "POST" | "PUT" | "DELETE"; path: string; body?: unknown }, done?: { say?: string | ((r: R, v: V) => string); then?: (r: R, v: V) => void; quiet?: boolean }) {
  const qc = useQueryClient();
  const toast = useToast();
  const key = useRef(newKey());
  return useMutation<R, Error, V>({
    mutationFn: (v) => {
      const s = send(v);
      return api<R>(s.method ?? "POST", s.path.startsWith("/api") ? s.path : H + s.path, { body: s.body, idempotencyKey: key.current });
    },
    onSuccess: (r, v) => {
      key.current = newKey();
      for (const k of ["hospital", "purchase-order", "suppliers", "notifications", "inbox"]) qc.invalidateQueries({ queryKey: [k] });
      if (done?.say) toast({ tone: "success", title: typeof done.say === "string" ? done.say : done.say(r, v) });
      done?.then?.(r, v);
    },
    // A refused request was not recorded, so a corrected one needs a new key. A lost connection may have been, so it keeps it.
    onError: (e) => {
      if (e instanceof ApiError && e.status > 0) key.current = newKey();
      if (!done?.quiet) toast({ tone: "error", title: "Not saved", body: errorMessage(e) });
    },
  });
}

export function useHospitalTime() {
  const { me } = useUserSession();
  const timeZone = me?.organisation?.timezone || "Africa/Lagos";
  const time = (v: unknown) => (v ? new Intl.DateTimeFormat("en-NG", { hour: "2-digit", minute: "2-digit", timeZone }).format(new Date(String(v))) : "—");
  const stamp = (v: unknown) => (v ? new Intl.DateTimeFormat("en-NG", { day: "numeric", month: "short", year: "numeric", hour: "2-digit", minute: "2-digit", timeZone }).format(new Date(String(v))) : "—");
  /** The hospital's own calendar day, whatever the phone is set to. */
  const today = new Intl.DateTimeFormat("en-CA", { timeZone }).format(new Date());
  const local = (v: unknown) => (v ? new Intl.DateTimeFormat("sv-SE", { timeZone, dateStyle: "short", timeStyle: "short" }).format(new Date(String(v))).replace(" ", "T") : "");
  return { time, stamp, today, local, timeZone };
}

// ------------------------------------------------------------------ words

const LABELS: Record<string, [string, "green" | "gold" | "red" | "navy" | "slate"]> = {
  PRESENT: ["Present", "green"], LATE: ["Late", "gold"], ABSENT: ["Absent", "red"], ON_LEAVE: ["On leave", "navy"], LEAVE_PENDING: ["Leave not approved", "gold"], NOT_IN_YET: ["Not in yet", "gold"], SCHEDULED: ["Scheduled", "slate"],
  LEFT_EARLY: ["Left early", "gold"], MISSING_OUT: ["No clock-out", "red"], COMPLETE: ["Complete", "green"], OPEN: ["At work", "green"], PENDING: ["Waiting", "gold"], INFO_REQUESTED: ["Question asked", "gold"], RETURNED: ["Returned", "gold"],
  REJECTED: ["Refused", "red"], APPROVED: ["Approved", "green"], SUBMITTED: ["In approval", "gold"], ORDERED: ["Ordered", "navy"], PAID: ["Paid", "green"], CANCELLED: ["Cancelled", "slate"], DRAFT: ["Draft", "slate"], LEFT: ["Left", "slate"],
  SUSPENDED: ["Suspended", "red"], INVITED: ["Invited", "gold"], RETIRED: ["Retired", "slate"], WAITING: ["To come", "slate"], SKIPPED: ["Skipped", "slate"], PATIENT: ["Patient", "green"], DEPARTMENT: ["Department", "navy"], RETURN: ["Return", "gold"],
  PATIENT_RETURN: ["Return", "gold"], DEPARTMENT_RETURN: ["Return", "gold"], PETTY_CASH: ["Petty cash", "slate"],
  CONFIRMED: ["Booked", "navy"], ARRIVED: ["Arrived", "green"], IN_PROGRESS: ["In progress", "gold"], COMPLETED: ["Done", "green"], NO_SHOW: ["Did not come", "red"], NEEDS_NEW_TIME: ["Needs a new time", "red"], RESCHEDULED: ["Moved", "slate"], DUPLICATE: ["Duplicate", "slate"], DECEASED: ["Deceased", "slate"],
  ACCEPTED: ["Accepted", "navy"], PARTIAL: ["Partly given", "gold"], DISPENSED: ["Dispensed", "green"], CLARIFICATION: ["Asked the doctor", "gold"], UNAVAILABLE: ["Not available", "red"], CLOSED_SHORT: ["Closed short", "slate"], STOPPED: ["Stopped", "slate"],
  AWAITING_COLLECTION: ["To collect", "gold"], COLLECTED: ["Collected", "navy"], RECEIVED: ["Received", "navy"], PROCESSING: ["Being tested", "gold"], AWAITING_VERIFICATION: ["To verify", "gold"], RELEASED: ["Released", "green"], REJECTED_SPECIMEN: ["Take again", "red"], RESULT_AVAILABLE: ["Result ready", "green"],
  GIVEN: ["Given", "green"], WITHHELD: ["Withheld", "gold"], REFUSED: ["Patient refused", "gold"], MISSED: ["Missed", "red"], NOT_AVAILABLE: ["Not available", "red"], DUE_NOW: ["Due now", "gold"], OVERDUE: ["Late", "red"], MISSED_UNRECORDED: ["Not recorded", "red"], LATER: ["Later", "slate"],
  AWAITING_INSPECTION: ["To inspect", "gold"], RESTOCKED: ["Back in stock", "green"], DESTROYED: ["Destroyed", "slate"], RECORDED: ["Recorded", "slate"], ACKNOWLEDGED: ["Accepted", "green"], IN_THEATRE: ["In theatre", "gold"], RECOVERY: ["In recovery", "navy"],
  EXPLANATION_REQUESTED: ["Explanation asked", "gold"], UNDER_INVESTIGATION: ["Being investigated", "gold"], ESCALATED: ["Escalated", "red"], RESOLVED: ["Settled", "green"], REQUESTED: ["To answer", "gold"], AWAITING_REVIEW: ["To review", "gold"], PARTIALLY_ACCEPTED: ["Partly accepted", "gold"],
};

export function Status({ value }: { value: unknown }) {
  const v = String(value ?? "");
  const known = LABELS[v];
  return v ? <Badge tone={known?.[1] ?? statusTone(v)}>{known?.[0] ?? titleCase(v)}</Badge> : null;
}

export const label = (v: unknown) => LABELS[String(v)]?.[0] ?? sentence(String(v ?? ""));
export const sentence = (v: string) => (v ? v.charAt(0).toUpperCase() + v.slice(1).toLowerCase().replace(/_/g, " ") : "");

export const PROCUREMENT_CATEGORIES = [["ROUTINE", "Routine"], ["EMERGENCY", "Emergency"], ["MEDICAL_SUPPLIES", "Medical supplies"], ["PHARMACEUTICALS", "Pharmaceuticals"], ["EQUIPMENT", "Equipment"], ["CAPITAL", "Capital expenditure"]] as [string, string][];
export const SUPPLY_TYPES = [["PHARMACEUTICALS", "Pharmaceuticals"], ["LAB_REAGENTS", "Laboratory reagents"], ["MEDICAL_CONSUMABLES", "Medical consumables"], ["PPE", "PPE"], ["CLEANING", "Cleaning"], ["SURGICAL", "Surgical"], ["EQUIPMENT", "Equipment"], ["GENERAL", "General"]] as [string, string][];
export const nameOf = (list: [string, string][], v: unknown) => list.find(([k]) => k === v)?.[1] ?? sentence(String(v ?? ""));

// ------------------------------------------------------------------ tables that become cards on a phone

export interface Col<T> {
  head: string;
  cell: (r: T) => ReactNode;
  right?: boolean;
  /** The first line of the card on a phone. */
  main?: boolean;
  hidden?: boolean;
}

export function List<T extends object>({ q, rows, cols, onOpen, empty, keyOf, actions }: { q?: { isLoading: boolean; error: unknown }; rows: T[] | undefined; cols: Col<T>[]; onOpen?: (r: T) => void; empty: ReactNode; keyOf?: (r: T, i: number) => string | number; actions?: (r: T) => ReactNode }) {
  if (q?.isLoading) return <Spinner />;
  if (q?.error) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  if (!rows?.length) return typeof empty === "string" ? <Empty title={empty} /> : <>{empty}</>;
  const shown = cols.filter((c) => !c.hidden);
  const k = keyOf ?? ((r: T, i: number) => (r as { id?: number }).id ?? i);
  const main = shown.find((c) => c.main) ?? shown[0];
  return (
    <>
      <div className="hidden md:block">
        <Table head={<>{shown.map((c) => <Th key={c.head} right={c.right}>{c.head}</Th>)}{actions && <Th />}</>}>
          {rows.map((r, i) => (
            <tr key={k(r, i)} className={clsx(onOpen && "cursor-pointer hover:bg-cloud/60")} onClick={onOpen && (() => onOpen(r))}>
              {shown.map((c) => (
                <td key={c.head} className={clsx(c.right && "num text-right")}>
                  {c === main && onOpen ? <button className="text-left font-semibold text-navy hover:underline" onClick={(e) => { e.stopPropagation(); onOpen(r); }}>{c.cell(r)}</button> : c.cell(r)}
                </td>
              ))}
              {actions && <td className="text-right" onClick={(e) => e.stopPropagation()}>{actions(r)}</td>}
            </tr>
          ))}
        </Table>
      </div>
      <ul className="flex flex-col divide-y divide-line md:hidden">
        {rows.map((r, i) => (
          <li key={k(r, i)} className="py-3 first:pt-0 last:pb-0">
            <div className={clsx(onOpen && "cursor-pointer")} onClick={onOpen && (() => onOpen(r))}>
              {onOpen ? <button className="mb-1.5 block text-left font-semibold text-navy">{main.cell(r)}</button> : <div className="mb-1.5 font-semibold text-navy">{main.cell(r)}</div>}
              <dl className="grid grid-cols-2 gap-x-4 gap-y-1.5 text-sm">
                {shown.filter((c) => c !== main).map((c) => <div key={c.head} className="min-w-0"><dt className="text-xs text-slate">{c.head}</dt><dd className={clsx("break-words", c.right && "num")}>{c.cell(r)}</dd></div>)}
              </dl>
            </div>
            {actions && <div className="mt-2.5 flex flex-wrap gap-2">{actions(r)}</div>}
          </li>
        ))}
      </ul>
    </>
  );
}

export function Paged<T extends object>({ q, page, onPage, size = 30, ...rest }: { q: { data?: Page<T>; isLoading: boolean; error: unknown }; page: number; onPage: (p: number) => void; size?: number; cols: Col<T>[]; onOpen?: (r: T) => void; empty: ReactNode; actions?: (r: T) => ReactNode }) {
  return (
    <>
      <List q={q} rows={q.data?.items} {...rest} />
      {q.data && <Pager page={page} size={size} total={q.data.total} onChange={onPage} />}
    </>
  );
}

// ------------------------------------------------------------------ forms

export interface F {
  name: string;
  label: string;
  type?: "text" | "email" | "tel" | "number" | "date" | "time" | "datetime-local" | "textarea" | "select" | "check" | "colour";
  options?: [string | number, string][];
  required?: boolean;
  hint?: ReactNode;
  wide?: boolean;
  min?: string | number;
  max?: string | number;
  step?: string | number;
  placeholder?: string;
  show?: (v: Values) => boolean;
}

export type Values = Record<string, string | boolean>;

export function valuesFrom(fields: F[], row: object | null | undefined, defaults: Values = {}): Values {
  const r = (row ?? {}) as Record<string, unknown>;
  return Object.fromEntries(fields.map((f) => {
    const v = r[f.name] ?? defaults[f.name];
    return [f.name, f.type === "check" ? !!v : v === null || v === undefined ? "" : f.type === "date" ? String(v).slice(0, 10) : String(v)];
  }));
}

/** What the API expects: blanks are absent, numbers are numbers. */
export function bodyFrom(fields: F[], v: Values) {
  return Object.fromEntries(fields.filter((f) => !f.show || f.show(v)).map((f) => {
    const x = v[f.name];
    if (f.type === "check") return [f.name, !!x];
    if (x === "" || x === undefined) return [f.name, null];
    const numeric = f.type === "number" || (f.type === "select" && typeof f.options?.find(([k]) => String(k) === x)?.[0] === "number");
    return [f.name, numeric ? Number(x) : typeof x === "string" ? x.trim() : x];
  }));
}

/** With {@code plain}, for clinical forms where nearly everything may be left out, the few that are needed are marked instead. */
export function Fields({ fields, values, set, errors = {}, plain }: { fields: F[]; values: Values; set: (v: Values) => void; errors?: Record<string, string>; plain?: boolean }) {
  const base = useId();
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      {fields.filter((f) => !f.show || f.show(values)).map((f) => {
        const id = `${base}-${f.name}`;
        const error = errors[f.name] ?? Object.entries(errors).find(([k]) => k.endsWith(`.${f.name}`))?.[1];
        const common = { id, required: f.required, "aria-invalid": !!error, className: clsx("input", error && "input-error", f.type === "colour" && "h-11 p-1"), value: String(values[f.name] ?? ""), placeholder: f.placeholder, onChange: (e: { target: { value: string } }) => set({ ...values, [f.name]: e.target.value }) };
        if (f.type === "check") {
          return (
            <label key={f.name} className={clsx("flex items-start gap-2.5 self-center text-sm", f.wide && "sm:col-span-2")}>
              <input type="checkbox" className="mt-0.5 size-4 accent-[var(--color-emerald)]" checked={!!values[f.name]} onChange={(e) => set({ ...values, [f.name]: e.target.checked })} />
              <span><span className="font-medium">{f.label}</span>{f.hint && <span className="block text-slate">{f.hint}</span>}</span>
            </label>
          );
        }
        return (
          <div key={f.name} className={clsx(f.wide && "sm:col-span-2")}>
            <Field label={plain ? (f.required ? `${f.label} (required)` : f.label) : f.required || f.type === "colour" ? f.label : `${f.label} (optional)`} htmlFor={id} error={error} hint={f.hint}>
              {f.type === "textarea" ? <textarea rows={3} {...common} />
                : f.type === "select" ? <select {...common}>{(!f.required || !values[f.name]) && <option value="">{f.required ? "Choose…" : plain ? "Not recorded" : "None"}</option>}{f.options?.map(([k, l]) => <option key={k} value={k}>{l}</option>)}</select>
                : <input type={f.type === "colour" ? "color" : f.type ?? "text"} min={f.min} max={f.max} step={f.step ?? (f.type === "number" ? "any" : undefined)} {...common} />}
            </Field>
          </div>
        );
      })}
    </div>
  );
}

/** A dialog for one record. Refusals stay on the form, next to the field where the server names one. */
export function FormDialog<R = { id: number }>({ title, intro, fields, initial, submit = "Save", send, say, onClose, onDone, children, size }: {
  title: string; intro?: ReactNode; fields: F[]; initial?: Values; submit?: string; send: (body: Record<string, unknown>, v: Values) => { method?: "POST" | "PUT" | "DELETE"; path: string; body?: unknown };
  say?: string; onClose: () => void; onDone?: (r: R) => void; children?: ReactNode; size?: "md" | "lg" | "xl";
}) {
  const [v, setV] = useState<Values>(() => initial ?? valuesFrom(fields, null));
  const form = useId();
  const save = useSave<void, R>(() => { const b = bodyFrom(fields, v); const s = send(b, v); return { ...s, body: s.body ?? b }; }, { say, quiet: true, then: (r) => { onDone?.(r); onClose(); } });
  return (
    <Dialog open onClose={onClose} title={title} size={size ?? (fields.length > 3 ? "lg" : "md")} footer={<><Button type="button" variant="secondary" onClick={onClose}>Cancel</Button><Button type="submit" form={form} loading={save.isPending}>{submit}</Button></>}>
      <form id={form} className="flex flex-col gap-4" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}>
        {intro && <div className="text-sm text-slate">{intro}</div>}
        <Fields fields={fields} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />
        {children}
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </form>
    </Dialog>
  );
}

/** Asks why, or only asks to confirm. */
export function ReasonDialog({ title, intro, submit, field = "reason", required = true, path, extra, say, onClose, danger, label: text = "Reason" }: { title: string; intro?: ReactNode; submit: string; field?: string; required?: boolean; path: string; extra?: object; say: string; onClose: () => void; danger?: boolean; label?: string }) {
  const [why, setWhy] = useState("");
  const id = useId();
  const save = useSave<void>(() => ({ path, body: { ...extra, [field]: why.trim() || null } }), { say, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={title} footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button variant={danger ? "danger" : "primary"} loading={save.isPending} disabled={required && why.trim().length < 3} onClick={() => save.mutate()}>{submit}</Button></>}>
      <div className="flex flex-col gap-4">
        {intro && <div className="text-sm text-slate">{intro}</div>}
        <Field label={required ? text : `${text} (optional)`} htmlFor={id}><textarea id={id} rows={3} maxLength={500} className="input" value={why} onChange={(e) => setWhy(e.target.value)} /></Field>
        {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
      </div>
    </Dialog>
  );
}

export function Pick({ label: text, value, onChange, options, all }: { label: string; value: string; onChange: (v: string) => void; options: [string | number, string][]; all?: string }) {
  return (
    <select aria-label={text} className="input w-auto max-w-full py-2 text-sm" value={value} onChange={(e) => onChange(e.target.value)}>
      {all !== undefined && <option value="">{all}</option>}
      {options.map(([k, l]) => <option key={k} value={k}>{l}</option>)}
    </select>
  );
}

export function DateRange({ from, to, onChange, max }: { from: string; to: string; onChange: (from: string, to: string) => void; max?: string }) {
  return (
    <div className="flex items-center gap-2">
      <input type="date" aria-label="From" className="input w-auto min-w-0 px-2.5 py-2 text-sm sm:px-3.5" value={from} max={to} onChange={(e) => e.target.value && onChange(e.target.value, to)} />
      <span className="text-sm text-slate">to</span>
      <input type="date" aria-label="To" className="input w-auto min-w-0 px-2.5 py-2 text-sm sm:px-3.5" value={to} min={from} max={max} onChange={(e) => e.target.value && onChange(from, e.target.value)} />
    </div>
  );
}

export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="grid gap-x-6 gap-y-3 text-sm sm:grid-cols-2">
      {items.filter(([, v]) => v !== null && v !== undefined && v !== "" && v !== false).map(([k, v]) => <div key={k}><dt className="text-slate">{k}</dt><dd className="font-medium text-navy">{v}</dd></div>)}
    </dl>
  );
}

export interface Department { id: number; code: string; name: string; status: string; headEmployeeId: number | null; headName: string | null; staff: number }
export const useDepartments = () => useH<Department[]>("/departments");
export const departmentOptions = (d?: Department[]) => (d ?? []).filter((x) => x.status === "ACTIVE").map((x) => [x.id, x.name] as [number, string]);

// ------------------------------------------------------------------ files kept with a record

export async function saveFile(path: string, fallback: string) {
  const { blob, filename } = await apiFile("GET", path);
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename ?? fallback;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 10_000);
}

export function Attachments({ type, id, canAdd, title = "Documents" }: { type: "EMPLOYEE" | "SUPPLIER" | "REQUISITION" | "LEAVE" | "EXPENSE_REQUEST" | "PATIENT" | "ORDER" | "DAY_REPORT" | "EXPLANATION"; id: number; canAdd: boolean; title?: string }) {
  const q = useH<{ id: number; title: string; expiresOn: string | null; createdAt: string; importedFrom?: string | null; uploadedByName?: string }[]>(`/attachments/${type}/${id}`);
  const qc = useQueryClient();
  const toast = useToast();
  const input = useRef<HTMLInputElement>(null);
  const [removing, setRemoving] = useState<{ id: number; title: string } | null>(null);
  const refresh = () => qc.invalidateQueries({ queryKey: ["hospital"] });
  const add = useMutation({
    mutationFn: (file: File) => {
      if (file.size > 4 * 1024 * 1024) throw new ApiError(413, "TOO_LARGE", "Choose a file of up to 4 MB.");
      return upload(`${H}/attachments/${type}/${id}?title=${encodeURIComponent(file.name.slice(0, 160))}`, file);
    },
    onSuccess: () => { refresh(); toast({ tone: "success", title: "Document added" }); },
    onError: (e) => toast({ tone: "error", title: "Not added", body: errorMessage(e) }),
  });
  const remove = useSave<number>((x) => ({ method: "DELETE", path: `/attachments/file/${x}` }), { say: "Document removed", then: () => setRemoving(null) });
  return (
    <div>
      <div className="mb-2 flex items-center justify-between gap-2">
        <h3 className="text-sm font-bold">{title}</h3>
        {canAdd && <><input ref={input} type="file" accept="image/png,image/jpeg,image/webp,application/pdf" className="hidden" onChange={(e) => { const f = e.target.files?.[0]; if (f) add.mutate(f); e.target.value = ""; }} />
          <Button size="sm" variant="secondary" loading={add.isPending} onClick={() => input.current?.click()}><Upload className="size-4" aria-hidden />Add file</Button></>}
      </div>
      {q.isLoading ? <p className="text-sm text-slate">Loading…</p> : q.error ? <p className="text-sm text-danger" role="alert">{errorMessage(q.error)}</p> : !q.data?.length ? <p className="text-sm text-slate">No documents{canAdd ? ". PDF or picture, up to 4 MB." : "."}</p> : (
        <ul className="flex flex-col gap-1.5">
          {q.data.map((d) => (
            <li key={d.id} className="flex items-center gap-2 rounded-xl bg-cloud px-3 py-2 text-sm">
              <Paperclip className="size-4 shrink-0 text-slate" aria-hidden />
              <span className="min-w-0 flex-1 truncate font-medium text-navy">{d.title}{d.expiresOn && <span className="font-normal text-slate"> · expires {date(d.expiresOn)}</span>}{d.importedFrom && <span className="font-normal text-slate"> · {date(d.createdAt)}, imported from {d.importedFrom}</span>}</span>
              <button className="rounded-lg p-1.5 text-slate hover:bg-white hover:text-navy" aria-label={`Download ${d.title}`} onClick={() => saveFile(`${H}/attachments/file/${d.id}`, d.title).catch((e) => toast({ tone: "error", title: "Could not open it", body: errorMessage(e) }))}><Download className="size-4" /></button>
              {canAdd && <button className="rounded-lg p-1.5 text-slate hover:bg-white hover:text-danger" aria-label={`Remove ${d.title}`} onClick={() => setRemoving(d)}><Trash2 className="size-4" /></button>}
            </li>
          ))}
        </ul>
      )}
      <Dialog open={!!removing} onClose={() => setRemoving(null)} title="Remove this document?" footer={<><Button variant="secondary" onClick={() => setRemoving(null)}>Keep it</Button><Button variant="danger" loading={remove.isPending} onClick={() => remove.mutate(removing!.id)}>Remove</Button></>}><p>{removing?.title}</p></Dialog>
    </div>
  );
}

// ------------------------------------------------------------------ lines of stock items

export interface Stock extends Shelf {
  id: number; sku: string; barcode: string | null; name: string; description: string | null; brand: string | null; categoryId: number | null; categoryName: string | null; supplyType: string | null; unitId: number; unitCode: string; allowsFraction: boolean;
  unitCost?: number; reorderLevel: number | null; reorderQuantity: number | null; preferredSupplierId: number | null; trackBatch: boolean; quantity: number; value?: number; sellingPrice?: number | null; importedFrom?: string | null;
}

export interface StockOptions {
  categories: { id: number; name: string; supplyType: string | null; active: boolean }[];
  units: { id: number; code: string; name: string; allowsFraction: boolean }[];
  stores: { id: number; name: string; branchId: number; branchName: string; status: string; defaultStore: boolean; departmentId: number | null; departmentName: string | null }[];
}
export const useStockOptions = () => useH<StockOptions>("/stock/options");

/** Finds the one item a scanned label belongs to, in a store. */
export async function scannedItem(code: string, store?: string): Promise<Stock | null> {
  const c = code.trim();
  const r = await api<Page<Stock>>("GET", `${H}/stock${query({ q: c, warehouseId: store, size: 20 })}`);
  return r.items.find((s) => s.barcode === c || s.sku.toLowerCase() === c.toLowerCase()) ?? null;
}

/** With onCode, Enter on something the list does not show yet is a scan: a scanner types faster than the list loads. */
export function ItemPicker({ onPick, store, exclude, inStockOnly, onCode, placeholder = "Add an item by name or code" }: { onPick: (s: Stock) => void; store?: string; exclude: number[]; inStockOnly?: boolean; onCode?: (code: string) => void; placeholder?: string }) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const found = useH<Page<Stock>>(open ? `/stock${query({ q, warehouseId: store, filter: inStockOnly ? "in" : "", size: 12 })}` : null, { keep: true });
  const items = (found.data?.items ?? []).filter((s) => !exclude.includes(s.id));
  const pick = (s: Stock) => { onPick(s); setQ(""); setOpen(false); };
  return (
    <div className="relative">
      <Plus className="pointer-events-none absolute left-3.5 top-1/2 size-4 -translate-y-1/2 text-slate" aria-hidden />
      <input className="input pl-10" value={q} placeholder={placeholder} aria-label="Add an item" onFocus={() => setOpen(true)} onBlur={() => setTimeout(() => setOpen(false), 150)} onChange={(e) => { setQ(e.target.value); setOpen(true); }}
        onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); if (!q.trim()) return; if (onCode && /^\S*\d\S*$/.test(q.trim()) && !items.some((s) => s.name.toLowerCase().includes(q.trim().toLowerCase()))) { onCode(q.trim()); setQ(""); setOpen(false); } else if (items[0]) pick(items[0]); } if (e.key === "Escape" && open) { e.preventDefault(); e.stopPropagation(); setOpen(false); } }} />
      {open && (
        <div className="absolute z-30 mt-1 max-h-72 w-full overflow-y-auto rounded-xl border border-line bg-white py-1 shadow-xl">
          {found.isLoading ? <p className="px-4 py-3 text-sm text-slate">Searching…</p> : items.length === 0 ? <p className="px-4 py-3 text-sm text-slate">{inStockOnly ? "Nothing in this store matches." : "No items found."}</p> : items.map((s) => (
            <button key={s.id} type="button" onMouseDown={(e) => e.preventDefault()} onClick={() => pick(s)} className="flex w-full items-center justify-between gap-3 px-4 py-2 text-left hover:bg-cloud">
              <span className="min-w-0"><span className="block truncate font-medium text-navy">{s.name}</span><span className="text-xs text-slate">{s.sku}{s.categoryName ? ` · ${s.categoryName}` : ""}</span><ShelfExpiry item={s} unit={s.unitCode} /></span>
              <span className={clsx("num shrink-0 text-sm", Number(s.quantity) <= 0 ? "text-danger" : "text-slate")}>{Number(s.quantity)} {s.unitCode}</span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

// ------------------------------------------------------------------ a dropdown you can type in

export interface Choice { id: number; label: string; note?: string | null }

/** Type to narrow, arrows and Enter to choose. With onSearch the list comes from the server as you type. */
export function Combobox({ label: text, value, chosen, options, onChange, all, onSearch, loading, wide }: { wide?: boolean; label: string; value: string; chosen?: string; options: Choice[]; onChange: (id: string) => void; all: string; onSearch?: (q: string) => void; loading?: boolean }) {
  const id = useId();
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState("");
  const [at, setAt] = useState(0);
  const box = useRef<HTMLDivElement>(null);
  const shown: { id: string; label: string; note?: string | null }[] = [
    ...(q ? [] : [{ id: "", label: all }]),
    ...options.filter((o) => onSearch || `${o.label} ${o.note ?? ""}`.toLowerCase().includes(q.trim().toLowerCase())).map((o) => ({ ...o, id: String(o.id) })),
  ];
  const current = value ? chosen ?? options.find((o) => String(o.id) === value)?.label ?? "…" : "";
  const search = (v: string) => { setQ(v); setAt(0); onSearch?.(v); };
  const close = () => { setOpen(false); search(""); };
  const pick = (v: string) => { onChange(v); close(); };
  return (
    <div ref={box} className={clsx("relative w-full", !wide && "sm:w-52")} onBlur={(e) => { if (!box.current?.contains(e.relatedTarget as Node)) close(); }}>
      <input role="combobox" aria-label={text} aria-expanded={open} aria-controls={`${id}-list`} aria-autocomplete="list" aria-activedescendant={open && shown[at] ? `${id}-${at}` : undefined}
        className={clsx("input py-2 pr-9 text-sm", value && !open && "font-semibold text-navy")} value={open ? q : current} placeholder={open && current ? current : all}
        onFocus={() => setOpen(true)} onClick={() => setOpen(true)} onChange={(e) => { setOpen(true); search(e.target.value); }}
        onKeyDown={(e) => {
          if (e.key === "ArrowDown") { e.preventDefault(); setOpen(true); setAt((i) => Math.min(i + 1, shown.length - 1)); }
          else if (e.key === "ArrowUp") { e.preventDefault(); setAt((i) => Math.max(i - 1, 0)); }
          else if (e.key === "Enter" && open && shown[at]) { e.preventDefault(); pick(shown[at].id); }
          else if (e.key === "Escape") close();
        }} />
      {value && !open ? <button type="button" className="absolute right-2 top-1/2 -translate-y-1/2 rounded p-1 text-slate hover:text-navy" aria-label={`Clear ${text.toLowerCase()}`} onClick={() => pick("")}><X className="size-4" /></button>
        : <ChevronDown className="pointer-events-none absolute right-3 top-1/2 size-4 -translate-y-1/2 text-slate" aria-hidden />}
      {open && (
        <ul id={`${id}-list`} role="listbox" aria-label={text} className="absolute z-30 mt-1 max-h-72 w-full min-w-60 overflow-y-auto rounded-xl border border-line bg-white py-1 shadow-xl">
          {shown.map((o, i) => (
            <li key={o.id || "all"} id={`${id}-${i}`} role="option" aria-selected={o.id === value} onMouseDown={(e) => e.preventDefault()} onClick={() => pick(o.id)} onMouseEnter={() => setAt(i)} className={clsx("cursor-pointer px-3.5 py-2 text-sm", i === at && "bg-cloud", o.id === value ? "font-semibold text-navy" : "text-charcoal")}>
              {o.label}{o.note && <span className="block text-xs font-normal text-slate">{o.note}</span>}
            </li>
          ))}
          {loading ? <li className="px-3.5 py-2 text-sm text-slate">Searching…</li> : shown.length === 0 && <li className="px-3.5 py-2 text-sm text-slate">Nothing matches.</li>}
        </ul>
      )}
    </div>
  );
}
