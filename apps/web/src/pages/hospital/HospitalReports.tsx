import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { Pager, Table, Th, useCan, useToast } from "../../components/kit";
import { Alert, Button, Card, Empty, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { Combobox, DateRange, H, query, saveFile, sentence, useDepartments, useH, useHospitalTime, useStockOptions, Pick } from "./kit";

interface Column { key: string; label: string; type: string }
interface Report { key: string; title: string; columns: Column[]; rows: Record<string, unknown>[]; totals: Record<string, number> }

/** Which filters each report answers to; showing one it ignores would mislead. */
const FILTERS: Record<string, string[]> = {
  ATTENDANCE_DAILY: ["branch", "department"], ATTENDANCE_SUMMARY: ["branch", "department"], LATE_ARRIVALS: ["branch", "department"], ABSENTEEISM: ["branch", "department"], SHIFT_COMPLIANCE: ["branch", "department"], STAFF_REGISTER: ["department"], LEAVE: ["department"],
  DISPENSING: ["store"], EARLY_REFILLS: ["store"], DEPARTMENT_ISSUES: ["store", "department"], STOCK_BALANCE: ["store"], STOCK_MOVEMENT: ["store"], BATCH_EXPIRY: ["store"], REQUISITIONS: ["department"], EXPENSES: ["department"],
};
const CODES = ["status", "movementType", "categoryName", "kind", "employmentType"];

export function HospitalReports() {
  const { me } = useUserSession();
  const can = useCan();
  const toast = useToast();
  const { today, stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const list = useH<{ key: string; title: string; group: string; dated: boolean }[]>("/reports");
  const key = params.get("report") ?? list.data?.[0]?.key ?? "";
  const about = list.data?.find((r) => r.key === key);
  const [from, setFrom] = useState(`${today.slice(0, 7)}-01`);
  const [to, setTo] = useState(today);
  const [dep, setDep] = useState("");
  const [branch, setBranch] = useState("");
  const [store, setStore] = useState("");
  const [page, setPage] = useState(0);
  const [busy, setBusy] = useState("");
  const departments = useDepartments();
  const stores = useStockOptions();
  const has = (f: string) => FILTERS[key]?.includes(f);
  const filter = { from, to, departmentId: has("department") ? dep : "", branchId: has("branch") ? branch : "", warehouseId: has("store") ? store : "" };
  const r = useH<Report>(about && me!.entitlements.features.HOSPITAL_REPORTS ? `/reports/${key}${query(filter)}` : null, { keep: true });
  const show = (c: Column, v: unknown) => v === null || v === undefined || v === "" ? "—" : c.type === "money" ? money(v as number) : c.type === "date" ? date(v as string) : c.type === "time" ? stamp(v) : c.type === "percent" ? `${Number(v)}%` : c.type === "number" ? new Intl.NumberFormat("en-NG", { maximumFractionDigits: 4 }).format(Number(v)) : Array.isArray(v) ? v.join(", ") : CODES.includes(c.key) && /^[A-Z_]+$/.test(String(v)) ? sentence(String(v)) : String(v);
  const right = (c: Column) => ["money", "number", "percent"].includes(c.type);
  const out = async (format: string) => {
    setBusy(format);
    await saveFile(`${H}/reports/${key}/export${query({ ...filter, format })}`, `report.${format}`).catch((e) => toast({ tone: "error", title: "Could not export", body: errorMessage(e) }));
    setBusy("");
  };
  if (list.isLoading) return <Spinner />;
  if (!list.data?.length) return <Empty title="No reports for your role" />;
  const groups = [...new Set(list.data.map((x) => x.group))];
  return (
    <>
      <PageHeader title="Reports" />
      <div className="grid items-start gap-6 lg:grid-cols-[220px_1fr] [&>*]:min-w-0">
        <nav aria-label="Reports" className="hidden flex-col gap-5 lg:flex">{groups.map((g) => <div key={g}><p className="mb-1 text-xs font-bold text-slate">{g}</p>{list.data.filter((x) => x.group === g).map((x) => <button key={x.key} aria-current={x.key === key} onClick={() => { setParams({ report: x.key }); setPage(0); }} className={x.key === key ? "block w-full rounded-lg bg-white px-3 py-2 text-left text-sm font-semibold text-navy ring-1 ring-line" : "block w-full rounded-lg px-3 py-2 text-left text-sm text-slate hover:text-navy"}>{x.title}</button>)}</div>)}</nav>
        <select aria-label="Report" className="input lg:hidden" value={key} onChange={(e) => { setParams({ report: e.target.value }); setPage(0); }}>{groups.map((g) => <optgroup key={g} label={g}>{list.data.filter((x) => x.group === g).map((x) => <option key={x.key} value={x.key}>{x.title}</option>)}</optgroup>)}</select>
        <Card title={about?.title} actions={<>{(["xlsx", "pdf", "csv"] as const).map((f) => <Button key={f} size="sm" variant="secondary" loading={busy === f} disabled={!!busy} onClick={() => out(f)}>{{ xlsx: "Excel", pdf: "PDF", csv: "CSV" }[f]}</Button>)}</>}>
          <div className="mb-5 flex flex-wrap gap-2">{about?.dated && <DateRange from={from} to={to} onChange={(a, b) => { setFrom(a); setTo(b); setPage(0); }} />}
            {has("branch") && me!.branches.length > 1 && <Combobox label="Branch" all="All branches" value={branch} onChange={setBranch} options={me!.branches.map((b) => ({ id: b.id, label: b.name }))} />}
            {has("department") && <Combobox label="Department" all="All departments" value={dep} onChange={setDep} options={(departments.data ?? []).map((d) => ({ id: d.id, label: d.name }))} />}
            {has("store") && (stores.data?.stores.length ?? 0) > 1 && <Pick label="Store" value={store} onChange={setStore} all="All stores" options={stores.data!.stores.map((s) => [s.id, s.name])} />}</div>
          {!me!.entitlements.features.HOSPITAL_REPORTS ? <Alert tone="info">Your plan does not include reports on screen. You can still export this one.</Alert> : r.isLoading ? <Spinner /> : r.error ? <Alert tone="error">{errorMessage(r.error)}</Alert> : r.data && (r.data.rows.length === 0 ? <Empty title="Nothing was recorded for this period." /> : <>
            <Table head={r.data.columns.map((c) => <Th key={c.key} right={right(c)}>{c.label}</Th>)}>
              {r.data.rows.slice(page * 50, page * 50 + 50).map((row, i) => <tr key={i}>{r.data!.columns.map((c) => <td key={c.key} className={right(c) ? "num text-right" : ""}>{show(c, row[c.key])}</td>)}</tr>)}
              {r.data.rows.length <= (page + 1) * 50 && r.data.columns.some((c) => r.data!.totals[c.key] !== undefined) && <tr className="border-t-2 border-navy font-bold text-navy">{r.data.columns.map((c, i) => <td key={c.key} className={right(c) ? "num text-right" : ""}>{r.data!.totals[c.key] !== undefined ? show(c, r.data!.totals[c.key]) : i === 0 ? "Total" : ""}</td>)}</tr>}
            </Table><Pager page={page} size={50} total={r.data.rows.length} onChange={setPage} /></>)}
          {!can("hospital.reports.view") && <p className="mt-4 text-xs text-slate">Covers the staff and records you may see.</p>}
        </Card>
      </div>
    </>
  );
}
