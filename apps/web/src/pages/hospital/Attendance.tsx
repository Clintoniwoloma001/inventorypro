
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { addDays, Pager, Tabs, useCan } from "../../components/kit";
import { Alert, Button, Card, Dialog, PageHeader, Spinner } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import type { Page } from "../../lib/types";
import { distanceText } from "../../lib/geofence";
import { AttendanceFilters, Downloads, useAttendanceFilter } from "./AttendanceFilters";
import { AttendanceOverview } from "./AttendanceOverview";
import { ClockCard, type Today } from "./ClockCard";
import { Lateness, MyLateness } from "./Lateness";
import { DateRange, FormDialog, List, Paged, Pick, query, ReasonDialog, Status, useH, useHospitalTime, useSave, type Col } from "./kit";

interface Day {
  id?: number; assignmentId: number | null; employeeId: number; employeeName: string; employeeNo: string; departmentName: string | null; shiftName: string | null; workDate: string; clockInAt?: string; clockOutAt?: string | null; clockInLocation?: string;
  minutesLate?: number; minutesEarly?: number; minutesWorked?: number | null; status?: string; day: string; leaveType?: string | null; corrected?: boolean; startsAt?: string; endsAt?: string;
}
interface Correction { id: number; employeeName: string; workDate: string; shiftName: string | null; requestedIn: string; requestedOut: string | null; clockInAt: string | null; clockOutAt: string | null; reason: string; status: string; decisionNote: string | null; decidedByName: string | null }
interface Attempt { id: number; employeeName: string; eventType: string; accepted: boolean; details: string | null; accuracyM: number | null; distanceM: number | null; locationName: string | null; createdAt: string }

const hours = (m?: number | null) => (m === null || m === undefined ? "—" : `${Math.floor(m / 60)} h ${m % 60} min`);

export function Attendance() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const self = can("hospital.attendance.self");
  const view = can("hospital.attendance.view");
  const tab = params.get("tab") ?? (view ? "overview" : "me");
  return (
    <>
      <PageHeader title="Attendance" actions={can("hospital.attendance.manage") && <Link to="/hospital/geofence"><Button variant="secondary">Attendance areas</Button></Link>} />
      <Tabs value={tab} onChange={(t) => setParams((p) => { p.set("tab", t); p.delete("state"); return p; })} tabs={[{ value: "overview", label: "Overview", hidden: !view }, { value: "register", label: "Daily records", hidden: !view }, { value: "me", label: "Mine", hidden: !self }, { value: "corrections", label: "Corrections", hidden: !can("hospital.attendance.approve") }, { value: "lateness", label: "Lateness penalties", hidden: !view }, { value: "attempts", label: "Clock attempts", hidden: !view }]} />
      {tab === "overview" ? <AttendanceOverview /> : tab === "me" ? <Mine /> : tab === "register" ? <Register /> : tab === "corrections" ? <Corrections /> : tab === "lateness" ? <Lateness /> : <Attempts />}
    </>
  );
}

function Mine() {
  const { today, time } = useHospitalTime();
  const [from, setFrom] = useState(addDays(today, -13));
  const [to, setTo] = useState(today);
  const now = useH<Today>("/attendance/today", { every: 60_000 });
  const days = useH<Day[]>(`/attendance/mine${query({ from, to })}`);
  const asked = useH<Page<Correction>>("/attendance/corrections?mine=true&size=5");
  const [fix, setFix] = useState<Day | "new" | null>(null);
  if (now.isLoading) return <Spinner />;
  if (!now.data) return now.error instanceof ApiError && now.error.status === 422 ? <Alert tone="info" title="Your account is not linked to a staff record">Ask HR to link it so you can clock in.</Alert> : <Alert tone="error">{errorMessage(now.error)}</Alert>;
  return (
    <div className="flex flex-col gap-6">
      <ClockCard today={now.data} />
      <MyLateness />
      <Card title="My record" actions={<div className="flex flex-wrap gap-2"><DateRange from={from} to={to} max={today} onChange={(a, b) => { setFrom(a); setTo(b); }} /></div>}>
        <List q={days} rows={days.data} empty="Nothing recorded in these dates." keyOf={(r, i) => `${r.workDate}-${r.assignmentId}-${i}`} cols={dayCols(time, false)} actions={(r) => (["ABSENT", "MISSING_OUT", "LATE", "LEFT_EARLY"].includes(r.day) ? <Button size="sm" variant="secondary" onClick={() => setFix(r)}>Ask to correct</Button> : null)} />
      </Card>
      {!!asked.data?.items.length && <Card title="My correction requests"><List rows={asked.data.items} empty="" cols={correctionCols(time, false)} /></Card>}
      {fix && <Correct day={fix === "new" ? null : fix} onClose={() => setFix(null)} />}
    </div>
  );
}

