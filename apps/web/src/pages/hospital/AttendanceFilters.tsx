import { ChevronLeft, ChevronRight, FileSpreadsheet, FileText } from "lucide-react";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { useCan, useDebounced, useToast } from "../../components/kit";
import { Button } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { Combobox, DateRange, H, query, saveFile, useDepartments, useH, useHospitalTime } from "./kit";
import { around, periodName, step, type Span } from "./period";

export interface AttendanceFilter { span: Span; from: string; to: string; branchId: string; departmentId: string; employeeId: string }

/** Kept in the address, so the overview and the register share one filter and a view can be bookmarked or reloaded. */
export function useAttendanceFilter(start: Exclude<Span, "custom">) {
  const [params, setParams] = useSearchParams();
  const { today } = useHospitalTime();
  const iso = (v: string | null) => (v && /^\d{4}-\d{2}-\d{2}$/.test(v) ? v : null);
  const span = (["day", "week", "month", "custom"].includes(params.get("span") ?? "") ? params.get("span") : start) as Span;
  const [a, b] = around(span === "custom" ? "month" : span, today);
  const f: AttendanceFilter = { span, from: iso(params.get("from")) ?? a, to: iso(params.get("to")) ?? b, branchId: params.get("branch") ?? "", departmentId: params.get("department") ?? "", employeeId: params.get("employee") ?? "" };
  const set = (change: Partial<AttendanceFilter> & { tab?: string; state?: string }) => {
    const n = { ...f, state: params.get("state") ?? "", tab: params.get("tab") ?? "", ...change };
    const p = new URLSearchParams();
    for (const [k, v] of [["tab", n.tab], ["span", n.span], ["from", n.from], ["to", n.to], ["branch", n.branchId], ["department", n.departmentId], ["employee", n.employeeId], ["state", n.state]]) if (v) p.set(k!, v);
    setParams(p, { replace: true });
  };
  return { f, set, state: params.get("state") ?? "" };
}

export function AttendanceFilters({ f, set }: { f: AttendanceFilter; set: (c: Partial<AttendanceFilter>) => void }) {
  const { me } = useUserSession();
  const can = useCan();
  const { today } = useHospitalTime();
  const departments = useDepartments();
  const [q, setQ] = useState("");
  const term = useDebounced(q, 200);
  const people = useH<Page<{ id: number; fullName: string; employeeNo: string; departmentName: string | null }>>(can("hospital.staff.view") ? `/staff${query({ q: term, branchId: f.branchId, departmentId: f.departmentId, size: 20 })}` : null, { keep: true });
  const person = useH<{ fullName: string }>(f.employeeId ? `/staff/${f.employeeId}` : null);
  const branches = me!.branches;
  const span = f.span;
  return (
    <div className="flex flex-wrap items-center gap-2">
      <div className="flex rounded-xl bg-cloud p-1 ring-1 ring-line" role="group" aria-label="Period">
        {(["day", "week", "month", "custom"] as const).map((s) => (
          <button key={s} aria-pressed={span === s} className={span === s ? "rounded-lg bg-white px-3 py-1.5 text-sm font-semibold text-navy shadow-sm" : "rounded-lg px-3 py-1.5 text-sm font-medium text-slate hover:text-navy"}
            onClick={() => { if (s === "custom") set({ span: s }); else { const [from, to] = around(s, today); set({ span: s, from, to }); } }}>{s.charAt(0).toUpperCase() + s.slice(1)}</button>
        ))}
      </div>
      {span === "custom" ? <DateRange from={f.from} to={f.to} onChange={(from, to) => set({ from, to })} /> : (
        <div className="flex items-center rounded-xl bg-white ring-1 ring-line">
          <button className="p-2.5 text-slate hover:text-navy" aria-label={`Earlier ${span}`} onClick={() => { const [from, to] = step(span, f.from, -1); set({ from, to }); }}><ChevronLeft className="size-4" /></button>
          <span className="num min-w-40 text-center text-sm font-semibold text-navy" aria-live="polite">{periodName(span, f.from, f.to, today)}</span>
          <button className="p-2.5 text-slate hover:text-navy disabled:opacity-30" aria-label={`Later ${span}`} disabled={f.to >= today} onClick={() => { const [from, to] = step(span, f.from, 1); set({ from, to }); }}><ChevronRight className="size-4" /></button>
        </div>
      )}
      {branches.length > 1 && <Combobox label="Branch" all="All branches" value={f.branchId} onChange={(branchId) => set({ branchId, employeeId: "" })} options={branches.map((b) => ({ id: b.id, label: b.name }))} />}
      <Combobox label="Department" all="All departments" value={f.departmentId} onChange={(departmentId) => set({ departmentId, employeeId: "" })} options={(departments.data ?? []).map((d) => ({ id: d.id, label: d.name, note: d.status === "ACTIVE" ? null : "Not in use" }))} />
      <Combobox label="Employee" all="All employees" value={f.employeeId} chosen={person.data?.fullName} onChange={(employeeId) => set({ employeeId })} onSearch={setQ} loading={people.isFetching} options={(people.data?.items ?? []).map((p) => ({ id: p.id, label: p.fullName, note: [p.employeeNo, p.departmentName].filter(Boolean).join(" · ") }))} />
    </div>
  );
}

export function Downloads({ report, f }: { report: string; f: AttendanceFilter }) {
  const toast = useToast();
  const [busy, setBusy] = useState<string | null>(null);
  const go = async (format: "xlsx" | "pdf") => {
    setBusy(format);
    try {
      await saveFile(`${H}/reports/${report}/export${query({ format, from: f.from, to: f.to, branchId: f.branchId, departmentId: f.departmentId, employeeId: f.employeeId })}`, `attendance.${format}`);
    } catch (e) {
      toast({ tone: "error", title: "Could not download the report", body: errorMessage(e) });
    } finally {
      setBusy(null);
    }
  };
  return (
    <>
      <Button variant="secondary" loading={busy === "xlsx"} disabled={!!busy} onClick={() => go("xlsx")}><FileSpreadsheet className="size-4" aria-hidden />Excel</Button>
      <Button variant="secondary" loading={busy === "pdf"} disabled={!!busy} onClick={() => go("pdf")}><FileText className="size-4" aria-hidden />PDF</Button>
    </>
  );
}
