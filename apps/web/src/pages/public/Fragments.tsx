import { Check, MapPin } from "lucide-react";
import { useState } from "react";
import { money } from "../../lib/format";

/** A phone walking into a hospital's attendance area. Drawn, not photographed, and labelled as an example. */
export function FenceScene({ className }: { className?: string }) {
  return (
    <figure className={className}>
      <svg viewBox="0 0 520 420" className="h-auto w-full" role="img" aria-label="Example: a member of staff walks into the hospital's attendance area, and clock-in becomes possible">
        <rect width="520" height="420" rx="24" fill="#dfeaee" />
        <g stroke="#fff" strokeLinecap="round"><path d="M-10 330 C140 300 300 372 540 318" strokeWidth="30" fill="none" /><path d="M92 -10 C120 130 74 250 104 430" strokeWidth="22" fill="none" /><path d="M432 -10 L404 430" strokeWidth="16" /></g>
        <g fill="#cddbe1"><rect x="138" y="40" width="70" height="46" rx="4" /><rect x="448" y="60" width="60" height="70" rx="4" /><rect x="20" y="70" width="46" height="90" rx="4" /><rect x="440" y="190" width="70" height="60" rx="4" /><rect x="16" y="210" width="50" height="60" rx="4" /></g>
        <circle cx="268" cy="196" r="118" fill="#0b8a94" fillOpacity=".16" stroke="#0b8a94" strokeWidth="3" strokeDasharray="8 7" />
        <g fill="#0b2545"><path d="M206 150h52v-26h44v26h30v92H206z" /></g><g fill="#fff"><rect x="274" y="132" width="12" height="32" rx="2" /><rect x="264" y="142" width="32" height="12" rx="2" /></g>
        <g fill="#7fa3b5"><rect x="218" y="168" width="14" height="14" /><rect x="242" y="168" width="14" height="14" /><rect x="308" y="180" width="14" height="14" /><rect x="218" y="196" width="14" height="14" /><rect x="242" y="196" width="14" height="14" /></g>
        <g className="fence-walker"><circle r="20" fill="#1d4ed8" fillOpacity=".2" /><circle r="9" fill="#1d4ed8" stroke="#fff" strokeWidth="3" /></g>
        <g className="fence-in"><rect x="150" y="350" width="236" height="46" rx="23" fill="#0b2545" /><text x="268" y="379" textAnchor="middle" fill="#fff" fontSize="16" fontWeight="700">Inside the area, clock in</text></g>
        <g className="fence-out"><rect x="150" y="350" width="236" height="46" rx="23" fill="#fff" /><text x="268" y="379" textAnchor="middle" fill="#14263d" fontSize="16" fontWeight="600">Too far away to clock in</text></g>
      </svg>
      <figcaption className="mt-2 flex items-center gap-1.5 text-xs opacity-75"><MapPin className="size-3.5" aria-hidden />Example</figcaption>
    </figure>
  );
}

const STAGES = [["Head of department", 0], ["Procurement review", 0], ["Hospital administrator", 100_000], ["Hospital owner", 500_000]] as const;
const STEPS = [25_000, 60_000, 100_000, 100_001, 250_000, 500_000, 500_001, 1_200_000];

/** What the approval builder does, small enough to play with. The stages and limits are an example, not anybody's settings. */
export function ApprovalExample() {
  const [i, setI] = useState(4);
  const amount = STEPS[i];
  return (
    <div className="rounded-2xl border border-line bg-white p-6">
      <label htmlFor="example-amount" className="text-sm font-semibold text-slate">A purchase of</label>
      <p className="num font-display text-3xl font-extrabold text-navy" aria-live="polite">{money(amount)}</p>
      <input id="example-amount" type="range" min={0} max={STEPS.length - 1} value={i} onChange={(e) => setI(Number(e.target.value))} aria-valuetext={money(amount)} className="mt-3 w-full accent-[var(--color-emerald)]" />
      <ol className="mt-5 flex flex-col gap-3">
        {STAGES.map(([name, above]) => {
          const on = amount > above;
          return <li key={name} className={on ? "flex items-center gap-3" : "flex items-center gap-3 opacity-50"}><span className={on ? "flex size-7 items-center justify-center rounded-full bg-emerald text-white" : "size-7 rounded-full border-2 border-dashed border-slate"}>{on && <Check className="size-4" aria-hidden />}</span><span className="text-sm"><b className="text-navy">{name}</b><span className="block text-xs text-slate">{on ? "Must approve" : "Not needed"}{above > 0 && `, only above ${money(above)}`}</span></span></li>;
        })}
      </ol>
      <p className="mt-5 text-xs text-slate">Example. Each hospital sets its own stages, people and amounts.</p>
    </div>
  );
}
