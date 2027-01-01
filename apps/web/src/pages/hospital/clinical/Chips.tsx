import clsx from "clsx";
import { Check } from "lucide-react";

export function Chips<T extends string | number>({ label, options, value, onChange, wrap = true }: { label: string; options: readonly (readonly [T, string])[]; value: T | T[] | null; onChange: (v: T) => void; wrap?: boolean }) {
  const on = (k: T) => (Array.isArray(value) ? value.includes(k) : value === k);
  return (
    <div role="group" aria-label={label} className={clsx("flex gap-2", wrap ? "flex-wrap" : "overflow-x-auto")}>
      {options.map(([k, l]) => (
        <button key={k} type="button" aria-pressed={on(k)} onClick={() => onChange(k)} className={clsx("inline-flex min-h-10 items-center gap-1.5 whitespace-nowrap rounded-xl px-3.5 py-2 text-sm font-semibold ring-1 ring-inset transition", on(k) ? "bg-emerald text-white ring-emerald" : "bg-white text-navy ring-line hover:bg-cloud")}>
          {on(k) && <Check className="size-4" aria-hidden />}{l}
        </button>
      ))}
    </div>
  );
}
