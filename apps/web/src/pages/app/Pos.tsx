import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Banknote, CreditCard, Landmark, Minus, NotebookPen, Plus, ScanBarcode, ShoppingCart, Trash2, UserRound, X } from "lucide-react";
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { Link } from "react-router-dom";
import { NumInput, ProductPicker, ScanButton, WarehouseSelect, useCan, useDebounced, useScanner, useToast, useWarehouse } from "../../components/kit";
import { Alert, Button, Card, Empty } from "../../components/ui";
import { ApiError, api, errorMessage, get } from "../../lib/api";
import { money, newKey } from "../../lib/format";
import { lineAmounts, outputRate, sumLines } from "../../lib/pricing";
import { useUserSession } from "../../lib/session";
import type { Customer, DocRef, Page, Product, TaxCode } from "../../lib/types";
import { useFinancialTransaction } from "../../pwa/busy";
import { ReceiptDialog } from "./SaleDocs";
import { TillBar, logVoid } from "./Till";

interface CartLine {
  productId: number;
  name: string;
  sku: string;
  barcode: string | null;
  unitCode: string;
  allowsFraction: boolean;
  listPrice: number;
  wholesalePrice: number | null;
  minPrice?: number | null;
  taxCodeId: number | null;
  available: number;
  stocked: boolean;
  quantity: string;
  price: string;
  discount: string;
}

type Method = "CASH" | "BANK_TRANSFER" | "CARD" | "CREDIT";
type Tender = Exclude<Method, "CREDIT">;
const TENDERS = [["CASH", "Cash", Banknote], ["BANK_TRANSFER", "Transfer", Landmark], ["CARD", "Card", CreditCard]] as const;
const NO_SPLIT: Record<Tender, string> = { CASH: "", BANK_TRANSFER: "", CARD: "" };
const round2 = (n: number) => Math.round(n * 100) / 100;

const CART_KEY = "inventrypro.pos.cart";

function beep(ok: boolean) {
  try {
    const Ctx = window.AudioContext ?? (window as unknown as { webkitAudioContext: typeof AudioContext }).webkitAudioContext;
    const ctx = new Ctx();
    const o = ctx.createOscillator();
    const g = ctx.createGain();
    o.frequency.value = ok ? 1250 : 220;
    o.type = ok ? "sine" : "square";
    g.gain.value = 0.08;
    o.connect(g).connect(ctx.destination);
    o.start();
    o.stop(ctx.currentTime + (ok ? 0.09 : 0.25));
    o.onended = () => ctx.close();
  } catch {
    /* sound is optional */
  }
}

function loadCart(key: string): CartLine[] {
  // The cart used to be kept under one key for everyone on the device; it now belongs to one person.
  localStorage.removeItem(CART_KEY);
  try {
    return JSON.parse(localStorage.getItem(key) ?? "[]");
  } catch {
    return [];
  }
}

