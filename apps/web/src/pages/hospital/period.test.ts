import { describe, expect, it } from "vitest";
import { around, axis, columnsFor, step } from "./period";

describe("attendance periods", () => {
  it("finds the week and month a day belongs to", () => {
    expect(around("week", "2026-12-20")).toEqual(["2026-12-14", "2026-12-20"]);
    expect(around("month", "2028-02-10")).toEqual(["2028-02-01", "2028-02-29"]);
  });
  it("steps across month and year ends", () => {
    expect(step("month", "2026-12-01", 1)).toEqual(["2027-01-01", "2027-01-31"]);
    expect(step("month", "2027-03-01", -1)).toEqual(["2027-02-01", "2027-02-28"]);
    expect(step("day", "2027-01-01", -1)).toEqual(["2026-12-31", "2026-12-31"]);
  });
  it("keeps every day's figures when it groups by week", () => {
    const d = (workDate: string) => ({ workDate, expected: 3, attended: 2, onTime: 1, lateDays: 1, absent: 1, lateMinutes: 9, half: 0 });
    const c = columnsFor([d("2026-10-01"), d("2026-10-07"), d("2026-10-08"), d("2026-11-30")], "2026-10-01", "2026-11-30");
    expect(c.reduce((s, x) => s + x.expected, 0)).toBe(12);
    expect(c[0]).toMatchObject({ workDate: "2026-10-01", until: "2026-10-07", expected: 6 });
    expect(c[c.length - 1].until).toBe("2026-11-30");
  });
  it("draws whole-number axes that cover the tallest column", () => {
    for (const m of [1, 3, 7, 28, 99, 1240]) {
      const a = axis(m);
      expect(a[a.length - 1]).toBeGreaterThanOrEqual(m);
      expect(a.every(Number.isInteger)).toBe(true);
      expect(a.length).toBeLessThanOrEqual(6);
    }
  });
});
