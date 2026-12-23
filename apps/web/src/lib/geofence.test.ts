import { describe, expect, it } from "vitest";
import { areaText, bearing, compass, judge, metresBetween, parsePoint, pointAt } from "./geofence";

const gate = { name: "Gate", latitude: 6.4541, longitude: 3.3947, radiusM: 100 };

describe("geofence", () => {
  it("places the edge where the distance equals the radius, in every direction", () => {
    for (const b of [0, 45, 90, 180, 270, 333]) {
      const p = pointAt(gate, 100, b);
      expect(metresBetween(gate, p)).toBeCloseTo(100, 3);
      expect(Math.abs(((bearing(gate, p) - b + 540) % 360) - 180)).toBeLessThan(0.01);
    }
  });

  it("changes side at the edge", () => {
    const at = (m: number) => judge({ ...pointAt(gate, m, 90), accuracyM: 0.5 }, [gate], 100)!;
    expect(at(99).side).toBe("IN");
    expect(at(101).side).toBe("OUT");
    expect(at(99).edgeM).toBeCloseTo(-1, 2);
    expect(compass(at(99).heading)).toBe("east");
    expect(compass(at(101).heading)).toBe("west");
  });

  it("says when GPS is too rough to be sure or to be accepted", () => {
    const v = judge({ ...pointAt(gate, 95, 0), accuracyM: 20 }, [gate], 10)!;
    expect(v.uncertain).toBe(true);
    expect(v.accurate).toBe(false);
  });

  it("uses the nearest edge when areas overlap", () => {
    const big = { name: "Campus", ...pointAt(gate, 150, 0), radiusM: 400 };
    expect(judge({ ...pointAt(gate, 120, 0), accuracyM: 5 }, [gate, big], 100)!.fence.name).toBe("Campus");
    expect(judge({ latitude: 0, longitude: 0, accuracyM: 5 }, [], 100)).toBeNull();
  });

  it("reads coordinates copied from a map", () => {
    expect(parsePoint("6.4541, 3.3947")).toEqual({ latitude: 6.4541, longitude: 3.3947 });
    expect(parsePoint("96, 3")).toBeNull();
    expect(parsePoint("Main gate")).toBeNull();
    expect(areaText(100)).toBe("3.1 hectares");
  });
});
