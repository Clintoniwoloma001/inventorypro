import { addDays } from "../../components/kit";

export type Span = "day" | "week" | "month" | "custom";

const noon = (iso: string) => new Date(`${iso}T12:00:00`);
export const monthEnd = (iso: string) => `${iso.slice(0, 7)}-${String(new Date(Number(iso.slice(0, 4)), Number(iso.slice(5, 7)), 0).getDate()).padStart(2, "0")}`;

/** The day, Monday-to-Sunday week or calendar month a date falls in. */
export function around(span: Exclude<Span, "custom">, iso: string): [string, string] {
  if (span === "day") return [iso, iso];
  if (span === "month") return [`${iso.slice(0, 7)}-01`, monthEnd(iso)];
  const start = addDays(iso, -((noon(iso).getDay() + 6) % 7));
  return [start, addDays(start, 6)];
}

export function step(span: Exclude<Span, "custom">, from: string, by: 1 | -1): [string, string] {
  if (span === "day") return around(span, addDays(from, by));
  if (span === "week") return around(span, addDays(from, 7 * by));
  return around(span, by > 0 ? addDays(monthEnd(from), 1) : addDays(`${from.slice(0, 7)}-01`, -1));
}

export function periodName(span: Span, from: string, to: string, today: string) {
  const f = (iso: string, o: Intl.DateTimeFormatOptions) => new Intl.DateTimeFormat("en-NG", o).format(noon(iso));
  if (span === "day") return from === today ? "Today" : f(from, { weekday: "short", day: "numeric", month: "short", year: "numeric" });
  if (span === "month") return f(from, { month: "long", year: "numeric" });
  return `${f(from, { day: "numeric", month: "short" })} to ${f(to, { day: "numeric", month: "short", year: "numeric" })}`;
}

export interface DaySums { workDate: string; expected: number; attended: number; onTime: number; lateDays: number; absent: number; lateMinutes: number; half: number }

/** Long periods are drawn by week, so every column stays wide enough to read and to touch. */
export function columnsFor(days: DaySums[], from: string, to: string): (DaySums & { until: string })[] {
  const length = Math.round((noon(to).getTime() - noon(from).getTime()) / 86_400_000) + 1;
  const size = length <= 31 ? 1 : length <= 186 ? 7 : 14;
  const known = new Map(days.map((d) => [d.workDate, d]));
  const out: (DaySums & { until: string })[] = [];
  for (let i = 0; i < length; i += size) {
    const start = addDays(from, i);
    const end = addDays(from, Math.min(i + size, length) - 1);
    const sum = { workDate: start, until: end, expected: 0, attended: 0, onTime: 0, lateDays: 0, absent: 0, lateMinutes: 0, half: 0 };
    for (let j = i; j < Math.min(i + size, length); j++) {
      const d = known.get(addDays(from, j));
      if (d) for (const k of ["expected", "attended", "onTime", "lateDays", "absent", "lateMinutes", "half"] as const) sum[k] += Number(d[k]);
    }
    out.push(sum);
  }
  return out;
}

/** A round top for an axis, with whole numbers at each line. */
export function axis(most: number): number[] {
  if (most <= 0) return [0, 1];
  const raw = most / 4;
  const power = 10 ** Math.floor(Math.log10(raw));
  const gap = Math.max(1, [1, 2, 5, 10].map((m) => m * power).find((g) => g >= raw)!);
  return Array.from({ length: Math.ceil(most / gap) + 1 }, (_, i) => i * gap);
}
