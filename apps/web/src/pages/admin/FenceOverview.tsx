import { lazy, Suspense, useMemo, useState } from "react";
import { Link } from "react-router-dom";
import clsx from "clsx";
import { SearchBox } from "../../components/kit";
import { Alert, Badge, Card, Empty, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { useAdmin } from "./shared";

const FenceMap = lazy(() => import("../../components/geofence/FenceMap"));
interface Row { tenantId: number; tenantName: string; isDemo: boolean; id: number | null; name: string; building: string | null; latitude: number; longitude: number; radiusM: number; status: string }

/** Where the staff of every hospital may clock in. */
export default function FenceOverview() {
  const q = useAdmin<Row[]>("/attendance-locations");
  const [term, setTerm] = useState("");
  const [picked, setPicked] = useState<string | null>(null);
  const [focus, setFocus] = useState<{ n: number; on: "all" | "selected" }>({ n: 0, on: "all" });
  const rows = useMemo(() => (q.data ?? []).filter((r) => r.tenantName.toLowerCase().includes(term.trim().toLowerCase())), [q.data, term]);
  const hospitals = useMemo(() => [...new Map(rows.map((r) => [r.tenantId, r])).values()], [rows]);
  const fences = useMemo(() => rows.filter((r) => r.id).map((r) => ({ id: r.id!, key: String(r.id), name: r.name, caption: r.tenantName, latitude: Number(r.latitude), longitude: Number(r.longitude), radiusM: r.radiusM, active: r.status === "ACTIVE" })), [rows]);
  if (q.isLoading) return <Spinner />;
  if (!q.data) return <Alert tone="error">{errorMessage(q.error)}</Alert>;
  return (
    <>
      <PageHeader title="Attendance areas" description="Every hospital's clock-in areas. Open a hospital to add, move, resize or test one." />
      <div className="grid gap-4 lg:grid-cols-[340px_minmax(0,1fr)]">
        <Card className="lg:max-h-[640px] lg:overflow-y-auto">
          <SearchBox value={term} onChange={setTerm} placeholder="Find a hospital" />
          {hospitals.length === 0 ? <Empty title="No hospitals yet" /> : <ul className="mt-4 flex flex-col divide-y divide-line">
            {hospitals.map((h) => {
              const own = rows.filter((r) => r.tenantId === h.tenantId && r.id);
              return (
                <li key={h.tenantId} className="py-3">
                  <div className="flex items-start justify-between gap-2"><Link className="font-semibold text-navy hover:underline" to={`/admin/tenants/${h.tenantId}?tab=areas`}>{h.tenantName}</Link>{h.isDemo && <Badge tone="gold">demo</Badge>}</div>
                  {own.length === 0 ? <p className="text-sm text-danger">No area set, so nobody can clock in</p> : <ul className="mt-1">{own.map((a) => <li key={a.id}><button className={clsx("w-full rounded-lg px-2 py-1.5 text-left text-sm hover:bg-cloud", picked === String(a.id) && "bg-cloud font-semibold")} onClick={() => { setPicked(String(a.id)); setFocus((f) => ({ n: f.n + 1, on: "selected" })); }}>{a.name}, {a.radiusM} m{a.status !== "ACTIVE" && <span className="text-slate"> (off)</span>}</button></li>)}</ul>}
                </li>
              );
            })}
          </ul>}
        </Card>
        <Suspense fallback={<Spinner />}><FenceMap className="h-[420px] rounded-2xl lg:h-[640px]" fences={fences} selected={picked} onSelect={setPicked} focus={focus} /></Suspense>
      </div>
    </>
  );
}
