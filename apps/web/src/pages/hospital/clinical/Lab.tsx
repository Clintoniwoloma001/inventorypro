import clsx from "clsx";
import { useState } from "react";
import { useSearchParams } from "react-router-dom";
import { NumInput, SearchBox, Tabs, useCan, useDebounced } from "../../../components/kit";
import { Alert, Badge, Button, Card, Dialog, Empty, Field, Input, PageHeader, Spinner } from "../../../components/ui";
import { errorMessage } from "../../../lib/api";
import { List, Pick, query, ReasonDialog, sentence, Status, useH, useHospitalTime, useSave } from "../kit";
import { Chips, Fold, Results, Trail, usedBody, UsedItems, useMyStores, waited, who, type EventRow, type Result, type Used } from "./shared";
import { LabTests } from "./ClinicalSettings";

interface Param { key: string; label: string; type: "NUMBER" | "TEXT" | "CHOICE"; unit: string | null; low: number | null; high: number | null; choices: string[] | null }
interface Item {
  id: number; orderId: number; patientId: number; testId: number; testName: string; status: string; statusNote: string | null; category: string; specimen: string; container: string | null; testInstructions: string | null; parameters: Param[]; turnaroundHours: number | null; needsSetup: boolean; orderNo: string; priority: string; indication: string | null; instructions: string | null; orderedAt: string; clinicianName: string; inpatient: boolean;
  patientNo: string; patientName: string; sex: string | null; dateOfBirth: string | null; specimenId: number | null; specimenNo: string | null; collectedAt: string | null; collectedByName: string | null; rejectReason: string | null; versionNo: number | null; results: Result[] | null; abnormal: boolean | null; comments: string | null; interpretation: string | null; enteredByName: string | null; enteredAt: string | null; verifiedByName: string | null; verifiedAt: string | null; lastControlPassed: boolean | null;
}
interface Full extends Item { versions: { versionNo: number; results: Result[]; comments: string | null; interpretation: string | null; amendReason: string | null; enteredByName: string; enteredAt: string; verifiedByName: string | null }[]; history: EventRow[]; expected: { productId: number; quantity: number; productName: string; unitCode: string }[]; used: { usageNo: string; purpose: string; usedByName: string; productName: string; quantity: number; unitCode: string; batchNo: string | null }[] }
interface Counts { collect: number; receive: number; work: number; verify: number; releasedToday: number }

