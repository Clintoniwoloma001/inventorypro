import { useQuery } from "@tanstack/react-query";
import { useCan } from "../../../components/kit";
import { get } from "../../../lib/api";
import type { F } from "../kit";

/** Where money was paid from or into. Without the right to see the accounts the hospital's usual bank account is used. */
export function useAccountField(label = "Account", show?: F["show"]): F[] {
  const can = useCan();
  const q = useQuery({ queryKey: ["money-accounts"], queryFn: () => get<{ id: number; name: string }[]>("/api/accounting/money-accounts"), enabled: can("hospital.expenses.pay", "accounting.view") });
  return q.data?.length ? [{ name: "moneyAccountId", label, type: "select", options: q.data.map((a) => [a.id, a.name]), hint: "Leave it empty for the usual bank account.", show }] : [];
}
