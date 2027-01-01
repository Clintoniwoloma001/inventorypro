import clsx from "clsx";
import { LocateFixed, LogIn, LogOut, MapPin, WifiOff } from "lucide-react";
import { useEffect, useState } from "react";
import { Alert, Button } from "../../components/ui";
import { ApiError, errorMessage } from "../../lib/api";
import { date } from "../../lib/format";
import { locationProblem } from "../../lib/geofence";
import { ReportRequired } from "./clinical/DayHome";
import { useHospitalTime, useSave } from "./kit";

export interface Today {
  employee: { fullName: string };
  serverTime: string;
  open: { id: number; clockInAt: string; clockInLocation: string | null; shiftName: string | null } | null;
  records: { id: number; clockInAt: string; clockOutAt: string | null; minutesLate: number; status: string }[];
  shifts: { id: number; workDate: string; startsAt: string; endsAt: string; name: string; colour: string }[];
  leave: { name: string; fromDate: string; toDate: string; status: string } | null;
  locationsReady: boolean;
}

export function useOnline() {
  const [online, setOnline] = useState(navigator.onLine);
  useEffect(() => {
    const f = () => setOnline(navigator.onLine);
    window.addEventListener("online", f);
    window.addEventListener("offline", f);
    return () => { window.removeEventListener("online", f); window.removeEventListener("offline", f); };
  }, []);
  return online;
}

/** Clocking happens only on the server, at once: the time and the place are its own to judge, so nothing is queued offline. */
export function ClockCard({ today }: { today: Today }) {
  const { time } = useHospitalTime();
  const online = useOnline();
  const [now, setNow] = useState(() => Date.now());
  // The phone's clock may be wrong; the server's time at load, moved on by elapsed time, is what is shown.
  const [offset] = useState(() => new Date(today.serverTime).getTime() - Date.now());
  const [finding, setFinding] = useState(false);
  const [problem, setProblem] = useState<string | null>(null);
  useEffect(() => {
    const t = setInterval(() => setNow(Date.now()), 1000);
    return () => clearInterval(t);
  }, []);
  const out = !!today.open;
  const save = useSave<GeolocationPosition>((g) => ({ path: "/attendance/clock", body: { type: out ? "CLOCK_OUT" : "CLOCK_IN", latitude: g.coords.latitude, longitude: g.coords.longitude, accuracyM: g.coords.accuracy } }), { say: out ? "Clocked out" : "Clocked in", quiet: true });
  const go = () => {
    save.reset();
    setProblem(null);
    if (!navigator.geolocation) return setProblem("This device cannot share its location.");
    setFinding(true);
    navigator.geolocation.getCurrentPosition((g) => { setFinding(false); save.mutate(g); }, (e) => { setFinding(false); setProblem(locationProblem(e)); }, { enableHighAccuracy: true, timeout: 25_000, maximumAge: 0 });
  };
  const owed = save.error instanceof ApiError && save.error.code === "END_OF_DAY_REPORT_REQUIRED" ? save.error : null;
  const next = today.shifts[0];
  const at = new Date(now + offset).toISOString();
  const worked = today.open ? Math.max(0, Math.floor((now + offset - new Date(today.open.clockInAt).getTime()) / 60_000)) : 0;
  const onLeave = today.leave?.status === "APPROVED";
  return (
    <section className="card overflow-hidden" aria-label="My attendance">
      <div className="grid gap-5 p-5 sm:p-6 md:grid-cols-[1fr_auto] md:items-center">
        <div>
          <p className="num font-display text-4xl font-extrabold text-navy">{time(at)}</p>
          <p className="mt-2 font-semibold text-navy">
            {out ? `At work since ${time(today.open!.clockInAt)}` : onLeave ? `On ${today.leave!.name.toLowerCase()} until ${date(today.leave!.toDate)}` : today.records.length > 0 ? "Finished for today" : "Not clocked in"}
            {out && <span className="num font-normal text-slate"> · {Math.floor(worked / 60)} h {worked % 60} min</span>}
          </p>
          {today.open?.clockInLocation && <p className="mt-1 flex items-center gap-1.5 text-sm text-slate"><MapPin className="size-4" aria-hidden />{today.open.clockInLocation}</p>}
          <p className="mt-1 text-sm text-slate">{next ? <><span className="mr-1.5 inline-block size-2.5 rounded-full" style={{ background: next.colour }} aria-hidden />{next.name} shift, {date(next.workDate)}, {time(next.startsAt)} to {time(next.endsAt)}</> : "No shifts coming up."}</p>
        </div>
        <Button size="lg" variant={out ? "navy" : "primary"} className="w-full min-w-52 py-4 text-lg md:w-auto" loading={finding || save.isPending} disabled={!online || !today.locationsReady} onClick={go}>
          {!finding && !save.isPending && (out ? <LogOut className="size-5" aria-hidden /> : <LogIn className="size-5" aria-hidden />)}{finding ? "Finding you…" : out ? "Clock out" : "Clock in"}
        </Button>
      </div>
      {(!online || !today.locationsReady || problem || (save.error && !owed)) && (
        <div className="border-t border-line p-4">
          {!online ? <p className="flex items-center gap-2 text-sm font-medium text-danger" role="alert"><WifiOff className="size-4" aria-hidden />You are offline. Attendance is only recorded with a connection.</p>
            : !today.locationsReady ? <Alert tone="warning">The hospital has not set its attendance areas yet.</Alert>
            : <Alert tone="error">{problem ?? errorMessage(save.error)}</Alert>}
        </div>
      )}
      {owed && <ReportRequired error={owed} onClose={() => save.reset()} retry={go} />}
      <p className={clsx("flex items-center gap-1.5 border-t border-line bg-cloud px-5 py-2.5 text-xs text-slate sm:px-6")}><LocateFixed className="size-3.5" aria-hidden />Your location is read only when you press the button.</p>
    </section>
  );
}
