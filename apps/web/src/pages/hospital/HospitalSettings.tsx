import { Plus } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../components/kit";
import { Alert, Button, Card, PageHeader, Spinner } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { GeofenceStudio } from "../../components/geofence/GeofenceStudio";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { Settings } from "../app/Settings";
import { BranchesTab } from "../app/Team";
import { BrandingEditor } from "./BrandingEditor";
import { Wards } from "./clinical/ClinicalSettings";
import { bodyFrom, Fields, FormDialog, List, Status, useDepartments, useH, useSave, valuesFrom, type Department, type F } from "./kit";

export function GeofencePage() {
  return <><PageHeader title="Attendance areas" description="Staff can clock in and out only inside these areas." actions={<Link to="/hospital/settings?tab=attendance"><Button variant="secondary">Attendance rules</Button></Link>} /><GeofenceStudio load="/api/hospital/attendance/areas" root="/api/hospital/attendance/locations" canEdit /></>;
}

export function HospitalSettings() {
  const can = useCan();
  const { me, reload } = useUserSession();
  const [params, setParams] = useSearchParams();
  const org = can("org.manage");
  const tabs = [
    { value: "hospital", label: "Hospital", hidden: !org }, { value: "departments", label: "Departments", hidden: !can("hospital.staff.manage", "org.manage") }, { value: "branches", label: "Branches", hidden: !can("branches.manage", "org.manage") }, { value: "wards", label: "Wards and beds", hidden: !can("clinical.settings") || !me!.entitlements.features.HOSPITAL_CLINICAL }, { value: "attendance", label: "Attendance rules", hidden: !can("hospital.attendance.manage") || !me!.entitlements.features.HOSPITAL_ATTENDANCE },
    { value: "branding", label: "Branding", hidden: !org }, { value: "documents", label: "Documents", hidden: !org },
  ];
  const tab = params.get("tab") ?? tabs.find((t) => !t.hidden)?.value ?? "";
  return (
    <>
      <PageHeader title="Settings" actions={<>{can("hospital.attendance.manage") && <Link to="/hospital/geofence"><Button variant="secondary">Attendance areas</Button></Link>}{can("hospital.workflows.manage") && <Link to="/hospital/settings/procurement-approvals"><Button variant="secondary">Approval workflows</Button></Link>}</>} />
      <Tabs value={tab} onChange={(t) => setParams({ tab: t })} tabs={tabs} />
      {tab === "hospital" ? <One path="/settings" title="Hospital" fields={HOSPITAL} /> : tab === "departments" ? <Departments /> : tab === "branches" ? <BranchesTab /> : tab === "wards" ? <Wards /> : tab === "attendance" ? <One path="/attendance/rules" title="Attendance rules" fields={RULES} />
        : tab === "branding" ? (me!.entitlements.features.HOSPITAL_BRANDING ? <BrandingEditor root="/api/branding" name={me!.organisation?.name ?? ""} onSaved={reload} /> : <Alert tone="info" title="Branding is not in your plan">The hospital's owner can ask InventryPro to add it.</Alert>) : tab === "documents" ? <Settings embedded /> : null}
    </>
  );
}

const HOSPITAL: F[] = [
  { name: "hospitalType", label: "Kind of hospital", type: "select", required: true, options: [["GENERAL", "General hospital"], ["SPECIALIST", "Specialist hospital"], ["TEACHING", "Teaching hospital"], ["CLINIC", "Clinic"], ["MATERNITY", "Maternity home"], ["DIAGNOSTIC", "Diagnostic centre"], ["PRIMARY_CARE", "Primary care centre"], ["OTHER", "Other"]] },
  { name: "contactPerson", label: "Contact person" }, { name: "website", label: "Website", placeholder: "https://" }, { name: "refillToleranceDays", label: "Days early a refill is allowed without a reason", type: "number", min: 0, max: 30, required: true },
];
const RULES: F[] = [
  { name: "lateGraceMinutes", label: "Minutes after the start before someone is late", type: "number", min: 0, max: 240, required: true }, { name: "earlyGraceMinutes", label: "Minutes before the end that still count as a full day", type: "number", min: 0, max: 240, required: true, hint: "Leaving earlier makes it a half day." },
  { name: "clockInEarlyMinutes", label: "How early someone may clock in, in minutes", type: "number", min: 0, max: 720, required: true }, { name: "missingOutAfterMinutes", label: "Close a forgotten clock-out after, in minutes", type: "number", min: 15, max: 1440, required: true },
  { name: "maxAccuracyM", label: "Worst GPS accuracy accepted, in metres", type: "number", min: 5, max: 1000, required: true, hint: "A smaller number is stricter. 100 suits most phones." }, { name: "allowUnscheduled", label: "Allow clocking in without a planned shift", type: "check" },
];

function One({ path, title, fields }: { path: string; title: string; fields: F[] }) {
  const q = useH<Record<string, unknown>>(path);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return <Form key={JSON.stringify(q.data)} path={path} title={title} fields={fields} row={q.data} />;
}

function Form({ path, title, fields, row }: { path: string; title: string; fields: F[]; row: object }) {
  const [v, setV] = useState(() => valuesFrom(fields, row));
  const save = useSave<void, unknown>(() => ({ method: "PUT", path, body: bodyFrom(fields, v) }), { say: "Saved", quiet: true });
  return <Card title={title}><form className="flex flex-col gap-5" onSubmit={(e) => { e.preventDefault(); save.mutate(); }}><Fields fields={fields} values={v} set={setV} errors={save.error instanceof ApiError ? save.error.fields : {}} />{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}<Button type="submit" className="self-start" loading={save.isPending}>Save</Button></form></Card>;
}

function Departments() {
  const can = useCan();
  const q = useDepartments();
  const people = useH<Page<{ id: number; fullName: string }>>("/staff?status=ACTIVE&size=100");
  const [edit, setEdit] = useState<Department | "new" | null>(null);
  const fields: F[] = [{ name: "name", label: "Name", required: true }, { name: "code", label: "Short code", required: true, hint: "For example PHARM." }, { name: "headEmployeeId", label: "Head of department", type: "select", options: people.data?.items.map((p) => [p.id, p.fullName]), hint: "They see its staff and approve its requests." }, { name: "status", label: "Status", type: "select", required: true, options: [["ACTIVE", "In use"], ["INACTIVE", "Not in use"]] }];
  const manage = can("hospital.staff.manage");
  return (
    <Card title="Departments" actions={manage && <Button onClick={() => setEdit("new")}><Plus className="size-4" aria-hidden />Add department</Button>}>
      <List q={q} rows={q.data} onOpen={manage ? setEdit : undefined} empty="No departments yet." cols={[{ head: "Department", main: true, cell: (d) => d.name }, { head: "Code", cell: (d) => d.code }, { head: "Head", cell: (d) => d.headName ?? <span className="text-danger">Nobody</span> }, { head: "Staff", right: true, cell: (d) => d.staff }, { head: "Status", cell: (d) => <Status value={d.status} /> }]} />
      {edit && people.data && <FormDialog title={edit === "new" ? "Add department" : `Edit ${edit.name}`} fields={fields} initial={valuesFrom(fields, edit === "new" ? null : edit, { status: "ACTIVE" })} say="Department saved" onClose={() => setEdit(null)} send={() => (edit === "new" ? { path: "/departments" } : { method: "PUT", path: `/departments/${edit.id}` })} />}
    </Card>
  );
}
