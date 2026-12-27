import { useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Download } from "lucide-react";
import { Fragment, useEffect, useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Table, Th, addDays, today, useCan } from "../../components/kit";
import { Alert, Button, Card, PageHeader, Spinner, Stat } from "../../components/ui";
import { errorMessage, get } from "../../lib/api";
import { date, dateTime, money, titleCase } from "../../lib/format";
import { percent, priceInsights, type Pricing } from "../../lib/priceInsights";
import { PricingReport } from "./PricingReport";
import { useBranches } from "./Team";
import { CloseTill } from "./Till";
import { PdfButtons } from "../../components/PdfButtons";
import { reportPdf, type DocBlock, type DocSpec } from "../../lib/pdf";

// ------------------------------------------------------------------ data

interface BranchFigures {
  id: number; code: string; name: string; status: string; headOffice: boolean; staff: number;
  salesCount?: number; salesTotal?: number; netSales?: number; tax?: number; discounts?: number; cost?: number; grossProfit?: number;
  creditSales?: number; returns?: number; cancelledCount?: number; cancelledTotal?: number; customers?: number; moneyIn?: number;
  products?: number; outOfStock?: number; lowStock?: number; units?: number; stockValue?: number;
  receipts?: number; purchasesReceived?: number; expenseCount?: number; expenses?: number; activity?: number;
  bargained?: number; bargainedLines?: number;
}
interface StaffFigures {
  userId: number; fullName: string; status: string; owner: boolean; roles: string | null; branches: string | null; acrossBranches?: boolean;
  lastLoginAt: string | null; salesCount?: number; salesTotal?: number; grossProfit?: number; discounts?: number; returns?: number; lastSaleAt?: string;
  cancelledCount?: number; cancelledTotal?: number; moneyIn?: number; activity?: number; signIns?: number; failedSignIns?: number; lastActivityAt?: string;
  voids?: number; voidValue?: number; reprints?: number; flags?: number; tillsClosed?: number; tillsShort?: number; tillShortage?: number; tillVariance?: number;
  bargained?: number; bargainedLines?: number;
}
interface CustomerFigures {
  id: number; code: string; name: string; phone: string | null; visits: number; total: number; onCredit: number; firstVisit: string; lastVisit: string; branches: number;
  productCount: number; products: { productId: number; name: string; unitCode: string; quantity: number; amount: number; times: number }[];
}
interface TillRow {
  id: number; branchId: number; branchName: string; userId: number; fullName: string; status: "OPEN" | "CLOSED"; openedAt: string; closedAt: string | null;
  openingFloat: number; autoOpened: boolean; cashSales: number | null; cashReceived: number | null; cashPaidOut: number | null; cancelledCash: number | null;
  expectedCash: number | null; countedCash: number | null; variance: number | null; notes: string | null;
}
interface FlagRow { id: number; action: string; summary: string; actorName: string; userId: number | null; branchId: number | null; branchName: string | null; entityType: string; entityId: string | null; createdAt: string }
interface Overview {
  from: string; to: string;
  sections: { sales: boolean; stock: boolean; purchasing: boolean; expenses: boolean; costs: boolean; activity: boolean };
  branches: BranchFigures[];
  totals: Partial<Record<keyof BranchFigures, number>>;
  daily?: { day: string; branchId: number; salesCount: number; salesTotal: number; grossProfit?: number }[];
  staff?: StaffFigures[];
  products?: { id: number; name: string; sku: string; unitCode: string; quantity: number; salesTotal: number; netSales: number; grossProfit?: number; salesCount: number; customers?: number; bargained?: number }[];
  productsByQuantity?: { id: number; name: string; sku: string; unitCode: string; quantity: number; salesTotal: number; salesCount: number }[];
  customers?: CustomerFigures[];
  walkIn?: { visits: number; total: number };
  warehouse?: { warehouses: number; units: number; value: number; transfersReceived: number; transferShortages: number };
  pricing?: Pricing;
  payments?: { method: string; branchId: number; count: number; amount: number }[];
  movements?: { branchId: number; movementType: string; count: number; quantity: number; value?: number }[];
  tills?: TillRow[];
  flags?: FlagRow[];
}

const n = (v: unknown) => Number(v ?? 0);
const count = (v: unknown) => n(v).toLocaleString();
const pct = (part: number, whole: number) => (whole ? `${((part / whole) * 100).toFixed(1)}%` : "—");

/** Fixed categorical order (validated for colour-blind separation). A branch keeps its colour whatever is filtered. */
const SERIES = ["#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#008a17", "#6a4ce2", "#ec4647"];
const OTHER = "#94a3b8";

const MOVEMENTS: Record<string, string> = {
  OPENING: "Opening stock", PURCHASE_RECEIPT: "Received from suppliers", PURCHASE_RETURN: "Returned to suppliers", SALE: "Sold",
  SALE_RETURN: "Returned by customers", SALE_CANCEL: "Put back from cancelled sales", TRANSFER_OUT: "Sent from the warehouse", TRANSFER_IN: "Received from the warehouse",
  ADJUSTMENT_IN: "Adjusted up", ADJUSTMENT_OUT: "Adjusted down", DAMAGE: "Damaged or lost", STOCKTAKE: "Stock count corrections",
};

