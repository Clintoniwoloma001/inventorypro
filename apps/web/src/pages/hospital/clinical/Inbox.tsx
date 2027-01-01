import { Link } from "react-router-dom";
import { Badge, Button, Card, PageHeader } from "../../../components/ui";
import { List, useH, useHospitalTime, useSave } from "../kit";

interface Unread { id: number; orderNo: string; kind: string; title: string; completedAt: string; patientId: number; patientNo: string; patientName: string; abnormal: boolean }
/** Results the doctor asked for and has not read. */
export function ResultsInbox() {
  const { stamp } = useHospitalTime();
  const q = useH<Unread[]>("/clinical/results/unread", { every: 60_000 });
  const read = useSave<number, unknown>((id) => ({ path: `/clinical/orders/${id}/reviewed` }), { say: "Marked as read" });
  return (
    <>
      <PageHeader title="Results to read" />
      <Card><List q={q} rows={q.data} empty="You have read every result" cols={[{ head: "Result", main: true, cell: (r) => <>{r.title} {r.abnormal && <Badge tone="red">Abnormal</Badge>}</> }, { head: "Patient", cell: (r) => <>{r.patientName}<span className="num block text-xs text-slate">{r.patientNo}</span></> }, { head: "Ready", cell: (r) => stamp(r.completedAt) }]} actions={(r) => <><Link to={`/hospital/clinical/patients/${r.patientId}`}><Button size="sm">Open</Button></Link><Button size="sm" variant="secondary" loading={read.isPending && read.variables === r.id} onClick={() => read.mutate(r.id)}>Mark as read</Button></>} /></Card>
    </>
  );
}
