import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { Plus } from "lucide-react";
import { useState } from "react";
import { ApiError, api, get } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { useAdminSession } from "../../lib/session";
import { Alert, Badge, Button, Card, Dialog, Input, PageHeader, Select, Spinner, statusTone } from "../../components/ui";

interface Admin {
  id: number;
  email: string;
  fullName: string;
  role: string;
  status: string;
  mustChangePassword: boolean;
  lastLoginAt?: string;
}

const ROLES: Record<string, string> = {
  SUPER_ADMIN: "Super admin: everything, including payment keys and staff",
  BILLING: "Billing: businesses, plans and payments",
  SUPPORT: "Support: view businesses and help customers",
};

export function Admins() {
  const { me } = useAdminSession();
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["admin", "admins"], queryFn: () => get<Admin[]>("/api/platform/admins", "admin") });
  const [open, setOpen] = useState(false);
  const toggle = useMutation({
    mutationFn: (a: Admin) => api("PUT", `/api/platform/admins/${a.id}/status`, { realm: "admin", body: { status: a.status === "ACTIVE" ? "DISABLED" : "ACTIVE" } }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["admin", "admins"] }),
  });
  return (
    <>
      <PageHeader title="Staff" description="People who can sign in to this administration portal." actions={<Button onClick={() => setOpen(true)}><Plus className="size-4" aria-hidden /> Add staff</Button>} />
      <Card>
        {q.isLoading ? <Spinner /> : (
          <ul className="divide-y divide-line">
            {q.data?.map((a) => (
              <li key={a.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
                <div>
                  <p className="font-semibold text-navy">{a.fullName} {a.id === me?.id && <span className="text-sm font-normal text-slate">(you)</span>}</p>
                  <p className="text-sm text-slate">{a.email} · last sign-in {dateTime(a.lastLoginAt)}</p>
                </div>
                <div className="flex items-center gap-2">
                  <Badge tone="navy">{titleCase(a.role)}</Badge>
                  <Badge tone={statusTone(a.status)}>{a.status.toLowerCase()}</Badge>
                  {a.mustChangePassword && <Badge tone="gold">temporary password</Badge>}
                  {a.id !== me?.id && <Button size="sm" variant="secondary" loading={toggle.isPending && toggle.variables?.id === a.id} onClick={() => toggle.mutate(a)}>{a.status === "ACTIVE" ? "Disable" : "Enable"}</Button>}
                </div>
              </li>
            ))}
          </ul>
        )}
        {toggle.error && <div className="mt-3"><Alert tone="error">{(toggle.error as ApiError).message}</Alert></div>}
      </Card>
      {open && <AddAdmin onClose={() => setOpen(false)} />}
    </>
  );
}

function AddAdmin({ onClose }: { onClose: () => void }) {
  const qc = useQueryClient();
  const [f, setF] = useState({ fullName: "", email: "", role: "SUPPORT", temporaryPassword: "" });
  const m = useMutation({
    mutationFn: () => api("POST", "/api/platform/admins", { realm: "admin", body: f }),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ["admin", "admins"] });
      onClose();
    },
  });
  const fe = (m.error as ApiError | null)?.fields ?? {};
  return (
    <Dialog open onClose={onClose} title="Add staff member"
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button loading={m.isPending} onClick={() => m.mutate()}>Add</Button></>}>
      <div className="space-y-4">
        <Input label="Full name" value={f.fullName} onChange={(e) => setF({ ...f, fullName: e.target.value })} error={fe.fullName} />
        <Input label="Email" type="email" value={f.email} onChange={(e) => setF({ ...f, email: e.target.value })} error={fe.email} />
        <Select label="Role" value={f.role} onChange={(e) => setF({ ...f, role: e.target.value })}>
          {Object.entries(ROLES).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
        </Select>
        <Input label="Temporary password" type="password" autoComplete="new-password" value={f.temporaryPassword} onChange={(e) => setF({ ...f, temporaryPassword: e.target.value })}
          error={fe.temporaryPassword} hint="At least 12 characters. Give it to them privately; they must change it at first sign-in." />
        {m.error && <Alert tone="error">{(m.error as ApiError).message}</Alert>}
      </div>
    </Dialog>
  );
}
