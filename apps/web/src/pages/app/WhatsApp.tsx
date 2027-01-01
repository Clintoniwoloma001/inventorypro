import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { CheckCircle2, ExternalLink, MessageCircle, Pause, Play, RotateCcw, Send, ShoppingBag, XCircle } from "lucide-react";
import { useEffect, useRef, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Pager, SearchBox, Table, Tabs, Th, useCan, useDebounced, useToast, useWarehouse } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Field, Input, PageHeader, Select, Spinner, Stat, statusTone } from "../../components/ui";
import { errorMessage, get, post, put } from "../../lib/api";
import { dateTime, money, titleCase } from "../../lib/format";
import type { Customer, Page, Product } from "../../lib/types";
import { Greetings } from "./Greetings";
import { usePaymentAccount } from "./OnlineOrders";

export type WhatsAppProvider = "CLICK_TO_CHAT" | "WAHA" | "EVOLUTION";

export interface WhatsAppSettings {
  provider: WhatsAppProvider;
  baseUrl: string | null;
  instanceName: string | null;
  hasApiKey: boolean;
  defaultCountryCode: string;
  delaySeconds: number;
  lastCheckedAt: string | null;
  lastCheckOk: boolean | null;
  lastCheckMessage: string | null;
  businessName: string;
}

interface CampaignRow {
  id: number;
  name: string;
  audience: string;
  provider: WhatsAppProvider;
  status: string;
  statusReason: string | null;
  total: number;
  sent: number;
  failed: number;
  skipped: number;
  createdAt: string;
  completedAt: string | null;
  createdByName: string | null;
}

interface CampaignMessage {
  id: number;
  customerId: number | null;
  recipientName: string | null;
  phone: string;
  body: string;
  status: string;
  error: string | null;
  sentAt: string | null;
  link?: string;
}

interface Campaign extends CampaignRow {
  message: string;
  queued: number;
  delaySeconds: number;
  waitSeconds: number;
  messages: CampaignMessage[];
}

interface Progress {
  id: number;
  status: string;
  statusReason: string | null;
  total: number;
  sent: number;
  failed: number;
  skipped: number;
  queued: number;
  waitSeconds: number;
}

interface SentMessage {
  id: number;
  customerId: number | null;
  recipientName: string | null;
  phone: string;
  body: string;
  provider: WhatsAppProvider;
  status: string;
  error: string | null;
  sentAt: string | null;
  createdAt: string;
  sentBy: string | null;
}

const PROVIDERS: { value: WhatsAppProvider; label: string; hint: string }[] = [
  { value: "CLICK_TO_CHAT", label: "Click to chat (free, no setup)", hint: "Each message opens in WhatsApp on this device, ready to send. You press send for every customer." },
  { value: "WAHA", label: "WAHA gateway (free, self-hosted)", hint: "Messages are sent for you from your business WhatsApp number through a WAHA server you run." },
  { value: "EVOLUTION", label: "Evolution API gateway (free, self-hosted)", hint: "Messages are sent for you from your business WhatsApp number through an Evolution API server you run." },
];

const PLACEHOLDERS = [
  { token: "{first_name}", label: "First name" },
  { token: "{name}", label: "Full name" },
  { token: "{balance}", label: "Balance owed" },
  { token: "{business}", label: "Business name" },
];

export function useWhatsAppSettings(enabled = true, root = "/api/whatsapp/settings") {
  return useQuery({ queryKey: ["whatsapp-settings"], queryFn: () => get<WhatsAppSettings>(root), enabled });
}

/** Opens a wa.me link in a new tab without giving WhatsApp's page a handle on this one. */
function openLink(link: string) {
  window.open(link, "_blank", "noopener,noreferrer");
}

type Tab = "bulk" | "greetings" | "history" | "setup";

