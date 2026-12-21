import { WifiOff } from "lucide-react";
import { useSyncExternalStore } from "react";

function subscribe(cb: () => void) {
  window.addEventListener("online", cb);
  window.addEventListener("offline", cb);
  return () => {
    window.removeEventListener("online", cb);
    window.removeEventListener("offline", cb);
  };
}

export function useOnline() {
  return useSyncExternalStore(subscribe, () => navigator.onLine, () => true);
}

/** Sales, payments and journals are never queued offline; this banner says so plainly. */
export function ConnectionStatus() {
  const online = useOnline();
  if (online) return null;
  return (
    <div role="alert" className="sticky top-0 z-40 flex items-center justify-center gap-2 bg-gold px-4 py-2 text-center text-sm font-medium text-navy">
      <WifiOff className="size-4 shrink-0" aria-hidden />
      You are offline. Nothing can be saved until the connection returns; no sale or payment is recorded while offline.
    </div>
  );
}
