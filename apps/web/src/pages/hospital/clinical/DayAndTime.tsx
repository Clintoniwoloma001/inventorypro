import clsx from "clsx";
import { ChevronLeft, ChevronRight } from "lucide-react";
import { useState } from "react";
import { addDays } from "../../../components/kit";
import { Button, Spinner } from "../../../components/ui";
import { Chips } from "./Chips";

export interface Slot { startsAt: string; endsAt: string; label: string }
export interface Day { date: string; open: boolean; full: boolean; closed: string | null; slots: Slot[]; booked: number | null; capacity: number | null }
export interface Times { days: Day[]; next: Slot | null; last: string }

const weekday = (d: string) => new Intl.DateTimeFormat("en-NG", { weekday: "short" }).format(new Date(`${d}T12:00:00`));
const dayMonth = (d: string) => new Intl.DateTimeFormat("en-NG", { day: "numeric", month: "short" }).format(new Date(`${d}T12:00:00`));

/** The day asked for, or else the first with a free time. */
export const shownDay = (days: Day[], picked: string | null) => days.find((d) => d.date === picked) ?? days.find((d) => d.slots.length > 0) ?? null;

/** A strip of days, then the free times of the chosen one. Used by staff and by the public page. */
export function DayAndTime({ times, loading, from, onFrom, today, value, onChange, date, onDate }: { /** The chosen day, when the page that shows this keeps it. */ date?: string | null; onDate?: (d: string) => void; times?: Times; loading: boolean; from: string; onFrom: (d: string) => void; today: string; value: Slot | null; onChange: (s: Slot | null, day: Day | null) => void }) {
  const [own, setOwn] = useState<string | null>(null);
  const picked = date === undefined ? own : date, setPicked = onDate ?? setOwn;
  const days = times?.days ?? [];
  const day = shownDay(days, picked);
  const choose = (d: Day) => { setPicked(d.date); onChange(null, d); };
  if (loading && !times) return <Spinner label="Finding free times" />;
  return (
    <div>
      <div className="flex items-center gap-2">
        <Button type="button" size="sm" variant="secondary" aria-label="Earlier days" disabled={from <= today} onClick={() => onFrom(addDays(from, -7) < today ? today : addDays(from, -7))}><ChevronLeft className="size-4" /></Button>
        <div className="flex min-w-0 flex-1 gap-2 overflow-x-auto pb-1" role="group" aria-label="Day">
          {days.map((d) => (
            <button key={d.date} type="button" aria-pressed={day?.date === d.date} disabled={!d.open && !d.full} onClick={() => choose(d)} className={clsx("min-w-[74px] flex-1 rounded-xl px-2 py-2.5 text-center ring-1 ring-inset transition disabled:opacity-45", day?.date === d.date ? "bg-navy text-white ring-navy" : "bg-white text-navy ring-line hover:bg-cloud")}>
              <span className="block text-xs">{weekday(d.date)}</span><b className="block text-sm">{dayMonth(d.date)}</b><span className={clsx("block text-[11px]", day?.date === d.date ? "text-white/80" : "text-slate")}>{d.full ? "Full" : d.slots.length ? `${d.slots.length} free` : "Closed"}</span>
            </button>
          ))}
        </div>
        <Button type="button" size="sm" variant="secondary" aria-label="Later days" disabled={!!times && addDays(from, 7) > times.last} onClick={() => onFrom(addDays(from, 7))}><ChevronRight className="size-4" /></Button>
      </div>
      <div className="mt-4">
        {day?.slots.length ? <Chips label="Time" options={day.slots.map((s) => [s.startsAt, s.label] as const)} value={value?.startsAt ?? null} onChange={(k) => onChange(day.slots.find((s) => s.startsAt === k)!, day)} />
          : <p className="text-sm text-slate">{day?.full ? "This day is fully booked." : "No free times on these days."}{times?.next && <> The next free time is <button type="button" className="font-semibold text-emerald-600 hover:underline" onClick={() => { const d = times.next!.startsAt.slice(0, 10); setPicked(d); onFrom(d); }}>{dayMonth(times.next.startsAt.slice(0, 10))}, {times.next.label}</button>.</>}</p>}
      </div>
    </div>
  );
}
