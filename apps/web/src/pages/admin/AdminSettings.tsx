import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { useEffect, useState } from "react";
import { ApiError, get, put } from "../../lib/api";
import { useAdminSession } from "../../lib/session";
import { Alert, Button, Card, Input, PageHeader, Spinner, Toggle } from "../../components/ui";
import { PaystackPanel } from "./PaystackPanel";

interface Setting {
  settingKey: string;
  settingValue: string;
  description: string;
}

const LABELS: Record<string, string> = {
  "brand.support_email": "Support email",
  "brand.support_phone": "Support phone",
  "email.sender_name": "Email sender name",
  "billing.grace_days": "Grace days after a missed renewal",
  "billing.renewal_notice_days": "Issue renewal invoice this many days before the period ends",
  "billing.reminder_days": "Send renewal reminders this many days before (comma separated)",
};

export function AdminSettings() {
  const { me } = useAdminSession();
  const superAdmin = me?.role === "SUPER_ADMIN";
  return (
    <>
      <PageHeader title="Settings" description="Payment gateway, billing rules and how InventryPro presents itself to businesses." />
      <div className="space-y-6">
        {superAdmin ? <PaystackPanel /> : <Alert tone="info">Only super administrators can view or change payment gateway keys.</Alert>}
        <GeneralSettings editable={superAdmin} />
      </div>
    </>
  );
}

function GeneralSettings({ editable }: { editable: boolean }) {
  const qc = useQueryClient();
  const q = useQuery({ queryKey: ["admin", "settings"], queryFn: () => get<Setting[]>("/api/platform/settings", "admin") });
  const [values, setValues] = useState<Record<string, string> | null>(null);
  useEffect(() => {
    if (q.data && !values) setValues(Object.fromEntries(q.data.map((s) => [s.settingKey, s.settingValue])));
  }, [q.data, values]);
  const save = useMutation({
    mutationFn: () => put("/api/platform/settings", { values }, "admin"),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["admin", "settings"] }),
  });
  if (!values) return <Card title="Platform">{q.isError ? <Alert tone="error">Could not load settings.</Alert> : <Spinner />}</Card>;
  const set = (k: string, v: string) => setValues({ ...values, [k]: v });
  return (
    <Card title="Platform and billing" description="Applies to every business on InventryPro.">
      <form
        className="space-y-5"
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate();
        }}
      >
        <Toggle
          label="Allow new businesses to sign up"
          description="When off, the public registration page is closed. You can still create businesses here."
          checked={values["registration.enabled"] === "true"}
          onChange={(v) => set("registration.enabled", String(v))}
          disabled={!editable}
        />
        <div className="grid gap-4 sm:grid-cols-2">
          {Object.keys(LABELS).map((k) => (
            <Input key={k} label={LABELS[k]} value={values[k] ?? ""} onChange={(e) => set(k, e.target.value)} disabled={!editable} />
          ))}
        </div>
        {save.error && <Alert tone="error">{(save.error as ApiError).message}</Alert>}
        {save.isSuccess && <Alert tone="success">Settings saved.</Alert>}
        {editable && (
          <div className="flex justify-end">
            <Button type="submit" loading={save.isPending}>
              Save settings
            </Button>
          </div>
        )}
      </form>
    </Card>
  );
}