export function Pos() {
  const { me } = useUserSession();
  const can = useCan();
  const toast = useToast();
  const qc = useQueryClient();
  const [warehouse] = useWarehouse();
  const cartKey = `${CART_KEY}.${me?.user.id ?? 0}`;
  const [cart, setCart] = useState<CartLine[]>(() => loadCart(cartKey));
  const [customer, setCustomer] = useState<Customer | null>(null);
  const [method, setMethod] = useState<Method>("CASH");
  const [paid, setPaid] = useState<string>("");
  const [tendered, setTendered] = useState<string>("");
  const [reference, setReference] = useState("");
  // Split payment: part cash, part transfer, part card.
  const [split, setSplit] = useState(false);
  const [amounts, setAmounts] = useState<Record<Tender, string>>(NO_SPLIT);
  const [refs, setRefs] = useState<Record<Tender, string>>(NO_SPLIT);
  const [lastSale, setLastSale] = useState<number | null>(null);
  const [scanError, setScanError] = useState<string | null>(null);
  const [code, setCode] = useState("");
  const scanInput = useRef<HTMLInputElement>(null);
  const key = useRef(newKey());

  const taxCodes = useQuery({ queryKey: ["tax-codes"], queryFn: () => get<TaxCode[]>("/api/catalog/tax-codes"), staleTime: 300_000 });
  const org = me?.organisation;
  const inclusive = !!org?.pricesIncludeTax;
  const vat = !!org?.vatRegistered;
  const wholesale = customer?.priceTier === "WHOLESALE";
  const canPrice = can("sales.price_override");
  // Bargaining: the price agreed with the customer, down to the product's lowest price (a manager can go lower).
  const canBargain = canPrice || can("sales.negotiate");
  const canCredit = can("sales.credit");

  useEffect(() => {
    localStorage.setItem(cartKey, JSON.stringify(cart));
  }, [cart, cartKey]);

  const add = useCallback((p: Product) => {
    setCart((c) => {
      const i = c.findIndex((l) => l.productId === p.id);
      if (i >= 0) {
        const next = [...c];
        next[i] = { ...next[i], quantity: String(Number(next[i].quantity || 0) + 1) };
        return [next[i], ...next.filter((_, j) => j !== i)];
      }
      return [{
        productId: p.id, name: p.name, sku: p.sku, barcode: p.barcode, unitCode: p.unitCode, allowsFraction: p.allowsFraction,
        listPrice: Number(p.sellingPrice), wholesalePrice: p.wholesalePrice == null ? null : Number(p.wholesalePrice),
        minPrice: p.minPrice == null ? null : Number(p.minPrice), taxCodeId: p.taxCodeId,
        available: Number(p.available), stocked: p.stocked, quantity: "1", price: String(Number(p.sellingPrice)), discount: "",
      }, ...c];
    });
  }, []);

  const lookup = useMutation({
    mutationFn: (c: string) => get<Product>(`/api/catalog/products/lookup?code=${encodeURIComponent(c)}${warehouse ? `&warehouseId=${warehouse.id}` : ""}`),
    onSuccess: (p) => {
      add(p);
      setScanError(null);
      beep(true);
    },
    onError: (e) => {
      setScanError(errorMessage(e));
      beep(false);
    },
  });
  const scan = useCallback((c: string) => {
    const v = c.trim();
    if (v) lookup.mutate(v);
  }, [lookup]);
  useScanner(scan, lastSale == null);

  // Keep the scan box ready: F2 jumps to it from anywhere on the page.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "F2") {
        e.preventDefault();
        scanInput.current?.focus();
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  // Wholesale customers buy at the wholesale price unless someone has typed a different one.
  useEffect(() => {
    setCart((c) => c.map((l) => {
      const base = wholesale && l.wholesalePrice != null ? l.wholesalePrice : l.listPrice;
      const other = wholesale ? l.listPrice : l.wholesalePrice ?? l.listPrice;
      return Number(l.price) === other ? { ...l, price: String(base) } : l;
    }));
  }, [wholesale]);

  const priced = useMemo(() => cart.map((l) => {
    const rate = outputRate(l.taxCodeId, taxCodes.data, vat);
    return { line: l, rate, a: lineAmounts(Number(l.quantity) || 0, Number(l.price) || 0, Number(l.discount) || 0, rate, inclusive) };
  }), [cart, taxCodes.data, vat, inclusive]);
  const totals = sumLines(priced.map((p) => p.a));
  const total = totals.total;

  // What the customer pays, by method. One method normally; several when the payment is split.
  const tenders: { method: Tender; amount: number; reference?: string }[] = split
    ? TENDERS.map(([m]) => ({ method: m, amount: round2(Number(amounts[m]) || 0), reference: refs[m] || undefined })).filter((t) => t.amount > 0)
    : method === "CREDIT" ? []
      : [{ method, amount: paid === "" ? total : Math.min(Number(paid) || 0, total), reference: reference || undefined }].filter((t) => t.amount > 0);
  const paidNum = round2(tenders.reduce((s, t) => s + t.amount, 0));
  const cashPart = round2(tenders.filter((t) => t.method === "CASH").reduce((s, t) => s + t.amount, 0));
  const tenderedNum = cashPart > 0 ? (tendered === "" ? cashPart : Number(tendered) || 0) : 0;
  const change = cashPart > 0 ? Math.max(0, round2(tenderedNum - cashPart)) : 0;
  const onAccount = round2(total - paidNum);
  const shortCash = cashPart > 0 && tenderedNum < cashPart;
  const rest = (m: Tender) => setAmounts((a) => ({ ...a, [m]: String(Math.max(0, round2(total - paidNum + (Number(a[m]) || 0)))) }));

  const problems: string[] = [];
  if (onAccount > 0 && !customer) problems.push("Choose a customer to leave a balance on their account, or take full payment.");
  if (onAccount > 0 && !canCredit) problems.push("Your role cannot sell on credit. Take full payment.");
  if (shortCash) problems.push("Cash given is less than the cash being paid.");
  if (onAccount < 0) problems.push("The payments add up to more than the total. Enter the extra cash under “Cash given” to work out the change.");
  priced.forEach(({ line: l }) => {
    if (!(Number(l.quantity) > 0)) problems.push(`Enter a quantity for ${l.name}.`);
    if (!canPrice && l.minPrice != null && Number(l.price) < l.minPrice) problems.push(`The lowest price for ${l.name} is ${money(l.minPrice)}. A manager must approve a lower price.`);
    else if (!l.allowsFraction && !Number.isInteger(Number(l.quantity))) problems.push(`${l.name} is sold in whole ${l.unitCode}.`);
  });

  const checkout = useMutation({
    mutationFn: () => {
      const payments = tenders;
      return api<DocRef>("POST", "/api/sales", {
        idempotencyKey: key.current,
        body: {
          warehouseId: warehouse?.id,
          customerId: customer?.id,
          channel: "POS",
          lines: cart.map((l) => ({
            productId: l.productId,
            quantity: Number(l.quantity),
            unitPrice: Number(l.price) !== (wholesale && l.wholesalePrice != null ? l.wholesalePrice : l.listPrice) ? Number(l.price) : undefined,
            discount: Number(l.discount) > 0 ? Number(l.discount) : undefined,
          })),
          payments,
          amountTendered: cashPart > 0 ? tenderedNum : undefined,
        },
      });
    },
    onSuccess: (r) => {
      key.current = newKey();
      // Cash taken with no till open opens one; show it.
      qc.invalidateQueries({ queryKey: ["till"] });
      setLastSale(r.id);
      setCart([]);
      setCustomer(null);
      setPaid("");
      setTendered("");
      setReference("");
      setSplit(false);
      setAmounts(NO_SPLIT);
      setRefs(NO_SPLIT);
      setMethod("CASH");
    },
    onError: (e) => {
      // A rejected sale used no key; a network failure keeps the key so a retry cannot post twice.
      if (e instanceof ApiError && e.status !== 0) key.current = newKey();
      toast({ tone: "error", title: "Sale not completed", body: errorMessage(e) });
    },
  });
  useFinancialTransaction(checkout.isPending);

  const update = (i: number, patch: Partial<CartLine>) => setCart((c) => c.map((l, j) => (j === i ? { ...l, ...patch } : l)));
  const step = (i: number, d: number) => update(i, { quantity: String(Math.max(0, (Number(cart[i].quantity) || 0) + d)) });

  if (!warehouse) return <Alert tone="warning" title="No store available">Your account is not linked to any active store. Ask the owner to give you access to a branch.</Alert>;

  return (
    <div className="grid gap-5 xl:grid-cols-[minmax(0,1fr)_400px]">
      <div className="min-w-0 space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h1 className="text-2xl font-extrabold">Point of sale</h1>
            <p className="text-sm text-slate">Scan a barcode or search. Press <kbd className="rounded border border-line bg-white px-1.5 text-xs">F2</kbd> to return to the scan box.</p>
          </div>
          <WarehouseSelect />
        </div>
        <TillBar branchId={warehouse.branchId} />

        <Card className="!p-4">
          <form className="flex flex-wrap gap-2" onSubmit={(e) => { e.preventDefault(); scan(code); setCode(""); }}>
            <div className="relative min-w-60 flex-1">
              <ScanBarcode className="pointer-events-none absolute left-3.5 top-1/2 size-5 -translate-y-1/2 text-emerald" aria-hidden />
              <input ref={scanInput} autoFocus value={code} onChange={(e) => setCode(e.target.value)} placeholder="Scan or type a barcode / SKU, then Enter"
                aria-label="Barcode or SKU" className="input h-12 pl-11 text-base" autoComplete="off" />
            </div>
            <Button type="submit" size="lg" variant="navy" loading={lookup.isPending}>Add</Button>
            <ScanButton onScan={scan} />
          </form>
          {scanError && <p className="mt-2 text-sm font-medium text-danger" role="alert">{scanError}</p>}
          <div className="mt-3"><ProductPicker onPick={(p) => { add(p); beep(true); }} warehouseId={warehouse.id} placeholder="…or search by name" /></div>
        </Card>

        <Card className="!p-0">
          {cart.length === 0 ? (
            <div className="p-6"><Empty title="The checkout list is empty">Scan an item's barcode label to add it. Scanning the same item again adds one more.</Empty></div>
          ) : (
            <div className="overflow-x-auto">
              <table className="w-full min-w-[720px] text-sm">
                <thead><tr className="border-b border-line">
                  <th className="table-head py-3 pl-5">Item</th><th className="table-head text-center">Qty</th><th className="table-head text-right">Price</th>
                  <th className="table-head text-right">Discount</th><th className="table-head text-right">Amount</th><th className="w-10 pr-4" />
                </tr></thead>
                <tbody>
                  {priced.map(({ line: l, a }, i) => {
                    const over = l.stocked && Number(l.quantity) > l.available;
                    return (
                      <tr key={l.productId} className="border-b border-line/70 last:border-0">
                        <td className="py-3 pl-5">
                          <p className="font-semibold text-navy">{l.name}</p>
                          <p className="text-xs text-slate">{l.sku}{l.barcode ? ` · ${l.barcode}` : ""}</p>
                          {over && <p className="text-xs font-medium text-danger">Only {l.available} {l.unitCode} in {warehouse.name}</p>}
                        </td>
                        <td className="px-2">
                          <div className="flex items-center justify-center gap-1">
                            <button type="button" onClick={() => step(i, -1)} className="rounded-lg p-1.5 text-slate ring-1 ring-line hover:bg-cloud" aria-label={`One less ${l.name}`}><Minus className="size-3.5" /></button>
                            <NumInput label={`Quantity of ${l.name}`} value={l.quantity} onChange={(v) => update(i, { quantity: v })} className="w-20" step={l.allowsFraction ? "any" : "1"} />
                            <button type="button" onClick={() => step(i, 1)} className="rounded-lg p-1.5 text-slate ring-1 ring-line hover:bg-cloud" aria-label={`One more ${l.name}`}><Plus className="size-3.5" /></button>
                          </div>
                          <p className="mt-0.5 text-center text-[11px] text-slate">{l.unitCode}</p>
                        </td>
                        <td className="px-2 text-right align-top pt-3">
                          <NumInput label={`Price of ${l.name}`} value={l.price} onChange={(v) => update(i, { price: v })} className="ml-auto w-32" disabled={!canBargain} />
                          {(() => {
                            const base = wholesale && l.wholesalePrice != null ? l.wholesalePrice : l.listPrice;
                            const p = Number(l.price);
                            const tooLow = !canPrice && l.minPrice != null && p < l.minPrice;
                            return (
                              <p className={clsx("mt-0.5 text-[11px]", tooLow ? "font-semibold text-danger" : "text-slate")}>
                                {p !== base && <>List <span className="num line-through">{money(base)}</span></>}
                                {p !== base && l.minPrice != null && !canPrice && " · "}
                                {l.minPrice != null && !canPrice && canBargain && <>Lowest <span className="num">{money(l.minPrice)}</span></>}
                              </p>
                            );
                          })()}
                        </td>
                        <td className="px-2 text-right">
                          <NumInput label={`Discount on ${l.name}`} value={l.discount} onChange={(v) => update(i, { discount: v })} className="ml-auto w-28" />
                        </td>
                        <td className="num px-2 text-right font-semibold text-navy">{money(inclusive ? a.gross : a.net)}</td>
                        <td className="pr-4 text-right">
                          <button type="button" onClick={() => { logVoid(warehouse.id, false, [cart[i]]); setCart((c) => c.filter((_, j) => j !== i)); }} className="rounded-lg p-1.5 text-slate hover:bg-danger-50 hover:text-danger" aria-label={`Remove ${l.name}`}><Trash2 className="size-4" /></button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
            </div>
          )}
        </Card>
      </div>

      <div className="space-y-4 xl:sticky xl:top-20 xl:self-start">
        <Card className="!p-5">
          <CustomerSelect value={customer} onChange={setCustomer} />
          <dl className="mt-5 space-y-1.5 text-sm">
            <Row label={`Subtotal (${cart.length} item${cart.length === 1 ? "" : "s"})`} value={money(totals.subtotal)} />
            {totals.discount > 0 && <Row label="Discount" value={`−${money(totals.discount)}`} />}
            {vat && <Row label={inclusive ? "VAT included" : "VAT"} value={money(totals.tax)} />}
          </dl>
          <div className="mt-3 flex items-end justify-between border-t border-line pt-3">
            <span className="font-semibold text-slate">Total</span>
            <span className="num font-display text-3xl font-extrabold text-navy">{money(total)}</span>
          </div>

          <div className="mt-5 flex items-center justify-between">
            <p className="label !mb-0">Payment</p>
            <button type="button" onClick={() => {
              const next = !split;
              setSplit(next);
              // Start the split from what was chosen: the whole amount on that method.
              setAmounts(next && method !== "CREDIT" ? { ...NO_SPLIT, [method]: String(paid === "" ? total : Number(paid) || 0) } : NO_SPLIT);
              setRefs(NO_SPLIT);
              setTendered("");
            }} className="text-xs font-semibold text-emerald-600 hover:underline" aria-pressed={split}>
              {split ? "Pay one way" : "Split payment (cash + transfer + card)"}
            </button>
          </div>

          {!split ? (
            <>
              <div className="mt-2 grid grid-cols-4 gap-1.5">
                {([...TENDERS, ["CREDIT", "On account", NotebookPen]] as const).map(([m, label, Icon]) => (
                  <button key={m} type="button" onClick={() => { setMethod(m); setPaid(""); setTendered(""); }}
                    disabled={m === "CREDIT" && !canCredit}
                    className={clsx("flex flex-col items-center gap-1 rounded-xl px-1 py-2.5 text-xs font-semibold ring-1 transition disabled:opacity-40",
                      method === m ? "bg-navy text-white ring-navy" : "bg-white text-navy ring-line hover:ring-navy/40")}>
                    <Icon className="size-5" aria-hidden />{label}
                  </button>
                ))}
              </div>
              {method !== "CREDIT" && (
                <div className="mt-3 grid grid-cols-2 gap-3">
                  <label className="text-sm">
                    <span className="label">Amount received</span>
                    <NumInput label="Amount received" value={paid === "" ? total : paid} onChange={setPaid} className="w-full !text-left" />
                  </label>
                  {method === "CASH" ? (
                    <label className="text-sm">
                      <span className="label">Cash given</span>
                      <NumInput label="Cash given" value={tendered === "" ? cashPart : tendered} onChange={setTendered} className="w-full !text-left" />
                    </label>
                  ) : (
                    <label className="text-sm">
                      <span className="label">Reference</span>
                      <input className="input px-2.5 py-1.5" value={reference} onChange={(e) => setReference(e.target.value)} placeholder="Optional" />
                    </label>
                  )}
                </div>
              )}
            </>
          ) : (
            <div className="mt-2 space-y-2">
              {TENDERS.map(([m, label, Icon]) => (
                <div key={m} className="grid grid-cols-[88px_minmax(0,1fr)_auto] items-center gap-2">
                  <span className="flex items-center gap-1.5 text-sm font-semibold text-navy"><Icon className="size-4 text-slate" aria-hidden />{label}</span>
                  <NumInput label={`${label} received`} value={amounts[m]} onChange={(v) => setAmounts((a) => ({ ...a, [m]: v }))} className="w-full !text-left" />
                  <button type="button" onClick={() => rest(m)} className="rounded-lg bg-cloud px-2 py-1.5 text-xs font-semibold text-navy ring-1 ring-line hover:ring-navy/30"
                    title={`Put what is left to pay on ${label.toLowerCase()}`}>Rest</button>
                  {m !== "CASH" && Number(amounts[m]) > 0 && (
                    <input className="input col-span-2 col-start-2 px-2.5 py-1 text-xs" value={refs[m]} onChange={(e) => setRefs((r) => ({ ...r, [m]: e.target.value }))}
                      placeholder={`${label} reference (optional)`} aria-label={`${label} reference`} />
                  )}
                </div>
              ))}
              {cashPart > 0 && (
                <label className="grid grid-cols-[88px_minmax(0,1fr)] items-center gap-2 text-sm">
                  <span className="font-semibold text-slate">Cash given</span>
                  <NumInput label="Cash given" value={tendered === "" ? cashPart : tendered} onChange={setTendered} className="w-full !text-left" />
                </label>
              )}
              <div className="flex justify-between rounded-xl bg-cloud px-3 py-2 text-sm">
                <span className="text-slate">Received</span>
                <span className="num font-semibold text-navy">{money(paidNum)}{onAccount > 0 ? ` · ${money(onAccount)} left` : ""}</span>
              </div>
            </div>
          )}
          {cashPart > 0 && total > 0 && (
            <div className="mt-2 flex flex-wrap gap-1.5">
              {[1000, 5000, 10000, 20000, 50000].map((n) => {
                const v = Math.ceil(cashPart / n) * n;
                return v > cashPart ? <button key={n} type="button" onClick={() => setTendered(String(v))} className="num rounded-lg bg-cloud px-2 py-1 text-xs font-semibold text-navy ring-1 ring-line hover:ring-navy/30">{money(v)}</button> : null;
              }).filter(Boolean).slice(0, 4)}
            </div>
          )}

          <dl className="mt-4 space-y-1.5 text-sm">
            {change > 0 && <div className="flex justify-between rounded-xl bg-gold-50 px-3 py-2 font-semibold"><dt>Change</dt><dd className="num text-lg">{money(change)}</dd></div>}
            {onAccount > 0 && cart.length > 0 && <div className="flex justify-between rounded-xl bg-danger-50 px-3 py-2 font-semibold text-danger"><dt>{customer ? "On account" : "Still to pay"}</dt><dd className="num text-lg">{money(onAccount)}</dd></div>}
          </dl>
          {cart.length > 0 && problems.length > 0 && <ul className="mt-3 space-y-1 text-sm text-danger">{problems.map((p) => <li key={p}>• {p}</li>)}</ul>}

          <Button size="lg" className="mt-4 w-full text-lg" disabled={cart.length === 0 || problems.length > 0} loading={checkout.isPending} onClick={() => checkout.mutate()}>
            <ShoppingCart className="size-5" />Checkout {cart.length > 0 && money(total)}
          </Button>
          {cart.length > 0 && <Button variant="ghost" className="mt-2 w-full" onClick={() => { logVoid(warehouse.id, true, cart); setCart([]); setCustomer(null); }}>Clear list</Button>}
        </Card>
        <p className="px-1 text-xs text-slate">Need a full invoice with a due date? <Link to="/app/sales?new=1" className="font-semibold text-emerald-600 hover:underline">Create an invoice</Link>.</p>
      </div>

      <ReceiptDialog saleId={lastSale} onClose={() => setLastSale(null)} onNewSale={() => { setLastSale(null); setTimeout(() => scanInput.current?.focus(), 50); }} />
    </div>
  );
}

function Row({ label, value }: { label: string; value: string }) {
  return <div className="flex justify-between"><dt className="text-slate">{label}</dt><dd className="num font-medium">{value}</dd></div>;
}

/** Walk-in by default; search to sell to a named customer (needed for credit, and for wholesale prices). */
export function CustomerSelect({ value, onChange, required }: { value: Customer | null; onChange: (c: Customer | null) => void; required?: boolean }) {
  const [q, setQ] = useState("");
  const [open, setOpen] = useState(false);
  const term = useDebounced(q, 200);
  const res = useQuery({ queryKey: ["customers", "picker", term], queryFn: () => get<Page<Customer>>(`/api/customers?status=ACTIVE&size=8&q=${encodeURIComponent(term)}`), enabled: open });
  if (value) {
    return (
      <div className="flex items-center gap-3 rounded-xl bg-cloud p-3 ring-1 ring-line">
        <span className="flex size-9 items-center justify-center rounded-full bg-navy text-white"><UserRound className="size-4" /></span>
        <div className="min-w-0 flex-1">
          <p className="truncate font-semibold text-navy">{value.name}</p>
          <p className="text-xs text-slate">{value.code}{Number(value.balance) > 0 ? ` · owes ${money(value.balance)}` : ""}{value.priceTier === "WHOLESALE" ? " · wholesale prices" : ""}</p>
        </div>
        <button type="button" onClick={() => onChange(null)} className="rounded-lg p-1.5 text-slate hover:bg-white" aria-label="Remove customer"><X className="size-4" /></button>
      </div>
    );
  }
  return (
    <div className="relative">
      <label className="label" htmlFor="customer-search">Customer{required ? "" : " (optional)"}</label>
      <input id="customer-search" className="input" placeholder={required ? "Search customers" : "Walk-in customer — search to choose"} value={q}
        onChange={(e) => { setQ(e.target.value); setOpen(true); }} onFocus={() => setOpen(true)} onBlur={() => setTimeout(() => setOpen(false), 150)}
        onKeyDown={(e) => { if (e.key === "Escape" && (open || q)) { e.preventDefault(); e.stopPropagation(); setOpen(false); setQ(""); } }} />
      {open && (
        <div className="absolute z-30 mt-1 max-h-72 w-full overflow-y-auto rounded-xl border border-line bg-white py-1 shadow-xl">
          {(res.data?.items ?? []).length === 0 ? <p className="px-4 py-3 text-sm text-slate">{res.isLoading ? "Searching…" : <>No customers found. <Link to="/app/customers?new=1" className="font-semibold text-emerald-600">Add one</Link></>}</p>
            : res.data!.items.map((c) => (
              <button key={c.id} type="button" onMouseDown={(e) => e.preventDefault()} onClick={() => { onChange(c); setQ(""); setOpen(false); }}
                className="flex w-full items-center justify-between px-4 py-2 text-left hover:bg-cloud">
                <span><span className="block font-medium text-navy">{c.name}</span><span className="block text-xs text-slate">{c.code}{c.phone ? ` · ${c.phone}` : ""}</span></span>
                {Number(c.balance) > 0 && <span className="num text-xs text-danger">owes {money(c.balance)}</span>}
              </button>
            ))}
        </div>
      )}
    </div>
  );
}
