import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import { CheckCircle2, ChevronLeft, Copy, ImageUp, MapPin, Minus, Phone, Plus, ShoppingBag } from "lucide-react";
import { useEffect, useState, type ReactNode } from "react";
import { Link, useNavigate, useParams } from "react-router-dom";
import { PdfButtons } from "../../components/PdfButtons";
import { ToastProvider } from "../../components/kit";
import { Alert, Badge, Button, Dialog, Field, Input, Spinner } from "../../components/ui";
import { api, ApiError, apiFile, errorMessage, get, upload } from "../../lib/api";
import { dateTime, money, newKey } from "../../lib/format";

/** The pages a customer opens from a WhatsApp message: the products, one product, and their order. No sign-in. */

interface Business { name: string; phone: string | null; addressLine: string | null; city: string | null; state: string | null; currency: string }
interface ShopProduct { id: number; name: string; description: string | null; brand: string | null; categoryName: string | null; unitCode: string; allowsFraction: boolean; price: number; inStock: boolean }
interface ShopData { business: Business; products: ShopProduct[] }
interface OrderData {
  business: Business;
  order: { orderNo: string; status: string; statusReason: string | null; total: number; customerName: string; customerPhone: string; deliveryAddress: string | null; note: string | null; createdAt: string; proofAt: string | null };
  lines: { productId: number; name: string; unitCode: string; quantity: number; unitPrice: number; amount: number }[];
  account: { bankName: string; accountName: string; accountNumber: string; instructions: string | null } | null;
  letterhead: boolean;
}

function Shell({ business, letterhead, children }: { business?: Business; letterhead?: string; children: ReactNode }) {
  const address = business && [business.addressLine, business.city, business.state].filter(Boolean).join(", ");
  return (
    <ToastProvider>
      <div className="min-h-dvh bg-cloud pb-28">
        <header className="border-b border-line bg-white">
          <div className="mx-auto max-w-2xl px-4 py-4">
            {letterhead ? <img src={letterhead} alt={business?.name} className="mx-auto max-h-40 w-full object-contain" /> : <h1 className="text-xl font-extrabold text-navy">{business?.name ?? " "}</h1>}
            {business && (
              <div className="mt-1 space-y-1 text-sm text-slate">
                {address && <p className="flex items-start gap-1.5"><MapPin className="mt-0.5 size-4 shrink-0" aria-hidden />{address}</p>}
                {business.phone && <p className="flex items-center gap-1.5"><Phone className="size-4 shrink-0" aria-hidden /><a className="font-semibold text-navy underline-offset-2 hover:underline" href={`tel:${business.phone.replace(/[^+\d]/g, "")}`}>{business.phone}</a></p>}
              </div>
            )}
          </div>
        </header>
        <main className="mx-auto max-w-2xl px-4 py-6">{children}</main>
      </div>
    </ToastProvider>
  );
}

function Missing({ error }: { error: unknown }) {
  const gone = error instanceof ApiError && error.status === 404;
  return <Shell><Alert tone="error" title={gone ? "This page is not available" : undefined}>{gone ? "The link may be incomplete, or the shop has closed it. Ask the shop to send it again." : errorMessage(error)}</Alert></Shell>;
}

function Quantity({ product, value, onChange }: { product: ShopProduct; value: number; onChange: (n: number) => void }) {
  const set = (n: number) => onChange(Math.max(0, Math.min(1_000_000, product.allowsFraction ? n : Math.floor(n))) || 0);
  return (
    <div className="flex items-center gap-2">
      <Button variant="secondary" aria-label={`Less ${product.name}`} disabled={value <= 0} onClick={() => set(value - 1)}><Minus className="size-4" /></Button>
      <input type="number" inputMode="decimal" min={0} step={product.allowsFraction ? "any" : 1} className="input num w-20 text-center" aria-label={`Quantity of ${product.name}`}
        value={value || ""} placeholder="0" onChange={(e) => set(Number(e.target.value))} />
      <Button variant="secondary" aria-label={`More ${product.name}`} onClick={() => set(value + 1)}><Plus className="size-4" /></Button>
      <span className="text-sm text-slate">{product.unitCode}</span>
    </div>
  );
}

