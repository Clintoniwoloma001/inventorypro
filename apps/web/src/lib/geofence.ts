/** Attendance areas are circles. The server decides who may clock in; this repeats its arithmetic so a map can show it live. */
export interface Point {
  latitude: number;
  longitude: number;
}

export interface Fence extends Point {
  id?: number;
  name: string;
  radiusM: number;
}

export interface Fix extends Point {
  accuracyM: number;
  at: number;
}

export type Side = "IN" | "OUT";

const EARTH_M = 6_371_008.8;
const rad = (d: number) => (d * Math.PI) / 180;
const deg = (r: number) => (r * 180) / Math.PI;

export function metresBetween(a: Point, b: Point) {
  const dLat = rad(b.latitude - a.latitude);
  const dLon = rad(b.longitude - a.longitude);
  const h = Math.sin(dLat / 2) ** 2 + Math.cos(rad(a.latitude)) * Math.cos(rad(b.latitude)) * Math.sin(dLon / 2) ** 2;
  return 2 * EARTH_M * Math.asin(Math.min(1, Math.sqrt(h)));
}

/** Compass bearing from a to b, 0 to 360, north being 0. */
export function bearing(a: Point, b: Point) {
  const dLon = rad(b.longitude - a.longitude);
  const y = Math.sin(dLon) * Math.cos(rad(b.latitude));
  const x = Math.cos(rad(a.latitude)) * Math.sin(rad(b.latitude)) - Math.sin(rad(a.latitude)) * Math.cos(rad(b.latitude)) * Math.cos(dLon);
  return (deg(Math.atan2(y, x)) + 360) % 360;
}

export function compass(b: number) {
  return ["north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west"][Math.round(b / 45) % 8];
}

/** The point a given distance away, used to place the handle that resizes a circle. */
export function pointAt(from: Point, metres: number, towards: number): Point {
  const d = metres / EARTH_M;
  const la = rad(from.latitude);
  const lo = rad(from.longitude);
  const b = rad(towards);
  const lat = Math.asin(Math.sin(la) * Math.cos(d) + Math.cos(la) * Math.sin(d) * Math.cos(b));
  const lon = lo + Math.atan2(Math.sin(b) * Math.sin(d) * Math.cos(la), Math.cos(d) - Math.sin(la) * Math.sin(lat));
  return { latitude: deg(lat), longitude: ((deg(lon) + 540) % 360) - 180 };
}

export interface Verdict {
  side: Side;
  fence: Fence;
  distanceM: number;
  /** Metres to the edge: negative inside, positive outside. */
  edgeM: number;
  /** The way to walk to reach the nearest part of the edge. */
  heading: number;
  /** GPS is only this good, so a reading this close to the edge could fall on either side. */
  uncertain: boolean;
  /** The clock refuses a reading less precise than the hospital allows, wherever it is. */
  accurate: boolean;
}

/** The nearest edge wins, exactly as when somebody clocks in, so overlapping areas work together. */
export function judge(p: Point & { accuracyM: number }, fences: Fence[], maxAccuracyM: number): Verdict | null {
  let best: Verdict | null = null;
  for (const fence of fences) {
    const distanceM = metresBetween(p, fence);
    const edgeM = distanceM - fence.radiusM;
    if (best && edgeM >= best.edgeM) continue;
    const side: Side = edgeM <= 0 ? "IN" : "OUT";
    best = {
      side, fence, distanceM, edgeM,
      heading: side === "IN" ? bearing(fence, p) : bearing(p, fence),
      uncertain: Math.abs(edgeM) < p.accuracyM,
      accurate: p.accuracyM <= maxAccuracyM,
    };
  }
  return best;
}

export function distanceText(m: number) {
  const a = Math.abs(m);
  return a >= 1000 ? `${(a / 1000).toFixed(a >= 10000 ? 0 : 1)} km` : a < 10 ? `${a.toFixed(1)} m` : `${Math.round(a)} m`;
}

export function areaText(radiusM: number) {
  const m2 = Math.PI * radiusM * radiusM;
  return m2 >= 1_000_000 ? `${(m2 / 1_000_000).toFixed(2)} km²` : m2 >= 10_000 ? `${(m2 / 10_000).toFixed(1)} hectares` : `${Math.round(m2).toLocaleString("en-NG")} m²`;
}

/** "6.4541, 3.3947", as copied from most map apps. */
export function parsePoint(text: string): Point | null {
  const m = /^\s*(-?\d{1,2}(?:\.\d+)?)\s*[,;\s]\s*(-?\d{1,3}(?:\.\d+)?)\s*$/.exec(text);
  if (!m) return null;
  const latitude = Number(m[1]);
  const longitude = Number(m[2]);
  return Math.abs(latitude) <= 90 && Math.abs(longitude) <= 180 ? { latitude, longitude } : null;
}

export function locationProblem(e: { code: number }) {
  return e.code === 1 ? "Location is turned off for this site. Allow location in your browser or phone settings, then try again."
    : e.code === 3 ? "Your phone took too long to find you. Move near a window or outdoors and try again."
    : "Your location could not be found. Turn on GPS and try again.";
}