function Correct({ day, onClose }: { day: Day | null; onClose: () => void }) {
  const { local } = useHospitalTime();
  return (
    <FormDialog title="Ask for a correction" intro={day && <>For {date(day.workDate)}{day.shiftName ? `, ${day.shiftName} shift` : ""}. Your supervisor decides, and both the old and new times are kept.</>} submit="Send request" say="Request sent" onClose={onClose}
      initial={{ clockIn: local(day?.clockInAt ?? day?.startsAt), clockOut: local(day?.clockOutAt ?? day?.endsAt), reason: "" }}
      fields={[{ name: "clockIn", label: "I arrived at", type: "datetime-local", required: true }, { name: "clockOut", label: "I left at", type: "datetime-local" }, { name: "reason", label: "What happened", type: "textarea", required: true, wide: true, hint: "For example: my phone battery died." }]}
      send={(b) => ({ path: "/attendance/corrections", body: { ...b, recordId: day?.id ?? null, assignmentId: day?.id ? null : day?.assignmentId } })} />
  );
}

function dayCols(time: (v: unknown) => string, person: boolean): Col<Day>[] {
  return [
    { head: "Name", hidden: !person, main: true, cell: (r) => <>{r.employeeName}<span className="block text-xs font-normal text-slate">{r.employeeNo}{r.departmentName ? ` · ${r.departmentName}` : ""}</span></> },
    { head: "Date", main: !person, cell: (r) => date(r.workDate) },
    { head: "Shift", cell: (r) => r.shiftName ?? "—" },
    { head: "In", cell: (r) => <span className="num">{time(r.clockInAt)}{r.clockInLocation && <span className="block text-xs text-slate">{r.clockInLocation}</span>}</span> },
    { head: "Out", cell: (r) => <span className="num">{time(r.clockOutAt)}</span> },
    { head: "Worked", right: true, cell: (r) => hours(r.minutesWorked) },
    { head: "Status", cell: (r) => <span className="flex flex-wrap items-center gap-1.5"><Status value={r.status === "OPEN" ? "OPEN" : r.day} />{!!r.minutesLate && <span className="text-xs text-slate">{r.minutesLate} min late</span>}{!!r.minutesEarly && <span className="text-xs text-slate">left {r.minutesEarly} min early</span>}{r.leaveType && <span className="text-xs text-slate">{r.leaveType}</span>}{r.corrected && <span className="text-xs text-slate">corrected</span>}</span> },
  ];
}

const STATES: [string, string][] = [["DONE", "Completed"], ["PRESENT", "On time"], ["LATE", "Late"], ["ABSENT", "Absent"], ["NOT_IN_YET", "Not in yet"], ["ON_LEAVE", "On leave"], ["LEFT_EARLY", "Half day (left early)"], ["MISSING_OUT", "No clock-out"], ["SCHEDULED", "Due later"]];

function Register() {
  const { time } = useHospitalTime();
  const { f, set, state } = useAttendanceFilter("day");
  const [page, setPage] = useState(0);
  const q = useH<Day[]>(`/attendance/register${query({ from: f.from, to: f.to, branchId: f.branchId, departmentId: f.departmentId, employeeId: f.employeeId })}`, { every: 60_000, keep: true });
  // Someone can be both late and early, so each is found by its own minutes.
  const rows = q.data?.filter((r) => !state || (state === "LEFT_EARLY" ? !!r.minutesEarly : state === "LATE" ? !!r.minutesLate : state === "DONE" ? r.status === "COMPLETE" && !r.minutesEarly : r.day === state)) ?? [];
  const change = (c: Parameters<typeof set>[0]) => { setPage(0); set(c); };
  return (
    <Card>
      <div className="mb-5 flex flex-wrap items-center gap-2">
        <AttendanceFilters f={f} set={change} />
        <Pick label="Status" value={state} onChange={(v) => change({ state: v })} all="Any status" options={STATES} />
        <div className="flex gap-2 xl:ml-auto"><Downloads report="ATTENDANCE_DAILY" f={f} /></div>
      </div>
      <List q={q} rows={rows.slice(page * 50, page * 50 + 50)} empty="Nobody matches in these dates." keyOf={(r, i) => `${r.employeeId}-${r.workDate}-${i}`} cols={dayCols(time, true)} />
      <Pager page={page} size={50} total={rows.length} onChange={setPage} />
    </Card>
  );
}

