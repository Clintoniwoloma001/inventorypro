import { describe, expect, it } from "vitest";
import { priceProblem, priceSent, reprice, type PricedLine } from "./pricing";

const line = (x: Partial<PricedLine> = {}): PricedLine => ({ name: "Breaker", listPrice: 5000, wholesalePrice: null, price: "5000", ...x });

describe("what a line sells for", () => {
  it("sends nothing when sold at the selling price", () => expect(priceSent(line(), false)).toEqual({ unitPrice: undefined, unitCost: undefined }));
  it("sends the price typed, above or below the selling price", () => {
    expect(priceSent(line({ own: true, price: "4200" }), false).unitPrice).toBe(4200);
    expect(priceSent(line({ own: true, price: "6100.50" }), false).unitPrice).toBe(6100.5);
  });
  it("asks for a price when it is blank or none is set", () => {
    expect(priceProblem(line(), false)).toBeNull();
    expect(priceProblem(line({ own: true, price: "" }), false)).toContain("Breaker");
    expect(priceProblem(line({ listPrice: 0, price: "" }), false)).toContain("Breaker");
    expect(priceProblem(line({ listPrice: 0, price: "0" }), false)).toContain("Breaker");
    expect(priceProblem(line({ listPrice: 0, price: "900" }), false)).toBeNull();
  });
  it("sends a cost only when neither price is on record", () => {
    expect(priceSent(line({ listPrice: 0, price: "900", needsCost: true, cost: "600" }), false)).toEqual({ unitPrice: 900, unitCost: 600 });
    expect(priceSent(line({ listPrice: 0, price: "900", needsCost: true, cost: "" }), false).unitCost).toBeUndefined();
    expect(priceSent(line({ needsCost: true, cost: "600" }), false).unitCost).toBeUndefined();
  });
  it("moves to the wholesale price and back, but never over a typed price", () => {
    const l = line({ wholesalePrice: 4500 });
    expect(reprice(l, true).price).toBe("4500");
    expect(reprice(reprice(l, true), false).price).toBe("5000");
    expect(reprice({ ...l, own: true, price: "5000" }, true).price).toBe("5000");
    expect(reprice(line({ listPrice: 0, price: "" }), true).price).toBe("");
  });
});
