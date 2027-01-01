export type Field = "shopQuantity" | "shopLevel" | "warehouseQuantity" | "warehouseLevel";

export interface SheetRow {
  productId: number; sku: string; name: string; categoryName: string | null; unitCode: string; allowsFraction: boolean; tracked: boolean;
  shopQuantity: number; shopLevel: number; warehouseQuantity?: number; warehouseLevel?: number;
}
export type SheetEdits = Record<number, Partial<Record<Field, string>>>;
export type SheetLine = { productId: number; shopBefore?: number; warehouseBefore?: number } & Partial<Record<Field, number>>;

export const currentValue = (r: SheetRow, f: Field) => Number(r[f] ?? 0);

/** Only what differs from the sheet is sent. An emptied quantity means "leave it"; an emptied level means "no alert". */
export function changedLines(rows: SheetRow[], edits: SheetEdits): SheetLine[] {
  return rows.flatMap((r) => {
    const e = edits[r.productId];
    if (!e) return [];
    const line: SheetLine = { productId: r.productId };
    for (const f of Object.keys(e) as Field[]) {
      const typed = e[f]!.trim();
      if (typed === "" && f.endsWith("Quantity")) continue;
      const v = Number(typed || 0);
      if (!Number.isFinite(v) || v < 0 || v === currentValue(r, f)) continue;
      line[f] = v;
      if (f === "shopQuantity") line.shopBefore = currentValue(r, f);
      if (f === "warehouseQuantity") line.warehouseBefore = currentValue(r, f);
    }
    return Object.keys(line).length > 1 ? [line] : [];
  });
}
