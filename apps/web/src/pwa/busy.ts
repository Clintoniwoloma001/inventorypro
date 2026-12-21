import { useEffect, useSyncExternalStore } from "react";

/**
 * Counts financial operations in progress (a payment, a sale being posted). While any is running the app never
 * reloads itself for an update, so a transaction is never cut off half way.
 */
let count = 0;
const subs = new Set<() => void>();

export function useFinancialTransaction(active: boolean) {
  useEffect(() => {
    if (!active) return;
    count++;
    subs.forEach((s) => s());
    return () => {
      count--;
      subs.forEach((s) => s());
    };
  }, [active]);
}

export function useTransactionInProgress() {
  return useSyncExternalStore(
    (cb) => {
      subs.add(cb);
      return () => subs.delete(cb);
    },
    () => count > 0,
  );
}
