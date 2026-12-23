import { LocateFixed } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { areaText, distanceText, locationProblem, type Point } from "../../lib/geofence";
import { Alert, Button, Dialog } from "../ui";
import { useToast } from "../kit";

const COMMON = [50, 100, 150, 200, 300];

/** Reads where the person is standing, asks how many metres the area should reach, then hands both over. Nothing changes if they cancel. */
export function HereButton({ radiusM, onSet, className, variant }: { radiusM?: number; onSet: (p: Point, radiusM: number) => void; className?: string; variant?: "secondary" }) {
  const toast = useToast();
  const [locating, setLocating] = useState(false);
  const [here, setHere] = useState<(Point & { accuracy: number }) | null>(null);
  const [radius, setRadius] = useState("");
  const box = useRef<HTMLInputElement>(null);
  // The dialog puts focus on its close button when it opens; the radius is what the person came to type.
  useEffect(() => {
    if (!here) return;
    const t = setTimeout(() => box.current?.select(), 60);
    return () => clearTimeout(t);
  }, [here]);
  const metres = Number(radius);
  const valid = Number.isInteger(metres) && metres >= 10 && metres <= 5000;

  const locate = () => {
    if (!navigator.geolocation) return toast({ tone: "error", title: "This device cannot share its location" });
    setLocating(true);
    navigator.geolocation.getCurrentPosition(
      (g) => {
        setLocating(false);
        setRadius(radiusM ? String(radiusM) : "");
        setHere({ latitude: Number(g.coords.latitude.toFixed(7)), longitude: Number(g.coords.longitude.toFixed(7)), accuracy: g.coords.accuracy });
      },
      (e) => {
        setLocating(false);
        toast({ tone: "error", title: "Location not available", body: locationProblem(e) });
      },
      { enableHighAccuracy: true, timeout: 20_000, maximumAge: 0 },
    );
  };
  const done = () => {
    if (!here || !valid) return;
    onSet({ latitude: here.latitude, longitude: here.longitude }, metres);
    setHere(null);
  };

  return (
    <>
      <Button type="button" variant={variant} className={className} loading={locating} onClick={locate}>{!locating && <LocateFixed className="size-5" aria-hidden />}Use my current location</Button>
      <Dialog open={!!here} onClose={() => setHere(null)} title="How far should the area reach?"
        footer={<><Button type="button" variant="secondary" onClick={() => setHere(null)}>Cancel</Button><Button type="button" disabled={!valid} onClick={done}>Show it on the map</Button></>}>
        {here && (
          <div className="flex flex-col gap-4">
            <p>The centre is where you are now, accurate to about {distanceText(here.accuracy)}.</p>
            {here.accuracy > 50 && <Alert tone="warning">That is not very exact. Go outside and try again, or drag the pin to the right place on the map.</Alert>}
            <div>
              <label htmlFor="here-radius" className="mb-1.5 block text-sm font-medium">Radius in metres</label>
              <input id="here-radius" ref={box} type="number" inputMode="numeric" min={10} max={5000} step={1} className="input num text-lg font-bold" placeholder="100" value={radius}
                aria-describedby="here-radius-help" onChange={(e) => setRadius(e.target.value)} onKeyDown={(e) => { if (e.key === "Enter") { e.preventDefault(); done(); } }} />
              <p id="here-radius-help" className="mt-1.5 text-sm text-slate">{valid ? `Covers ${areaText(metres)}, ${distanceText(metres * 2)} from edge to edge.` : "From 10 to 5,000 metres, measured from where you stand."}</p>
            </div>
            <div className="flex flex-wrap gap-2">{COMMON.map((m) => <Button key={m} type="button" size="sm" variant="secondary" aria-pressed={metres === m} onClick={() => setRadius(String(m))}>{m} m</Button>)}</div>
          </div>
        )}
      </Dialog>
    </>
  );
}
