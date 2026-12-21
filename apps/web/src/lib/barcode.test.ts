import { describe, expect, it } from "vitest";
import { PATTERNS, bars, labelSvg, symbols, wrapName } from "./barcode";

describe("Code 128", () => {
  it("has a valid symbol table", () => {
    PATTERNS.slice(0, 106).forEach((p) => expect(p.split("").reduce((a, b) => a + Number(b), 0)).toBe(11));
    expect(PATTERNS[106].split("").reduce((a, b) => a + Number(b), 0)).toBe(13);
    expect(new Set(PATTERNS).size).toBe(PATTERNS.length);
  });

  it("packs digits in pairs and switches to set B for an odd last digit", () => {
    // 2000000000015 → C: 20 00 00 00 00 01, then Code B, "5"
    const s = symbols("2000000000015");
    expect(s.slice(0, 7)).toEqual([105, 20, 0, 0, 0, 0, 1]);
    expect(s[7]).toBe(100);
    expect(s[8]).toBe("5".charCodeAt(0) - 32);
    expect(s.at(-1)).toBe(106);
  });

  it("computes the standard checksum", () => {
    // Start B + "PJJ123C": (104 + 48*1 + 42*2 + 42*3 + 17*4 + 18*5 + 19*6 + 35*7) = 879; 879 mod 103 = 55
    expect(symbols("PJJ123C").at(-2)).toBe(55);
  });

  it("rejects characters outside printable ASCII", () => {
    expect(() => symbols("naïve")).toThrow();
  });

  it("draws a label with the item name and code", () => {
    const svg = labelSvg({ name: "Mono Solar Panel 450W", code: "CAB6MM", price: "₦110,000.00" });
    expect(svg).toContain("Mono Solar Panel 450W");
    expect(svg).toContain("CAB6MM");
    expect(bars("CAB6MM").bars.length).toBeGreaterThan(10);
  });

  it("wraps long names onto two lines", () => {
    expect(wrapName("A very long product name that will not fit on one label line at all", 30)).toHaveLength(2);
  });
});
