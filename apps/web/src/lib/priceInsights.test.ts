import { describe, expect, it } from "vitest";
import { priceInsights, type PricedProduct, type PriceFigures, type Pricing } from "./priceInsights";

const none: PriceFigures = { netSales: 0, cost: 0, profit: 0, loss: 0, lossCost: 0, lossLines: 0, lines: 0, belowList: 0, belowListLines: 0, aboveList: 0, aboveListLines: 0, noCostLines: 0, noCostSales: 0, noListLines: 0, lateCost: 0 };
const product = (p: Partial<PricedProduct>): PricedProduct => ({ ...none, id: 1, name: "Breaker", sku: "B", unitCode: "PCS", category: null, sellingPrice: 0, purchasePrice: 0, quantity: 1, averagePrice: 0, lowestPrice: 0, highestPrice: 0, averageCost: null, ...p });
const report = (totals: Partial<PriceFigures>, products: PricedProduct[] = [], staff: Pricing["staff"] = []): Pricing => ({ totals: { ...none, ...totals }, products, categories: [], staff, losses: [] });
const said = (p: Pricing) => priceInsights(p).map((i) => i.text).join("\n");

describe("priceInsights", () => {
  it("says nothing about loss when costs are unknown, and asks for them", () => {
    const list = priceInsights(report({ lines: 2, noCostLines: 2, noCostSales: 9000 }, [product({ noCostLines: 2, noCostSales: 9000 })]));
    expect(list).toHaveLength(1);
    expect(list[0].tone).toBe("info");
    expect(list[0].text).toContain("no cost known");
  });
  it("shows how deep a loss was and which product lost most", () => {
    const text = said(report({ lossLines: 1, loss: 2000, lossCost: 10000 }, [product({ name: "Fuse", loss: 500 }), product({ loss: 1500, averagePrice: 4000, averageCost: 5000 })]));
    expect(text).toContain("sold below cost once");
    expect(text).toContain("20.0%");
    expect(text).toContain("Breaker lost the most");
  });
  it("warns when a selling price does not cover its cost", () => {
    expect(said(report({}, [product({ sellingPrice: 100, purchasePrice: 100 })]))).toContain("not above the cost price for Breaker");
    expect(said(report({}, [product({ sellingPrice: 100, purchasePrice: 0 })]))).toBe("");
  });
  it("names who gave most off only when there is someone to compare with", () => {
    const a = { ...none, userId: 1, fullName: "Ada", belowList: 300 }, b = { ...none, userId: 2, fullName: "Bola", belowList: 100 };
    expect(said(report({ belowList: 400, belowListLines: 2 }, [], [a, b]))).toContain("Ada gave the most off");
    expect(said(report({ belowList: 300, belowListLines: 1 }, [], [a]))).not.toContain("Ada");
  });
});