export function Lab() {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const [params, setParams] = useSearchParams();
  const order = params.get("open");
  const view = params.get("view") ?? (order ? "OPEN" : can("lab.verify") && !can("lab.work") ? "VERIFY" : "COLLECT");
  const [q, setQ] = useState("");
  const term = useDebounced(q, 250);
  const bench = !["TESTS", "CONTROLS"].includes(view);
  const counts = useH<Counts>("/lab/counts", { every: 30_000 });
  const list = useH<Item[]>(bench ? `/lab/worklist${query({ view, q: term })}` : null, { every: 20_000, keep: true });
  const [collect, setCollect] = useState<Item[] | null>(null);
  const [reject, setReject] = useState<Item | null>(null);
  const [cancel, setCancel] = useState<Item | null>(null);
  const [open, setOpen] = useState<number | null>(null);
  const receive = useSave<number>((id) => ({ path: `/lab/specimens/${id}/receive`, body: { accept: true } }), { say: "Specimen received" });
  const rows = (list.data ?? []).filter((r) => !order || String(r.orderId) === order);
  const orders = [...new Map(rows.map((r) => [view === "COLLECT" || view === "OPEN" ? r.orderId : r.id, r])).entries()];
  const c = counts.data, n = (v?: number) => (v ? ` (${v})` : "");
  const work = can("lab.work");
  return (
    <>
      <PageHeader title="Laboratory" />
      <Tabs value={view} onChange={(v) => setParams({ view: v })} tabs={[{ value: "COLLECT", label: `1. Collect${n(c?.collect)}` }, { value: "RECEIVE", label: `2. Receive${n(c?.receive)}` }, { value: "WORK", label: `3. Test${n(c?.work)}` }, { value: "VERIFY", label: `4. Verify${n(c?.verify)}` }, { value: "DONE", label: "Finished" }, { value: "OPEN", label: "This request", hidden: !order }, { value: "CONTROLS", label: "Quality control" }, { value: "TESTS", label: "Test list", hidden: !can("lab.verify") }]} />
      {view === "CONTROLS" ? <Controls /> : view === "TESTS" ? <LabTests /> : (
        <Card>
          <div className="mb-5"><SearchBox value={q} onChange={setQ} placeholder="Patient, request, test or specimen" /></div>
          {list.isLoading ? <Spinner /> : list.error ? <Alert tone="error">{errorMessage(list.error)}</Alert> : !rows.length ? <Empty title="Nothing waiting here" /> : (
            <ul className="divide-y divide-line">
              {orders.map(([key, r]) => {
                const group = view === "COLLECT" || view === "OPEN" ? rows.filter((x) => x.orderId === r.orderId) : [r];
                const take = group.filter((x) => ["ORDERED", "AWAITING_COLLECTION", "REJECTED_SPECIMEN"].includes(x.status));
                return (
                  <li key={key} className="flex flex-wrap items-center gap-x-5 gap-y-2 py-4 first:pt-0">
                    <div className="min-w-52 flex-1"><p className="flex flex-wrap items-center gap-2"><b className="text-navy">{r.patientName}</b>{r.priority !== "ROUTINE" && <Badge tone="red">{r.priority === "STAT" ? "Now" : "Urgent"}</Badge>}{r.inpatient && <Badge tone="navy">Inpatient</Badge>}</p><p className="text-sm text-slate">{[r.patientNo, who(r), r.orderNo, r.clinicianName].filter(Boolean).join(" · ")}</p>{r.indication && <p className="text-sm">{r.indication}</p>}</div>
                    <ul className="min-w-52 flex-1 text-sm">{group.map((x) => <li key={x.id} className="flex flex-wrap items-center gap-1.5"><button type="button" className="font-semibold text-navy hover:underline" onClick={() => setOpen(x.id)}>{x.testName}</button><span className="text-slate">{x.specimenNo ?? x.specimen}</span>{x.status !== "AWAITING_COLLECTION" && <Status value={x.status} />}{x.abnormal && <Badge tone="red">Abnormal</Badge>}{x.lastControlPassed === false && <Badge tone="red">Control failed</Badge>}{x.rejectReason && x.status === "REJECTED_SPECIMEN" && <span className="w-full text-xs text-danger">{x.rejectReason}</span>}</li>)}</ul>
                    <div className="flex flex-wrap items-center gap-2"><span className="text-xs text-slate" title={stamp(r.orderedAt)}>{view === "DONE" ? stamp(r.verifiedAt ?? r.orderedAt) : waited(r.orderedAt)}</span>
                      {work && take.length > 0 && <Button size="sm" onClick={() => setCollect(take)}>Collect specimen</Button>}
                      {work && view === "RECEIVE" && <><Button size="sm" loading={receive.isPending && receive.variables === r.specimenId} onClick={() => receive.mutate(r.specimenId!)}>Receive</Button><Button size="sm" variant="secondary" onClick={() => setReject(r)}>Cannot use</Button></>}
                      {view === "WORK" && work && <Button size="sm" onClick={() => setOpen(r.id)}>Enter result</Button>}{view === "VERIFY" && <Button size="sm" onClick={() => setOpen(r.id)}>{can("lab.verify") ? "Check and release" : "Open"}</Button>}{view === "DONE" && <Button size="sm" variant="secondary" onClick={() => setOpen(r.id)}>Open</Button>}
                      {work && view === "COLLECT" && <Button size="sm" variant="ghost" onClick={() => setCancel(r)}>Cancel</Button>}</div>
                  </li>
                );
              })}
            </ul>
          )}
        </Card>
      )}
      {collect && <Collect items={collect} onClose={() => setCollect(null)} />}
      {reject && <ReasonDialog title={`Specimen ${reject.specimenNo} cannot be used`} submit="Ask for another" path={`/lab/specimens/${reject.specimenId}/receive`} extra={{ accept: false }} say="A new specimen was asked for" onClose={() => setReject(null)} />}
      {cancel && <ReasonDialog title={`Cancel ${cancel.testName}?`} danger submit="Cancel the test" path={`/lab/items/${cancel.id}/cancel`} say="Test cancelled" onClose={() => setCancel(null)} />}
      {open && <Test id={open} onClose={() => setOpen(null)} />}
    </>
  );
}

