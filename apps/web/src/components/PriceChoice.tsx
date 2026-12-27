import clsx from "clsx";
import { money } from "../lib/format";
import { basePrice, soldAtOwnPrice, type PricedLine } from "../lib/pricing";
import { NumInput } from "./kit";

/** What one line sells for: the listed price, or the price agreed with the customer. Products with no price always ask. */
export function PriceChoice({ line, wholesale, canBargain, floor, onChange }: {
  line: PricedLine; wholesale: boolean; canBargain: boolean; floor?: number | null; onChange: (patch: Partial<PricedLine>) => void;
}) {
  const base = basePrice(line, wholesale);
  const own = soldAtOwnPrice(line, wholesale);
  const tooLow = floor != null && line.price !== "" && Number(line.price) < floor;
  const asksCost = base === 0 && line.needsCost;
  return (
    <div className="flex flex-wrap items-start gap-x-3 gap-y-2">
      <div className="w-48">
        {base > 0 && canBargain ? (
          <div role="group" aria-label={`How ${line.name} is priced`} className="mb-1 grid grid-cols-2 rounded-lg bg-cloud p-0.5 text-xs font-semibold ring-1 ring-line">
            {([[false, "Selling price"], [true, "Other price"]] as const).map(([v, label]) => (
              <button key={label} type="button" aria-pressed={own === v} onClick={() => { if (own !== v) onChange({ own: v, price: String(base) }); }}
                className={clsx("rounded-md px-1 py-1.5", own === v ? "bg-navy text-white" : "text-slate hover:text-navy")}>{label}</button>
            ))}
          </div>
        ) : <p className="mb-1 text-left text-xs font-medium text-slate">{base > 0 ? "Selling price" : "Price sold (none set yet)"}</p>}
        {own ? <NumInput label={`Price ${line.name} was sold for`} value={line.price} onChange={(price) => onChange({ own: true, price })} className="w-full" placeholder="Enter price" autoFocus={base > 0 && !!line.own} />
          : <p className="num px-2.5 py-1.5 text-right font-semibold text-navy">{money(base)}</p>}
        {own && base > 0 && <p className="mt-0.5 text-right text-xs text-slate">Selling price <span className="num">{money(base)}</span></p>}
        {floor != null && own && <p className={clsx("mt-0.5 text-right text-xs", tooLow ? "font-semibold text-danger" : "text-slate")}>Lowest <span className="num">{money(floor)}</span></p>}
      </div>
      {asksCost && (
        <div className="w-32">
          <p className="mb-1 text-left text-xs font-medium text-slate">Cost (optional)</p>
          <NumInput label={`Cost price of ${line.name} (optional)`} value={line.cost ?? ""} onChange={(cost) => onChange({ cost })} className="w-full" placeholder="Each" />
        </div>
      )}
    </div>
  );
}