function correctionCols(time: (v: unknown) => string, person: boolean): Col<Correction>[] {
  return [
    { head: "Name", hidden: !person, main: true, cell: (r) => r.employeeName },
    { head: "Date", main: !person, cell: (r) => date(r.workDate) },
    { head: "Recorded", cell: (r) => <span className="num">{r.clockInAt ? `${time(r.clockInAt)} to ${time(r.clockOutAt)}` : "Nothing"}</span> },
    { head: "Asked for", cell: (r) => <span className="num font-semibold text-navy">{time(r.requestedIn)} to {time(r.requestedOut)}</span> },
    { head: "Reason", cell: (r) => r.reason },
    { head: "Status", cell: (r) => <><Status value={r.status} />{r.decidedByName && <span className="block text-xs text-slate">{r.decidedByName}{r.decisionNote ? `: ${r.decisionNote}` : ""}</span>}</> },
  ];
}

function Corrections() {
  const { time } = useHospitalTime();
  const [page, setPage] = useState(0);
  const [status, setStatus] = useState("PENDING");
  const [refuse, setRefuse] = useState<Correction | null>(null);
  const [approve, setApprove] = useState<Correction | null>(null);
  const q = useH<Page<Correction>>(`/attendance/corrections${query({ status, page })}`);
  const save = useSave<Correction>((c) => ({ path: `/attendance/corrections/${c.id}/decision`, body: { approve: true } }), { say: "Attendance corrected", then: () => setApprove(null) });
  return (
    <Card>
      <div className="mb-5"><Pick label="Status" value={status} onChange={(v) => { setStatus(v); setPage(0); }} all="All" options={[["PENDING", "Waiting"], ["APPROVED", "Approved"], ["REJECTED", "Refused"]]} /></div>
      <Paged q={q} page={page} onPage={setPage} empty="No corrections here." cols={correctionCols(time, true)} actions={(r) => r.status === "PENDING" ? <span className="inline-flex gap-2"><Button size="sm" onClick={() => setApprove(r)}>Approve</Button><Button size="sm" variant="secondary" onClick={() => setRefuse(r)}>Refuse</Button></span> : null} />
      {refuse && <ReasonDialog title={`Refuse ${refuse.employeeName}'s correction?`} submit="Refuse" danger path={`/attendance/corrections/${refuse.id}/decision`} extra={{ approve: false }} field="note" say="Correction refused" onClose={() => setRefuse(null)} />}
      <Dialog open={!!approve} onClose={() => setApprove(null)} title="Change this attendance record?" footer={<><Button variant="secondary" onClick={() => setApprove(null)}>Back</Button><Button loading={save.isPending} onClick={() => save.mutate(approve!)}>Approve</Button></>}>
        {approve && <p>{approve.employeeName}, {date(approve.workDate)}: {time(approve.requestedIn)} to {time(approve.requestedOut)}. The original times stay in the audit trail.</p>}
      </Dialog>
    </Card>
  );
}

function Attempts() {
  const { stamp } = useHospitalTime();
  const [page, setPage] = useState(0);
  const [accepted, setAccepted] = useState("false");
  const q = useH<Page<Attempt>>(`/attendance/events${query({ accepted, page })}`);
  return (
    <Card description="Every press of the clock button is kept, including those refused. None can be edited or deleted." title="Clock attempts">
      <div className="mb-5"><Pick label="Result" value={accepted} onChange={(v) => { setAccepted(v); setPage(0); }} all="All" options={[["false", "Refused"], ["true", "Accepted"]]} /></div>
      <Paged q={q} page={page} onPage={setPage} empty="No attempts here." cols={[
        { head: "Name", cell: (r) => r.employeeName, main: true }, { head: "Time", cell: (r) => stamp(r.createdAt) }, { head: "Action", cell: (r) => ({ CLOCK_IN: "Clock in", CLOCK_OUT: "Clock out", CORRECTION: "Correction", MISSING_OUT: "Closed automatically" } as Record<string, string>)[r.eventType] ?? r.eventType },
        { head: "Result", cell: (r) => r.accepted ? <Status value="APPROVED" /> : <span className="text-danger">{r.details ?? "Refused"}</span> },
        { head: "Distance", right: true, cell: (r) => r.distanceM === null ? "—" : <>{distanceText(r.distanceM)}<span className="block text-xs text-slate">{r.locationName}, GPS ±{distanceText(r.accuracyM ?? 0)}</span></> },
      ]} />
    </Card>
  );
}