function Collect({ items, onClose }: { items: Item[]; onClose: () => void }) {
  const kinds = [...new Set(items.map((i) => i.specimen))];
  const [specimen, setSpecimen] = useState(kinds[0]);
  const of = items.filter((i) => i.specimen === specimen || !kinds.includes(specimen));
  const save = useSave<void, { specimenNo: string }>(() => ({ path: "/lab/collect", body: { itemIds: of.map((i) => i.id), specimen } }), { say: (r) => `Label it ${r.specimenNo}`, quiet: true, then: onClose });
  return (
    <Dialog open onClose={onClose} title={`Collect from ${items[0].patientName}`} footer={<><Button variant="secondary" onClick={onClose}>Cancel</Button><Button disabled={!specimen.trim()} loading={save.isPending} onClick={() => save.mutate()}>Collected</Button></>}>
      <div className="flex flex-col gap-4"><p className="num text-sm text-slate">{items[0].patientNo} · {who(items[0])}</p>{kinds.length > 1 && <Chips label="Specimen" options={kinds.map((k) => [k, k] as const)} value={specimen} onChange={setSpecimen} />}<Input label="Specimen" value={specimen} onChange={(e) => setSpecimen(e.target.value)} /><ul className="text-sm">{of.map((i) => <li key={i.id}><b className="text-navy">{i.testName}</b>{i.container && `, ${i.container}`}{i.testInstructions && <span className="block text-slate">{i.testInstructions}</span>}</li>)}</ul>{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
    </Dialog>
  );
}

function Test({ id, onClose }: { id: number; onClose: () => void }) {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const q = useH<Full>(`/lab/items/${id}`);
  const stores = useMyStores(can("lab.work"));
  const [v, setV] = useState<Record<string, string> | null>(null);
  const [f, setF] = useState({ comments: "", interpretation: "", amend: "", abnormal: "AUTO" });
  const [used, setUsed] = useState<Used[] | null>(null);
  const [repeat, setRepeat] = useState(false);
  const [why, setWhy] = useState(""), [failed, setFailed] = useState(true);
  const t = q.data, store = String(stores.data?.[0]?.id ?? "");
  const items = used ?? (t?.expected ?? []).filter(() => !t?.used.length).map((e) => ({ item: { id: e.productId, name: e.productName, unitCode: e.unitCode }, quantity: String(Number(e.quantity)), batchNo: "", expected: Number(e.quantity) }));
  const values = v ?? Object.fromEntries((t?.results ?? []).map((r) => [r.key, String(r.value)]));
  const body = { warehouseId: store ? Number(store) : null, used: usedBody(items) };
  const save = useSave<void, boolean>(() => ({ path: `/lab/items/${id}/result`, body: { values, abnormal: f.abnormal === "AUTO" ? null : f.abnormal === "YES", comments: f.comments || null, interpretation: f.interpretation || null, amendReason: f.amend || null, ...body } }), { say: "Result saved, now to be verified", quiet: true, then: onClose });
  const again = useSave<void, boolean>(() => ({ path: `/lab/items/${id}/repeat`, body: { failed, reason: why, ...body } }), { say: "Repeat recorded", quiet: true, then: () => { setRepeat(false); setUsed([]); } });
  const start = useSave<void, unknown>(() => ({ path: `/lab/items/${id}/start` }), { quiet: true });
  const verify = useSave<void, unknown>(() => ({ path: `/lab/items/${id}/verify`, body: { interpretation: f.interpretation || null } }), { say: "Result released to the doctor", quiet: true, then: onClose });
  const working = !!t && can("lab.work") && ["RECEIVED", "PROCESSING"].includes(t.status);
  const amending = !!t && can("lab.work") && v !== null && ["AWAITING_VERIFICATION", "VERIFIED", "RELEASED"].includes(t.status);
  const released = t?.status === "RELEASED";
  const error = save.error ?? verify.error ?? again.error ?? start.error;
  return (
    <Dialog open onClose={onClose} size="xl" title={t ? `${t.testName}, ${t.patientName}` : "Test"} footer={!t ? undefined : working || amending ? <><Button variant="secondary" onClick={() => (amending ? setV(null) : onClose())}>{amending ? "Cancel" : "Close"}</Button><Button disabled={!Object.values(values).some((x) => x.trim()) || (amending && !!t.verifiedAt && f.amend.trim().length < 5)} loading={save.isPending} onClick={() => save.mutate()}>Save result</Button></> : t.status === "AWAITING_VERIFICATION" && can("lab.verify") ? <Button loading={verify.isPending} onClick={() => verify.mutate()}>Verify and release</Button> : undefined}>
      {q.isLoading ? <Spinner /> : !t ? <Alert tone="error">{errorMessage(q.error)}</Alert> : (
        <div className="flex flex-col gap-5">
          <p className="num text-sm text-slate">{[t.patientNo, who(t), t.orderNo, t.specimenNo && `specimen ${t.specimenNo}`, t.clinicianName].filter(Boolean).join(" · ")}</p>
          {t.indication && <p className="text-sm"><b className="text-navy">Asked because:</b> {t.indication}</p>}
          {t.lastControlPassed === false && <Alert tone="error" title="The last quality control of this test failed">Run a control that passes before you release results.</Alert>}
          {t.needsSetup && <Alert tone="warning">The doctor typed this test. Its ranges and specimen are not set up yet.</Alert>}
          {t.status === "RECEIVED" && can("lab.work") && <Button className="self-start" variant="secondary" loading={start.isPending} onClick={() => start.mutate()}>Mark as started</Button>}
          {working || amending ? (
            <>
              <div className="grid gap-3 sm:grid-cols-2">{t.parameters.map((p) => { const x = values[p.key] ?? "", num = Number(x), out = p.type === "NUMBER" && x !== "" && ((p.low !== null && num < Number(p.low)) || (p.high !== null && num > Number(p.high))); return <div key={p.key} className={clsx("rounded-xl p-3", out ? "bg-danger-50" : "bg-cloud")}><p className="text-sm font-semibold text-navy">{p.label} <span className="font-normal text-slate">{(p.low !== null || p.high !== null) && `${p.low ?? "…"} to ${p.high ?? "…"} `}{p.unit}</span></p><div className="mt-1.5">{p.type === "CHOICE" ? <Chips label={p.label} options={(p.choices ?? []).map((c) => [c, c] as const)} value={x} onChange={(c) => setV({ ...values, [p.key]: c })} /> : p.type === "NUMBER" ? <NumInput label={p.label} className="text-lg font-bold" value={x} onChange={(c) => setV({ ...values, [p.key]: c })} /> : <textarea aria-label={p.label} rows={2} className="input" value={x} onChange={(e) => setV({ ...values, [p.key]: e.target.value })} />}</div>{out && <p className="mt-1 text-xs font-semibold text-danger">Outside the range</p>}</div>; })}</div>
              <div className="grid gap-4 sm:grid-cols-2"><Field label="Overall" htmlFor="ab"><select id="ab" className="input" value={f.abnormal} onChange={(e) => setF({ ...f, abnormal: e.target.value })}><option value="AUTO">By the ranges</option><option value="YES">Abnormal</option><option value="NO">Normal</option></select></Field><Input label="Comment (optional)" value={f.comments} onChange={(e) => setF({ ...f, comments: e.target.value })} /></div>
              {amending && <Input label="Why is it being changed?" value={f.amend} hint="The earlier result stays on the record." onChange={(e) => setF({ ...f, amend: e.target.value })} />}
              {store ? <div><p className="label">Items used from {stores.data![0].name}</p><UsedItems store={store} rows={items} onChange={setUsed} /></div> : !stores.isLoading && <p className="text-sm text-slate">Your department has no store, so items used are not recorded here.</p>}
              {working && (repeat ? <div className="flex flex-col gap-3 rounded-xl bg-gold-50 p-4"><Chips label="Why again" options={[["F", "The test failed"], ["R", "Repeat to confirm"]]} value={failed ? "F" : "R"} onChange={(k) => setFailed(k === "F")} /><Input label="What happened" value={why} onChange={(e) => setWhy(e.target.value)} /><p className="text-sm">The items above are recorded as used for this attempt.</p><div className="flex gap-2"><Button size="sm" variant="secondary" onClick={() => setRepeat(false)}>Cancel</Button><Button size="sm" disabled={why.trim().length < 3} loading={again.isPending} onClick={() => again.mutate()}>Record and test again</Button></div></div> : <button type="button" className="self-start text-sm font-semibold text-slate hover:underline" onClick={() => setRepeat(true)}>The test failed or must be repeated</button>)}
            </>
          ) : t.results && (
            <div><Results rows={t.results} />{(t.comments || t.interpretation) && <p className="mt-2 text-sm">{[t.comments, t.interpretation].filter(Boolean).join(". ")}</p>}<p className="mt-2 text-xs text-slate">Entered by {t.enteredByName}, {stamp(t.enteredAt)}{t.verifiedByName && `. Verified by ${t.verifiedByName}, ${stamp(t.verifiedAt)}`}</p>{can("lab.work") && <button type="button" className="mt-2 text-sm font-semibold text-emerald-600 hover:underline" onClick={() => setV(values)}>{released ? "Correct a released result" : "Change before it is verified"}</button>}</div>
          )}
          {t.status === "AWAITING_VERIFICATION" && can("lab.verify") && !amending && <Field label="Interpretation (optional)" htmlFor="ip"><textarea id="ip" rows={2} className="input" value={f.interpretation} onChange={(e) => setF({ ...f, interpretation: e.target.value })} /></Field>}
          {error && <Alert tone="error">{errorMessage(error)}</Alert>}
          <div>
            {t.used.length > 0 && <Fold title="Items used" note={`${t.used.length} recorded`}><ul className="text-sm">{t.used.map((u, i) => <li key={i}>{Number(u.quantity)} {u.unitCode} {u.productName}{u.batchNo && `, batch ${u.batchNo}`}, {sentence(u.purpose).toLowerCase()}, {u.usedByName}</li>)}</ul></Fold>}
            {t.versions.length > 1 && <Fold title="Earlier results" note={`${t.versions.length - 1} kept`}>{t.versions.slice(1).map((x) => <div key={x.versionNo} className="mb-3"><p className="text-xs text-slate">Version {x.versionNo}, {x.enteredByName}, {stamp(x.enteredAt)}</p><Results rows={x.results} /></div>)}</Fold>}
            <Fold title="Every step"><Trail rows={t.history} /></Fold>
          </div>
        </div>
      )}
    </Dialog>
  );
}

interface Control { id: number; testName: string; lotNo: string; level: string | null; expected: string; measured: string; passed: boolean; actionTaken: string | null; runByName?: string; createdAt: string }
function Controls() {
  const can = useCan();
  const { stamp } = useHospitalTime();
  const q = useH<Control[]>("/lab/controls");
  const tests = useH<{ id: number; name: string }[]>("/lab/tests");
  const stores = useMyStores(can("lab.work"));
  const [open, setOpen] = useState(false);
  const [f, setF] = useState({ testId: "", lotNo: "", level: "", expected: "", measured: "", passed: "YES", action: "" });
  const [used, setUsed] = useState<Used[]>([]);
  const store = String(stores.data?.[0]?.id ?? "");
  const save = useSave<void, number>(() => ({ path: "/lab/controls", body: { testId: Number(f.testId), lotNo: f.lotNo, level: f.level || null, expected: f.expected, measured: f.measured, passed: f.passed === "YES", actionTaken: f.action || null, warehouseId: store ? Number(store) : null, used: usedBody(used) } }), { say: "Control recorded", quiet: true, then: () => { setOpen(false); setUsed([]); } });
  return (
    <Card title="Quality control" actions={can("lab.work") && <Button size="sm" onClick={() => setOpen(true)}>Record a control</Button>}>
      <List q={q} rows={q.data} cols={[{ head: "Test", main: true, cell: (r) => r.testName }, { head: "Lot", cell: (r) => [r.lotNo, r.level].filter(Boolean).join(", ") }, { head: "Expected", cell: (r) => r.expected }, { head: "Measured", cell: (r) => r.measured }, { head: "Result", cell: (r) => <Badge tone={r.passed ? "green" : "red"}>{r.passed ? "Passed" : "Failed"}</Badge> }, { head: "Action", cell: (r) => r.actionTaken ?? "—" }, { head: "When", cell: (r) => stamp(r.createdAt) }]} empty="No controls recorded yet" />
      {open && <Dialog open onClose={() => setOpen(false)} size="lg" title="Record a control" footer={<><Button variant="secondary" onClick={() => setOpen(false)}>Cancel</Button><Button disabled={!f.testId || !f.lotNo || !f.expected || !f.measured || (f.passed === "NO" && f.action.trim().length < 3)} loading={save.isPending} onClick={() => save.mutate()}>Save</Button></>}>
        <div className="flex flex-col gap-4"><Pick label="Test" value={f.testId} onChange={(testId) => setF({ ...f, testId })} all="Choose the test" options={(tests.data ?? []).map((t) => [t.id, t.name])} /><div className="grid gap-4 sm:grid-cols-2"><Input label="Control lot" value={f.lotNo} onChange={(e) => setF({ ...f, lotNo: e.target.value })} /><Input label="Level (optional)" value={f.level} onChange={(e) => setF({ ...f, level: e.target.value })} /><Input label="Expected" value={f.expected} onChange={(e) => setF({ ...f, expected: e.target.value })} /><Input label="Measured" value={f.measured} onChange={(e) => setF({ ...f, measured: e.target.value })} /></div><Chips label="Result" options={[["YES", "Passed"], ["NO", "Failed"]]} value={f.passed} onChange={(passed) => setF({ ...f, passed })} />{f.passed === "NO" && <Input label="What was done about it?" value={f.action} onChange={(e) => setF({ ...f, action: e.target.value })} />}{store && <div><p className="label">Items used</p><UsedItems store={store} rows={used} onChange={setUsed} /></div>}{save.error && <Alert tone="error">{errorMessage(save.error)}</Alert>}</div>
      </Dialog>}
    </Card>
  );
}
