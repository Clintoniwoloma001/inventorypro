import clsx from "clsx";

/** Hospital OS: the InventryPro bars, with the tallest crossed. */
export function HospitalMark({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 64 64" className={clsx("shrink-0", className)} aria-hidden>
      <rect width="64" height="64" rx="16" fill="#0b8a94" />
      <rect x="11" y="37" width="9" height="14" rx="2.5" fill="#fff" opacity=".75" />
      <rect x="44" y="37" width="9" height="14" rx="2.5" fill="#fff" opacity=".75" />
      <rect x="26.5" y="13" width="11" height="38" rx="3" fill="#fff" />
      <rect x="17" y="21" width="30" height="11" rx="3" fill="#fff" />
    </svg>
  );
}
