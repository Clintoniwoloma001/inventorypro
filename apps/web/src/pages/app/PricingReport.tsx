import clsx from "clsx";
import { CircleAlert, Download, Info, TrendingDown, TrendingUp } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { Table, Th } from "../../components/kit";
import { Button, Card, Stat } from "../../components/ui";
import { date, money } from "../../lib/format";
import { percent, priceInsights, times, type Insight, type PricedProduct, type Pricing } from "../../lib/priceInsights";
import { downloadCsv } from "./Reports";

const n = (v: unknown) => Number(v ?? 0);
const count = (v: unknown) => n(v).toLocaleString();
const cap = (s: string) => s[0].toUpperCase() + s.slice(1);
const FIRST = 15;
const ICONS = { bad: TrendingDown, warn: CircleAlert, good: TrendingUp, info: Info };
const INK: Record<Insight["tone"], string> = { bad: "text-danger", warn: "text-[#9a6b00]", good: "text-emerald-600", info: "text-slate" };

const VIEWS: Record<string, { label: string; keep: (p: PricedProduct) => boolean }> = {
  all: { label: "All sold", keep: () => true },
  loss: { label: "Sold at a loss", keep: (p) => n(p.loss) > 0 },
  below: { label: "Below selling price", keep: (p) => n(p.belowList) > 0 },
  above: { label: "Above selling price", keep: (p) => n(p.aboveList) > 0 },
  unknown: { label: "No cost price", keep: (p) => n(p.noCostLines) > 0 },
};

