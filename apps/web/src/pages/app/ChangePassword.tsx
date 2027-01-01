import clsx from "clsx";
import { KeyRound } from "lucide-react";
import { useState } from "react";
import { useToast } from "../../components/kit";
import { Alert, Button, Dialog, Input } from "../../components/ui";
import { errorMessage, post } from "../../lib/api";
import { useUserSession } from "../../lib/session";
import { AuthShell } from "../admin/AuthShell";

function PasswordForm({ onDone }: { onDone: () => unknown }) {
  const [v, setV] = useState({ now: "", next: "", again: "" });
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const set = (k: keyof typeof v) => (e: { target: { value: string } }) => setV({ ...v, [k]: e.target.value });
  return (
    <form className="space-y-4" noValidate onSubmit={async (e) => {
      e.preventDefault();
      setError(null);
      if (v.next !== v.again) return setError("The two new passwords are not the same.");
      setBusy(true);
      try {
        await post("/api/auth/password/change", { currentPassword: v.now, newPassword: v.next });
        await onDone();
      } catch (x) {
        setError(errorMessage(x));
      } finally {
        setBusy(false);
      }
    }}>
      {error && <Alert tone="error">{error}</Alert>}
      <Input label="Current password" type="password" autoComplete="current-password" value={v.now} onChange={set("now")} />
      <Input label="New password" type="password" autoComplete="new-password" hint="At least 10 characters. A short sentence works well." value={v.next} onChange={set("next")} />
      <Input label="Repeat new password" type="password" autoComplete="new-password" value={v.again} onChange={set("again")} />
      <Button type="submit" className="w-full" loading={busy} disabled={!v.now || !v.next || !v.again}>Save password</Button>
    </form>
  );
}

/** Nobody works under a password somebody else chose for them. */
export function ForcedPassword() {
  const { reload, logout } = useUserSession();
  return (
    <AuthShell title="Choose your own password" subtitle="You signed in with a temporary password. Replace it to continue.">
      <PasswordForm onDone={reload} />
      <button type="button" onClick={logout} className="mt-4 w-full text-center text-sm text-slate hover:text-navy">Sign out</button>
    </AuthShell>
  );
}

export function ChangePasswordButton({ className }: { className?: string }) {
  const [open, setOpen] = useState(false);
  const toast = useToast();
  return (
    <>
      <button type="button" onClick={() => setOpen(true)} className={clsx("flex items-center gap-3 rounded-xl px-3 py-2 text-sm", className)}><KeyRound className="size-4" aria-hidden />Change my password</button>
      <Dialog open={open} onClose={() => setOpen(false)} title="Change my password">{open && <PasswordForm onDone={() => { setOpen(false); toast({ tone: "success", title: "Password changed" }); }} />}</Dialog>
    </>
  );
}