export function Shop() {
  const { token = "", productId } = useParams();
  const shop = useQuery({ queryKey: ["shop", token], queryFn: () => get<ShopData>(`/api/public/shop/${encodeURIComponent(token)}`) });
  // Opened on one product: start with one of it. Quantities are kept while moving between products.
  const [basket, setBasket] = useState<Record<number, number>>(productId ? { [Number(productId)]: 1 } : {});
  const [checkout, setCheckout] = useState(false);
  if (shop.isLoading) return <Shell><Spinner /></Shell>;
  if (!shop.data) return <Missing error={shop.error} />;
  const { business, products } = shop.data;
  const one = productId ? products.find((p) => p.id === Number(productId)) : undefined;
  const chosen = products.filter((p) => p.inStock && (basket[p.id] ?? 0) > 0);
  const total = chosen.reduce((sum, p) => sum + Number(p.price) * basket[p.id], 0);
  const setQuantity = (id: number) => (n: number) => setBasket((b) => ({ ...b, [id]: n }));
  return (
    <Shell business={business}>
      {productId && products.length > 1 && <Link to={`/shop/${token}`} className="mb-4 inline-flex items-center gap-1 text-sm font-semibold text-navy hover:underline"><ChevronLeft className="size-4" aria-hidden />All products</Link>}
      {productId && !one ? <Alert tone="warning">This product is no longer on sale.</Alert> : one ? (
        <article className="card p-6">
          {(one.categoryName || one.brand) && <p className="text-sm text-slate">{[one.categoryName, one.brand].filter(Boolean).join(" · ")}</p>}
          <h2 className="mt-1 text-2xl font-extrabold text-navy">{one.name}</h2>
          <p className="num mt-3 text-3xl font-extrabold text-emerald-600">{money(one.price, business.currency)}<span className="text-base font-medium text-slate"> per {one.unitCode}</span></p>
          {one.description && <p className="mt-4 whitespace-pre-line text-slate">{one.description}</p>}
          <div className="mt-6 border-t border-line pt-5">
            {one.inStock ? <>
              <p className="mb-2 text-sm font-semibold text-navy">How many?</p>
              <Quantity product={one} value={basket[one.id] ?? 0} onChange={setQuantity(one.id)} />
              <p className="num mt-4 flex justify-between text-lg font-bold text-navy"><span>Total</span><span>{money(Number(one.price) * (basket[one.id] ?? 0), business.currency)}</span></p>
            </> : <Badge tone="red">Out of stock</Badge>}
          </div>
        </article>
      ) : products.length === 0 ? <Alert tone="info">These products are no longer on sale. Please contact the shop.</Alert> : (
        <ul className="space-y-3">
          {products.map((p) => (
            <li key={p.id} className="card p-4">
              <Link to={`/shop/${token}/${p.id}`} className="block">
                <p className="font-semibold text-navy underline-offset-2 hover:underline">{p.name}</p>
                <p className="num text-emerald-600">{money(p.price, business.currency)} <span className="text-sm text-slate">per {p.unitCode}</span></p>
              </Link>
              <div className="mt-3">{p.inStock ? <Quantity product={p} value={basket[p.id] ?? 0} onChange={setQuantity(p.id)} /> : <Badge tone="red">Out of stock</Badge>}</div>
            </li>
          ))}
        </ul>
      )}
      <div className="fixed inset-x-0 bottom-0 border-t border-line bg-white p-4">
        <div className="mx-auto flex max-w-2xl items-center justify-between gap-4">
          <div><p className="text-xs text-slate">{chosen.length === 1 ? "1 product" : `${chosen.length} products`}</p><p className="num text-xl font-extrabold text-navy">{money(total, business.currency)}</p></div>
          <Button size="lg" disabled={chosen.length === 0} onClick={() => setCheckout(true)}><ShoppingBag className="size-5" />Order</Button>
        </div>
      </div>
      {checkout && <Checkout token={token} items={chosen.map((p) => ({ product: p, quantity: basket[p.id] }))} total={total} currency={business.currency} onClose={() => setCheckout(false)} />}
    </Shell>
  );
}

