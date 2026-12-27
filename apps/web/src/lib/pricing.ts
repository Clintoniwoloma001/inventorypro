import type { TaxCode } from "./types";

/**
 * Mirrors the server's sale arithmetic so the total on screen is the total that will be posted: each line is rounded
 * to kobo, tax is worked out per line, and document totals are sums of rounded lines. The server remains the authority.
 */

/** The part of a sale line that decides its price. A listed price of 0 means none has been set yet. */
export interface PricedLine {
  name: string;
  listPrice: number;
  wholesalePrice: number | null;
  price: string;
  /** Sold at a price typed by the seller, not the listed one. */
  own?: boolean;
  /** Nothing on record says what it cost, so the seller may say. */
  needsCost?: boolean;
  cost?: string;
}

export const basePrice = (l: Pick<PricedLine, "listPrice" | "wholesalePrice">, wholesale: boolean) => (wholesale && l.wholesalePrice ? l.wholesalePrice : l.listPrice);

export const soldAtOwnPrice = (l: PricedLine, wholesale: boolean) => {
  const base = basePrice(l, wholesale);
  return base === 0 || !!l.own || Number(l.price) !== base;
};

/** Why a line cannot be sold at the price typed, if it cannot. */
export function priceProblem(l: PricedLine, wholesale: boolean) {
  if (l.price.trim() === "" || (basePrice(l, wholesale) === 0 && !(Number(l.price) > 0))) return `Enter the price you sold ${l.name} for.`;
  return null;
}

/** What the server is told about the price; nothing when it sold at the listed price. */
export const priceSent = (l: PricedLine, wholesale: boolean) => ({
  unitPrice: soldAtOwnPrice(l, wholesale) ? Number(l.price) : undefined,
  unitCost: basePrice(l, wholesale) === 0 && l.needsCost && Number(l.cost) > 0 ? Number(l.cost) : undefined,
});

/** Moves a line to the wholesale or retail price when the customer changes, unless someone typed a price. */
export function reprice<T extends PricedLine>(l: T, wholesale: boolean): T {
  if (l.own) return l;
  const was = basePrice(l, !wholesale), base = basePrice(l, wholesale);
  return was === base || Number(l.price) !== was ? l : { ...l, price: base > 0 ? String(base) : "" };
}

const toKobo = (naira: number) => Math.round(Number(naira) * 100);
const round = (v: number) => Math.round(v + 1e-9);

export interface LineAmounts {
  amount: number; // quantity × price, before discount
  discount: number;
  net: number;
  tax: number;
  gross: number;
}

export function lineAmounts(quantity: number, unitPrice: number, discount: number, ratePercent: number, inclusive: boolean): LineAmounts {
  const amountK = round(toKobo(unitPrice) * (Number(quantity) || 0));
  const discountK = Math.min(toKobo(discount || 0), amountK);
  const baseK = amountK - discountK;
  let netK: number;
  let taxK: number;
  if (inclusive) {
    netK = round((baseK * 100) / (100 + ratePercent));
    taxK = baseK - netK;
  } else {
    netK = baseK;
    taxK = round((baseK * ratePercent) / 100);
  }
  return { amount: amountK / 100, discount: discountK / 100, net: netK / 100, tax: taxK / 100, gross: (netK + taxK) / 100 };
}

export function sumLines(lines: LineAmounts[]) {
  const k = (f: (l: LineAmounts) => number) => lines.reduce((s, l) => s + toKobo(f(l)), 0) / 100;
  return { subtotal: k((l) => l.amount), discount: k((l) => l.discount), net: k((l) => l.net), tax: k((l) => l.tax), total: k((l) => l.gross) };
}

/** The VAT rate a product sells at: its own code, else the business default; nothing when the business is not VAT-registered. */
export function outputRate(taxCodeId: number | null | undefined, codes: TaxCode[] | undefined, vatRegistered: boolean) {
  if (!vatRegistered || !codes) return 0;
  const code = taxCodeId ? codes.find((c) => c.id === taxCodeId) : codes.find((c) => c.kind === "VAT" && c.defaultCode);
  return code && code.treatment === "STANDARD" ? Number(code.rate) : 0;
}

export function inputRate(taxCodeId: number | null | undefined, codes: TaxCode[] | undefined) {
  const code = taxCodeId ? codes?.find((c) => c.id === taxCodeId) : undefined;
  return code && code.treatment === "STANDARD" ? Number(code.rate) : 0;
}

export const kobo = toKobo;
