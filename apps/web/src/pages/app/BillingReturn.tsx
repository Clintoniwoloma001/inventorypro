import { useQuery } from "@tanstack/react-query";
import { CheckCircle2, Clock, XCircle } from "lucide-react";
import { Link, useSearchParams } from "react-router-dom";
import { ApiError, post } from "../../lib/api";
import { money } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import { Button, Card, Spinner } from "../../components/ui";

/**
 * Where Paystack sends the customer back. Arriving here proves nothing: the page asks the API, which asks Paystack
 * directly, and only a payment Paystack confirms as successful for the right amount activates the plan.
 */
export function BillingReturn() {
  const [params] = useSearchParams();
  const reference = params.get("reference") ?? params.get("trxref");
  const { reload } = useUserSession();
  const q = useQuery({
    queryKey: ["confirm", reference],
    enabled: !!reference,
    retry: false,
    queryFn: async () => {
      const r = await post<{ status: string; amount: number; currency: string; failureReason?: string }>(`/api/billing/payments/${encodeURIComponent(reference!)}/confirm`);
      if (r.status === "SUCCESS") await reload();
      return r;
    },
    refetchInterval: (query) => (query.state.data?.status === "INITIATED" ? 4000 : false),
  });
  const r = q.data;
  return (
    <div className="mx-auto max-w-lg">
      <Card>
        {!reference ? <p className="text-slate">No payment reference was given.</p>
          : q.isLoading ? <Spinner label="Confirming your payment with Paystack" />
          : q.isError ? <Result icon={<XCircle className="size-12 text-danger" />} title="We could not confirm this payment" text={(q.error as ApiError).message} />
          : r?.status === "SUCCESS" ? <Result icon={<CheckCircle2 className="size-12 text-emerald" />} title="Payment received" text={`${money(r.amount, r.currency)} was paid and your subscription is active.`} />
          : r?.status === "INITIATED" ? <Result icon={<Clock className="size-12 text-gold" />} title="Waiting for Paystack" text="The payment has not been confirmed yet. This page checks again every few seconds." />
          : <Result icon={<XCircle className="size-12 text-danger" />} title="The payment did not go through" text={r?.failureReason ?? "No money was taken for this attempt. You can try again."} />}
        <Link to="/app/billing"><Button variant="secondary" className="mt-6 w-full">Back to subscription</Button></Link>
      </Card>
    </div>
  );
}

function Result({ icon, title, text }: { icon: React.ReactNode; title: string; text: string }) {
  return <div className="flex flex-col items-center py-6 text-center">{icon}<h1 className="mt-4 text-2xl font-extrabold">{title}</h1><p className="mt-2 text-slate">{text}</p></div>;
}