export function WhatsApp() {
  const can = useCan();
  const [params, setParams] = useSearchParams();
  const bulk = can("whatsapp.bulk");
  const [tab, setTab] = useState<Tab>(bulk ? "bulk" : "history");
  const settings = useWhatsAppSettings();
  const openId = params.get("campaign") ? Number(params.get("campaign")) : null;
  const s = settings.data;
  return (
    <>
      <PageHeader title="WhatsApp" description="Message your customers on WhatsApp, one at a time from a customer's page or all at once from here." />
      {s && (
        <div className="mb-5">
          {s.provider === "CLICK_TO_CHAT" ? (
            <Alert tone="info" title="Sending with click to chat">
              Each message opens in WhatsApp on this device with the text filled in; you press send. {can("org.manage") ? "To send bulk messages automatically from your business number, connect a free WAHA or Evolution API gateway under Setup." : "An owner or administrator can connect a gateway to send automatically."}
            </Alert>
          ) : s.lastCheckOk === false ? (
            <Alert tone="warning" title="The WhatsApp gateway is not ready">{s.lastCheckMessage}</Alert>
          ) : null}
        </div>
      )}
      <Tabs<Tab> value={tab} onChange={setTab} tabs={[
        { value: "bulk", label: "Bulk messages", hidden: !bulk },
        { value: "greetings", label: "Birthdays & greetings", hidden: !bulk },
        { value: "history", label: "Single messages" },
        { value: "setup", label: "Setup", hidden: !can("org.manage") },
      ]} />
      {settings.isLoading ? <Spinner /> : settings.error ? <Alert tone="error">{errorMessage(settings.error)}</Alert> : s && (
        <>
          {tab === "bulk" && bulk && <Bulk settings={s} onOpen={(id) => setParams({ campaign: String(id) })} />}
          {tab === "greetings" && bulk && <Greetings gateway={s.provider !== "CLICK_TO_CHAT"} onSetup={can("org.manage") ? () => setTab("setup") : undefined} />}
          {tab === "history" && <History />}
          {tab === "setup" && can("org.manage") && <Setup settings={s} />}
        </>
      )}
      {openId && s && <CampaignView id={openId} settings={s} onClose={() => setParams({})} />}
    </>
  );
}

// ------------------------------------------------------------------ bulk

function Bulk({ settings, onOpen }: { settings: WhatsAppSettings; onOpen: (id: number) => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [page, setPage] = useState(0);
  const [name, setName] = useState("");
  const [message, setMessage] = useState("Hello {first_name}, ");
  const [audience, setAudience] = useState<"ALL" | "OWING" | "SELECTED">("ALL");
  const [picked, setPicked] = useState<Customer[]>([]);
  const products = useMessageProducts();
  const area = useRef<HTMLTextAreaElement>(null);
  const ids = picked.map((c) => c.id);
  const preview = useQuery({
    queryKey: ["whatsapp-audience", audience, ids.join(",")],
    queryFn: () => post<{ customers: number; withPhone: number }>("/api/whatsapp/audience", { audience, customerIds: ids }),
  });
  const list = useQuery({ queryKey: ["whatsapp-campaigns", page], queryFn: () => get<Page<CampaignRow>>(`/api/whatsapp/campaigns?page=${page}&size=20`) });
  const create = useMutation({
    mutationFn: () => post<Campaign>("/api/whatsapp/campaigns", { name, message, audience, customerIds: ids, ...products.body }),
    onSuccess: (c) => {
      qc.invalidateQueries({ queryKey: ["whatsapp-campaigns"] });
      toast({ tone: "success", title: `Bulk message ready for ${c.total - c.skipped} customer(s)` });
      setName("");
      products.clear();
      onOpen(c.id);
    },
  });
  const insert = (token: string) => {
    const el = area.current;
    if (!el) return setMessage((m) => m + token);
    const start = el.selectionStart ?? message.length;
    const end = el.selectionEnd ?? message.length;
    setMessage(message.slice(0, start) + token + message.slice(end));
    requestAnimationFrame(() => { el.focus(); el.setSelectionRange(start + token.length, start + token.length); });
  };
  const reach = preview.data?.withPhone ?? 0;
  const gateway = settings.provider !== "CLICK_TO_CHAT";
  return (
    <div className="grid gap-6 xl:grid-cols-[minmax(0,1fr)_minmax(0,1.1fr)]">
      <Card title="New bulk message" description={gateway
        ? `Sent automatically from your WhatsApp number, one message every ${settings.delaySeconds} seconds.`
        : "You will open each customer's chat in turn and press send in WhatsApp."}>
        <div className="space-y-4">
          {create.error && <Alert tone="error">{errorMessage(create.error)}</Alert>}
          <Input label="Name (for your records)" value={name} onChange={(e) => setName(e.target.value)} placeholder="e.g. December promo" maxLength={120} />
          <Select label="Send to" value={audience} onChange={(e) => setAudience(e.target.value as typeof audience)}>
            <option value="ALL">All active customers with a phone number</option>
            <option value="OWING">Customers who owe money</option>
            <option value="SELECTED">Customers I choose</option>
          </Select>
          {audience === "SELECTED" && <CustomerChooser picked={picked} onChange={setPicked} />}
          <Field label="Message" htmlFor="wa-message" hint="Placeholders are replaced for each customer.">
            <textarea id="wa-message" ref={area} className="input min-h-36" value={message} maxLength={4000} onChange={(e) => setMessage(e.target.value)} />
          </Field>
          <div className="flex flex-wrap gap-1.5">
            {PLACEHOLDERS.map((p) => (
              <button key={p.token} type="button" onClick={() => insert(p.token)}
                className="rounded-full bg-cloud px-2.5 py-1 text-xs font-semibold text-navy ring-1 ring-line hover:bg-emerald-50">
                + {p.label}
              </button>
            ))}
          </div>
          <ProductChooser products={products} />
          <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl bg-cloud p-3 text-sm">
            <span className="text-slate">
              {preview.isLoading ? "Counting customers…" : preview.data ? (
                <><span className="font-semibold text-navy">{reach}</span> customer{reach === 1 ? "" : "s"} will get it
                  {preview.data.customers > reach && <> · {preview.data.customers - reach} skipped (no usable phone number)</>}</>
              ) : preview.error ? errorMessage(preview.error) : null}
            </span>
            <Button loading={create.isPending} disabled={!message.trim() || reach === 0} onClick={() => create.mutate()}>
              <Send className="size-4" />{gateway ? "Start sending" : "Prepare messages"}
            </Button>
          </div>
          {gateway && (
            <p className="text-xs text-slate">
              Only message customers who expect to hear from you. WhatsApp may block numbers that send many unwanted messages.
            </p>
          )}
        </div>
      </Card>
      <Card title="Bulk messages">
        {list.isLoading ? <Spinner /> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No bulk messages yet.</p>}
            head={<><Th>Message</Th><Th>Status</Th><Th right>Sent</Th><Th right>Failed</Th><Th right>Skipped</Th></>}>
            {list.data?.items.map((c) => (
              <tr key={c.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => onOpen(c.id)}>
                <td><p className="font-semibold text-navy">{c.name}</p><p className="text-xs text-slate">{dateTime(c.createdAt)}{c.createdByName ? ` · ${c.createdByName}` : ""}</p></td>
                <td><Badge tone={campaignTone(c.status)}>{titleCase(c.status)}</Badge></td>
                <td className="num text-right">{c.sent} / {c.total - c.skipped}</td>
                <td className={clsx("num text-right", c.failed > 0 ? "font-semibold text-danger" : "text-slate")}>{c.failed || "—"}</td>
                <td className="num text-right text-slate">{c.skipped || "—"}</td>
              </tr>
            ))}
          </Table>
        )}
        {list.data && <Pager page={page} size={20} total={list.data.total} onChange={setPage} />}
      </Card>
    </div>
  );
}