function Checkout({ token, items, total, currency, onClose }: { token: string; items: { product: ShopProduct; quantity: number }[]; total: number; currency: string; onClose: () => void }) {
  const nav = useNavigate();
  const [key] = useState(newKey);
  const [f, setF] = useState({ name: "", phone: "", address: "", note: "" });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF({ ...f, [k]: e.target.value });
  // A changed form is a new request; the same form sent twice (a double tap, a lost connection) is one order.
  const place = useMutation({
    mutationFn: () => api<{ token: string }>("POST", `/api/public/shop/${encodeURIComponent(token)}/orders`, {
      idempotencyKey: `${key}-${JSON.stringify(f).split("").reduce((h, c) => (h * 31 + c.charCodeAt(0)) | 0, 7)}`,
      body: { ...f, items: items.map((i) => ({ productId: i.product.id, quantity: i.quantity })) },
    }),
    onSuccess: (r) => nav(`/order/${r.token}`),
  });
  return (
    <Dialog open onClose={onClose} title="Your order"
      footer={<><Button variant="secondary" onClick={onClose}>Back</Button><Button type="submit" form="checkout" loading={place.isPending}>Order and see how to pay</Button></>}>
      <form id="checkout" className="space-y-4" onSubmit={(e) => { e.preventDefault(); place.mutate(); }}>
        <ul className="space-y-1 text-sm">{items.map((i) => <li key={i.product.id} className="flex justify-between gap-3"><span>{i.quantity} × {i.product.name}</span><span className="num">{money(Number(i.product.price) * i.quantity, currency)}</span></li>)}
          <li className="num flex justify-between border-t border-line pt-2 text-base font-bold text-navy"><span>Total</span><span>{money(total, currency)}</span></li></ul>
        <Input label="Your name" required maxLength={160} autoComplete="name" value={f.name} onChange={set("name")} />
        <Input label="Phone number" required type="tel" maxLength={40} autoComplete="tel" value={f.phone} onChange={set("phone")} hint="The shop calls this number to arrange delivery." />
        <Input label="Delivery address" maxLength={500} autoComplete="street-address" value={f.address} onChange={set("address")} hint="Leave empty to agree it on the phone." />
        <Input label="Anything the shop should know (optional)" maxLength={500} value={f.note} onChange={set("note")} />
        {place.error && <Alert tone="error">{errorMessage(place.error)}</Alert>}
      </form>
    </Dialog>
  );
}

/** Phone photos can be larger than the 4 MB the server takes: those are scaled down first. */
async function shrink(file: File): Promise<File> {
  if (file.size < 3_000_000) return file;
  try {
    const img = await createImageBitmap(file);
    const scale = Math.min(1, 2000 / Math.max(img.width, img.height));
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(img.width * scale);
    canvas.height = Math.round(img.height * scale);
    canvas.getContext("2d")!.drawImage(img, 0, 0, canvas.width, canvas.height);
    const blob = await new Promise<Blob | null>((done) => canvas.toBlob(done, "image/jpeg", 0.85));
    return blob ? new File([blob], "payment.jpg", { type: "image/jpeg" }) : file;
  } catch {
    return file;
  }
}

const STEPS: Record<string, { tone: "info" | "success" | "warning" | "error"; title: string; text: string }> = {
  PAYMENT_SENT: { tone: "success", title: "Thank you, your order is with the shop", text: "They will check your payment and call you to arrange delivery." },
  CONFIRMED: { tone: "success", title: "Payment confirmed", text: "The shop has your payment and will call you to arrange delivery." },
  DELIVERED: { tone: "success", title: "Delivered", text: "Thank you for your order." },
  CANCELLED: { tone: "error", title: "This order was cancelled", text: "Contact the shop if you have questions." },
};

