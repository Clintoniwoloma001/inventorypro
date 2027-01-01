import { describe, expect, it } from "vitest";
import { type SheetRow, changedLines } from "./stockSheet";

const row: SheetRow = { productId: 1, sku: "A", name: "Cable", categoryName: null, unitCode: "PCS", allowsFraction: false, tracked: false, shopQuantity: 10, shopLevel: 5, warehouseQuantity: 0, warehouseLevel: 0 };

describe("stock sheet", () => {
  it("sends only what changed, with the quantity the person saw", () => {
    expect(changedLines([row], { 1: { shopQuantity: "12", shopLevel: "5", warehouseQuantity: "200", warehouseLevel: "50" } }))
      .toEqual([{ productId: 1, shopQuantity: 12, shopBefore: 10, warehouseQuantity: 200, warehouseBefore: 0, warehouseLevel: 50 }]);
  });
  it("keeps a quantity that was emptied but clears a level", () => {
    expect(changedLines([row], { 1: { shopQuantity: "" } })).toEqual([]);
    expect(changedLines([row], { 1: { shopLevel: "" } })).toEqual([{ productId: 1, shopLevel: 0 }]);
    expect(changedLines([row], { 1: { shopQuantity: "0" } })).toEqual([{ productId: 1, shopQuantity: 0, shopBefore: 10 }]);
  });
  it("ignores negative figures and products that were not touched", () => {
    expect(changedLines([row, { ...row, productId: 2 }], { 1: { shopQuantity: "-3" } })).toEqual([]);
  });
});