export function downloadCsv(filename: string, header: string[], rows: (string | number | null | undefined)[][]) {
  const cell = (v: string | number | null | undefined) => {
    const s = v == null ? "" : String(v);
    const safe = /^[=+\-@]/.test(s) && !/^-?\d/.test(s) ? `'${s}` : s; // keep spreadsheet formulas out
    return /[",\n]/.test(safe) ? `"${safe.replace(/"/g, '""')}"` : safe;
  };
  const csv = [header, ...rows].map((r) => r.map(cell).join(",")).join("\r\n");
  const url = URL.createObjectURL(new Blob(["﻿" + csv], { type: "text/csv;charset=utf-8" }));
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

// ------------------------------------------------------------------ periods

function periods() {
  const t = today();
  const d = new Date(t + "T00:00:00");
  const iso = (x: Date) => `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, "0")}-${String(x.getDate()).padStart(2, "0")}`;
  const monday = addDays(t, -((d.getDay() + 6) % 7));
  const firstOfMonth = iso(new Date(d.getFullYear(), d.getMonth(), 1));
  return {
    today: { label: "Today", from: t, to: t },
    yesterday: { label: "Yesterday", from: addDays(t, -1), to: addDays(t, -1) },
    week: { label: "This week", from: monday, to: t },
    month: { label: "This month", from: firstOfMonth, to: t },
    lastMonth: { label: "Last month", from: iso(new Date(d.getFullYear(), d.getMonth() - 1, 1)), to: addDays(firstOfMonth, -1) },
    d30: { label: "Last 30 days", from: addDays(t, -29), to: t },
    year: { label: "This year", from: iso(new Date(d.getFullYear(), 0, 1)), to: t },
  };
}

// ------------------------------------------------------------------ page

export function Reports() {
  const [params, setParams] = useSearchParams();
  const presets = useMemo(periods, []);
  const from = params.get("from") ?? presets.month.from;
  const to = params.get("to") ?? presets.month.to;
  const branchId = params.get("branchId") ?? "";
  const section = params.get("section");
  const set = (patch: Record<string, string>) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v ? next.set(k, v) : next.delete(k)));
    setParams(next, { replace: true });
  };
  const preset = Object.entries(presets).find(([, p]) => p.from === from && p.to === to)?.[0] ?? "custom";
  const all = useBranches();
  const report = useQuery({
    queryKey: ["report", from, to, branchId],
    queryFn: () => get<Overview>(`/api/reports/overview?from=${from}&to=${to}${branchId ? `&branchId=${branchId}` : ""}`),
  });
  const colour = useMemo(() => {
    const ids = (all.data ?? []).map((b) => b.id);
    return (id: number) => { const i = ids.indexOf(id); return i >= 0 && i < SERIES.length ? SERIES[i] : OTHER; };
  }, [all.data]);
  const r = report.data;
  useEffect(() => {
    if (!section || !r) return;
    // Sections above may still be growing (the chart measures itself), so scroll again once they settle.
    const go = () => document.getElementById(section)?.scrollIntoView({ block: "start" });
    const timers = [setTimeout(go, 50), setTimeout(go, 500)];
    return () => timers.forEach(clearTimeout);
  }, [section, r]);
  const shown = (r?.branches ?? []).filter((b) => b.status !== "INACTIVE" || n(b.salesCount) > 0 || n(b.units) > 0);
  const branchName = (id: number) => r?.branches.find((b) => b.id === id)?.name ?? all.data?.find((b) => b.id === id)?.name ?? `Branch ${id}`;

  return (
    <>
      <PageHeader title="Reports" description="How each branch, each member of staff and each product is doing, for any period."
        actions={r && <PdfButtons source={() => reportPdf(overviewDoc(r, branchName))} printLabel="Print report" />} />
      <div className="mb-6 flex flex-wrap items-center gap-2">
        <select className="input w-auto" aria-label="Period" value={preset} onChange={(e) => { const p = presets[e.target.value as keyof typeof presets]; if (p) set({ from: p.from, to: p.to }); }}>
          {Object.entries(presets).map(([k, p]) => <option key={k} value={k}>{p.label}</option>)}
          <option value="custom">Custom dates</option>
        </select>
        <input type="date" aria-label="From" className="input w-auto" value={from} max={to} onChange={(e) => set({ from: e.target.value })} />
        <span className="text-slate">to</span>
        <input type="date" aria-label="To" className="input w-auto" value={to} min={from} max={today()} onChange={(e) => set({ to: e.target.value })} />
        {(all.data?.length ?? 0) > 1 && (
          <select className="input w-auto" aria-label="Branch" value={branchId} onChange={(e) => set({ branchId: e.target.value })}>
            <option value="">All my branches</option>
            {all.data?.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
          </select>
        )}
      </div>

      {report.isLoading ? <Spinner /> : report.isError ? <Alert tone="error">{errorMessage(report.error)}</Alert> : r && (
        <div className="space-y-6">
          <Headline r={r} />
          <BranchTable r={r} rows={shown} colour={colour} onPick={(id) => set({ branchId: String(id) })} />
          {r.sections.sales && r.daily && <SalesChart r={r} colour={colour} branchName={branchName} />}
          {r.pricing && <PricingReport pricing={r.pricing} from={r.from} to={r.to} />}
          {r.sections.sales && r.staff && <StaffTable r={r} />}
          {r.sections.sales && (
            <div className="grid gap-6 xl:grid-cols-2">
              {r.products && <BestSellers r={r} />}
              {r.productsByQuantity && <MostSold r={r} />}
            </div>
          )}
          {r.sections.sales && r.customers && <TopCustomers r={r} />}
          {r.sections.sales && r.payments && <Payments r={r} colour={colour} branchName={branchName} />}
          {r.sections.stock && r.movements && <Movements r={r} rows={shown} />}
          {r.flags && <LossPreventionCard r={r} />}
          {r.tills && <Tills r={r} />}
        </div>
      )}
    </>
  );
}

function Headline({ r }: { r: Overview }) {
  const t = r.totals;
  const s = r.sections;
  return (
    <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
      {s.sales && <Stat label="Sales" value={money(t.salesTotal)} hint={`${count(t.salesCount)} sales · average ${money(n(t.salesCount) ? n(t.salesTotal) / n(t.salesCount) : 0)}`} />}
      {s.sales && s.costs && <Stat label="Gross profit" value={money(t.grossProfit)} tone="green" hint={n(r.pricing?.totals.noCostLines) > 0 ? `Too high: ${money(r.pricing?.totals.noCostSales)} of sales have no cost price yet` : `${pct(n(t.grossProfit), n(t.netSales))} of sales before VAT`} />}
      {s.sales && <Stat label="Money received" value={money(t.moneyIn)} hint={n(t.creditSales) > 0 ? `${money(t.creditSales)} sold on credit` : "Cash, transfer, card and customer payments"} />}
      {s.sales && <Stat label="Cancelled sales" value={count(t.cancelledCount)} tone={n(t.cancelledCount) > 0 ? "red" : undefined} hint={n(t.cancelledCount) > 0 ? `${money(t.cancelledTotal)} cancelled` : "None in this period"} />}
      {s.expenses && <Stat label="Expenses" value={money(t.expenses)} hint={`${count(t.expenseCount)} recorded`} />}
      {s.purchasing && <Stat label="Stock received" value={money(t.purchasesReceived)} hint={`${count(t.receipts)} deliveries from suppliers`} />}
      {s.stock && s.costs && <Stat label="Stock value now" value={money(t.stockValue)} hint={`${count(t.units)} units in stock`} />}
      {s.stock && <Stat label="Needs re-ordering now" value={count(n(t.outOfStock) + n(t.lowStock))} tone={n(t.outOfStock) > 0 ? "red" : undefined}
        hint={`${count(t.outOfStock)} out of stock · ${count(t.lowStock)} low`} />}
      {s.sales && r.productsByQuantity?.[0] && <Stat label="Most sold item" value={<span className="text-lg">{r.productsByQuantity[0].name}</span>}
        hint={`${count(r.productsByQuantity[0].quantity)} ${r.productsByQuantity[0].unitCode} in ${count(r.productsByQuantity[0].salesCount)} sales · ${money(r.productsByQuantity[0].salesTotal)}`} />}
      {s.sales && r.customers?.[0] && <Stat label="Best customer" value={<span className="text-lg">{r.customers[0].name}</span>}
        hint={`${money(r.customers[0].total)} in ${count(r.customers[0].visits)} visit${n(r.customers[0].visits) === 1 ? "" : "s"}${r.customers[0].products[0] ? ` · mostly ${r.customers[0].products[0].name}` : ""}`} />}
      {s.sales && <Stat label="Given away in bargaining" value={money(t.bargained)} tone={n(t.bargained) > 0 ? "gold" : undefined}
        hint={n(t.bargainedLines) ? `${count(t.bargainedLines)} item${n(t.bargainedLines) === 1 ? "" : "s"} sold below the list price` : "Everything sold at the list price"} />}
      {r.warehouse && <Stat label="In the warehouse" value={money(r.warehouse.value)}
        hint={`${count(r.warehouse.units)} units · not in the shop figures${n(r.warehouse.transferShortages) ? ` · ${money(r.warehouse.transferShortages)} missing on arrival` : ""}`} />}
    </div>
  );
}

function Swatch({ colour }: { colour: string }) {
  return <span className="inline-block size-2.5 shrink-0 rounded-sm" style={{ background: colour }} aria-hidden />;
}

function BranchTable({ r, rows, colour, onPick }: { r: Overview; rows: BranchFigures[]; colour: (id: number) => string; onPick: (id: number) => void }) {
  const s = r.sections;
  const t = r.totals;
  const cols: { key: string; label: string; value: (b: Partial<BranchFigures>) => string; csv: (b: Partial<BranchFigures>) => string | number; on: boolean; tone?: (b: Partial<BranchFigures>) => string | undefined }[] = [
    { key: "sales", label: "Sales", value: (b) => money(b.salesTotal), csv: (b) => n(b.salesTotal), on: s.sales },
    { key: "count", label: "No. of sales", value: (b) => count(b.salesCount), csv: (b) => n(b.salesCount), on: s.sales },
    { key: "avg", label: "Average sale", value: (b) => money(n(b.salesCount) ? n(b.salesTotal) / n(b.salesCount) : 0), csv: (b) => (n(b.salesCount) ? (n(b.salesTotal) / n(b.salesCount)).toFixed(2) : 0), on: s.sales },
    { key: "profit", label: "Gross profit", value: (b) => money(b.grossProfit), csv: (b) => n(b.grossProfit), on: s.sales && s.costs },
    { key: "margin", label: "Margin", value: (b) => pct(n(b.grossProfit), n(b.netSales)), csv: (b) => pct(n(b.grossProfit), n(b.netSales)), on: s.sales && s.costs },
    { key: "disc", label: "Discounts", value: (b) => money(b.discounts), csv: (b) => n(b.discounts), on: s.sales },
    { key: "bargain", label: "Bargained off list", value: (b) => (n(b.bargained) ? money(b.bargained) : "—"), csv: (b) => n(b.bargained), on: s.sales },
    { key: "cancel", label: "Cancelled", value: (b) => (n(b.cancelledCount) ? `${count(b.cancelledCount)} · ${money(b.cancelledTotal)}` : "—"), csv: (b) => n(b.cancelledTotal), on: s.sales, tone: (b) => (n(b.cancelledCount) ? "text-danger" : undefined) },
    { key: "in", label: "Money received", value: (b) => money(b.moneyIn), csv: (b) => n(b.moneyIn), on: s.sales },
    { key: "exp", label: "Expenses", value: (b) => money(b.expenses), csv: (b) => n(b.expenses), on: s.expenses },
    { key: "recv", label: "Stock received", value: (b) => money(b.purchasesReceived), csv: (b) => n(b.purchasesReceived), on: s.purchasing },
    { key: "value", label: "Stock value", value: (b) => money(b.stockValue), csv: (b) => n(b.stockValue), on: s.stock && s.costs },
    { key: "attn", label: "Out / low", value: (b) => `${count(b.outOfStock)} / ${count(b.lowStock)}`, csv: (b) => `${n(b.outOfStock)}/${n(b.lowStock)}`, on: s.stock, tone: (b) => (n(b.outOfStock) ? "text-danger" : undefined) },
    { key: "act", label: "Actions logged", value: (b) => count(b.activity), csv: (b) => n(b.activity), on: s.activity },
  ];
  const on = cols.filter((c) => c.on);
  const exportCsv = () => downloadCsv(`branches-${r.from}-to-${r.to}.csv`, ["Branch", ...on.map((c) => c.label), "Staff"],
    rows.map((b) => [b.name, ...on.map((c) => c.csv(b)), b.staff]));
  return (
    <Card title="Branches side by side" description={`${date(r.from)} to ${date(r.to)}. Select a branch to see only its figures.`}
      actions={<Button variant="secondary" size="sm" onClick={exportCsv}><Download className="size-4" />CSV</Button>}>
      <Table head={<><Th>Branch</Th>{on.map((c) => <Th key={c.key} right>{c.label}</Th>)}<Th right>Staff</Th><Th /></>}>
        {rows.map((b) => (
          <tr key={b.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => onPick(b.id)}>
            <td><span className="flex items-center gap-2 font-semibold text-navy"><Swatch colour={colour(b.id)} />{b.name}</span>{b.status !== "ACTIVE" && <span className="text-xs text-slate">{b.status === "RESERVED" ? "Not trading yet" : "Closed"}</span>}</td>
            {on.map((c) => <td key={c.key} className={clsx("num whitespace-nowrap text-right", c.tone?.(b))}>{c.value(b)}</td>)}
            <td className="num text-right">{count(b.staff)}</td>
            <td onClick={(e) => e.stopPropagation()}>{s.activity && <Link to={`/app/activity?branchId=${b.id}&from=${r.from}&to=${r.to}`} className="text-sm font-semibold text-emerald-600 hover:underline">Activity</Link>}</td>
          </tr>
        ))}
        {rows.length > 1 && (
          <tr className="bg-cloud/70 font-bold">
            <td>All branches</td>
            {on.map((c) => <td key={c.key} className="num whitespace-nowrap text-right">{c.value(t as Partial<BranchFigures>)}</td>)}
            <td /><td />
          </tr>
        )}
      </Table>
    </Card>
  );
}

// ------------------------------------------------------------------ sales chart

type Bucket = { key: string; label: string; byBranch: Map<number, number>; total: number; count: number };

function buckets(r: Overview): { list: Bucket[]; unit: string } {
  const days = Math.round((new Date(r.to).getTime() - new Date(r.from).getTime()) / 86400000) + 1;
  const unit = days > 92 ? "month" : days > 31 ? "week" : "day";
  const keyOf = (iso: string) => {
    if (unit === "month") return iso.slice(0, 7);
    if (unit === "week") { const d = new Date(iso + "T00:00:00"); return addDays(iso, -((d.getDay() + 6) % 7)); }
    return iso;
  };
  const map = new Map<string, Bucket>();
  for (let d = r.from; d <= r.to; d = addDays(d, 1)) {
    const k = keyOf(d);
    if (!map.has(k)) {
      const label = unit === "month" ? new Date(k + "-01T00:00:00").toLocaleDateString(undefined, { month: "short", year: "2-digit" })
        : new Date(k + "T00:00:00").toLocaleDateString(undefined, { day: "numeric", month: "short" });
      map.set(k, { key: k, label: unit === "week" ? `Week of ${label}` : label, byBranch: new Map(), total: 0, count: 0 });
    }
  }
  for (const row of r.daily ?? []) {
    const b = map.get(keyOf(row.day));
    if (!b) continue;
    b.byBranch.set(row.branchId, (b.byBranch.get(row.branchId) ?? 0) + n(row.salesTotal));
    b.total += n(row.salesTotal);
    b.count += n(row.salesCount);
  }
  return { list: [...map.values()], unit };
}

function SalesChart({ r, colour, branchName }: { r: Overview; colour: (id: number) => string; branchName: (id: number) => string }) {
  const [hover, setHover] = useState<number | null>(null);
  const [table, setTable] = useState(false);
  const { list, unit } = useMemo(() => buckets(r), [r]);
  const branchIds = useMemo(() => [...new Set((r.daily ?? []).map((d) => d.branchId))].sort((a, b) => r.branches.findIndex((x) => x.id === a) - r.branches.findIndex((x) => x.id === b)), [r]);
  const max = Math.max(1, ...list.map((b) => b.total));
  const h = hover == null ? null : list[hover];
  const best = list.reduce<Bucket | null>((m, b) => (!m || b.total > m.total ? b : m), null);
  return (
    <Card title={`Sales by ${unit}`} description={best && best.total > 0 ? `Busiest ${unit}: ${best.label} with ${money(best.total)}.` : "No sales in this period."}
      actions={<button className="text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setTable(!table)}>{table ? "Show chart" : "Show as table"}</button>}>
      {branchIds.length > 1 && (
        <div className="mb-3 flex flex-wrap gap-x-4 gap-y-1 text-sm text-slate">
          {branchIds.map((id) => <span key={id} className="flex items-center gap-1.5"><Swatch colour={colour(id)} />{branchName(id)}</span>)}
        </div>
      )}
      {table ? (
        <Table head={<><Th>{titleCase(unit)}</Th>{branchIds.length > 1 && branchIds.map((id) => <Th key={id} right>{branchName(id)}</Th>)}<Th right>Total</Th><Th right>Sales</Th></>}>
          {list.filter((b) => b.total > 0).map((b) => (
            <tr key={b.key}><td>{b.label}</td>{branchIds.length > 1 && branchIds.map((id) => <td key={id} className="num text-right">{money(b.byBranch.get(id) ?? 0)}</td>)}<td className="num text-right font-semibold">{money(b.total)}</td><td className="num text-right">{count(b.count)}</td></tr>
          ))}
        </Table>
      ) : (
        <div className="relative">
          <div className="flex h-56 items-end gap-[2px] border-b border-line" onMouseLeave={() => setHover(null)} role="img"
            aria-label={`Sales by ${unit}, ${date(r.from)} to ${date(r.to)}. Highest ${best ? money(best.total) : "none"}.`}>
            {list.map((b, i) => (
              <div key={b.key} className="flex h-full min-w-0 flex-1 cursor-default flex-col justify-end" onMouseEnter={() => setHover(i)} onFocus={() => setHover(i)} tabIndex={-1}>
                <div className={clsx("flex flex-col-reverse gap-[2px] overflow-hidden rounded-t transition-opacity", hover != null && hover !== i && "opacity-60")} style={{ height: `${(b.total / max) * 100}%` }}>
                  {branchIds.map((id) => {
                    const v = b.byBranch.get(id) ?? 0;
                    return v > 0 && <div key={id} style={{ height: `${(v / b.total) * 100}%`, background: colour(id) }} />;
                  })}
                </div>
              </div>
            ))}
          </div>
          <div className="mt-1.5 flex justify-between text-xs text-slate"><span>{list[0]?.label}</span><span>{list[list.length - 1]?.label}</span></div>
          {h && (
            <div className="pointer-events-none absolute top-0 z-10 min-w-44 rounded-xl bg-navy px-3 py-2 text-xs text-white shadow-xl"
              style={{ left: `clamp(0px, calc(${((hover! + 0.5) / list.length) * 100}% - 88px), calc(100% - 180px))` }}>
              <p className="font-semibold">{h.label}</p>
              <p className="num">{money(h.total)} · {count(h.count)} sales</p>
              {branchIds.length > 1 && branchIds.map((id) => (h.byBranch.get(id) ?? 0) > 0 && (
                <p key={id} className="num mt-0.5 flex items-center gap-1.5"><Swatch colour={colour(id)} />{branchName(id)}: {money(h.byBranch.get(id))}</p>
              ))}
            </div>
          )}
        </div>
      )}
    </Card>
  );
}

// ------------------------------------------------------------------ staff

function StaffTable({ r }: { r: Overview }) {
  const s = r.sections;
  const rows = r.staff ?? [];
  const exportCsv = () => downloadCsv(`staff-${r.from}-to-${r.to}.csv`,
    ["Name", "Roles", "Branches", "Sales", "No. of sales", "Average sale", ...(s.costs ? ["Gross profit"] : []), "Discounts given", "Bargained off list", "Cancelled sales", "Cancelled value", "Money received", "Till variance", ...(s.activity ? ["Removed before payment", "Value removed", "Reprints", "Red flags", "Actions logged", "Sign-ins", "Failed sign-ins"] : []), "Last signed in"],
    rows.map((u) => [u.fullName, u.owner ? "Owner" : u.roles, u.branches ?? "All branches", n(u.salesTotal), n(u.salesCount), n(u.salesCount) ? (n(u.salesTotal) / n(u.salesCount)).toFixed(2) : 0,
      ...(s.costs ? [n(u.grossProfit)] : []), n(u.discounts), n(u.bargained), n(u.cancelledCount), n(u.cancelledTotal), n(u.moneyIn),
      n(u.tillVariance), ...(s.activity ? [n(u.voids), n(u.voidValue), n(u.reprints), n(u.flags), n(u.activity), n(u.signIns), n(u.failedSignIns)] : []), u.lastLoginAt ?? ""]));
  return (
    <Card title="Staff performance" description="What each person sold, gave away in discounts, cancelled and collected in this period, and how active they were."
      actions={<Button variant="secondary" size="sm" onClick={exportCsv}><Download className="size-4" />CSV</Button>}>
      <Table empty={rows.length === 0 && <p className="py-8 text-center text-slate">No staff in this branch.</p>}
        head={<><Th>Person</Th><Th right>Sales</Th><Th right>No.</Th><Th right>Average</Th>{s.costs && <Th right>Gross profit</Th>}<Th right>Discounts</Th><Th right>Bargained</Th><Th right>Cancelled</Th><Th right>Received</Th><Th right>Till +/−</Th>{s.activity && <Th right>Removed before payment</Th>}{s.activity && <Th right>Reprints</Th>}{s.activity && <Th right>Red flags</Th>}{s.activity && <Th right>Actions</Th>}{s.activity && <Th right>Sign-ins</Th>}<Th>Last active</Th></>}>
        {rows.map((u) => (
          <tr key={u.userId} className={clsx(u.status === "DISABLED" && "opacity-60")}>
            <td>
              <Link to={`/app/activity?userId=${u.userId}&from=${r.from}&to=${r.to}`} className="font-semibold text-navy hover:underline">{u.fullName}</Link>
              <p className="text-xs text-slate">{u.owner ? "Owner" : u.roles ?? "No role"} · {u.branches ?? "All branches"}{u.status === "DISABLED" ? " · disabled" : ""}</p>
            </td>
            <td className="num whitespace-nowrap text-right font-semibold">{money(u.salesTotal)}</td>
            <td className="num text-right">{count(u.salesCount)}</td>
            <td className="num whitespace-nowrap text-right">{money(n(u.salesCount) ? n(u.salesTotal) / n(u.salesCount) : 0)}</td>
            {s.costs && <td className="num whitespace-nowrap text-right">{money(u.grossProfit)}</td>}
            <td className="num whitespace-nowrap text-right">{n(u.discounts) ? money(u.discounts) : "—"}</td>
            <td className="num whitespace-nowrap text-right" title={n(u.bargainedLines) ? `${count(u.bargainedLines)} item(s) sold below the list price` : undefined}>{n(u.bargained) ? money(u.bargained) : "—"}</td>
            <td className={clsx("num whitespace-nowrap text-right", n(u.cancelledCount) > 0 && "font-semibold text-danger")}>{n(u.cancelledCount) ? `${count(u.cancelledCount)} · ${money(u.cancelledTotal)}` : "—"}</td>
            <td className="num whitespace-nowrap text-right">{n(u.moneyIn) ? money(u.moneyIn) : "—"}</td>
            <td className={clsx("num whitespace-nowrap text-right", n(u.tillVariance) < 0 && "font-semibold text-danger")} title={n(u.tillsClosed) ? `${count(u.tillsClosed)} till(s) closed, ${count(u.tillsShort)} short` : undefined}>
              {n(u.tillsClosed) ? (n(u.tillVariance) === 0 ? "Balanced" : money(u.tillVariance)) : "—"}
            </td>
            {s.activity && <td className={clsx("num whitespace-nowrap text-right", n(u.voids) >= 5 && "font-semibold text-danger")}>{n(u.voids) ? `${count(u.voids)} · ${money(u.voidValue)}` : "—"}</td>}
            {s.activity && <td className={clsx("num text-right", n(u.reprints) > 1 && "font-semibold text-danger")}>{n(u.reprints) ? count(u.reprints) : "—"}</td>}
            {s.activity && <td className={clsx("num text-right", n(u.flags) > 0 && "font-semibold text-danger")}>{n(u.flags) ? count(u.flags) : "—"}</td>}
            {s.activity && <td className="num text-right">{count(u.activity)}</td>}
            {s.activity && <td className="num whitespace-nowrap text-right">{count(u.signIns)}{n(u.failedSignIns) > 0 && <span className="text-danger" title="Failed sign-ins"> · {count(u.failedSignIns)} failed</span>}</td>}
            <td className="whitespace-nowrap text-slate">{u.lastActivityAt ? dateTime(u.lastActivityAt) : u.lastLoginAt ? dateTime(u.lastLoginAt) : "Never"}</td>
          </tr>
        ))}
      </Table>
    </Card>
  );
}

// ------------------------------------------------------------------ products, payments, stock

function BestSellers({ r }: { r: Overview }) {
  const rows = r.products ?? [];
  const top = Math.max(1, ...rows.map((p) => n(p.netSales)));
  return (
    <Card title="Biggest earners" description="Products by sales before VAT, after returns.">
      {rows.length === 0 ? <p className="py-6 text-center text-slate">No sales in this period.</p> : (
        <ul className="space-y-3">
          {rows.map((p) => (
            <li key={p.id}>
              <div className="flex items-baseline justify-between gap-3 text-sm">
                <span className="min-w-0 truncate font-medium text-navy">{p.name}</span>
                <span className="num shrink-0 font-semibold">{money(p.netSales)}</span>
              </div>
              <div className="mt-1 flex items-center gap-3">
                <div className="h-2 flex-1 rounded-full bg-cloud"><div className="h-2 rounded-full bg-emerald" style={{ width: `${(n(p.netSales) / top) * 100}%` }} /></div>
                <span className="num w-40 shrink-0 text-right text-xs text-slate">{count(p.quantity)} {p.unitCode}{r.sections.costs && p.grossProfit != null ? ` · ${pct(n(p.grossProfit), n(p.netSales))} margin` : ""}</span>
              </div>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}

function Payments({ r, colour, branchName }: { r: Overview; colour: (id: number) => string; branchName: (id: number) => string }) {
  const rows = r.payments ?? [];
  const methods = [...new Set(rows.map((p) => p.method))];
  const total = rows.reduce((s, p) => s + n(p.amount), 0);
  const branchIds = [...new Set(rows.map((p) => p.branchId))];
  return (
    <Card title="Money received by method" description="Sales paid at the till plus customer payments on account.">
      {rows.length === 0 ? <p className="py-6 text-center text-slate">Nothing received in this period.</p> : (
        <ul className="space-y-3">
          {methods.map((m) => {
            const mine = rows.filter((p) => p.method === m);
            const sum = mine.reduce((s, p) => s + n(p.amount), 0);
            return (
              <li key={m}>
                <div className="flex items-baseline justify-between gap-3 text-sm">
                  <span className="font-medium text-navy">{titleCase(m)} <span className="text-xs font-normal text-slate">{count(mine.reduce((s, p) => s + n(p.count), 0))} payments</span></span>
                  <span className="num font-semibold">{money(sum)} <span className="text-xs font-normal text-slate">{pct(sum, total)}</span></span>
                </div>
                <div className="mt-1 flex h-2 gap-[2px] overflow-hidden rounded-full bg-cloud" title={mine.map((p) => `${branchName(p.branchId)}: ${money(p.amount)}`).join("\n")}>
                  {mine.map((p) => <div key={p.branchId} style={{ width: `${(n(p.amount) / total) * 100}%`, background: branchIds.length > 1 ? colour(p.branchId) : "var(--color-emerald)" }} />)}
                </div>
              </li>
            );
          })}
        </ul>
      )}
    </Card>
  );
}

function Movements({ r, rows }: { r: Overview; rows: BranchFigures[] }) {
  const moves = r.movements ?? [];
  const types = Object.keys(MOVEMENTS).filter((t) => moves.some((m) => m.movementType === t));
  const branches = rows.filter((b) => moves.some((m) => m.branchId === b.id));
  const get = (b: number, t: string) => moves.find((m) => m.branchId === b && m.movementType === t);
  return (
    <Card title="Stock in and out" description="Units moved in this period, by branch. Values are at cost.">
      {types.length === 0 ? <p className="py-6 text-center text-slate">No stock movement in this period.</p> : (
        <Table head={<><Th>Movement</Th>{branches.map((b) => <Th key={b.id} right>{b.name}</Th>)}{r.sections.costs && <Th right>Value</Th>}</>}>
          {types.map((t) => (
            <tr key={t}>
              <td className="text-navy">{MOVEMENTS[t]}</td>
              {branches.map((b) => { const m = get(b.id, t); return <td key={b.id} className="num text-right">{m ? count(Math.abs(n(m.quantity))) : "—"}</td>; })}
              {r.sections.costs && <td className="num text-right">{money(Math.abs(moves.filter((m) => m.movementType === t).reduce((s, m) => s + n(m.value), 0)))}</td>}
            </tr>
          ))}
        </Table>
      )}
    </Card>
  );
}

// ------------------------------------------------------------------ loss prevention

/** `actions` are listed; `counted` (default: all of them) are counted, so an alert is not counted on top of the event it is about. */
const FLAG_TYPES: { label: string; actions: string[]; counted?: string[] }[] = [
  { label: "Sales cancelled", actions: ["SALE_CANCELLED"] },
  { label: "Sold below cost", actions: ["FLAG_BELOW_COST"] },
  { label: "Price or discount overrides, back-dated sales", actions: ["FLAG_SALE_OVERRIDE"] },
  { label: "Items removed before payment", actions: ["CART_CLEARED", "CART_ITEM_REMOVED", "FLAG_LARGE_VOID", "FLAG_MANY_VOIDS"], counted: ["CART_CLEARED", "CART_ITEM_REMOVED"] },
  { label: "Receipts reprinted", actions: ["RECEIPT_REPRINTED", "FLAG_REPRINT"], counted: ["RECEIPT_REPRINTED"] },
  { label: "Stock written off", actions: ["FLAG_STOCK_WRITE_OFF"] },
  { label: "Product prices lowered", actions: ["FLAG_PRICE_LOWERED"] },
  { label: "Credit limits raised", actions: ["FLAG_CREDIT_LIMIT_RAISED"] },
  { label: "Tills short or over", actions: ["FLAG_TILL_SHORT", "FLAG_TILL_OVER"] },
  { label: "Accounts locked or passwords reset", actions: ["FLAG_ACCOUNT_LOCKED", "PASSWORD_RESET_BY_MANAGER"] },
];

function LossPreventionCard({ r }: { r: Overview }) {
  const [filter, setFilter] = useState<string | null>(null);
  const rows = r.flags ?? [];
  const typeOf = (a: string) => FLAG_TYPES.find((t) => t.actions.includes(a));
  const counts = FLAG_TYPES.map((t) => ({ ...t, n: rows.filter((x) => (t.counted ?? t.actions).includes(x.action)).length }));
  const shown = filter ? rows.filter((x) => typeOf(x.action)?.label === filter) : rows;
  const serious = (a: string) => a.startsWith("FLAG_") || a === "SALE_CANCELLED";
  return (
    <section id="loss" className="scroll-mt-20">
      <Card title="Loss prevention" description="Things staff can do to take cash or stock without it showing. Each is in the activity log, and the serious ones alert you as they happen.">
        <div className="mb-4 flex flex-wrap gap-2">
          {counts.map((t) => (
            <button key={t.label} onClick={() => setFilter(filter === t.label ? null : t.label)} aria-pressed={filter === t.label}
              className={clsx("rounded-xl px-3 py-2 text-left text-sm ring-1 transition", filter === t.label ? "bg-navy text-white ring-navy" : t.n > 0 ? "bg-danger-50 text-danger ring-danger/20" : "bg-cloud text-slate ring-line")}>
              <span className="num block text-lg font-extrabold">{t.n}</span>{t.label}
            </button>
          ))}
        </div>
        <Table empty={shown.length === 0 && <p className="py-8 text-center text-slate">Nothing to look at in this period.</p>}
          head={<><Th>When</Th><Th>Who</Th><Th>What happened</Th><Th>Branch</Th></>}>
          {shown.slice(0, 100).map((x) => (
            <tr key={x.id}>
              <td className="whitespace-nowrap text-slate">{dateTime(x.createdAt)}</td>
              <td className="whitespace-nowrap">{x.userId ? <Link className="font-semibold text-navy hover:underline" to={`/app/activity?userId=${x.userId}&from=${r.from}&to=${r.to}`}>{x.actorName}</Link> : x.actorName}</td>
              <td className={serious(x.action) ? "text-danger" : "text-navy"}>
                {x.entityType === "SALE" && x.entityId ? <Link to={`/app/sales/${x.entityId}`} className="hover:underline">{x.summary}</Link> : x.summary}
              </td>
              <td className="whitespace-nowrap text-slate">{x.branchName ?? "Business-wide"}</td>
            </tr>
          ))}
        </Table>
      </Card>
    </section>
  );
}

function Tills({ r }: { r: Overview }) {
  const can = useCan();
  const qc = useQueryClient();
  const [closing, setClosing] = useState<TillRow | null>(null);
  const rows = r.tills ?? [];
  const short = rows.filter((t) => n(t.variance) < 0);
  return (
    <section id="tills" className="scroll-mt-20">
      <Card title="Tills and cash-ups" description={`Cash expected against cash counted when each till closed. ${short.length ? `${short.length} short by ${money(short.reduce((s, t) => s - n(t.variance), 0))} in total.` : "No shortages in this period."}`}
        actions={rows.length > 0 && <Button variant="secondary" size="sm" onClick={() => downloadCsv(`tills-${r.from}-to-${r.to}.csv`,
          ["Cashier", "Branch", "Opened", "Closed", "Float", "Cash sales", "Cash payments", "Paid out", "Cancelled cash", "Expected", "Counted", "Variance", "Notes"],
          rows.map((t) => [t.fullName, t.branchName, t.openedAt, t.closedAt ?? "open", n(t.openingFloat), n(t.cashSales), n(t.cashReceived), n(t.cashPaidOut), n(t.cancelledCash), n(t.expectedCash), t.countedCash ?? "", t.variance ?? "", t.notes ?? ""]))}>
          <Download className="size-4" />CSV</Button>}>
        <Table empty={rows.length === 0 && <p className="py-8 text-center text-slate">No tills were opened in this period. Cash taken at the till opens one automatically.</p>}
          head={<><Th>Cashier</Th><Th>Opened</Th><Th>Closed</Th><Th right>Float</Th><Th right>Cash sales</Th><Th right>Paid out</Th><Th right>Expected</Th><Th right>Counted</Th><Th right>Difference</Th><Th /></>}>
          {rows.map((t) => {
            const v = n(t.variance);
            return (
              <tr key={t.id}>
                <td><p className="font-semibold text-navy">{t.fullName}</p><p className="text-xs text-slate">{t.branchName}{t.autoOpened ? " · opened automatically" : ""}</p></td>
                <td className="whitespace-nowrap text-slate">{dateTime(t.openedAt)}</td>
                <td className="whitespace-nowrap text-slate">{t.closedAt ? dateTime(t.closedAt) : <span className="font-semibold text-[#9a6b00]">Still open</span>}</td>
                <td className="num text-right">{money(t.openingFloat)}</td>
                <td className="num text-right">{t.cashSales == null ? "—" : money(n(t.cashSales) + n(t.cashReceived))}</td>
                <td className="num text-right">{t.cashPaidOut == null ? "—" : money(t.cashPaidOut)}</td>
                <td className="num text-right">{t.expectedCash == null ? "—" : money(t.expectedCash)}</td>
                <td className="num text-right">{t.countedCash == null ? "—" : money(t.countedCash)}</td>
                <td className={clsx("num whitespace-nowrap text-right font-semibold", v < 0 ? "text-danger" : v > 0 ? "text-[#9a6b00]" : "text-emerald-600")} title={t.notes ?? undefined}>
                  {t.status === "OPEN" ? "—" : v === 0 ? "Balanced" : v < 0 ? `Short ${money(-v)}` : `Over ${money(v)}`}
                </td>
                <td>{t.status === "OPEN" && can("sales.view_all") && <Button size="sm" variant="secondary" onClick={() => setClosing(t)}>Close</Button>}</td>
              </tr>
            );
          })}
        </Table>
      </Card>
      {closing && <CloseTill id={closing.id} who={closing.fullName} onClose={() => { setClosing(null); qc.invalidateQueries({ queryKey: ["report"] }); }} />}
    </section>
  );
}

// ------------------------------------------------------------------ customers and most sold

function MostSold({ r }: { r: Overview }) {
  const rows = r.productsByQuantity ?? [];
  const top = Math.max(1, ...rows.map((p) => n(p.quantity)));
  return (
    <Card title="Most sold items" description="By quantity sold, after returns.">
      {rows.length === 0 ? <p className="py-6 text-center text-slate">No sales in this period.</p> : (
        <ol className="space-y-3">
          {rows.map((p, i) => (
            <li key={p.id}>
              <div className="flex items-baseline justify-between gap-3 text-sm">
                <span className="min-w-0 truncate font-medium text-navy"><span className="num mr-2 text-slate">{i + 1}.</span>{p.name}</span>
                <span className="num shrink-0 font-semibold">{count(p.quantity)} {p.unitCode}</span>
              </div>
              <div className="mt-1 flex items-center gap-3">
                <div className="h-2 flex-1 rounded-full bg-cloud"><div className="h-2 rounded-full bg-navy" style={{ width: `${(n(p.quantity) / top) * 100}%` }} /></div>
                <span className="num w-40 shrink-0 text-right text-xs text-slate">{count(p.salesCount)} sales · {money(p.salesTotal)}</span>
              </div>
            </li>
          ))}
        </ol>
      )}
    </Card>
  );
}

function TopCustomers({ r }: { r: Overview }) {
  const rows = r.customers ?? [];
  const [open, setOpen] = useState<number | null>(null);
  const named = rows.reduce((t, c) => t + n(c.total), 0);
  const exportCsv = () => downloadCsv(`top-customers-${r.from}-to-${r.to}.csv`,
    ["Customer", "Code", "Phone", "Visits", "Spent", "On credit", "First visit", "Last visit", "Bought most", "Quantity"],
    rows.map((c) => [c.name, c.code, c.phone ?? "", n(c.visits), n(c.total), n(c.onCredit), c.firstVisit, c.lastVisit, c.products[0]?.name ?? "", c.products[0] ? n(c.products[0].quantity) : ""]));
  return (
    <Card title="Customers who bought the most" description={`Named customers, by what they spent in this period, and what each bought most.${r.walkIn && n(r.walkIn.visits) ? ` Walk-in sales (no customer chosen): ${count(r.walkIn.visits)} for ${money(r.walkIn.total)}.` : ""}`}
      actions={rows.length > 0 && <Button variant="secondary" size="sm" onClick={exportCsv}><Download className="size-4" />CSV</Button>}>
      <Table empty={rows.length === 0 && <p className="py-8 text-center text-slate">No sales to named customers in this period. Choose the customer at the till to see who buys the most.</p>}
        head={<><Th>Customer</Th><Th right>Visits</Th><Th right>Spent</Th><Th right>Share</Th><Th>Bought most</Th><Th>Last visit</Th></>}>
        {rows.map((c, i) => (
          <Fragment key={c.id}>
            <tr className="cursor-pointer hover:bg-cloud/60" onClick={() => setOpen(open === c.id ? null : c.id)} aria-expanded={open === c.id}>
              <td><p className="font-semibold text-navy"><span className="num mr-2 text-slate">{i + 1}.</span>{c.name}</p><p className="text-xs text-slate">{c.code}{c.phone ? ` · ${c.phone}` : ""}</p></td>
              <td className="num text-right">{count(c.visits)}</td>
              <td className="num text-right font-semibold">{money(c.total)}{n(c.onCredit) > 0 && <span className="block text-xs font-normal text-[#9a6b00]">{money(c.onCredit)} on credit</span>}</td>
              <td className="num text-right text-slate">{pct(n(c.total), named + n(r.walkIn?.total))}</td>
              <td className="text-sm">{c.products[0] ? <><span className="font-medium text-navy">{c.products[0].name}</span> <span className="num text-slate">× {count(c.products[0].quantity)} {c.products[0].unitCode}</span></> : "—"}
                {c.productCount > 1 && <span className="block text-xs text-emerald-600">{open === c.id ? "Hide" : `+ ${c.productCount - 1} more item${c.productCount === 2 ? "" : "s"}`}</span>}</td>
              <td className="whitespace-nowrap text-slate">{date(c.lastVisit)}</td>
            </tr>
            {open === c.id && (
              <tr className="bg-cloud/40">
                <td colSpan={6} className="px-6 py-3">
                  <ul className="grid gap-1.5 sm:grid-cols-2">
                    {c.products.map((p) => (
                      <li key={p.productId} className="flex justify-between gap-3 text-sm">
                        <span className="text-navy">{p.name}</span>
                        <span className="num text-slate">{count(p.quantity)} {p.unitCode} · {count(p.times)}× · {money(p.amount)}</span>
                      </li>
                    ))}
                  </ul>
                </td>
              </tr>
            )}
          </Fragment>
        ))}
      </Table>
    </Card>
  );
}

// ------------------------------------------------------------------ printable report

/** The report as a document: the same figures as on screen, on the business's paper with its letterhead. */
function overviewDoc(r: Overview, branchName: (id: number) => string): DocSpec {
  const s = r.sections;
  const t = r.totals;
  const blocks: DocBlock[] = [];
  const stats: { label: string; value: string; hint?: string }[] = [];
  if (s.sales) {
    stats.push({ label: "Sales", value: money(t.salesTotal), hint: `${count(t.salesCount)} sales` });
    if (s.costs) stats.push({ label: "Gross profit", value: money(t.grossProfit), hint: `${pct(n(t.grossProfit), n(t.netSales))} of sales before VAT` });
    stats.push({ label: "Money received", value: money(t.moneyIn) });
    stats.push({ label: "Cancelled sales", value: count(t.cancelledCount), hint: money(t.cancelledTotal) });
    stats.push({ label: "Given away in bargaining", value: money(t.bargained) });
    if (r.productsByQuantity?.[0]) stats.push({ label: "Most sold item", value: r.productsByQuantity[0].name, hint: `${count(r.productsByQuantity[0].quantity)} ${r.productsByQuantity[0].unitCode}` });
    if (r.customers?.[0]) stats.push({ label: "Best customer", value: r.customers[0].name, hint: money(r.customers[0].total) });
  }
  if (s.stock && s.costs) stats.push({ label: "Stock value now", value: money(t.stockValue), hint: `${count(t.units)} units` });
  if (r.warehouse) stats.push({ label: "In the warehouse", value: money(r.warehouse.value), hint: `${count(r.warehouse.units)} units` });
  if (stats.length) blocks.push({ type: "stats", stats });

  const bcols = [{ label: "Branch", weight: 3, main: true }, ...(s.sales ? [{ label: "Sales", align: "RIGHT" as const, weight: 2 }, { label: "No.", align: "RIGHT" as const, weight: 1 }] : []),
    ...(s.sales && s.costs ? [{ label: "Gross profit", align: "RIGHT" as const, weight: 2 }] : []),
    ...(s.sales ? [{ label: "Discounts", align: "RIGHT" as const, weight: 2 }, { label: "Bargained", align: "RIGHT" as const, weight: 2 }, { label: "Cancelled", align: "RIGHT" as const, weight: 2 },
      { label: "Received", align: "RIGHT" as const, weight: 2 }] : []),
    ...(s.stock ? [{ label: "Low / out", align: "RIGHT" as const, weight: 1 }] : []), ...(s.stock && s.costs ? [{ label: "Stock value", align: "RIGHT" as const, weight: 2 }] : [])];
  const brow = (b: Partial<Record<keyof BranchFigures, unknown>>, name: string) => [name, ...(s.sales ? [money(b.salesTotal), count(b.salesCount)] : []), ...(s.sales && s.costs ? [money(b.grossProfit)] : []),
    ...(s.sales ? [money(b.discounts), money(b.bargained), n(b.cancelledCount) ? `${count(b.cancelledCount)} · ${money(b.cancelledTotal)}` : "—", money(b.moneyIn)] : []),
    ...(s.stock ? [`${count(b.lowStock)} / ${count(b.outOfStock)}`] : []), ...(s.stock && s.costs ? [money(b.stockValue)] : [])];
  blocks.push({ type: "heading", text: "Branches" });
  blocks.push({ type: "table", columns: bcols, lines: [...r.branches.map((b) => ({ cells: brow(b, b.name) })), ...(r.branches.length > 1 ? [{ cells: brow(t, "All branches"), style: "TOTAL" as const }] : [])] });

  if (s.sales && r.staff?.length) {
    blocks.push({ type: "heading", text: "Staff" });
    blocks.push({ type: "table", columns: [{ label: "Person", weight: 3, main: true }, { label: "Sales", align: "RIGHT", weight: 2 }, { label: "No.", align: "RIGHT", weight: 1 },
      { label: "Discounts", align: "RIGHT", weight: 2 }, { label: "Bargained", align: "RIGHT", weight: 2 }, { label: "Cancelled", align: "RIGHT", weight: 2 },
      { label: "Received", align: "RIGHT", weight: 2 }, { label: "Till +/−", align: "RIGHT", weight: 2 }, ...(s.activity ? [{ label: "Red flags", align: "RIGHT" as const, weight: 1 }] : [])],
    lines: r.staff.map((u) => ({ cells: [u.fullName + (u.roles ? `\n${u.owner ? "Owner" : u.roles}` : ""), money(u.salesTotal), count(u.salesCount), money(u.discounts), money(u.bargained),
      n(u.cancelledCount) ? `${count(u.cancelledCount)} · ${money(u.cancelledTotal)}` : "—", money(u.moneyIn), n(u.tillsClosed) ? money(u.tillVariance) : "—", ...(s.activity ? [count(u.flags)] : [])] })) });
  }
  if (r.pricing && n(r.pricing.totals.lines) > 0) {
    blocks.push({ type: "heading", text: "Sold for, against cost and selling price" });
    priceInsights(r.pricing).forEach((i) => blocks.push({ type: "text", text: i.text }));
    blocks.push({ type: "table", columns: [{ label: "Product", weight: 4, main: true }, { label: "Sold", align: "RIGHT", weight: 1 }, { label: "Cost each", align: "RIGHT", weight: 2 }, { label: "Selling price", align: "RIGHT", weight: 2 },
      { label: "Sold for (average)", align: "RIGHT", weight: 2 }, { label: "Profit", align: "RIGHT", weight: 2 }, { label: "Margin", align: "RIGHT", weight: 1 }, { label: "Lost below cost", align: "RIGHT", weight: 2 }],
    lines: r.pricing.products.slice(0, 40).map((p) => ({ cells: [p.name, count(p.quantity), p.averageCost == null ? "Not set" : money(p.averageCost), n(p.sellingPrice) > 0 ? money(p.sellingPrice) : "Not set", money(p.averagePrice),
      p.averageCost == null ? "—" : money(p.profit), p.averageCost == null ? "—" : percent(n(p.profit), n(p.netSales)), n(p.loss) > 0 ? money(p.loss) : "—"] })) });
    if (r.pricing.products.length > 40) blocks.push({ type: "text", text: `The first 40 of ${r.pricing.products.length} products are shown, biggest losses first. The CSV on the Reports page has them all.` });
  }
  if (r.productsByQuantity?.length) {
    blocks.push({ type: "heading", text: "Most sold items" });
    blocks.push({ type: "table", columns: [{ label: "#", weight: 1 }, { label: "Item", weight: 6, main: true }, { label: "Quantity", align: "RIGHT", weight: 2 }, { label: "Sales", align: "RIGHT", weight: 1 },
      { label: "Value", align: "RIGHT", weight: 3 }],
    lines: r.productsByQuantity.map((p, i) => ({ cells: [String(i + 1), p.name, `${count(p.quantity)} ${p.unitCode}`, count(p.salesCount), money(p.salesTotal)] })) });
  }
  if (r.customers?.length) {
    blocks.push({ type: "heading", text: "Customers who bought the most" });
    blocks.push({ type: "table", columns: [{ label: "Customer", weight: 4, main: true }, { label: "Visits", align: "RIGHT", weight: 1 }, { label: "Spent", align: "RIGHT", weight: 2 },
      { label: "Bought most", weight: 4 }, { label: "Last visit", align: "RIGHT", weight: 2 }],
    lines: r.customers.map((c) => ({ cells: [`${c.name}\n${c.code}`, count(c.visits), money(c.total), c.products[0] ? `${c.products[0].name} × ${count(c.products[0].quantity)}` : "—", date(c.lastVisit)] })) });
    if (r.walkIn && n(r.walkIn.visits)) blocks.push({ type: "text", text: `Walk-in sales (no customer chosen): ${count(r.walkIn.visits)} for ${money(r.walkIn.total)}.` });
  }
  if (r.payments?.length) {
    const methods = [...new Set(r.payments.map((p) => p.method))];
    blocks.push({ type: "heading", text: "Money received by method" });
    blocks.push({ type: "table", columns: [{ label: "Method", weight: 3, main: true }, { label: "Branch", weight: 3 }, { label: "Payments", align: "RIGHT", weight: 1 }, { label: "Amount", align: "RIGHT", weight: 2 }],
      lines: methods.flatMap((m) => r.payments!.filter((p) => p.method === m).map((p) => ({ cells: [titleCase(m), branchName(p.branchId), count(p.count), money(p.amount)] }))) });
  }
  return { kind: "SALES_REPORT", title: "Business report", subtitle: `${date(r.from)} to ${date(r.to)}`, orientation: "LANDSCAPE", blocks };
}
