import { useState } from "react";
import { useNavigate } from "react-router-dom";
import { Pager, SearchBox, useDebounced } from "../../components/kit";
import { Button, Card, PageHeader } from "../../components/ui";
import { useAdminSession } from "../../lib/session";
import type { Page } from "../../lib/types";
import { List, Pick, Status, query } from "../hospital/kit";
import { ModulesDialog, PRODUCT_NAME, useAdmin, type Product, type Setup } from "./shared";

interface Row { id: number; name: string; product: Product; status: string; planName: string }

/** One way in to every organisation's look and switched-on modules. */
export function BrandingHome() {
  const nav = useNavigate();
  const { me } = useAdminSession();
  const [q, setQ] = useState("");
  const [product, setProduct] = useState("");
  const [page, setPage] = useState(0);
  const [modules, setModules] = useState<number | null>(null);
  const list = useAdmin<Page<Row>>(`/tenants${query({ q: useDebounced(q, 250), product, page, size: 25 })}`);
  const setup = useAdmin<Setup>(modules ? `/tenants/${modules}/setup` : null);
  return (
    <>
      <PageHeader title="Branding and configuration" description="Choose an organisation to change its look or which modules it has." />
      <Card>
        <div className="mb-4 flex flex-wrap items-end gap-3"><SearchBox value={q} onChange={(v) => { setQ(v); setPage(0); }} placeholder="Name, email or ID" /><Pick label="Product" value={product} onChange={(v) => { setProduct(v); setPage(0); }} options={[["BUSINESS", "Business OS"], ["HOSPITAL", "Hospital OS"]]} all="Both products" /></div>
        <List q={list} rows={list.data?.items} empty="No organisation matches" cols={[{ head: "Organisation", main: true, cell: (t) => t.name }, { head: "Product", cell: (t) => PRODUCT_NAME[t.product] }, { head: "Plan", cell: (t) => t.planName }, { head: "Status", cell: (t) => <Status value={t.status} /> }]}
          actions={(t) => <span className="inline-flex flex-wrap justify-end gap-2">
            {me?.role === "SUPER_ADMIN" && <Button size="sm" variant="secondary" onClick={() => nav(`/admin/tenants/${t.id}?tab=${t.product === "HOSPITAL" ? "branding" : "letterhead"}`)}>{t.product === "HOSPITAL" ? "Branding" : "Letterhead"}</Button>}
            {me?.role !== "SUPPORT" && <Button size="sm" variant="secondary" loading={modules === t.id && setup.isLoading} onClick={() => setModules(t.id)}>Modules</Button>}
          </span>} />
        {list.data && <Pager page={page} size={25} total={list.data.total} onChange={setPage} />}
      </Card>
      {modules && setup.data && <ModulesDialog key={modules} tenantId={modules} modules={setup.data.modules} onClose={() => setModules(null)} />}
    </>
  );
}
