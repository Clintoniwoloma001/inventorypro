import type { TaxCode } from "./types";

/**
 * Mirrors the server's sale arithmetic so the total on screen is the total that will be posted: each line is rounded
 * to kobo, tax is worked out per line, and document totals are sums of rounded lines. The server remains the authority.
 */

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
