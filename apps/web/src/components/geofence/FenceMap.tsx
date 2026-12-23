import L from "leaflet";
import "leaflet/dist/leaflet.css";
import { useEffect, useRef } from "react";
import { metresBetween, pointAt, type Fence, type Fix, type Point, type Side } from "../../lib/geofence";

export interface MapFence extends Fence {
  key: string;
  active: boolean;
  caption?: string;
}

export interface Crossing extends Point {
  side: Side;
}

const ll = (p: Point): L.LatLngTuple => [p.latitude, p.longitude];
const pt = (l: L.LatLng): Point => ({ latitude: l.lat, longitude: l.wrap().lng });
const icon = (cls: string, size: number, html = "") => L.divIcon({ className: "", html: `<span class="${cls}">${html}</span>`, iconSize: [size, size], iconAnchor: [size / 2, size / 2] });

/**
 * Circles on a street map. The selected one can be moved by its centre and resized by its edge; while testing, the person
 * and the way they walked are drawn instead. Everything drawn comes from the props.
 */
export default function FenceMap({ fences, selected, editable, onSelect, onMove, onResize, onPick, person, trail, crossings, follow, onPersonDrag, focus, className }: {
  fences: MapFence[];
  selected: string | null;
  editable?: boolean;
  onSelect?: (key: string) => void;
  onMove?: (p: Point) => void;
  onResize?: (radiusM: number) => void;
  /** A click on empty map. */
  onPick?: (p: Point) => void;
  person?: (Fix & { side: Side | null }) | null;
  trail?: (Point & { side: Side })[];
  crossings?: Crossing[];
  follow?: boolean;
  onPersonDrag?: (p: Point) => void;
  /** Change the number to show every area, or the selected one, again. */
  focus: { n: number; on: "all" | "selected" };
  className?: string;
}) {
  const box = useRef<HTMLDivElement>(null);
  const map = useRef<L.Map | null>(null);
  const layers = useRef<{ fences: L.LayerGroup; handles: L.LayerGroup; walk: L.LayerGroup; person: L.LayerGroup } | null>(null);
  const cb = useRef({ onSelect, onMove, onResize, onPick, onPersonDrag });
  const dragging = useRef(false);
  const data = useRef({ fences, selected });
  useEffect(() => {
    cb.current = { onSelect, onMove, onResize, onPick, onPersonDrag };
    data.current = { fences, selected };
  });

  useEffect(() => {
    const m = L.map(box.current!, { zoomControl: false, attributionControl: true }).setView([9.06, 7.49], 6);
    L.control.zoom({ position: "bottomright" }).addTo(m);
    L.control.scale({ imperial: false, position: "bottomleft" }).addTo(m);
    L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, attribution: '&copy; <a href="https://www.openstreetmap.org/copyright" target="_blank" rel="noreferrer">OpenStreetMap</a> contributors' }).addTo(m);
    m.on("click", (e) => cb.current.onPick?.(pt(e.latlng)));
    layers.current = { fences: L.layerGroup().addTo(m), handles: L.layerGroup().addTo(m), walk: L.layerGroup().addTo(m), person: L.layerGroup().addTo(m) };
    map.current = m;
    const size = new ResizeObserver(() => m.invalidateSize());
    size.observe(box.current!);
    return () => {
      size.disconnect();
      m.remove();
      map.current = null;
    };
  }, []);

  useEffect(() => {
    if (dragging.current) return;
    const { fences: g, handles } = layers.current!;
    g.clearLayers();
    handles.clearLayers();
    for (const f of fences) {
      const on = f.key === selected;
      const colour = !f.active ? "#64748b" : on ? "#0d9488" : "#1d4ed8";
      const circle = L.circle(ll(f), { radius: f.radiusM, color: colour, weight: on ? 3 : 2, fillColor: colour, fillOpacity: on ? 0.2 : 0.1, dashArray: f.active ? undefined : "6 6", bubblingMouseEvents: false }).addTo(g);
      const name = document.createElement("span");
      name.textContent = f.caption ? `${f.caption}: ${f.name}` : f.name;
      circle.bindTooltip(name, { direction: "top", permanent: on, className: "fence-label", offset: [0, -14], interactive: false });
      circle.on("click", (e) => (cb.current.onPick && on ? cb.current.onPick(pt(e.latlng)) : cb.current.onSelect?.(f.key)));
      if (!on || !editable) {
        L.marker(ll(f), { icon: icon(`fence-dot${f.active ? "" : " fence-dot-off"}`, 14), title: f.name, keyboard: false }).on("click", () => cb.current.onSelect?.(f.key)).addTo(g);
        continue;
      }
      const centre = L.marker(ll(f), { icon: icon("fence-centre", 36, "<i></i>"), draggable: true, title: "Drag to move the area", zIndexOffset: 500 }).addTo(handles);
      const edge = L.marker(ll(pointAt(f, f.radiusM, 90)), { icon: icon("fence-edge", 28, "<i></i>"), draggable: true, title: "Drag to resize the area", zIndexOffset: 600 }).addTo(handles);
      centre.on("dragstart", () => { dragging.current = true; });
      centre.on("drag", () => {
        const c = pt(centre.getLatLng());
        circle.setLatLng(centre.getLatLng());
        edge.setLatLng(ll(pointAt(c, circle.getRadius(), 90)));
      });
      centre.on("dragend", () => { dragging.current = false; cb.current.onMove?.(pt(centre.getLatLng())); });
      const reach = () => Math.min(5000, Math.max(10, Math.round(metresBetween(pt(circle.getLatLng()), pt(edge.getLatLng())))));
      edge.on("dragstart", () => { dragging.current = true; });
      edge.on("drag", () => circle.setRadius(reach()));
      edge.on("dragend", () => { dragging.current = false; cb.current.onResize?.(reach()); });
    }
  }, [fences, selected, editable]);

  useEffect(() => {
    const g = layers.current!.walk;
    g.clearLayers();
    const t = trail ?? [];
    for (let i = 1; i < t.length; i++) L.polyline([ll(t[i - 1]), ll(t[i])], { color: t[i].side === "IN" ? "#059669" : "#dc2626", weight: 5, opacity: 0.85, interactive: false }).addTo(g);
    (crossings ?? []).forEach((c, i) => L.marker(ll(c), { icon: icon(`fence-cross ${c.side === "IN" ? "fence-cross-in" : "fence-cross-out"}`, 26, String(i + 1)), title: c.side === "IN" ? "Entered here" : "Left here", keyboard: false }).addTo(g));
  }, [trail, crossings]);

  const canDrag = !!onPersonDrag;
  useEffect(() => {
    if (dragging.current) return;
    const g = layers.current!.person;
    g.clearLayers();
    if (!person) return;
    const colour = person.side === "IN" ? "#059669" : person.side === "OUT" ? "#dc2626" : "#2563eb";
    if (person.accuracyM > 0) L.circle(ll(person), { radius: person.accuracyM, color: colour, weight: 1, fillColor: colour, fillOpacity: 0.12, interactive: false }).addTo(g);
    const me = L.marker(ll(person), { icon: icon(`fence-person ${person.side === "IN" ? "fence-person-in" : person.side === "OUT" ? "fence-person-out" : ""}`, 26), draggable: canDrag, title: canDrag ? "Drag to test another spot" : "You are here", zIndexOffset: 900 }).addTo(g);
    // Redrawing replaces the marker, so a drag reports as it goes and is only redrawn once it ends.
    me.on("dragstart", () => { dragging.current = true; });
    me.on("drag", () => cb.current.onPersonDrag?.(pt(me.getLatLng())));
    me.on("dragend", () => { dragging.current = false; cb.current.onPersonDrag?.(pt(me.getLatLng())); });
    if (follow && !map.current!.getBounds().pad(-0.25).contains(ll(person))) map.current!.panTo(ll(person));
  }, [person, follow, canDrag]);

  const ready = fences.length > 0;
  useEffect(() => {
    const { fences: all, selected: key } = data.current;
    const show = focus.on === "selected" ? all.filter((f) => f.key === key) : all;
    if (show.length === 0) return;
    const b = L.latLngBounds([]);
    show.forEach((f) => b.extend(L.latLng(ll(f)).toBounds(f.radiusM * 2)));
    map.current!.fitBounds(b, { padding: [40, 40], maxZoom: 18, animate: !window.matchMedia?.("(prefers-reduced-motion: reduce)").matches });
  }, [focus, ready]);

  return <div ref={box} className={className} role="application" aria-label="Map of attendance areas" />;
}