export function CustomerOrder() {
  const { token = "" } = useParams();
  const qc = useQueryClient();
  const path = `/api/public/orders/${encodeURIComponent(token)}`;
  const q = useQuery({ queryKey: ["customer-order", token], queryFn: () => get<OrderData>(path), refetchInterval: 60_000 });
  const [copied, setCopied] = useState(false);
  const send = useMutation({ mutationFn: async (file: File) => upload<OrderData>(`${path}/proof`, await shrink(file)), onSuccess: (d) => { qc.setQueryData(["customer-order", token], d); window.scrollTo(0, 0); } });
  const head = useQuery({ queryKey: ["customer-letterhead", token], queryFn: async () => (await apiFile("GET", `${path}/letterhead`)).blob, enabled: !!q.data?.letterhead, staleTime: Infinity });
  const [headUrl, setHeadUrl] = useState<string>();
  useEffect(() => {
    if (!head.data) return;
    const url = URL.createObjectURL(head.data);
    setHeadUrl(url);
    return () => URL.revokeObjectURL(url);
  }, [head.data]);
  if (q.isLoading) return <Shell><Spinner /></Shell>;
  if (!q.data) return <Missing error={q.error} />;
  const { business, order: o, lines, account } = q.data;
  const step = STEPS[o.status];
  const paid = o.status === "CONFIRMED" || o.status === "DELIVERED";
  return (
    <Shell business={business} letterhead={headUrl}>
      <div className="space-y-5">
        {step && <Alert tone={step.tone} title={step.title}>{step.text}{o.status === "CANCELLED" && o.statusReason && ` Reason: ${o.statusReason}`}</Alert>}
        {account && (
          <section className="card space-y-4 p-5">
            {o.statusReason && <Alert tone="warning" title="The shop could not confirm your payment">{o.statusReason}</Alert>}
            <div><h2 className="text-lg font-bold">1. Transfer {money(o.total, business.currency)}</h2><p className="text-sm text-slate">Use your bank app, and put {o.orderNo} as the description.</p></div>
            <dl className="grid grid-cols-[auto_1fr] items-center gap-x-2 gap-y-2 rounded-xl bg-cloud p-4 text-sm">
              <dt className="text-slate">Bank</dt><dd className="text-right font-semibold text-navy">{account.bankName}</dd>
              <dt className="text-slate">Account name</dt><dd className="text-right font-semibold text-navy">{account.accountName}</dd>
              <dt className="text-slate">Account no.</dt><dd className="num flex items-center justify-end gap-1 text-lg font-extrabold text-navy">{account.accountNumber}
                <Button size="sm" variant="ghost" className="-mr-3" aria-label="Copy account number" onClick={() => { navigator.clipboard?.writeText(account.accountNumber).then(() => setCopied(true), () => {}); }}><Copy className="size-4" />{copied ? "Copied" : "Copy"}</Button></dd>
            </dl>
            {account.instructions && <p className="whitespace-pre-line text-sm text-slate">{account.instructions}</p>}
            <div><h2 className="text-lg font-bold">2. Upload your payment receipt</h2><p className="text-sm text-slate">A screenshot of the successful transfer. You then get your receipt, and the shop is told.</p></div>
            <label className="flex cursor-pointer flex-col items-center gap-2 rounded-2xl border-2 border-dashed border-line p-6 text-center hover:bg-cloud focus-within:ring-2 focus-within:ring-navy">
              <ImageUp className="size-7 text-slate" aria-hidden /><span className="font-semibold text-navy">{send.isPending ? "Uploading…" : "Choose the screenshot"}</span>
              <input type="file" accept="image/png,image/jpeg,image/webp" className="sr-only" disabled={send.isPending} onChange={(e) => { const f = e.target.files?.[0]; e.target.value = ""; if (f) send.mutate(f); }} />
            </label>
            {send.error && <Alert tone="error">{errorMessage(send.error)}</Alert>}
          </section>
        )}
        <section className="card p-5">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div><h2 className="text-lg font-bold">{account ? "Your order" : "Your receipt"}</h2><p className="num text-sm text-slate">{o.orderNo} · {dateTime(o.createdAt)}</p></div>
            {paid ? <Badge tone="green"><CheckCircle2 className="size-3" aria-hidden /> Paid</Badge> : o.status === "PAYMENT_SENT" ? <Badge tone="gold">Payment being confirmed</Badge> : null}
          </div>
          <ul className="mt-4 divide-y divide-line text-sm">
            {lines.map((l) => <li key={l.productId} className="flex justify-between gap-3 py-2"><span><span className="font-semibold text-navy">{l.name}</span><span className="num block text-slate">{Number(l.quantity)} {l.unitCode} × {money(l.unitPrice, business.currency)}</span></span><span className="num font-medium">{money(l.amount, business.currency)}</span></li>)}
          </ul>
          <p className="num flex justify-between border-t border-line pt-3 text-lg font-extrabold text-navy"><span>Total</span><span>{money(o.total, business.currency)}</span></p>
          <p className="mt-4 text-sm text-slate">For {o.customerName}, +{o.customerPhone}{o.deliveryAddress && <>. Deliver to {o.deliveryAddress}</>}</p>
          {!account && <div className="mt-4 flex flex-wrap gap-2"><PdfButtons printLabel="Print receipt" source={() => ({ method: "GET", path: `${path}/receipt`, filename: `receipt-${o.orderNo}.pdf` })} /></div>}
        </section>
        <Field label="Keep this page" htmlFor="order-link" hint="This address is your order. Open it again any time to see where it is."><input id="order-link" readOnly className="input text-sm" value={window.location.href} onFocus={(e) => e.target.select()} /></Field>
      </div>
    </Shell>
  );
}
