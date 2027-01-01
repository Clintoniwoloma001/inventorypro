import { describe, expect, it } from "vitest";
import { fileParts, guessItems, toItems } from "./oldList";

describe("lists from an old system", () => {
  it("reads items and leaves out what is not certain", () => {
    const rows = [["Inventory", "Class", "Qty", "Expiry", "Number"], ["KETAMINE 500MG", "DRUGS", "8", "2028-03-07", "743"], ["BROMAZEPAM", "DRUGS", "-3", "soon", ""], ["", "DRUGS", "1", "", ""]];
    const map = guessItems(rows[0]);
    expect(map).toEqual(["name", "category", "quantity", "expiryDate", ""]);
    const { items, notes } = toItems(rows, map);
    expect(items).toHaveLength(2);
    expect(items[0]).toMatchObject({ name: "KETAMINE 500MG", quantity: 8, expiryDate: "2028-03-07", note: "Number: 743" });
    expect(items[1]).toMatchObject({ quantity: null, expiryDate: null });
    expect(notes).toHaveLength(2);
  });
  it("finds the patient in a file's name", () => {
    expect(fileParts("P-00012__Blood test.pdf")).toEqual({ patientRef: "P-00012", ref: "P-00012__Blood test", on: null, title: "Blood test" });
    expect(fileParts("2343__f77__2026-05-01__Scan__left.pdf")).toEqual({ patientRef: "2343", ref: "f77", on: "2026-05-01", title: "Scan left" });
    expect(fileParts("scan.pdf")).toBeNull();
  });
});
