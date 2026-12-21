import { useState } from "react";
import { useForm } from "react-hook-form";
import { zodResolver } from "@hookform/resolvers/zod";
import { z } from "zod";
import { Navigate, useLocation, useNavigate } from "react-router-dom";
import { AuthShell } from "./AuthShell";
import { Alert, Button, Input } from "../../components/ui";
import { ApiError, post } from "../../lib/api";
import { useAdminSession } from "../../lib/session";

const loginSchema = z.object({ email: z.email("Enter your email address"), password: z.string().min(1, "Enter your password") });

export function AdminLogin() {
  const { me, login } = useAdminSession();
  const nav = useNavigate();
  const location = useLocation();
  const [error, setError] = useState<string | null>(null);
  const f = useForm({ resolver: zodResolver(loginSchema), defaultValues: { email: "", password: "" } });
  if (me) return <Navigate to={(location.state as { from?: string })?.from ?? "/admin"} replace />;
  return (
    <AuthShell title="Platform administration" subtitle="For InventryPro staff only.">
      <form
        className="space-y-4"
        noValidate
        onSubmit={f.handleSubmit(async (v) => {
          setError(null);
          try {
            await login(v.email, v.password);
            nav("/admin", { replace: true });
          } catch (e) {
            setError(e instanceof ApiError ? e.message : "Could not sign in.");
          }
        })}
      >
        {error && <Alert tone="error">{error}</Alert>}
        <Input label="Email" type="email" autoComplete="username" {...f.register("email")} error={f.formState.errors.email?.message} />
        <Input label="Password" type="password" autoComplete="current-password" {...f.register("password")} error={f.formState.errors.password?.message} />
        <Button type="submit" className="w-full" loading={f.formState.isSubmitting}>
          Sign in
        </Button>
      </form>
    </AuthShell>
  );
}

const changeSchema = z
  .object({ currentPassword: z.string().min(1, "Enter your current password"), newPassword: z.string().min(12, "Use at least 12 characters"), confirm: z.string() })
  .refine((v) => v.newPassword === v.confirm, { path: ["confirm"], message: "The passwords do not match" });

export function AdminChangePassword({ forced }: { forced?: boolean }) {
  const { reload, logout } = useAdminSession();
  const [error, setError] = useState<string | null>(null);
  const f = useForm({ resolver: zodResolver(changeSchema), defaultValues: { currentPassword: "", newPassword: "", confirm: "" } });
  return (
    <AuthShell title="Choose a new password" subtitle={forced ? "Your account uses a temporary password. Replace it before continuing." : undefined}>
      <form
        className="space-y-4"
        noValidate
        onSubmit={f.handleSubmit(async (v) => {
          setError(null);
          try {
            await post("/api/platform/auth/password", { currentPassword: v.currentPassword, newPassword: v.newPassword }, "admin");
            await reload();
          } catch (e) {
            setError(e instanceof ApiError ? e.message : "Could not change the password.");
          }
        })}
      >
        {error && <Alert tone="error">{error}</Alert>}
        <Input label="Current password" type="password" autoComplete="current-password" {...f.register("currentPassword")} error={f.formState.errors.currentPassword?.message} />
        <Input label="New password" type="password" autoComplete="new-password" hint="At least 12 characters. A short sentence works well." {...f.register("newPassword")} error={f.formState.errors.newPassword?.message} />
        <Input label="Repeat new password" type="password" autoComplete="new-password" {...f.register("confirm")} error={f.formState.errors.confirm?.message} />
        <Button type="submit" className="w-full" loading={f.formState.isSubmitting}>
          Save password
        </Button>
        {forced && (
          <button type="button" onClick={logout} className="w-full text-center text-sm text-slate hover:text-navy">
            Sign out
          </button>
        )}
      </form>
    </AuthShell>
  );
}