/** Cost, selling price and what customers really paid, side by side. Prices added after a sale are used for that sale too. */
export function PricingReport({ pricing, from, to }: { pricing: Pricing; from: string; to: string }) {
  const [view, setView] = useState("all");
  const [all, setAll] = useState(false);
  const t = pricing.totals;
  const insights = priceInsights(pricing);
  const matching = pricing.products.filter(VIEWS[view].keep);
  const rows = all ? matching : matching.slice(0, FIRST);
  const exportCsv = () => downloadCsv(`prices-${from}-to-${to}.csv`,
    ["Product", "SKU", "Category", "Quantity", "Unit", "Average cost", "Selling price now", "Average sold for", "Lowest", "Highest", "Sales before VAT (cost known)", "Cost", "Profit", "Margin", "Lost below cost", "Below selling price", "Above selling price", "Sales with no cost known"],
    pricing.products.map((p) => [p.name, p.sku, p.category, n(p.quantity), p.unitCode, p.averageCost, n(p.sellingPrice) || "", n(p.averagePrice), n(p.lowestPrice), n(p.highestPrice), n(p.netSales), n(p.cost), n(p.profit),
      percent(n(p.profit), n(p.netSales)), n(p.loss), n(p.belowList), n(p.aboveList), n(p.noCostSales)]));
  return (
    <section id="prices" className="scroll-mt-20 space-y-6">
      <Card title="Sold for, against cost and selling price"
        description="Profit is before VAT. A cost or selling price added later is also used for sales made before it, wherever none was recorded at the sale."
        actions={pricing.products.length > 0 && <Button variant="secondary" size="sm" onClick={exportCsv}><Download className="size-4" />CSV</Button>}>
        {n(t.lines) === 0 ? <p className="py-6 text-center text-slate">No sales in this period.</p> : (
          <div className="space-y-6">
            <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
              <Stat label="Profit where cost is known" value={money(t.profit)} tone={n(t.profit) < 0 ? "red" : "green"} hint={`${percent(n(t.profit), n(t.netSales))} margin on ${money(t.netSales)}`} />
              <Stat label="Lost by selling below cost" value={money(t.loss)} tone={n(t.loss) > 0 ? "red" : undefined}
                hint={n(t.lossLines) ? `${cap(times(n(t.lossLines)))}, ${percent(n(t.loss), n(t.lossCost))} below what they cost` : "Nothing sold below a known cost"} />
              <Stat label="Below selling price" value={money(t.belowList)} hint={`${n(t.belowListLines) ? cap(times(n(t.belowListLines))) : "Never"}, counting discounts · ${money(t.aboveList)} gained above it`} />
              <Stat label="Sold with no cost known" value={money(t.noCostSales)} hint={n(t.noCostLines) ? "Left out of the profit here" : "Every item sold has a cost"} />
            </div>
            {n(t.lateCost) > 0 && <p className="text-sm text-slate">{money(t.lateCost)} of the cost comes from cost prices added after the sale. The Accounting pages keep the cost recorded on the day, so their profit can be higher.</p>}
            {insights.length > 0 && (
              <ul className="space-y-2.5" aria-label="What stands out">
                {insights.map((i) => { const Icon = ICONS[i.tone]; return <li key={i.text} className="flex gap-3 text-sm text-navy"><Icon className={clsx("mt-0.5 size-4 shrink-0", INK[i.tone])} aria-hidden /><span>{i.text}</span></li>; })}
              </ul>
            )}
            <div>
              <div className="mb-3 flex flex-wrap gap-2">
                {Object.entries(VIEWS).map(([k, v]) => (
                  <button key={k} aria-pressed={view === k} onClick={() => { setView(k); setAll(false); }}
                    className={clsx("rounded-xl px-3 py-1.5 text-sm font-semibold ring-1", view === k ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:bg-cloud")}>
                    {v.label} <span className="num">{pricing.products.filter(v.keep).length}</span>
                  </button>
                ))}
              </div>
              <Table empty={rows.length === 0 && <p className="py-8 text-center text-slate">No products here in this period.</p>}
                head={<><Th>Product</Th><Th right>Sold</Th><Th right>Cost each</Th><Th right>Selling price</Th><Th right>Sold for (average)</Th><Th right>Profit</Th><Th right>Margin</Th><Th right>Lost below cost</Th><Th right>Against selling price</Th></>}>
                {rows.map((p) => {
                  const listed = n(p.aboveList) - n(p.belowList);
                  return (
                    <tr key={p.id}>
                      <td className="min-w-44"><p className="font-semibold text-navy">{p.name}</p>{p.category && <p className="text-xs text-slate">{p.category}</p>}</td>
                      <td className="num whitespace-nowrap text-right">{count(p.quantity)} {p.unitCode}</td>
                      <td className="num whitespace-nowrap text-right">{p.averageCost == null ? <span className="text-slate">Not set</span> : money(p.averageCost)}{n(p.lateCost) > 0 && <span className="block text-xs text-slate">added later</span>}</td>
                      <td className="num whitespace-nowrap text-right">{n(p.sellingPrice) > 0 ? money(p.sellingPrice) : <span className="text-slate">Not set</span>}</td>
                      <td className="num whitespace-nowrap text-right font-semibold">{money(p.averagePrice)}{n(p.lowestPrice) !== n(p.highestPrice) && <span className="block text-xs font-normal text-slate">{money(p.lowestPrice)} to {money(p.highestPrice)}</span>}</td>
                      <td className={clsx("num whitespace-nowrap text-right font-semibold", n(p.profit) < 0 && "text-danger")}>{p.averageCost == null ? "—" : money(p.profit)}</td>
                      <td className={clsx("num text-right", n(p.profit) < 0 && "text-danger")}>{p.averageCost == null ? "—" : percent(n(p.profit), n(p.netSales))}</td>
                      <td className={clsx("num whitespace-nowrap text-right", n(p.loss) > 0 && "font-semibold text-danger")}>{n(p.loss) > 0 ? money(p.loss) : "—"}</td>
                      <td className={clsx("num whitespace-nowrap text-right", listed < 0 ? "text-[#9a6b00]" : listed > 0 && "text-emerald-600")}>{n(p.noListLines) === n(p.lines) ? "—" : listed === 0 ? "Same" : `${money(Math.abs(listed))} ${listed < 0 ? "below" : "above"}`}</td>
                    </tr>
                  );
                })}
              </Table>
              {matching.length > FIRST && <button className="mt-3 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setAll(!all)}>{all ? "Show fewer" : `Show all ${matching.length}`}</button>}
            </div>
          </div>
        )}
      </Card>
      {n(t.lines) > 0 && (
        <div className="grid gap-6 xl:grid-cols-2">
          <Compare title="Profit by category" description="Which kinds of goods earn, and which lose." first="Category" rows={pricing.categories.map((c) => ({ ...c, key: c.name, label: c.name }))} />
          <Compare title="Prices agreed by staff" description="What each person's prices earned, lost and gave away." first="Person" rows={pricing.staff.map((s) => ({ ...s, key: String(s.userId), label: s.fullName }))} />
        </div>
      )}
      {pricing.losses.length > 0 && (
        <Card title="Sales below cost" description={`The ${pricing.losses.length === 100 ? "100 biggest losses" : "sales that lost money"} in this period, biggest first.`}>
          <Table head={<><Th>Sale</Th><Th>Item</Th><Th>Sold by</Th><Th right>Sold for, before VAT</Th><Th right>Cost</Th><Th right>Lost</Th><Th right>Depth</Th></>}>
            {pricing.losses.map((l, i) => (
              <tr key={i}>
                <td className="whitespace-nowrap"><Link to={`/app/sales/${l.saleId}`} className="font-semibold text-navy hover:underline">{l.invoiceNo}</Link><p className="text-xs text-slate">{date(l.saleDate)}</p></td>
                <td>{l.name} <span className="num text-slate">× {count(l.quantity)} {l.unitCode}</span></td>
                <td className="whitespace-nowrap text-slate">{l.soldBy ?? "System"}</td>
                <td className="num whitespace-nowrap text-right">{money(l.net)}</td>
                <td className="num whitespace-nowrap text-right">{money(l.cost)}{l.costAddedLater && <span className="block text-xs text-slate">added later</span>}</td>
                <td className="num whitespace-nowrap text-right font-semibold text-danger">{money(l.loss)}</td>
                <td className="num text-right text-danger">{percent(n(l.loss), n(l.cost))}</td>
              </tr>
            ))}
          </Table>
        </Card>
      )}
    </section>
  );
}

function Compare({ title, description, first, rows }: { title: string; description: string; first: string; rows: (Pricing["totals"] & { key: string; label: string })[] }) {
  return (
    <Card title={title} description={description}>
      <Table head={<><Th>{first}</Th><Th right>Profit</Th><Th right>Margin</Th><Th right>Lost below cost</Th><Th right>Below selling price</Th></>}>
        {rows.map((r) => {
          const known = n(r.lines) > n(r.noCostLines);
          return (
            <tr key={r.key}>
              <td className="font-semibold text-navy">{r.label}{n(r.noCostLines) > 0 && <span className="block text-xs font-normal text-slate">Some goods have no cost price</span>}</td>
              <td className={clsx("num whitespace-nowrap text-right font-semibold", n(r.profit) < 0 && "text-danger")}>{known ? money(r.profit) : "—"}</td>
              <td className="num text-right">{known ? percent(n(r.profit), n(r.netSales)) : "—"}</td>
              <td className={clsx("num whitespace-nowrap text-right", n(r.loss) > 0 && "font-semibold text-danger")}>{n(r.loss) > 0 ? money(r.loss) : "—"}</td>
              <td className="num whitespace-nowrap text-right">{n(r.belowList) > 0 ? money(r.belowList) : "—"}</td>
            </tr>
          );
        })}
      </Table>
    </Card>
  );
}
