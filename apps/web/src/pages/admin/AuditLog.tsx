import { useQuery } from "@tanstack/react-query";
import { Search } from "lucide-react";
import { useState } from "react";
import { Link } from "react-router-dom";
import { ApiError, get } from "../../lib/api";
import { dateTime, titleCase } from "../../lib/format";
import { Alert, Button, Card, Empty, PageHeader, Spinner } from "../../components/ui";

interface Entry {
  id: number;
  actorName: string;
  action: string;
  tenantId?: number;
  tenantName?: string;
  summary: string;
  ipAddress?: string;
  createdAt: string;
}

export function AuditLog() {
  const [q, setQ] = useState("");
  const [page, setPage] = useState(0);
  const list = useQuery({
    queryKey: ["admin", "audit", q, page],
    queryFn: () => get<{ items: Entry[]; total: number; size: number }>(`/api/platform/audit-logs?q=${encodeURIComponent(q)}&page=${page}`, "admin"),
  });
  return (
    <>
      <PageHeader title="Audit log" description="Every action taken by InventryPro staff. Entries cannot be edited or deleted." />
      <Card>
        <label className="relative block max-w-md">
          <span className="sr-only">Search</span>
          <Search className="absolute top-3 left-3 size-4 text-slate" aria-hidden />
          <input className="input pl-9" placeholder="Search actions, businesses or details" value={q} onChange={(e) => { setQ(e.target.value); setPage(0); }} />
        </label>
        <div className="mt-4">
          {list.isLoading ? <Spinner /> : list.isError ? <Alert tone="error">Could not load the audit log. {(list.error as ApiError).message}</Alert> : !list.data?.items.length ? <Empty title="Nothing recorded yet" /> : (
            <ul className="divide-y divide-line text-sm">
              {list.data.items.map((e) => (
                <li key={e.id} className="py-3">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <span className="font-semibold text-navy">{titleCase(e.action)}</span>
                    <span className="text-slate">{dateTime(e.createdAt)}</span>
                  </div>
                  <p className="mt-0.5 text-charcoal">{e.summary}</p>
                  <p className="mt-0.5 text-xs text-slate">
                    {e.actorName}{e.ipAddress && ` · ${e.ipAddress}`}
                    {e.tenantId && <> · <Link className="hover:underline" to={`/admin/tenants/${e.tenantId}`}>{e.tenantName}</Link></>}
                  </p>
                </li>
              ))}
            </ul>
          )}
        </div>
        {list.data && list.data.total > list.data.size && (
          <div className="mt-4 flex justify-end gap-2">
            <Button variant="secondary" size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Newer</Button>
            <Button variant="secondary" size="sm" disabled={(page + 1) * list.data.size >= list.data.total} onClick={() => setPage(page + 1)}>Older</Button>
          </div>
        )}
      </Card>
    </>
  );
}
