import { money } from "./format";

/** What goods sold for against their cost and selling price. Mirrors the server's PricingReport. */
export interface PriceFigures {
  netSales: number; cost: number; profit: number; loss: number; lossCost: number; lossLines: number; lines: number;
  belowList: number; belowListLines: number; aboveList: number; aboveListLines: number;
  noCostLines: number; noCostSales: number; noListLines: number; lateCost: number;
}
export interface PricedProduct extends PriceFigures {
  id: number; name: string; sku: string; unitCode: string; category: string | null; sellingPrice: number; purchasePrice: number;
  quantity: number; averagePrice: number; lowestPrice: number; highestPrice: number; averageCost: number | null;
}
export interface Pricing {
  totals: PriceFigures;
  products: PricedProduct[];
  categories: (PriceFigures & { name: string })[];
  staff: (PriceFigures & { userId: number | null; fullName: string })[];
  losses: { saleId: number; invoiceNo: string; saleDate: string; name: string; quantity: number; unitCode: string; net: number; cost: number; loss: number; costAddedLater: boolean; soldBy: string | null }[];
}
export interface Insight { tone: "bad" | "warn" | "good" | "info"; text: string }

const n = (v: unknown) => Number(v ?? 0);
/** Counts lines on receipts, not pieces: four breakers in one sale is once. */
export const times = (c: number) => (c === 1 ? "once" : `${c.toLocaleString()} times`);
export const percent = (part: number, whole: number) => (whole ? `${((part / whole) * 100).toFixed(1)}%` : "—");
const biggest = <T,>(rows: T[], by: (r: T) => number) => rows.reduce<T | null>((m, r) => (by(r) > 0 && (!m || by(r) > by(m)) ? r : m), null);

/** The points worth acting on, most serious first. Says nothing it has no figures for. */
export function priceInsights(p: Pricing): Insight[] {
  const out: Insight[] = [];
  const t = p.totals;
  if (n(t.lossLines) > 0) {
    out.push({ tone: "bad", text: `Goods were sold below cost ${times(n(t.lossLines))}, losing ${money(t.loss)}: ${percent(n(t.loss), n(t.lossCost))} of what those goods cost.` });
    const worst = biggest(p.products, (x) => n(x.loss));
    if (worst) out.push({ tone: "bad", text: `${worst.name} lost the most, ${money(worst.loss)}. It sold for ${money(worst.averagePrice)} on average and cost ${money(worst.averageCost)}.` });
  }
  const under = p.products.filter((x) => n(x.sellingPrice) > 0 && n(x.purchasePrice) > 0 && n(x.sellingPrice) <= n(x.purchasePrice));
  if (under.length) out.push({ tone: "bad", text: `The selling price is not above the cost price for ${under.slice(0, 3).map((x) => x.name).join(", ")}${under.length > 3 ? ` and ${under.length - 3} more` : ""}. Raise it, or every sale at that price earns nothing.` });
  if (n(t.belowList) > 0) {
    const who = p.staff.length > 1 ? biggest(p.staff, (x) => n(x.belowList)) : null;
    out.push({ tone: "warn", text: `Goods were sold below the selling price ${times(n(t.belowListLines))}, for ${money(t.belowList)} less in all.${who ? ` ${who.fullName} gave the most off, ${money(who.belowList)}.` : ""}` });
  }
  if (n(t.aboveList) > 0) {
    const up = biggest(p.products, (x) => n(x.aboveList) - n(x.belowList));
    out.push({ tone: "good", text: `Goods were sold above the selling price ${times(n(t.aboveListLines))}, bringing in ${money(t.aboveList)} more.${up ? ` Customers paid most over the price for ${up.name}, so it may be priced too low.` : ""}` });
  }
  const best = biggest(p.products, (x) => n(x.profit));
  if (best) out.push({ tone: "good", text: `${best.name} earned the most profit: ${money(best.profit)}, a margin of ${percent(n(best.profit), n(best.netSales))}.` });
  if (n(t.noCostLines) > 0) out.push({ tone: "info", text: `${money(t.noCostSales)} of goods sold with no cost known, so the profit or loss on them cannot be shown. Add a cost price to the product and these sales are included.` });
  return out;
}
