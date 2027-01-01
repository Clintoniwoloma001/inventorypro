import { readDate } from "./PatientImport";

export const ITEM_FIELDS: [string, string, string[]][] = [
  ["name", "Name", ["name", "item", "itemname", "drug", "drugname", "medicine", "product", "productname", "inventory", "description"]], ["category", "Category", ["category", "class", "inventoryclass", "type", "group"]], ["unit", "Unit", ["unit", "uom", "unitofmeasure", "pack"]],
  ["quantity", "Quantity in stock", ["quantity", "qty", "stock", "instock", "balance", "onhand", "quantityinstock"]], ["expiryDate", "Expiry date", ["expiry", "expirydate", "expires", "expdate", "exp"]], ["batchNo", "Batch number", ["batch", "batchno", "batchnumber", "lot", "lotno"]],
  ["cost", "Cost price", ["cost", "costprice", "unitcost", "purchasecost", "purchaseprice"]], ["price", "Selling price", ["price", "sellingprice", "saleprice", "unitprice"]],
];

export interface OldItem { name: string; category: string | null; unit: string | null; quantity: number | null; expiryDate: string | null; batchNo: string | null; cost: number | null; price: number | null; note: string | null }

export function guessItems(head: string[]) {
  const used = new Set<string>();
  return head.map((h) => { const k = h.toLowerCase().replace(/[^a-z]/g, ""), f = ITEM_FIELDS.find(([key, , names]) => !used.has(key) && names.includes(k)); if (f) used.add(f[0]); return f?.[0] ?? ""; });
}

/** What cannot be read for certain is left empty and said, never guessed. A stock below zero is a mistake in the old system, not stock. */
export function toItems(rows: string[][], map: string[]) {
  const items: OldItem[] = [], notes: string[] = [];
  for (const row of rows.slice(1)) {
    const v: Record<string, string> = {}, rest: string[] = [];
    rows[0].forEach((h, i) => { const c = (row[i] ?? "").trim(); if (!c) return; if (map[i]) v[map[i]] = v[map[i]] ? `${v[map[i]]} ${c}` : c; else rest.push(`${h || `Column ${i + 1}`}: ${c}`); });
    if (!v.name) continue;
    const number = (k: string, what: string) => {
      if (!v[k]) return null;
      const n = Number(v[k].replace(/[₦,\s]/g, ""));
      if (Number.isFinite(n) && n >= 0) return n;
      notes.push(`${v.name}: the ${what} "${v[k]}" was left out.`);
      return null;
    };
    const expiryDate = v.expiryDate ? readDate(v.expiryDate) : null;
    if (v.expiryDate && !expiryDate) notes.push(`${v.name}: the expiry date "${v.expiryDate}" could not be read.`);
    items.push({ name: v.name, category: v.category ?? null, unit: v.unit ?? null, quantity: number("quantity", "quantity"), expiryDate, batchNo: v.batchNo ?? null, cost: number("cost", "cost"), price: number("price", "price"), note: rest.join(", ").slice(0, 300) || null });
  }
  return { items, notes };
}

/** "P-00012__Blood test.pdf", or with the old system's own reference and date: "P-00012__ref__2026-05-01__Blood test.pdf". */
export function fileParts(name: string) {
  const p = name.replace(/\.[a-z]{3,4}$/i, "").split("__").map((x) => x.trim());
  if (p.length < 2 || !p[0] || !p[p.length - 1]) return null;
  const on = p.length > 3 && /^\d{4}-\d\d-\d\d$/.test(p[2]) ? p[2] : null;
  return { patientRef: p[0], ref: (p.length > 2 ? p[1] : p.join("__")).slice(0, 120), on, title: p.slice(on ? 3 : p.length > 2 ? 2 : 1).join(" ").slice(0, 160) };
}
