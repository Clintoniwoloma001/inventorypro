import clsx from "clsx";

/** The InventryPro mark: rising stock bars with a gold profit line. Drawn inline so it inherits no external requests. */
export function Mark({ className }: { className?: string }) {
  return (
    <svg viewBox="0 0 64 64" className={clsx("shrink-0", className)} aria-hidden>
      <rect width="64" height="64" rx="16" fill="#101C32" />
      <rect x="13" y="36" width="10" height="15" rx="2.5" fill="#13B981" />
      <rect x="27" y="27" width="10" height="24" rx="2.5" fill="#13B981" />
      <rect x="41" y="18" width="10" height="33" rx="2.5" fill="#13B981" />
      <path d="M12 30 L26 19 L34 24 L48 12" fill="none" stroke="#F4B942" strokeWidth="4" strokeLinecap="round" strokeLinejoin="round" />
      <circle cx="48" cy="12" r="3.5" fill="#F4B942" />
    </svg>
  );
}

export function Logo({ dark, className, tagline }: { dark?: boolean; className?: string; tagline?: boolean }) {
  return (
    <span className={clsx("inline-flex items-center gap-2.5", className)}>
      <Mark className="size-9" />
      <span className="leading-none">
        <span className={clsx("font-display text-xl font-extrabold tracking-tight", dark ? "text-white" : "text-navy")}>
          Inventry<span className="text-emerald">Pro</span>
        </span>
        {tagline && <span className={clsx("mt-1 block text-[11px] font-medium", dark ? "text-white/60" : "text-slate")}>Smarter Business. Greater Profit.</span>}
      </span>
    </span>
  );
}
