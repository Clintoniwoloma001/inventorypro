import { ShieldAlert } from "lucide-react";
import { useState } from "react";
import { Link, useParams } from "react-router-dom";
import { Alert, Button, Card, Input } from "../../../components/ui";
import { errorMessage, type ApiError } from "../../../lib/api";
import { useSave } from "../kit";

/** A chart outside somebody's care opens only in an emergency, for eight hours, with a reason that is reviewed. */
export function EmergencyAccess({ error, patientId }: { error: ApiError; patientId?: number }) {
  const { id } = useParams();
  const pid = patientId ?? Number((error.details as { patientId?: number } | undefined)?.patientId ?? id);
  const [why, setWhy] = useState("");
  const open = useSave<void>(() => ({ path: `/clinical/patients/${pid}/emergency-access`, body: { reason: why } }), { say: "Chart opened", quiet: true });
  if (error.code !== "CHART_RESTRICTED") return <Alert tone="error">{errorMessage(error)}</Alert>;
  return (
    <div className="mx-auto max-w-xl py-8">
      <Card>
        <ShieldAlert className="mb-3 size-8 text-danger" aria-hidden />
        <h1 className="text-xl font-extrabold">This patient is not in your care</h1>
        <p className="mt-2 text-sm text-slate">{error.message}</p>
        <div className="mt-5 flex flex-col gap-4">
          <Input label="What is the emergency?" value={why} hint="At least 10 characters. Your name and this reason are sent to the person who reviews access." onChange={(e) => setWhy(e.target.value)} />
          {open.error && <Alert tone="error">{errorMessage(open.error)}</Alert>}
          <div className="flex gap-2"><Link to="/hospital/clinical/queue"><Button variant="secondary">Go back</Button></Link><Button variant="danger" disabled={why.trim().length < 10} loading={open.isPending} onClick={() => open.mutate()}>Open the chart</Button></div>
        </div>
      </Card>
    </div>
  );
}