/** The products chosen for a message, and the shop that sells them. */
function useMessageProducts() {
  const [current, , stores] = useWarehouse();
  const [store, setStore] = useState<number>();
  const [picked, setPicked] = useState<Product[]>([]);
  const shops = stores.filter((s) => (s as { kind?: string }).kind !== "WAREHOUSE");
  const shop = shops.find((s) => s.id === store) ?? shops.find((s) => s.id === current?.id) ?? shops[0];
  return {
    shops, shop, picked, setPicked, clear: () => setPicked([]),
    setShop: (id: number) => { setStore(id); setPicked([]); },
    body: picked.length > 0 ? { productIds: picked.map((p) => p.id), warehouseId: shop?.id } : {},
  };
}

/** Adds products in stock to a message. The customer taps one to see it, order and pay. */
function ProductChooser({ products: { shops, shop, setShop, picked, setPicked } }: { products: ReturnType<typeof useMessageProducts> }) {
  const can = useCan();
  const allowed = can("products.view") || can("sales.create");
  const [open, setOpen] = useState(false);
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const account = usePaymentAccount(open);
  const found = useQuery({
    queryKey: ["message-products", shop?.id, term], enabled: open && !!shop && allowed,
    queryFn: () => get<Page<Product>>(`/api/catalog/products?status=ACTIVE&page=0&size=50&warehouseId=${shop!.id}&q=${encodeURIComponent(term)}`),
  });
  if (!allowed || !shop) return null;
  const has = (id: number) => picked.some((p) => p.id === id);
  if (!open) return <Button variant="secondary" onClick={() => setOpen(true)}><ShoppingBag className="size-4" />Add products customers can order</Button>;
  return (
    <fieldset className="space-y-3 rounded-xl p-3 ring-1 ring-line">
      <legend className="px-1 text-sm font-semibold text-navy">Products to order</legend>
      {account.data && !account.data.accountNumber && <Alert tone="warning" title="No payment account yet">The business owner must set the account customers pay into under <Link className="font-semibold underline" to="/app/settings/orders">Settings, Online orders</Link>.</Alert>}
      {shops.length > 1 && <Select label="Shop that sells them" value={shop.id} onChange={(e) => setShop(Number(e.target.value))}>{shops.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</Select>}
      <SearchBox value={q} onChange={setQ} placeholder="Find products" />
      {picked.length > 0 && <div className="flex flex-wrap gap-1.5">{picked.map((p) => (
        <button key={p.id} type="button" aria-label={`Remove ${p.name}`} onClick={() => setPicked(picked.filter((x) => x.id !== p.id))} className="rounded-full bg-emerald-50 px-2.5 py-1 text-xs font-semibold text-emerald-600 ring-1 ring-emerald/20">{p.name} ×</button>
      ))}</div>}
      <ul className="max-h-56 divide-y divide-line overflow-y-auto text-sm">
        {found.isLoading && <li className="py-2 text-slate">Searching…</li>}
        {found.error && <li className="py-2 text-danger">{errorMessage(found.error)}</li>}
        {found.data?.items.map((p) => {
          const priceless = !(Number(p.sellingPrice) > 0);
          const out = priceless || (p.stocked && Number(p.available) <= 0);
          return (
            <li key={p.id}><label className={clsx("flex items-center gap-3 px-1 py-2", out ? "opacity-50" : "cursor-pointer")}>
              <input type="checkbox" checked={has(p.id)} disabled={out || (!has(p.id) && picked.length >= 20)} onChange={() => setPicked(has(p.id) ? picked.filter((x) => x.id !== p.id) : [...picked, p])} />
              <span className="flex-1 font-medium text-navy">{p.name}</span>
              <span className="num text-xs text-slate">{priceless ? "set a selling price first" : <>{money(p.sellingPrice)} · {out ? "out of stock" : p.stocked ? `${Number(p.available)} ${p.unitCode}` : "service"}</>}</span>
            </label></li>
          );
        })}
        {found.data?.items.length === 0 && <li className="py-2 text-slate">No products found.</li>}
      </ul>
      <p className="text-xs text-slate">Each product is added under your message with its price and a link. Up to 20.</p>
    </fieldset>
  );
}

function CustomerChooser({ picked, onChange }: { picked: Customer[]; onChange: (c: Customer[]) => void }) {
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const found = useQuery({ queryKey: ["customers", term, false, 0], queryFn: () => get<Page<Customer>>(`/api/customers?page=0&size=30&q=${encodeURIComponent(term)}`) });
  const has = (id: number) => picked.some((p) => p.id === id);
  const toggle = (c: Customer) => onChange(has(c.id) ? picked.filter((p) => p.id !== c.id) : [...picked, c]);
  return (
    <div className="rounded-xl p-3 ring-1 ring-line">
      <SearchBox value={q} onChange={setQ} placeholder="Find customers by name or phone" />
      {picked.length > 0 && (
        <div className="mt-3 flex flex-wrap gap-1.5">
          {picked.map((c) => (
            <button key={c.id} type="button" onClick={() => toggle(c)} className="rounded-full bg-emerald-50 px-2.5 py-1 text-xs font-semibold text-emerald-600 ring-1 ring-emerald/20">
              {c.name} ×
            </button>
          ))}
        </div>
      )}
      <ul className="mt-3 max-h-56 divide-y divide-line overflow-y-auto text-sm">
        {found.isLoading && <li className="py-2 text-slate">Searching…</li>}
        {found.data?.items.map((c) => (
          <li key={c.id}>
            <label className="flex cursor-pointer items-center gap-3 px-1 py-2">
              <input type="checkbox" checked={has(c.id)} onChange={() => toggle(c)} />
              <span className="flex-1 font-medium text-navy">{c.name}</span>
              <span className={clsx("text-xs", c.phone ? "text-slate" : "text-danger")}>{c.phone || "No phone"}</span>
            </label>
          </li>
        ))}
        {found.data?.items.length === 0 && <li className="py-2 text-slate">No customers found.</li>}
      </ul>
    </div>
  );
}

function campaignTone(status: string) {
  if (status === "SENDING") return "gold" as const;
  if (status === "PAUSED") return "navy" as const;
  return statusTone(status);
}

// ------------------------------------------------------------------ one bulk message

function CampaignView({ id, settings, onClose }: { id: number; settings: WhatsAppSettings; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const detail = useQuery({ queryKey: ["whatsapp-campaign", id], queryFn: () => get<Campaign>(`/api/whatsapp/campaigns/${id}`) });
  const c = detail.data;
  const gateway = c ? c.provider !== "CLICK_TO_CHAT" : false;
  const [live, setLive] = useState<Progress | null>(null);
  const [error, setError] = useState<string | null>(null);
  const refresh = () => {
    qc.invalidateQueries({ queryKey: ["whatsapp-campaign", id] });
    qc.invalidateQueries({ queryKey: ["whatsapp-campaigns"] });
  };
  const status = live?.status ?? c?.status;

  // While this screen is open, a gateway bulk message is sent from here at the set pace; the server's background job
  // carries on when the screen is closed. The server decides whose turn it is, so the two never double up.
  useEffect(() => {
    if (!c || !gateway || status !== "SENDING") return;
    let stopped = false;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const tick = async () => {
      try {
        const p = await post<Progress>(`/api/whatsapp/campaigns/${id}/send-next`);
        if (stopped) return;
        setError(null);
        setLive(p);
        qc.invalidateQueries({ queryKey: ["whatsapp-campaign", id] });
        if (p.status !== "SENDING") { qc.invalidateQueries({ queryKey: ["whatsapp-campaigns"] }); return; }
        timer = setTimeout(tick, Math.max(1, p.waitSeconds) * 1000);
      } catch (e) {
        if (stopped) return;
        setError(errorMessage(e));
        timer = setTimeout(tick, 15_000);
      }
    };
    timer = setTimeout(tick, Math.max(0, c.waitSeconds) * 1000);
    return () => { stopped = true; if (timer) clearTimeout(timer); };
    // Restart the loop only when the campaign starts or stops sending, not on every progress update.
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [id, gateway, status, c?.id]);

  const action = useMutation({
    mutationFn: (what: "pause" | "resume" | "cancel" | "retry-failed") => post<Campaign>(`/api/whatsapp/campaigns/${id}/${what}`),
    onSuccess: (r) => { setLive(null); qc.setQueryData(["whatsapp-campaign", id], r); refresh(); },
    onError: (e) => toast({ tone: "error", title: errorMessage(e) }),
  });
  const opened = useMutation({
    mutationFn: (m: CampaignMessage) => post<Progress>(`/api/whatsapp/campaigns/${id}/messages/${m.id}/opened`),
    onSuccess: (p) => { setLive(p); refresh(); },
  });
  const open = (m: CampaignMessage) => {
    if (!m.link) return;
    openLink(m.link);
    if (m.status === "QUEUED") opened.mutate(m);
  };

  const n = live ?? c;
  const reachable = n ? n.total - n.skipped : 0;
  const done = n ? n.sent + n.failed : 0;
  const pct = reachable > 0 ? Math.round((done / reachable) * 100) : 100;
  const nextQueued = c?.messages.find((m) => m.status === "QUEUED");
  const active = status === "SENDING" || status === "PAUSED";
  return (
    <Dialog open onClose={onClose} title={c?.name ?? "Bulk message"} size="xl"
      footer={c && <>
        {status === "SENDING" && gateway && <Button variant="secondary" loading={action.isPending} onClick={() => action.mutate("pause")}><Pause className="size-4" />Pause</Button>}
        {status === "PAUSED" && <Button variant="secondary" loading={action.isPending} onClick={() => action.mutate("resume")}><Play className="size-4" />Resume</Button>}
        {(n?.failed ?? 0) > 0 && status !== "CANCELLED" && <Button variant="secondary" loading={action.isPending} onClick={() => action.mutate("retry-failed")}><RotateCcw className="size-4" />Retry failed</Button>}
        {active && <Button variant="danger" loading={action.isPending} onClick={() => { if (window.confirm("Stop this bulk message? Messages not yet sent will not be sent.")) action.mutate("cancel"); }}><XCircle className="size-4" />Stop</Button>}
        {!gateway && status === "SENDING" && nextQueued && <Button onClick={() => open(nextQueued)}><ExternalLink className="size-4" />Open next chat ({nextQueued.recipientName})</Button>}
      </>}>
      {!c || !n ? <Spinner /> : (
        <div className="space-y-5">
          <div className="grid gap-3 sm:grid-cols-4">
            <Stat label="Status" value={<Badge tone={campaignTone(status ?? "")}>{titleCase(status)}</Badge>} />
            <Stat label={gateway ? "Sent" : "Opened"} value={`${n.sent} / ${reachable}`} tone="green" />
            <Stat label="Failed" value={n.failed} tone={n.failed > 0 ? "red" : undefined} />
            <Stat label="Skipped" value={n.skipped} hint={n.skipped > 0 ? "No usable phone number" : undefined} />
          </div>
          <div>
            <div className="h-2.5 overflow-hidden rounded-full bg-cloud" role="progressbar" aria-valuenow={pct} aria-valuemin={0} aria-valuemax={100}>
              <div className="h-full rounded-full bg-emerald transition-all" style={{ width: `${pct}%` }} />
            </div>
            <p className="mt-2 text-sm text-slate">
              {status === "SENDING" && gateway && (live && live.waitSeconds > 0 ? `Next message in about ${live.waitSeconds} seconds. ` : "Sending… ")}
              {status === "SENDING" && gateway && "You can close this window; sending carries on in the background."}
              {status === "SENDING" && !gateway && "Open each chat, press send in WhatsApp, then come back for the next one."}
              {(live?.statusReason ?? c.statusReason) && <span className="block font-medium text-navy">{live?.statusReason ?? c.statusReason}</span>}
            </p>
            {error && <Alert tone="warning">{error}</Alert>}
          </div>
          <div className="rounded-xl bg-cloud p-3 text-sm whitespace-pre-wrap text-navy">{c.message}</div>
          <div className="overflow-x-auto rounded-xl ring-1 ring-line">
            <table className="w-full text-sm">
              <thead><tr className="border-b border-line bg-cloud/60"><th className="table-head py-2 pl-4">Customer</th><th className="table-head">Phone</th><th className="table-head">Status</th><th className="table-head pr-4" /></tr></thead>
              <tbody>
                {c.messages.map((m) => (
                  <tr key={m.id} className="border-b border-line/70 last:border-0">
                    <td className="py-2 pl-4 font-medium text-navy">{m.recipientName ?? "—"}</td>
                    <td className="num text-slate">{m.phone ? (m.status === "SKIPPED" ? m.phone : `+${m.phone}`) : "—"}</td>
                    <td>
                      <Badge tone={m.status === "SENT" || m.status === "OPENED" ? "green" : m.status === "FAILED" ? "red" : m.status === "QUEUED" || m.status === "SENDING" ? "gold" : "slate"}>{titleCase(m.status)}</Badge>
                      {m.error && <p className="mt-0.5 text-xs text-slate">{m.error}</p>}
                    </td>
                    <td className="pr-4 text-right">
                      {m.link && !gateway && (m.status === "QUEUED" || m.status === "OPENED") && (
                        <Button size="sm" variant={m.status === "QUEUED" ? "primary" : "secondary"} onClick={() => open(m)}><ExternalLink className="size-3.5" />{m.status === "QUEUED" ? "Open chat" : "Open again"}</Button>
                      )}
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {!gateway && settings.provider !== "CLICK_TO_CHAT" && <p className="text-xs text-slate">This bulk message was prepared for click to chat before a gateway was connected.</p>}
        </div>
      )}
    </Dialog>
  );
}

// ------------------------------------------------------------------ single messages

function History() {
  const [page, setPage] = useState(0);
  const list = useQuery({ queryKey: ["whatsapp-messages", page], queryFn: () => get<Page<SentMessage>>(`/api/whatsapp/messages?page=${page}&size=30`) });
  return (
    <Card title="Single messages" description="Messages sent to one customer from their page in Customers.">
      {list.isLoading ? <Spinner /> : (
        <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">No messages yet. Open a customer and choose WhatsApp.</p>}
          head={<><Th>Customer</Th><Th>Message</Th><Th>Status</Th><Th>When</Th></>}>
          {list.data?.items.map((m) => (
            <tr key={m.id}>
              <td><p className="font-semibold text-navy">{m.recipientName ?? `+${m.phone}`}</p><p className="num text-xs text-slate">+{m.phone}</p></td>
              <td className="max-w-md"><p className="line-clamp-2 text-slate">{m.body}</p></td>
              <td><Badge tone={m.status === "SENT" || m.status === "OPENED" ? "green" : m.status === "FAILED" ? "red" : "slate"}>{titleCase(m.status)}</Badge>{m.error && <p className="mt-0.5 text-xs text-slate">{m.error}</p>}</td>
              <td className="text-slate">{dateTime(m.sentAt ?? m.createdAt)}{m.sentBy && <p className="text-xs">{m.sentBy}</p>}</td>
            </tr>
          ))}
        </Table>
      )}
      {list.data && <Pager page={page} size={30} total={list.data.total} onChange={setPage} />}
    </Card>
  );
}

// ------------------------------------------------------------------ setup

/** {@code root} is where the settings live: a hospital keeps its own beside its patient messages. */
export function Setup({ settings, root = "/api/whatsapp/settings" }: { settings: WhatsAppSettings; root?: string }) {
  const qc = useQueryClient();
  const toast = useToast();
  const [f, setF] = useState({
    provider: settings.provider, baseUrl: settings.baseUrl ?? "", apiKey: "", instanceName: settings.instanceName ?? "",
    defaultCountryCode: settings.defaultCountryCode, delaySeconds: String(settings.delaySeconds),
  });
  const set = (k: keyof typeof f) => (e: { target: { value: string } }) => setF((s) => ({ ...s, [k]: e.target.value }));
  const save = useMutation({
    mutationFn: () => put<WhatsAppSettings>(root, { ...f, delaySeconds: Number(f.delaySeconds) }),
    onSuccess: (s) => { qc.setQueryData(["whatsapp-settings"], s); setF((x) => ({ ...x, apiKey: "" })); toast({ tone: "success", title: "WhatsApp settings saved" }); },
  });
  const test = useMutation({
    mutationFn: () => post<{ ok: boolean; message: string }>(`${root}/test`),
    onSuccess: () => qc.invalidateQueries({ queryKey: ["whatsapp-settings"] }),
  });
  const gateway = f.provider !== "CLICK_TO_CHAT";
  const changed = f.provider !== settings.provider || f.baseUrl !== (settings.baseUrl ?? "") || f.apiKey !== "" || f.instanceName !== (settings.instanceName ?? "")
    || f.defaultCountryCode !== settings.defaultCountryCode || f.delaySeconds !== String(settings.delaySeconds);
  return (
    <div className="grid gap-6 xl:grid-cols-[minmax(0,1.2fr)_minmax(0,1fr)]">
      <Card title="How messages are sent">
        <div className="space-y-4">
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
          <div className="space-y-2" role="radiogroup" aria-label="Sending method">
            {PROVIDERS.map((p) => (
              <label key={p.value} className={clsx("flex cursor-pointer gap-3 rounded-xl p-3 ring-1", f.provider === p.value ? "bg-emerald-50 ring-emerald/40" : "ring-line hover:bg-cloud")}>
                <input type="radio" name="wa-provider" className="mt-1" checked={f.provider === p.value} onChange={() => setF((s) => ({ ...s, provider: p.value }))} />
                <span><span className="block font-semibold text-navy">{p.label}</span><span className="text-sm text-slate">{p.hint}</span></span>
              </label>
            ))}
          </div>
          {gateway && (
            <div className="grid gap-4 sm:grid-cols-2">
              <div className="sm:col-span-2">
                <Input label="Gateway address" value={f.baseUrl} onChange={set("baseUrl")} placeholder="https://whatsapp.yourbusiness.com" hint="The public https:// address of your gateway server." />
              </div>
              <Input label="API key" type="password" autoComplete="off" value={f.apiKey} onChange={set("apiKey")}
                placeholder={settings.hasApiKey ? "Saved. Leave blank to keep it" : ""} hint={f.provider === "WAHA" ? "WAHA_API_KEY of your WAHA server" : "AUTHENTICATION_API_KEY of your Evolution server"} />
              <Input label={f.provider === "WAHA" ? "Session name" : "Instance name"} value={f.instanceName} onChange={set("instanceName")}
                placeholder={f.provider === "WAHA" ? "default" : ""} hint={f.provider === "WAHA" ? "Leave blank for \"default\"" : "The instance linked to your WhatsApp number"} />
            </div>
          )}
          <div className="grid gap-4 sm:grid-cols-2">
            <Input label="Country code for local numbers" value={f.defaultCountryCode} onChange={set("defaultCountryCode")} inputMode="numeric" maxLength={4}
              hint="234 turns 0803… into +234803…" />
            {gateway && <Input label="Seconds between bulk messages" type="number" min={3} max={120} value={f.delaySeconds} onChange={set("delaySeconds")} hint="Slower is safer for your number" />}
          </div>
          <div className="flex flex-wrap gap-2">
            <Button loading={save.isPending} disabled={!changed} onClick={() => save.mutate()}>Save</Button>
            {settings.provider !== "CLICK_TO_CHAT" && <Button variant="secondary" loading={test.isPending} disabled={changed} onClick={() => test.mutate()}>Test connection</Button>}
          </div>
          {test.data && <Alert tone={test.data.ok ? "success" : "error"}>{test.data.message}</Alert>}
          {test.error && <Alert tone="error">{errorMessage(test.error)}</Alert>}
          {!test.data && settings.provider !== "CLICK_TO_CHAT" && settings.lastCheckedAt && (
            <p className={clsx("flex items-center gap-1.5 text-sm", settings.lastCheckOk ? "text-emerald-600" : "text-danger")}>
              {settings.lastCheckOk ? <CheckCircle2 className="size-4" /> : <XCircle className="size-4" />}
              Last checked {dateTime(settings.lastCheckedAt)}: {settings.lastCheckMessage}
            </p>
          )}
        </div>
      </Card>
      <Card title="Free gateways" description="Both are open source and free to run. They link to WhatsApp like WhatsApp Web does, from your own number.">
        <div className="space-y-4 text-sm text-slate">
          <div>
            <p className="font-semibold text-navy">WAHA (WhatsApp HTTP API)</p>
            <p>Run it on any server with Docker, then open its dashboard, start the <code>default</code> session and scan the QR code with the business phone.</p>
            <pre className="mt-2 overflow-x-auto rounded-lg bg-navy p-3 text-xs text-white">docker run -d -p 3000:3000 -e WAHA_API_KEY=choose-a-long-key devlikeapro/waha</pre>
          </div>
          <div>
            <p className="font-semibold text-navy">Evolution API</p>
            <p>Run it with Docker, create an instance, connect it by scanning the QR code, and enter the instance name here.</p>
          </div>
          <Alert tone="warning" title="Before you connect a gateway">
            These gateways are community projects, not WhatsApp's official Business API. Put the gateway behind https, keep its API key secret,
            and message only customers who expect to hear from you: WhatsApp can ban numbers that send bulk or unwanted messages.
          </Alert>
        </div>
      </Card>
    </div>
  );
}

// ------------------------------------------------------------------ from a customer's page

/** The WhatsApp button and message box on a customer's page. */
export function WhatsAppCustomerDialog({ customer, onClose }: { customer: { id: number; name: string; phone: string | null }; onClose: () => void }) {
  const qc = useQueryClient();
  const toast = useToast();
  const settings = useWhatsAppSettings();
  const [message, setMessage] = useState("Hello {first_name}, ");
  const products = useMessageProducts();
  const clickToChat = settings.data?.provider === "CLICK_TO_CHAT";
  const send = useMutation({
    mutationFn: async () => {
      // A tab opened before the request keeps the browser from blocking it as a pop-up.
      const tab = clickToChat ? window.open("about:blank", "_blank") : null;
      if (tab) tab.opener = null;
      try {
        const r = await post<{ status: string; link: string }>("/api/whatsapp/messages", { customerId: customer.id, message, ...products.body });
        if (clickToChat) {
          if (tab) tab.location.href = r.link;
          else openLink(r.link);
        }
        return r;
      } catch (e) {
        tab?.close();
        throw e;
      }
    },
    onSuccess: (r) => {
      qc.invalidateQueries({ queryKey: ["whatsapp-messages"] });
      toast({ tone: "success", title: r.status === "SENT" ? `WhatsApp message sent to ${customer.name}` : `WhatsApp opened for ${customer.name}` });
      onClose();
    },
  });
  return (
    <Dialog open onClose={onClose} title={`WhatsApp ${customer.name}`}
      footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button>
        <Button loading={send.isPending} disabled={!message.trim() || !settings.data} onClick={() => send.mutate()}>
          <MessageCircle className="size-4" />{clickToChat ? "Open in WhatsApp" : "Send"}
        </Button></>}>
      <div className="space-y-4">
        {send.error && <Alert tone="error">{errorMessage(send.error)}</Alert>}
        <p className="text-sm text-slate">To <span className="num font-semibold text-navy">{customer.phone}</span>
          {clickToChat ? ". WhatsApp opens with the message filled in; press send there." : `, from your WhatsApp number through your gateway.`}</p>
        <Field label="Message" htmlFor="wa-one" hint="{first_name}, {name}, {balance} and {business} are filled in for you.">
          <textarea id="wa-one" className="input min-h-32" value={message} maxLength={4000} onChange={(e) => setMessage(e.target.value)} autoFocus />
        </Field>
        <ProductChooser products={products} />
      </div>
    </Dialog>
  );
}
