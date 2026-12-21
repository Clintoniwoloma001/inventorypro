import { RefreshCw } from "lucide-react";
import { useEffect, useState } from "react";
import { Button } from "../components/ui";
import { useTransactionInProgress } from "./busy";

type Updater = () => void;
let pending: Updater | null = null;
const subs = new Set<() => void>();

/** Called by the service-worker registration when a new version is waiting. */
export function announceUpdate(apply: Updater) {
  pending = apply;
  subs.forEach((s) => s());
}

export function UpdatePrompt() {
  const [apply, setApply] = useState<Updater | null>(pending);
  const busy = useTransactionInProgress();
  useEffect(() => {
    const s = () => setApply(() => pending);
    subs.add(s);
    return () => {
      subs.delete(s);
    };
  }, []);
  // Hold the notice back while a financial transaction is running.
  if (!apply || busy) return null;
  return (
    <div role="status" className="fixed inset-x-3 bottom-3 z-50 mx-auto flex max-w-md items-center gap-3 rounded-2xl bg-navy p-4 text-white shadow-2xl sm:bottom-5">
      <RefreshCw className="size-5 shrink-0 text-emerald" aria-hidden />
      <p className="flex-1 text-sm">A new version of InventryPro is ready.</p>
      <Button size="sm" onClick={apply}>
        Reload
      </Button>
      <button className="text-sm text-white/60 hover:text-white" onClick={() => setApply(null)}>
        Later
      </button>
    </div>
  );
}
