import { useState } from "react";
import { Link } from "react-router-dom";
import { Alert, Badge, Button, Card, Dialog, Empty, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import { List, Pick } from "../hospital/kit";
import { AdminForm, useAdmin, useAdminSave } from "./shared";

interface DemoView { exists: boolean; clinical?: boolean; tenant?: { id: number; name: string }; accounts?: { fullName: string; email: string; roles: string | null }[] }
interface Request { id: number; fullName: string; organisation: string; email: string; phone: string | null; staffCount: string | number | null; message: string | null; status: string; createdAt: string; handledByName: string | null }

/** The sample hospital for showing Hospital OS, and the people who asked to see it. */
export function Demo() {
  const { me } = useAdminSession();
  const boss = me?.role === "SUPER_ADMIN";
  const demo = useAdmin<DemoView>(me?.role === "BILLING" ? null : "/demo-hospital");
  const requests = useAdmin<Request[]>("/demo-requests");
  const [making, setMaking] = useState(false);
  const [removing, setRemoving] = useState(false);
  const [adding, setAdding] = useState(false);
  const remove = useAdminSave(() => ({ method: "DELETE", path: "/demo-hospital" }), "Demo hospital removed", () => setRemoving(false));
  const mark = useAdminSave<{ id: number; status: string }>((r) => ({ method: "PUT", path: `/demo-requests/${r.id}`, body: { status: r.status } }), "Request updated");
  const d = demo.data;
  return (
    <>
      <PageHeader title="Demo hospital" description="A made-up hospital with sample staff, attendance, stock and approvals. It is marked as a demo on every screen, sends no email and is left out of your figures." />
      <div className="flex flex-col gap-6">
        {me?.role !== "BILLING" && <Card title={d?.tenant?.name ?? "Sample hospital"} actions={boss && d && <>{d.exists && <Button variant="ghost" onClick={() => setRemoving(true)}>Remove</Button>}<Button variant={d.exists && !d.clinical ? "secondary" : "primary"} onClick={() => setMaking(true)}>{d.exists ? "Reset demo" : "Create demo hospital"}</Button>{d.exists && !d.clinical && <Button onClick={() => setAdding(true)}>Add what is missing</Button>}</>}>
          {demo.isLoading ? <Spinner /> : !d ? <Alert tone="error">{errorMessage(demo.error)}</Alert> : !d.exists ? <Empty title="There is no demo hospital yet" /> : <>
            <p className="mb-4 text-sm">Sign in at <Link className="font-semibold text-emerald-600 hover:underline" to="/hospital/login">{location.host}/hospital/login</Link> as any of these people, with the password chosen when the demo was created. <Link className="font-semibold text-emerald-600 hover:underline" to={`/admin/tenants/${d.tenant!.id}`}>Open its page</Link></p>
            <List rows={d.accounts} empty="No accounts" keyOf={(a) => a.email} cols={[{ head: "Name", main: true, cell: (a) => a.fullName }, { head: "Role", cell: (a) => a.roles }, { head: "Email", cell: (a) => <span className="break-all">{a.email}</span> }]} />
          </>}
        </Card>}
        <Card title="Demo requests" description="From the Hospital OS page.">
          <List q={requests} rows={requests.data} empty="Nobody has asked yet" cols={[
            { head: "From", main: true, cell: (r) => <>{r.fullName}<span className="block text-xs font-normal text-slate">{r.organisation}</span></> }, { head: "Contact", cell: (r) => <>{r.email}{r.phone && <span className="block">{r.phone}</span>}</> }, { head: "Staff", cell: (r) => r.staffCount ?? "Not said" },
            { head: "Message", cell: (r) => <span className="whitespace-pre-line">{r.message ?? ""}</span> }, { head: "Asked", cell: (r) => dateTime(r.createdAt) }, { head: "Status", cell: (r) => <Badge tone={r.status === "NEW" ? "gold" : r.status === "CONTACTED" ? "navy" : "slate"}>{titleCase(r.status)}</Badge> },
          ]} actions={(r) => <Pick label="Mark as" value={r.status} onChange={(status) => mark.mutate({ id: r.id, status })} options={[["NEW", "New"], ["CONTACTED", "Contacted"], ["CLOSED", "Closed"]]} />} />
        </Card>
      </div>
      {making && <AdminForm title={d?.exists ? "Reset the demo hospital" : "Create the demo hospital"} submit={d?.exists ? "Erase and reset" : "Create"} danger={d?.exists} say="Demo hospital ready" onClose={() => setMaking(false)} fields={[{ name: "password", label: "Password for every demo account", required: true, wide: true, hint: "Share it only with people you are showing the demo to. It can't be looked up later." }]}
        intro={d?.exists ? "Everything done in the demo is erased and the sample data starts again. No real organisation is touched. It can take a few minutes; keep this page open." : "It can take a few minutes; keep this page open."} send={(b) => ({ path: "/demo-hospital", body: { ...b, inParts: true }, then: ["/demo-hospital/clinic", "/demo-hospital/clinic", "/demo-hospital/clinic"] })} />}
      {adding && <AdminForm title="Add what the demo is missing" submit="Add them" say="Added to the demo" onClose={() => setAdding(false)} fields={[{ name: "password", label: "Password for the new demo accounts", required: true, wide: true, hint: "Use the demo's present password if you want one for everybody. It can't be looked up later." }]}
        intro="First the doctors, nurses, laboratory, wards, bookings and invented patients; then payroll, assets, blood bank, kitchen and HMOs; then lateness penalties, maternity and fertility. One part is added each time, so press again while the button is still here. Everything already in the demo stays. Each can take a minute or two." send={() => ({ path: "/demo-hospital/clinic" })} />}
      <Dialog open={removing} onClose={() => setRemoving(false)} title="Remove the demo hospital" footer={<><Button variant="secondary" onClick={() => setRemoving(false)}>Keep it</Button><Button variant="danger" loading={remove.isPending} onClick={() => remove.mutate()}>Remove</Button></>}>
        <p>The sample hospital and everything in it is erased. You can create it again at any time.</p>{remove.error && <Alert tone="error">{errorMessage(remove.error)}</Alert>}
      </Dialog>
    </>
  );
}
