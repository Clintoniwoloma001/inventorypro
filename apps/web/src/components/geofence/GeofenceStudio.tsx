import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Check, Crosshair, Footprints, MapPin, Maximize2, MousePointerClick, Navigation, RotateCcw, ServerCog, Square } from "lucide-react";
import { lazy, Suspense, useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react";
import { errorMessage, get, post, put, type Realm } from "../../lib/api";
import { areaText, compass, distanceText, judge, locationProblem, parsePoint, type Fix, type Point, type Side } from "../../lib/geofence";
import { Alert, Badge, Button, Dialog, Input, Select, Spinner } from "../ui";
import { useToast } from "../kit";
import type { Crossing, MapFence } from "./FenceMap";
import { HereButton } from "./HereButton";

const FenceMap = lazy(() => import("./FenceMap"));

interface Location extends Point {
  id: number;
  branchId: number;
  branchName: string;
  name: string;
  building: string | null;
  radiusM: number;
  status: "ACTIVE" | "INACTIVE";
}

interface Data {
  locations: Location[];
  rules: { maxAccuracyM: number };
  branches: { id: number; name: string }[];
}

interface Draft extends Point {
  id: number | null;
  branchId: number;
  name: string;
  building: string;
  radiusM: number;
  status: "ACTIVE" | "INACTIVE";
}

interface ServerVerdict {
  code: "INSIDE" | "OUTSIDE_AREA" | "LOW_ACCURACY" | "NO_LOCATIONS";
  allowed: boolean;
  maxAccuracyM: number;
  nearest: { name: string; edgeM: number } | null;
}

type Mode = "edit" | "walk" | "pin";

const clock = new Intl.DateTimeFormat("en-NG", { hour: "2-digit", minute: "2-digit", second: "2-digit" });
const NEW = "new";
/** The map beside the controls on a computer, above them on a phone. */
const COLUMNS = "grid gap-4 lg:grid-cols-[340px_minmax(0,1fr)] xl:grid-cols-[380px_minmax(0,1fr)]";

/** Set, see and test the areas a hospital's staff clock in from. Used by the hospital itself and by InventryPro for any hospital. */
export function GeofenceStudio({ load, root, realm = "user", canEdit }: { load: string; root: string; realm?: Realm; canEdit: boolean }) {
  const qc = useQueryClient();
  const toast = useToast();
  const key = ["geofence", realm, load];
  const q = useQuery({ queryKey: key, queryFn: () => get<Data>(load, realm) });
  const [picked, setPicked] = useState<number | null>(null);
  const [draft, setDraft] = useState<Draft | null>(null);
  const [mode, setMode] = useState<Mode>("edit");
  const [focus, setFocus] = useState<{ n: number; on: "all" | "selected" }>({ n: 0, on: "all" });
  const [coords, setCoords] = useState("");
  const [leaving, setLeaving] = useState<(() => void) | null>(null);

  const locations = useMemo(() => q.data?.locations ?? [], [q.data]);
  const saved = draft?.id ? locations.find((l) => l.id === draft.id) : undefined;
  const dirty = !!draft && (!saved || saved.name !== draft.name || (saved.building ?? "") !== draft.building || saved.latitude !== draft.latitude || saved.longitude !== draft.longitude
    || saved.radiusM !== draft.radiusM || saved.status !== draft.status || saved.branchId !== draft.branchId);

  const fences = useMemo<MapFence[]>(() => {
    const all: MapFence[] = locations.map((l) => ({ ...(draft?.id === l.id ? { ...l, ...draft, id: l.id } : l), key: String(l.id), active: (draft?.id === l.id ? draft.status : l.status) === "ACTIVE" }));
    if (draft && !draft.id) all.push({ ...draft, id: undefined, name: draft.name || "New area", key: NEW, active: draft.status === "ACTIVE" });
    return all;
  }, [locations, draft]);
  const selected = draft ? (draft.id ? String(draft.id) : NEW) : picked ? String(picked) : null;

  const show = useCallback((on: "all" | "selected") => setFocus((f) => ({ n: f.n + 1, on })), []);
  const guarded = (next: () => void) => (dirty ? setLeaving(() => next) : next());

  const open = (l: Location) => guarded(() => {
    setPicked(l.id);
    setDraft(canEdit ? { id: l.id, branchId: l.branchId, name: l.name, building: l.building ?? "", latitude: l.latitude, longitude: l.longitude, radiusM: l.radiusM, status: l.status } : null);
    setCoords("");
    show("selected");
  });

  const place = (p: Point) => {
    const at = { latitude: Number(p.latitude.toFixed(7)), longitude: Number(p.longitude.toFixed(7)) };
    setDraft((d) => (d ? { ...d, ...at } : { id: null, branchId: q.data!.branches[0]?.id ?? 0, name: "", building: "", radiusM: 100, status: "ACTIVE", ...at }));
  };

  /** Centre and radius together, from where the person is standing. */
  const placeHere = (p: Point, radiusM: number) => {
    place(p);
    setDraft((d) => d && { ...d, radiusM });
    show("selected");
  };

  const save = useMutation({
    mutationFn: (d: Draft) => {
      const body = { branchId: d.branchId, name: d.name.trim(), building: d.building.trim() || null, latitude: d.latitude, longitude: d.longitude, radiusM: d.radiusM, status: d.status };
      return d.id ? put<{ id: number }>(`${root}/${d.id}`, body, realm) : post<{ id: number }>(root, body, realm);
    },
    onSuccess: async (r, d) => {
      await qc.invalidateQueries({ queryKey: key });
      qc.invalidateQueries({ queryKey: ["hospital"] });
      qc.invalidateQueries({ queryKey: ["admin", "attendance-locations"] });
      setPicked(r.id);
      setDraft({ ...d, id: r.id, name: d.name.trim(), building: d.building.trim() });
      toast({ tone: "success", title: `${d.name.trim()} saved`, body: d.status === "ACTIVE" ? "Staff can clock in inside it from now." : "It is off, so nobody can clock in there." });
    },
  });

  if (q.isLoading) return <Spinner label="Loading areas" />;
  if (q.error || !q.data) return <Alert tone="error" title="The attendance areas could not be loaded">{errorMessage(q.error)}</Alert>;

  const walking = mode !== "edit";
  const tabs = (
    <div className="card p-1.5">
      <div className="grid grid-cols-3 gap-1" role="tablist" aria-label="Map tools">
        {([["edit", canEdit ? "Set areas" : "Areas", MapPin], ["walk", "Walk test", Footprints], ["pin", "Try a spot", MousePointerClick]] as const).map(([m, label, Icon]) => (
          <button key={m} role="tab" aria-selected={mode === m} onClick={() => setMode(m)}
            className={clsx("flex flex-col items-center gap-1 rounded-xl px-2 py-2.5 text-xs font-semibold transition", mode === m ? "bg-navy text-white" : "text-slate hover:bg-cloud hover:text-navy")}>
            <Icon className="size-4.5" aria-hidden />{label}
          </button>
        ))}
      </div>
    </div>
  );

  if (walking) {
    return <Tester key={mode} tabs={tabs} live={mode === "walk"} root={root} realm={realm} maxAccuracyM={q.data.rules.maxAccuracyM} fences={fences.filter((f) => f.active)} unsaved={dirty}
      start={draft ?? locations.find((l) => l.id === picked) ?? locations[0]} allFences={fences} selected={selected} focus={focus} show={show} />;
  }
  return (
    <div className={COLUMNS}>
      <div className="order-2 flex min-w-0 flex-col gap-4 lg:order-1">
        {tabs}
        {draft && (
          <form className="card flex flex-col gap-4 p-5" onSubmit={(e) => { e.preventDefault(); save.mutate(draft); }}>
            <div className="flex items-center justify-between gap-2">
              <h2 className="text-lg font-bold">{draft.id ? "Edit area" : "New area"}</h2>
              {dirty && <Badge tone="gold">Not saved</Badge>}
            </div>
            <Input label="Name" required maxLength={120} value={draft.name} placeholder="Main gate" onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
            <Input label="Building or note (optional)" maxLength={120} value={draft.building} onChange={(e) => setDraft({ ...draft, building: e.target.value })} />
            {q.data.branches.length > 1 && (
              <Select label="Site" value={draft.branchId} onChange={(e) => setDraft({ ...draft, branchId: Number(e.target.value) })}>
                {q.data.branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
              </Select>
            )}
            <div>
              <div className="mb-1.5 flex items-end justify-between gap-3">
                <label htmlFor="fence-radius" className="text-sm font-medium">Distance from the centre</label>
                <span className="flex items-center gap-1.5">
                  <input aria-label="Radius in metres" type="number" min={10} max={5000} required value={draft.radiusM} onChange={(e) => setDraft({ ...draft, radiusM: Math.min(5000, Math.round(Number(e.target.value))) })} className="input num w-24 px-2.5 py-1.5 text-right" />
                  <span className="text-sm text-slate">m</span>
                </span>
              </div>
              <input id="fence-radius" type="range" min={10} max={Math.max(500, draft.radiusM)} step={5} value={draft.radiusM} onChange={(e) => setDraft({ ...draft, radiusM: Number(e.target.value) })} className="w-full accent-[var(--color-emerald)]" />
              <dl className="mt-3 grid grid-cols-2 gap-2 text-sm">
                <div className="rounded-xl bg-cloud px-3 py-2"><dt className="text-xs text-slate">Area covered</dt><dd className="num font-bold text-navy">{areaText(draft.radiusM)}</dd></div>
                <div className="rounded-xl bg-cloud px-3 py-2"><dt className="text-xs text-slate">Edge to edge</dt><dd className="num font-bold text-navy">{distanceText(draft.radiusM * 2)}</dd></div>
              </dl>
              {draft.radiusM < 40 && <p className="mt-2 text-sm text-[#8a5f00]">Phones are often 10 to 30 m out, more so indoors. Under 40 m, some staff may be refused while at work.</p>}
            </div>
            <div>
              <Input label="Centre" value={coords || `${draft.latitude.toFixed(6)}, ${draft.longitude.toFixed(6)}`} aria-label="Centre coordinates" onFocus={(e) => e.target.select()} onChange={(e) => {
                  setCoords(e.target.value);
                  const p = parsePoint(e.target.value);
                  if (p) { place(p); show("selected"); }
                }} onBlur={() => setCoords("")} />
              <p className="mt-1.5 text-sm text-slate">Click the map, drag the pin or paste coordinates.</p>
              <HereButton variant="secondary" className="mt-2 w-full" radiusM={draft.radiusM} onSet={placeHere} />
            </div>
            <label className="flex items-center gap-2.5 text-sm font-medium"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={draft.status === "ACTIVE"} onChange={(e) => setDraft({ ...draft, status: e.target.checked ? "ACTIVE" : "INACTIVE" })} />Staff can clock in here</label>
            {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
            <div className="flex gap-2">
              <Button type="submit" className="flex-1" loading={save.isPending} disabled={!dirty}><Check className="size-4" aria-hidden />Save area</Button>
              <Button type="button" variant="secondary" onClick={() => guarded(() => { setDraft(null); setPicked(null); show("all"); })}>Close</Button>
            </div>
          </form>
        )}
        {!draft && (
          <div className="card p-5">
            <h2 className="mb-3 text-lg font-bold">Attendance areas</h2>
            {canEdit && <HereButton className="mb-4 w-full" onSet={placeHere} />}
            {locations.length === 0 ? <p className="text-sm text-slate">{canEdit ? "No areas yet. Click the hospital on the map, or stand at the hospital and use your current location. Staff cannot clock in until there is one." : "No areas have been set yet."}</p> : (
              <ul className="-mx-2 flex flex-col">
                {locations.map((l) => (
                  <li key={l.id}>
                    <button onClick={() => open(l)} className="flex w-full items-center gap-3 rounded-xl px-2 py-2.5 text-left transition hover:bg-cloud">
                      <span className={clsx("flex size-9 shrink-0 items-center justify-center rounded-full", l.status === "ACTIVE" ? "bg-emerald-50 text-emerald-600" : "bg-cloud text-slate")}><MapPin className="size-4.5" aria-hidden /></span>
                      <span className="min-w-0 flex-1"><span className="block truncate font-semibold text-navy">{l.name}</span><span className="block truncate text-xs text-slate">{l.building || l.branchName} · {distanceText(l.radiusM)} · {areaText(l.radiusM)}</span></span>
                      {l.status !== "ACTIVE" && <Badge>Off</Badge>}
                    </button>
                  </li>
                ))}
              </ul>
            )}
            {canEdit && locations.length > 0 && <p className="mt-3 border-t border-line pt-3 text-sm text-slate">Use your location or click an empty part of the map to add another.</p>}
          </div>
        )}
      </div>
      <div className="order-1 min-w-0 lg:order-2">
        <MapFrame show={show} one={!!selected}>
          <FenceMap className="fence-map" fences={fences} selected={selected} editable={canEdit && !!draft} focus={focus} onSelect={(k) => { const l = locations.find((x) => String(x.id) === k); if (l) open(l); }}
            onMove={place} onResize={(radiusM) => setDraft((d) => d && { ...d, radiusM })} onPick={canEdit ? place : undefined} />
        </MapFrame>
      </div>
      <Dialog open={!!leaving} onClose={() => setLeaving(null)} title="Leave without saving?" footer={<><Button variant="secondary" onClick={() => setLeaving(null)}>Keep editing</Button><Button variant="danger" onClick={() => { const next = leaving!; setLeaving(null); setDraft(null); next(); }}>Discard changes</Button></>}>
        <p>The changes to {draft?.name || "this area"} have not been saved.</p>
      </Dialog>
    </div>
  );
}

function MapFrame({ children, show, one, banner }: { children: ReactNode; show: (on: "all" | "selected") => void; one: boolean; banner?: ReactNode }) {
  return (
    <div className="card relative isolate overflow-hidden lg:sticky lg:top-20">
      <Suspense fallback={<div className="fence-map flex items-center justify-center"><Spinner label="Loading map" /></div>}>{children}</Suspense>
      {banner && <div className="pointer-events-none absolute inset-x-3 top-3 z-[500] sm:right-16">{banner}</div>}
      <div className={clsx("absolute right-3 z-[500] flex flex-col gap-2", banner ? "bottom-28" : "top-3")}>
        <button type="button" onClick={() => show("all")} title="Show every area" aria-label="Show every area" className="rounded-xl bg-white p-2.5 text-navy shadow-lg ring-1 ring-line hover:bg-cloud"><Maximize2 className="size-4.5" /></button>
        {one && <button type="button" onClick={() => show("selected")} title="Show the selected area" aria-label="Show the selected area" className="rounded-xl bg-white p-2.5 text-navy shadow-lg ring-1 ring-line hover:bg-cloud"><Crosshair className="size-4.5" /></button>}
      </div>
    </div>
  );
}

interface Pass extends Crossing {
  at: number;
  accuracyM: number;
  fence: string;
  uncertain: boolean;
}

/**
 * Walk test: follows the phone and marks every point where it went in or out. Try a spot: the same with a pin dragged by hand.
 * Neither clocks anybody in, and the route stays in this browser; only "Check with the server" sends one point.
 */
function Tester({ tabs, live, root, realm, maxAccuracyM, fences, allFences, unsaved, start, selected, focus, show }: {
  tabs: ReactNode; live: boolean; root: string; realm: Realm; maxAccuracyM: number; fences: MapFence[]; allFences: MapFence[]; unsaved: boolean; start?: Point; selected: string | null;
  focus: { n: number; on: "all" | "selected" }; show: (on: "all" | "selected") => void;
}) {
  const [on, setOn] = useState(false);
  const [fix, setFix] = useState<Fix | null>(() => (live || !start ? null : { latitude: start.latitude, longitude: start.longitude, accuracyM: 0, at: 0 }));
  const [trail, setTrail] = useState<(Point & { side: Side })[]>([]);
  const [passes, setPasses] = useState<Pass[]>([]);
  const [problem, setProblem] = useState<string | null>(null);
  const last = useRef<Side | null>(null);
  const areas = useRef({ fences, maxAccuracyM });
  useEffect(() => {
    areas.current = { fences, maxAccuracyM };
  });

  const take = useCallback((f: Fix) => {
    setFix(f);
    const v = judge(f, areas.current.fences, areas.current.maxAccuracyM);
    // A reading the clock would refuse says nothing reliable about the edge, so it is shown but not drawn into the route.
    if (!v || !v.accurate) return;
    setTrail((t) => [...t.slice(-1999), { latitude: f.latitude, longitude: f.longitude, side: v.side }]);
    if (last.current && last.current !== v.side) {
      navigator.vibrate?.(v.side === "IN" ? [80, 60, 80] : 350);
      setPasses((p) => [...p, { latitude: f.latitude, longitude: f.longitude, side: v.side, at: f.at, accuracyM: f.accuracyM, fence: v.fence.name, uncertain: v.uncertain }]);
    }
    last.current = v.side;
  }, []);

  useEffect(() => {
    if (!live || !on) return;
    const id = navigator.geolocation.watchPosition((g) => {
      setProblem(null);
      take({ latitude: g.coords.latitude, longitude: g.coords.longitude, accuracyM: g.coords.accuracy, at: Date.now() });
    }, (e) => {
      setProblem(locationProblem(e));
      if (e.code === 1) setOn(false);
    }, { enableHighAccuracy: true, maximumAge: 0, timeout: 30_000 });
    // The screen must stay on for the browser to keep reporting. The lock is lost when the page is hidden, so ask again on return.
    let lock: WakeLockSentinel | null = null;
    let done = false;
    const wake = () => {
      if (document.visibilityState !== "visible") return;
      navigator.wakeLock?.request("screen").then((l) => { if (done) l.release(); else lock = l; }).catch(() => {});
    };
    wake();
    document.addEventListener("visibilitychange", wake);
    return () => {
      done = true;
      navigator.geolocation.clearWatch(id);
      document.removeEventListener("visibilitychange", wake);
      lock?.release().catch(() => {});
    };
  }, [live, on, take]);

  const server = useMutation({ mutationFn: (f: Fix) => post<ServerVerdict>(`${root}/test`, { latitude: f.latitude, longitude: f.longitude, accuracyM: f.accuracyM }, realm) });
  const clear = () => {
    setTrail([]);
    setPasses([]);
    last.current = null;
    server.reset();
  };
  const v = fix ? judge(fix, fences, maxAccuracyM) : null;
  const inside = v?.side === "IN";
  const move = (p: Point) => {
    server.reset();
    take({ ...p, accuracyM: 0, at: Date.now() });
  };

  const banner = v && fix && (
    <div className={clsx("rounded-2xl px-4 py-3 text-white shadow-xl transition-colors", !v.accurate ? "bg-[#8a5f00]" : inside ? "bg-[#047857]" : "bg-[#b91c1c]")} role="status" aria-live="polite">
      <p className="text-xs font-bold uppercase tracking-wider opacity-80">{!v.accurate ? "GPS not accurate enough" : inside ? `Inside ${v.fence.name}` : `Outside ${v.fence.name}`}</p>
      <p className="mt-0.5 flex items-center gap-2 font-display text-lg font-extrabold leading-tight sm:text-xl">
        <Navigation className="size-5 shrink-0 transition-transform" style={{ transform: `rotate(${v.heading - 45}deg)` }} aria-hidden />
        {distanceText(v.edgeM)} {inside ? "to the edge" : "from the edge"}, {compass(v.heading)}
      </p>
      {live && <p className="mt-0.5 text-xs opacity-90">GPS accurate to {distanceText(fix.accuracyM)}{!v.accurate ? `; the clock needs ${maxAccuracyM} m or better` : v.uncertain ? ". This close to the edge, it could read either way" : ""}</p>}
    </div>
  );

  return (
    <div className={COLUMNS}>
      <div className="order-2 flex min-w-0 flex-col gap-4 lg:order-1">
      {tabs}
      <div className="card flex flex-col gap-4 p-5">
        <div>
          <h2 className="text-lg font-bold">{live ? "Walk the edges" : "Try a spot"}</h2>
          <p className="mt-1 text-sm text-slate">{live ? "Open this page on your phone, press Start and walk out of the area and back. Your phone buzzes and a numbered mark drops each time you cross an edge." : "Click or drag the pin on the map to see whether staff could clock in there."} Nobody is clocked in.</p>
        </div>
        {unsaved && <Alert tone="info">You are testing changes that are not saved yet. Staff still use the saved area.</Alert>}
        {fences.length === 0 && <Alert tone="warning">There is no active area to test.</Alert>}
        {problem && <Alert tone="error">{problem}</Alert>}
        {live && (on
          ? <Button variant="danger" size="lg" onClick={() => setOn(false)}><Square className="size-4 fill-current" aria-hidden />Stop walking</Button>
          : <Button size="lg" disabled={fences.length === 0} onClick={() => { if (!navigator.geolocation) return setProblem("This device cannot share its location."); clear(); setProblem(null); setOn(true); }}><Footprints className="size-5" aria-hidden />Start walk test</Button>)}
        {live && on && !fix && <p className="text-sm text-slate" role="status">Finding you…</p>}
        {passes.length > 0 && (
          <div>
            <div className="mb-2 flex items-center justify-between"><h3 className="text-sm font-bold">Where the edge was crossed</h3><button className="inline-flex items-center gap-1 text-sm font-semibold text-slate hover:text-navy" onClick={clear}><RotateCcw className="size-3.5" aria-hidden />Clear</button></div>
            <ol className="flex max-h-56 flex-col gap-1.5 overflow-y-auto">
              {passes.map((p, i) => (
                <li key={i} className="flex items-center gap-3 rounded-xl bg-cloud px-3 py-2 text-sm">
                  <span className={clsx("flex size-6 shrink-0 items-center justify-center rounded-full text-xs font-bold text-white", p.side === "IN" ? "bg-[#047857]" : "bg-[#b91c1c]")}>{i + 1}</span>
                  <span className="min-w-0 flex-1"><b className="text-navy">{p.side === "IN" ? "Entered" : "Left"}</b> {p.fence}<span className="num block text-xs text-slate">{clock.format(p.at)}{live && ` · GPS ±${distanceText(p.accuracyM)}`}</span></span>
                </li>
              ))}
            </ol>
          </div>
        )}
        {fix && (
          <div className="border-t border-line pt-4">
            <Button variant="secondary" className="w-full" loading={server.isPending} onClick={() => server.mutate(fix)}><ServerCog className="size-4" aria-hidden />Check this spot with the server</Button>
            {server.data && (
              <div className="mt-3"><Alert tone={server.data.allowed ? "success" : "warning"} title={server.data.allowed ? "Clocking in would be accepted here" : "Clocking in would be refused here"}>
                {server.data.code === "NO_LOCATIONS" ? "No active area is saved." : server.data.code === "LOW_ACCURACY" ? `The location must be accurate to ${server.data.maxAccuracyM} m or better.`
                  : `${distanceText(server.data.nearest!.edgeM)} ${server.data.allowed ? "inside" : "outside"} the saved edge of ${server.data.nearest!.name}.`}
              </Alert></div>
            )}
            {server.error && <div className="mt-3"><Alert tone="error">{errorMessage(server.error)}</Alert></div>}
          </div>
        )}
        {!live && passes.length === 0 && fix && <p className="text-sm text-slate">Drag the pin across an edge to mark the exact point.</p>}
      </div>
      </div>
      <div className="order-1 min-w-0 lg:order-2">
        <MapFrame show={show} one={!!selected} banner={banner}>
          <FenceMap className="fence-map" fences={allFences} selected={selected} focus={focus} person={fix && { ...fix, side: v?.accurate ? v.side : null }} trail={trail} crossings={passes} follow={live && on} onPersonDrag={live ? undefined : move} onPick={live ? undefined : move} />
        </MapFrame>
      </div>
    </div>
  );
}
