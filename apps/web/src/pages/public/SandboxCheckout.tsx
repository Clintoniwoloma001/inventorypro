import { useMutation, useQuery } from "@tanstack/react-query";
import { FlaskConical } from "lucide-react";
import { useNavigate, useSearchParams } from "react-router-dom";
import { ApiError, api, get } from "../../lib/api";
import { money } from "../../lib/format";
import { Alert, Button } from "../../components/ui";
import { AuthShell } from "../admin/AuthShell";

/**
 * Development-only stand-in for the Paystack payment page, used when no Paystack keys are saved. The API serves these
 * endpoints only in the dev and test profiles; in staging and production they do not exist.
 */
export function SandboxCheckout() {
  const [params] = useSearchParams();
  const reference = params.get("reference") ?? "";
  const nav = useNavigate();
  const q = useQuery({ queryKey: ["sandbox", reference], queryFn: () => get<{ amount: number; currency: string; outcome: string }>(`/api/public/sandbox-payments/${encodeURIComponent(reference)}`), retry: false });
  const decide = useMutation({
    mutationFn: (approve: boolean) => api("POST", `/api/public/sandbox-payments/${encodeURIComponent(reference)}?approve=${approve}`),
    onSuccess: () => nav(`/app/billing/return?reference=${encodeURIComponent(reference)}`),
  });
  return (
    <AuthShell title="Test payment" subtitle="Development sandbox. No money moves.">
      <Alert tone="warning" title="Not a real payment page">
        <span className="flex items-center gap-1.5"><FlaskConical className="size-4" aria-hidden /> Shown because Paystack keys have not been saved in the platform settings.</span>
      </Alert>
      {q.isError ? <div className="mt-4"><Alert tone="error">{(q.error as ApiError).message}</Alert></div> : q.data && (
        <>
          <p className="num mt-6 text-center font-display text-3xl font-extrabold text-navy">{money(q.data.amount, q.data.currency)}</p>
          <p className="mt-1 text-center text-sm text-slate">{reference}</p>
          <div className="mt-6 grid grid-cols-2 gap-3">
            <Button variant="secondary" loading={decide.isPending && decide.variables === false} onClick={() => decide.mutate(false)}>Decline</Button>
            <Button loading={decide.isPending && decide.variables === true} onClick={() => decide.mutate(true)}>Approve</Button>
          </div>
        </>
      )}
    </AuthShell>
  );
}
