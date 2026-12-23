import { useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Tabs, useCan } from "../../components/kit";
import { Alert, Badge, Button, Card, Dialog, PageHeader, Spinner } from "../../components/ui";
import { errorMessage } from "../../lib/api";
import { date, money } from "../../lib/format";
import { Suppliers } from "../app/Parties";
import { List, nameOf, PROCUREMENT_CATEGORIES, useH, useSave } from "./kit";

interface Supplier { id: number; name: string; suppliedCategories: string[] | null }
interface View { categories: string[]; quotations: { id: number; quotedOn: string; reference: string | null; total: number; requisitionId: number; requisitionNo: string; title: string; chosen: boolean }[] }

export function HospitalSuppliers() {
  const [params, setParams] = useSearchParams();
  const tab = params.get("tab") ?? "all";
  return (
    <>
      <Tabs value={tab} onChange={(t) => setParams(t === "all" ? {} : { tab: t })} tabs={[{ value: "all", label: "Suppliers and balances" }, { value: "supplies", label: "What they supply and quoted" }]} />
      {tab === "all" ? <Suppliers /> : <Supplies />}
    </>
  );
}

function Supplies() {
  const q = useH<Supplier[]>("/suppliers");
  const [open, setOpen] = useState<Supplier | null>(null);
  return (
    <>
      <PageHeader title="What suppliers supply" />
      <Card><List q={q} rows={q.data} onOpen={setOpen} empty="No suppliers yet." cols={[{ head: "Supplier", main: true, cell: (s) => s.name }, { head: "Supplies", cell: (s) => (s.suppliedCategories?.length ? s.suppliedCategories.map((c) => nameOf(PROCUREMENT_CATEGORIES, c)).join(", ") : <span className="text-slate">Not recorded</span>) }]} /></Card>
      {open && <SupplierDialog s={open} onClose={() => setOpen(null)} />}
    </>
  );
}

function SupplierDialog({ s, onClose }: { s: Supplier; onClose: () => void }) {
  const can = useCan();
  const q = useH<View>(`/suppliers/${s.id}`);
  const [edited, setEdited] = useState<string[] | null>(null);
  const cats = edited ?? q.data?.categories ?? [];
  const save = useSave<void, unknown>(() => ({ method: "PUT", path: `/suppliers/${s.id}/categories`, body: { categories: cats } }), { say: "Supplier saved", quiet: true, then: onClose });
  const edit = can("suppliers.manage");
  return (
    <Dialog open onClose={onClose} title={s.name} size="lg" footer={edit && edited && <Button loading={save.isPending} onClick={() => save.mutate()}>Save</Button>}>
      {!q.data ? q.error ? <Alert tone="error">{errorMessage(q.error)}</Alert> : <Spinner /> : (
        <div className="flex flex-col gap-6">
          <fieldset disabled={!edit}><legend className="label">Supplies</legend><div className="grid gap-2 sm:grid-cols-2">{PROCUREMENT_CATEGORIES.map(([k, l]) => <label key={k} className="flex items-center gap-2 text-sm"><input type="checkbox" className="size-4 accent-[var(--color-emerald)]" checked={cats.includes(k)} onChange={() => setEdited(cats.includes(k) ? cats.filter((c) => c !== k) : [...cats, k])} />{l}</label>)}</div></fieldset>
          <section><h3 className="mb-2 text-sm font-bold">Quotations</h3>{q.data.quotations.length === 0 ? <p className="text-sm text-slate">None yet.</p> : <ul className="divide-y divide-line text-sm">{q.data.quotations.map((x) => <li key={x.id} className="flex flex-wrap justify-between gap-2 py-2.5"><Link className="font-medium text-navy hover:underline" to={`/hospital/procurement/${x.requisitionId}`}>{x.title}<span className="block text-xs font-normal text-slate">{x.requisitionNo}, {date(x.quotedOn)}</span></Link><span className="num font-semibold">{money(x.total)} {x.chosen && <Badge tone="green">Chosen</Badge>}</span></li>)}</ul>}</section>
          {save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}
        </div>
      )}
    </Dialog>
  );
}
