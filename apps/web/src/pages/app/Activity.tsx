import { useQuery } from "@tanstack/react-query";
import { Download } from "lucide-react";
import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Pager, SearchBox, Table, Th, addDays, today, useDebounced } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, PageHeader, Spinner } from "../../components/ui";
import { errorMessage, get } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { useUserSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { downloadCsv } from "./Reports";

interface Entry {
  id: number;
  action: string;
  entityType: string;
  entityId: string | null;
  summary: string;
  details: unknown;
  actorType: string;
  actorName: string;
  userId: number | null;
  branchId: number | null;
  branchName: string | null;
  ipAddress: string | null;
  userAgent: string | null;
  createdAt: string;
}

const AREAS: { value: string; label: string; types: string[]; tone: "green" | "gold" | "navy" | "slate" | "red" }[] = [
  { value: "SALES", label: "Sales and payments", types: ["SALE", "PAYMENT", "CUSTOMER", "TILL"], tone: "green" },
  { value: "STOCK", label: "Stock and products", types: ["ADJUSTMENT", "PRODUCT", "TRANSFER", "STOCKTAKE"], tone: "gold" },
  { value: "PURCHASING", label: "Purchasing", types: ["PURCHASE_ORDER", "GOODS_RECEIPT", "SUPPLIER_INVOICE", "SUPPLIER"], tone: "navy" },
  { value: "MONEY", label: "Money and books", types: ["EXPENSE", "JOURNAL", "ACCOUNT", "MONEY_ACCOUNT", "PERIOD"], tone: "slate" },
  { value: "TEAM", label: "Team and access", types: ["USER", "ROLE", "EMPLOYEE", "BRANCH", "WAREHOUSE"], tone: "red" },
  { value: "SETTINGS", label: "Settings and plan", types: ["ORGANISATION", "SUBSCRIPTION", "TENANT"], tone: "slate" },
];

export const areaOf = (entityType: string) => AREAS.find((a) => a.types.includes(entityType));

/** Where the record an entry is about can be opened, when it has a screen of its own. */
function linkFor(e: Entry) {
  if (!e.entityId) return null;
  switch (e.entityType) {
    case "SALE": return `/app/sales/${e.entityId}`;
    case "PURCHASE_ORDER": return `/app/purchasing/${e.entityId}`;
    case "CUSTOMER": return `/app/customers?id=${e.entityId}`;
    case "SUPPLIER": return `/app/suppliers?id=${e.entityId}`;
    default: return null;
  }
}

function device(ua: string | null) {
  if (!ua) return null;
  const os = /iPhone|iPad/.test(ua) ? "iPhone/iPad" : /Android/.test(ua) ? "Android" : /Windows/.test(ua) ? "Windows" : /Mac OS/.test(ua) ? "Mac" : /Linux/.test(ua) ? "Linux" : "";
  const browser = /Edg\//.test(ua) ? "Edge" : /Firefox\//.test(ua) ? "Firefox" : /Chrome\//.test(ua) ? "Chrome" : /Safari\//.test(ua) ? "Safari" : "";
  return [browser, os].filter(Boolean).join(" on ") || null;
}

function pretty(details: unknown) {
  if (typeof details !== "string") return JSON.stringify(details, null, 2);
  try {
    return JSON.stringify(JSON.parse(details), null, 2);
  } catch {
    return details;
  }
}

export function Activity() {
  const { me } = useUserSession();
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const [open, setOpen] = useState<Entry | null>(null);
  const term = useDebounced(q, 300);
  const userId = params.get("userId") ?? "";
  const branchId = params.get("branchId") ?? "";
  const area = params.get("area") ?? "";
  const from = params.get("from") ?? addDays(today(), -29);
  const to = params.get("to") ?? today();
  const signIns = params.get("signIns") === "1";
  const set = (k: string, v: string) => {
    const next = new URLSearchParams(params);
    if (v) next.set(k, v); else next.delete(k);
    setParams(next, { replace: true });
    setPage(0);
  };
  const people = useQuery({ queryKey: ["activity-people"], queryFn: () => get<{ userId: number; name: string }[]>("/api/audit-logs/people") });
  const query = `area=${area}&userId=${userId}&branchId=${branchId}&from=${from}&to=${to}&signIns=${signIns}&q=${encodeURIComponent(term)}`;
  const list = useQuery({
    queryKey: ["activity", query, page],
    queryFn: () => get<Page<Entry>>(`/api/audit-logs?${query}&page=${page}&size=50`),
  });
  const who = people.data?.find((p) => String(p.userId) === userId)?.name;
  const where = me?.branches.find((b) => String(b.id) === branchId)?.name;
  const exportCsv = async () => {
    const all = await get<Page<Entry>>(`/api/audit-logs?${query}&page=0&size=200`);
    downloadCsv(`activity-${from}-to-${to}.csv`, ["When", "Who", "Branch", "Area", "What", "Action", "IP address"],
      all.items.map((e) => [e.createdAt, e.actorName, e.branchName ?? "Business-wide", areaOf(e.entityType)?.label ?? titleCase(e.entityType), e.summary, e.action, e.ipAddress ?? ""]));
  };
  return (
    <>
      <PageHeader title={me?.product === "HOSPITAL" ? "Audit trail" : "Activity"} description={me?.product === "HOSPITAL" ? "Everything your team does: dispensing, stock changes, approvals, attendance corrections, payments and changes to access. It cannot be edited or deleted." : "Everything your team does in InventryPro: sales, cancellations, stock changes, orders, payments and changes to access. It cannot be edited or deleted."}
        actions={<Button variant="secondary" onClick={exportCsv}><Download className="size-4" />Export CSV</Button>} />
      <Card>
        <div className="mb-4 flex flex-wrap items-center gap-2">
          <SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Search what happened, e.g. an invoice number" />
          <select className="input w-auto" aria-label="Person" value={userId} onChange={(e) => set("userId", e.target.value)}>
            <option value="">Everyone</option>
            {people.data?.map((p) => <option key={p.userId} value={p.userId}>{p.name}</option>)}
          </select>
          {(me?.branches.length ?? 0) > 1 && (
            <select className="input w-auto" aria-label="Branch" value={branchId} onChange={(e) => set("branchId", e.target.value)}>
              <option value="">All branches</option>
              {me?.branches.map((b) => <option key={b.id} value={b.id}>{b.name}</option>)}
            </select>
          )}
          <select className="input w-auto" aria-label="Area" value={area} onChange={(e) => set("area", e.target.value)}>
            <option value="">All areas</option>
            {AREAS.map((a) => <option key={a.value} value={a.value}>{a.label}</option>)}
          </select>
        </div>
        <div className="mb-4 flex flex-wrap items-center gap-3 text-sm">
          <label className="flex items-center gap-2">From <input type="date" className="input w-auto py-1.5" value={from} max={to} onChange={(e) => set("from", e.target.value)} /></label>
          <label className="flex items-center gap-2">to <input type="date" className="input w-auto py-1.5" value={to} min={from} max={today()} onChange={(e) => set("to", e.target.value)} /></label>
          <label className="flex items-center gap-2"><input type="checkbox" checked={signIns} onChange={(e) => set("signIns", e.target.checked ? "1" : "")} />Include sign-ins</label>
          {(who || where) && <span className="text-slate">Showing {who ?? "everyone"}{where ? ` at ${where}` : ""}. <button className="font-semibold text-emerald-600 hover:underline" onClick={() => setParams({}, { replace: true })}>Clear</button></span>}
        </div>
        {list.isLoading ? <Spinner /> : list.isError ? <Alert tone="error">{errorMessage(list.error)}</Alert> : (
          <Table empty={list.data?.items.length === 0 && <p className="py-10 text-center text-slate">Nothing in this period.</p>}
            head={<><Th>When</Th><Th>Who</Th><Th>What happened</Th><Th>Area</Th><Th>Branch</Th></>}>
            {list.data?.items.map((e) => {
              const a = areaOf(e.entityType);
              return (
                <tr key={e.id} className="cursor-pointer hover:bg-cloud/60" onClick={() => setOpen(e)}>
                  <td className="whitespace-nowrap text-slate">{dateTime(e.createdAt)}</td>
                  <td className="whitespace-nowrap">
                    {e.userId ? <button className="font-semibold text-navy hover:underline" onClick={(ev) => { ev.stopPropagation(); set("userId", String(e.userId)); }}>{e.actorName}</button>
                      : <span className="text-slate">{e.actorName}</span>}
                  </td>
                  <td className={e.action === "LOGIN_FAILED" || e.action.endsWith("CANCELLED") ? "text-danger" : "text-navy"}>{e.summary}</td>
                  <td>{a ? <Badge tone={a.tone}>{a.label}</Badge> : <Badge>{titleCase(e.entityType)}</Badge>}</td>
                  <td className="whitespace-nowrap text-slate">{e.branchName ?? "Business-wide"}</td>
                </tr>
              );
            })}
          </Table>
        )}
        {list.data && <Pager page={page} size={50} total={list.data.total} onChange={setPage} />}
      </Card>
      {open && (
        <Dialog open onClose={() => setOpen(null)} title="Activity details" size="lg">
          <dl className="grid grid-cols-[8rem_1fr] gap-x-4 gap-y-2 text-sm">
            <dt className="text-slate">What</dt><dd className="font-medium text-navy">{open.summary}</dd>
            <dt className="text-slate">Who</dt><dd>{open.actorName}{open.actorType !== "USER" ? ` (${titleCase(open.actorType)})` : ""}</dd>
            <dt className="text-slate">When</dt><dd>{dateTime(open.createdAt)}</dd>
            <dt className="text-slate">Branch</dt><dd>{open.branchName ?? "Business-wide"}</dd>
            <dt className="text-slate">Action</dt><dd className="font-mono text-xs">{open.action}</dd>
            {open.ipAddress && <><dt className="text-slate">From</dt><dd>{open.ipAddress}{device(open.userAgent) ? ` · ${device(open.userAgent)}` : ""}</dd></>}
          </dl>
          {linkFor(open) && <Link to={linkFor(open)!} className="mt-4 inline-block font-semibold text-emerald-600 hover:underline">Open the record →</Link>}
          {open.details != null && (
            <pre className="mt-4 max-h-72 overflow-auto rounded-xl bg-cloud p-3 text-xs">{pretty(open.details)}</pre>
          )}
        </Dialog>
      )}
    </>
  );
}
