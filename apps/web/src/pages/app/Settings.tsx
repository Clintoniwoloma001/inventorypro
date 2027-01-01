import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { ImagePlus, RotateCcw, Save, Trash2, Upload } from "lucide-react";
import { createContext, useContext, useEffect, useRef, useState, type ReactNode } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { PdfButtons } from "../../components/PdfButtons";
import { PdfPreview } from "../../components/PdfPreview";
import { Tabs, ToastProvider, useDebounced, useToast } from "../../components/kit";
import { Alert, Badge, Button, Card, Field, Input, PageHeader, Select, Spinner, Toggle } from "../../components/ui";
import { usePrivateImage, type Branding } from "../../lib/branding";
import { useUserSession } from "../../lib/session";
import { ApiError, api, apiFile, errorMessage, get, upload, type Realm } from "../../lib/api";
import { pdfBlob, type PdfSource } from "../../lib/pdf";

// ------------------------------------------------------------------ types (mirror the server's PrintSettings)

type Size = string;
interface Paper { size: Size; orientation: "PORTRAIT" | "LANDSCAPE"; width: number | null; height: number | null; unit: "MM" | "CM" | "IN" }
interface Margins { top: number; right: number; bottom: number; left: number }
interface PrintSettings {
  letterheadFileId: number | null;
  letterhead: { enabled: boolean; documents: Record<string, boolean>; everyPage: boolean; showBusinessDetails: boolean };
  paperMode: "SAME" | "SEPARATE";
  sharedPaper: Paper;
  invoice: { paper: Paper; margins: Margins; scale: number; itemColumn: "NARROW" | "STANDARD" | "WIDE"; footer: "BOTTOM" | "AFTER_CONTENT"; pageNumbers: boolean;
    showTerms: boolean; showBankDetails: boolean; signature: boolean; signatureLabel: string };
  receipt: { paper: Paper; margins: Margins; layout: "COMPACT" | "DETAILED"; showBusinessHeader: boolean; showCustomer: boolean; showItemDetails: boolean;
    showPaymentMethods: boolean; showReference: boolean; showTaxBreakdown: boolean; showCashier: boolean; showQr: boolean; showBarcode: boolean };
  documents: { paper: Paper; margins: Margins; pageNumbers: boolean; showGeneratedBy: boolean };
  invoiceTerms: string | null;
  receiptFooter: string | null;
}
interface PaperSizeInfo { code: string; label: string; widthMm: number; heightMm: number; thermal: boolean }
interface LetterheadFile { fileId: number; name?: string; contentType: string; sizeBytes: number; width: number | null; height: number | null; uploadedAt?: string }
interface View { settings: PrintSettings; letterheadFile: LetterheadFile | null; paperSizes: PaperSizeInfo[]; documentTypes: string[] }

type Tab = "letterhead" | "invoice" | "receipt" | "other" | "preview";
type Kind = "INVOICE" | "RECEIPT" | "REPORT";

const DOC_LABELS: Record<string, string> = {
  INVOICE: "Invoices", RECEIPT: "Receipts", SALES_REPORT: "Sales reports", PURCHASE_ORDER: "Purchase orders", QUOTATION: "Quotations",
  STATEMENT: "Statements", FINANCIAL_REPORT: "Financial reports", OTHER: "Other documents (stock lists, transfer notes)",
};
/** Hosting accepts request bodies up to 4.5 MB. */
const MAX_UPLOAD = 4 * 1024 * 1024;

/** Whose settings these are: the signed-in business, or one business opened by the super administrator. */
const Source = createContext<{ base: string; realm: Realm }>({ base: "/api", realm: "user" });

/** The same screen for a business, inside its page in the platform admin. */
export function TenantBranding({ tenantId }: { tenantId: number }) {
  return <Source.Provider value={{ base: `/api/platform/tenants/${tenantId}`, realm: "admin" }}><ToastProvider><Settings embedded /></ToastProvider></Source.Provider>;
}

/** Settings → Business settings → Document branding & print. For the owner and business administrators. */
export function Settings({ embedded = false }: { embedded?: boolean }) {
  const { base, realm } = useContext(Source);
  const param = embedded ? "section" : "tab";
  const qc = useQueryClient();
  const toast = useToast();
  const [params, setParams] = useSearchParams();
  const view = useQuery({ queryKey: ["document-settings", base], queryFn: () => get<View>(`${base}/document-settings`, realm) });
  const [draft, setDraft] = useState<PrintSettings | null>(null);
  const [pending, setPending] = useState<LetterheadFile | null>(null);
  const tab = (params.get(param) as Tab) || "letterhead";
  const setTab = (t: Tab) => setParams((p) => { if (t === "letterhead") p.delete(param); else p.set(param, t); return p; }, { replace: true });
  const [previewKind, setPreviewKind] = useState<Kind>("INVOICE");
  const [manyLines, setManyLines] = useState(false);

  // The draft starts from what is saved, and starts again whenever the saved settings change.
  const saved = view.data?.settings ?? null;
  const [seen, setSeen] = useState<PrintSettings | null>(null);
  if (saved && saved !== seen) {
    setSeen(saved);
    setDraft(structuredClone(saved));
    setPending(null);
  }
  const dirty = !!draft && !!saved && JSON.stringify(draft) !== JSON.stringify(saved);
  useEffect(() => {
    if (!dirty) return;
    const warn = (e: BeforeUnloadEvent) => e.preventDefault();
    window.addEventListener("beforeunload", warn);
    return () => window.removeEventListener("beforeunload", warn);
  }, [dirty]);

  const save = useMutation({
    mutationFn: () => api<View>("PUT", `${base}/document-settings`, { body: draft, realm }),
    onSuccess: (v) => {
      qc.setQueryData(["document-settings", base], v);
      toast({ tone: "success", title: "Print settings saved", body: "New invoices, receipts and reports use them from now on." });
    },
  });

  const kind: Kind = tab === "receipt" ? "RECEIPT" : tab === "other" ? "REPORT" : tab === "preview" ? previewKind : "INVOICE";
  const lines = manyLines && tab === "preview" ? (kind === "REPORT" ? 120 : 40) : undefined;
  const debounced = useDebounced(JSON.stringify(draft), 500);
  const sample = useQuery({
    queryKey: ["document-sample", base, kind, lines, debounced],
    queryFn: () => pdfBlob(sampleSource(base, realm, kind, JSON.parse(debounced) as PrintSettings, lines)),
    enabled: !!draft && debounced !== "null",
    placeholderData: (prev) => prev,
    retry: false,
  });

  if (view.isLoading || !draft || !view.data) return <Spinner />;
  if (view.isError) return <Alert tone="error">{errorMessage(view.error)}</Alert>;
  const sizes = view.data.paperSizes;
  const update = (fn: (d: PrintSettings) => void) => setDraft((d) => {
    const next = structuredClone(d!);
    fn(next);
    return next;
  });
  const letterheadFile = pending && pending.fileId === draft.letterheadFileId ? pending
    : draft.letterheadFileId === view.data.settings.letterheadFileId ? view.data.letterheadFile : null;
  const fieldError = save.error instanceof ApiError ? (save.error.details?.field as string | undefined) : undefined;

  return (
    <>
      {!embedded && <p className="mb-1 text-sm text-slate"><Link to="/app/settings" className="hover:text-navy">Settings</Link> › Business settings</p>}
      <PageHeader title="Document branding & print" description="Your letterhead, and the paper each document prints on. Applies to every invoice, receipt, order, statement and report this business produces."
        actions={<>
          {dirty ? <Badge tone="gold">Unsaved changes</Badge> : <Badge tone="green">All changes saved</Badge>}
          <Button variant="ghost" disabled={!dirty} onClick={() => { setDraft(structuredClone(saved!)); setPending(null); }}><RotateCcw className="size-4" />Discard</Button>
          <Button loading={save.isPending} disabled={!dirty} onClick={() => save.mutate()}><Save className="size-4" />Save changes</Button>
        </>} />
      {save.isError && <div className="mb-4"><Alert tone="error" title="Not saved">{errorMessage(save.error)}</Alert></div>}

      <Tabs value={tab} onChange={setTab} tabs={[
        { value: "letterhead", label: "Letterhead & branding" },
        { value: "invoice", label: "Invoice printing" },
        { value: "receipt", label: "Receipt printing" },
        { value: "other", label: "Other documents & reports" },
        { value: "preview", label: "Preview & test print" },
      ]} />

      <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(320px,460px)]">
        <div className="min-w-0 space-y-6">
          {tab === "letterhead" && <LetterheadTab draft={draft} update={update} file={letterheadFile} onUploaded={(f) => { setPending(f); update((d) => { d.letterheadFileId = f.fileId; d.letterhead.enabled = true; }); }} />}
          {tab === "invoice" && <InvoiceTab draft={draft} update={update} sizes={sizes} error={fieldError} />}
          {tab === "receipt" && <ReceiptTab draft={draft} update={update} sizes={sizes} error={fieldError} />}
          {tab === "other" && <OtherTab draft={draft} update={update} sizes={sizes} error={fieldError} />}
          {tab === "preview" && (
            <Card title="Preview & test print" description="Try any document with the settings on this page, saved or not. Print a test page on your printer, or download it, before saving.">
              <div className="flex flex-wrap items-center gap-2">
                {(["INVOICE", "RECEIPT", "REPORT"] as Kind[]).map((k) => (
                  <button key={k} onClick={() => setPreviewKind(k)} aria-pressed={previewKind === k}
                    className={clsx("rounded-xl px-3 py-2 text-sm font-semibold ring-1", previewKind === k ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line hover:text-navy")}>
                    {k === "INVOICE" ? "Sample invoice" : k === "RECEIPT" ? "Sample receipt" : "Sample report"}
                  </button>
                ))}
              </div>
              <div className="mt-4"><Toggle checked={manyLines} onChange={setManyLines} label="Many lines" description="See how long documents continue onto more pages (or a longer receipt)." /></div>
              <dl className="mt-4 grid gap-2 text-sm sm:grid-cols-2">
                <Summary label="Invoices" value={describe(draft.paperMode === "SAME" ? draft.sharedPaper : draft.invoice.paper, sizes)} />
                <Summary label="Receipts" value={describe(draft.paperMode === "SAME" ? draft.sharedPaper : draft.receipt.paper, sizes)} />
                <Summary label="Other documents" value={describe(draft.documents.paper, sizes)} />
                <Summary label="Letterhead" value={!draft.letterheadFileId ? "None" : draft.letterhead.enabled ? (draft.letterhead.everyPage ? "On, every page" : "On, first page") : "Off"} />
              </dl>
              <div className="mt-5 flex flex-wrap gap-2">
                <PdfButtons source={() => sampleSource(base, realm, previewKind, draft, lines)} printLabel="Test print" />
              </div>
              {dirty && <p className="mt-3 text-sm text-[#9a6b00]">These settings are not saved yet. Real documents keep using the saved ones until you save.</p>}
            </Card>
          )}
        </div>
        <div className="lg:sticky lg:top-20">
          <Card title="Live preview" description={`${kind === "INVOICE" ? "A sample invoice" : kind === "RECEIPT" ? "A sample receipt" : "A sample report"}, exactly as the PDF prints.`}>
            {sample.isError ? <Alert tone="warning">{errorMessage(sample.error)}</Alert>
              : <PdfPreview blob={sample.data} maxPages={tab === "preview" ? 3 : 1} maxWidth={420} className={clsx("max-h-[75vh] overflow-auto", sample.isFetching && "opacity-70")} />}
          </Card>
        </div>
      </div>
    </>
  );
}

function sampleSource(base: string, realm: Realm, kind: Kind, settings: PrintSettings, lines?: number): PdfSource {
  return { method: "POST", path: `${base}/documents/sample`, realm, body: { kind, lines, settings }, filename: `sample-${kind.toLowerCase()}.pdf` };
}

function Summary({ label, value }: { label: string; value: string }) {
  return <div className="flex justify-between gap-3 rounded-xl bg-cloud px-3 py-2"><dt className="text-slate">{label}</dt><dd className="font-semibold text-navy">{value}</dd></div>;
}

type Update = (fn: (d: PrintSettings) => void) => void;

// ------------------------------------------------------------------ letterhead

function LetterheadTab({ draft, update, file, onUploaded }: { draft: PrintSettings; update: Update; file: LetterheadFile | null; onUploaded: (f: LetterheadFile) => void }) {
  const { base, realm } = useContext(Source);
  const input = useRef<HTMLInputElement>(null);
  const [drag, setDrag] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const send = useMutation({
    mutationFn: (f: File) => upload<LetterheadFile>(`${base}/document-settings/letterhead`, f, "file", realm),
    onSuccess: (f) => { setError(null); onUploaded(f); },
    onError: (e) => setError(errorMessage(e)),
  });
  const pick = (f: File | undefined) => {
    if (!f) return;
    if (!/^image\/(png|jpeg|webp)$/.test(f.type) && !/\.(png|jpe?g|webp)$/i.test(f.name)) return setError("Use a PNG, JPG or WebP image.");
    if (f.size > MAX_UPLOAD) return setError(`The file is ${(f.size / 1024 / 1024).toFixed(1)} MB. Use one of 4 MB or less.`);
    send.mutate(f);
  };
  const image = useQuery({
    queryKey: ["letterhead-image", base, draft.letterheadFileId],
    queryFn: async () => URL.createObjectURL((await apiFile("GET", `${base}/document-settings/letterhead/${draft.letterheadFileId}`, { realm })).blob),
    enabled: draft.letterheadFileId != null,
    staleTime: Infinity,
  });
  const lh = draft.letterhead;
  return (
    <>
      {image.isError && <Alert tone="error" title="The letterhead image is missing">{errorMessage(image.error)}</Alert>}
      <Card title="Your letterhead" description="Upload your official stationery as an image: the full page design with your logo, name, address and footer. It prints behind the document's content, which is kept between its header and footer.">
        <div onDragOver={(e) => { e.preventDefault(); setDrag(true); }} onDragLeave={() => setDrag(false)}
          onDrop={(e) => { e.preventDefault(); setDrag(false); pick(e.dataTransfer.files[0]); }}
          className={clsx("grid gap-5 rounded-xl border-2 border-dashed p-4 sm:grid-cols-[180px_minmax(0,1fr)]", drag ? "border-emerald bg-emerald-50" : "border-line")}>
          <div className="flex aspect-[210/297] items-center justify-center overflow-hidden rounded-lg bg-white ring-1 ring-line">
            {draft.letterheadFileId && image.data ? <img src={image.data} alt="Your letterhead" className="h-full w-full object-contain" />
              : draft.letterheadFileId ? <Spinner /> : <ImagePlus className="size-10 text-slate/50" aria-hidden />}
          </div>
          <div className="space-y-3 text-sm">
            {draft.letterheadFileId ? (
              <>
                <p className="font-semibold text-navy">{file?.name ?? "Letterhead"}{file?.width ? ` · ${file.width} × ${file.height} px` : ""}</p>
                {file?.sizeBytes ? <p className="text-slate">{(file.sizeBytes / 1024 / 1024).toFixed(2)} MB · {file.contentType === "image/jpeg" ? "JPG" : "PNG"}</p> : null}
                {file && file.fileId !== undefined && draft.letterheadFileId !== null && <p className="text-xs text-slate">Its proportions are kept: it is scaled to the page width, never stretched or cropped.</p>}
              </>
            ) : <p className="text-slate">No letterhead. Documents use your business name and address as their heading.</p>}
            <p className="text-slate">Drag an image here, or choose one. PNG, JPG or WebP, up to 4 MB, at least 600 pixels wide. For A4, 2,480 × 3,508 pixels (300 dpi) prints sharply.</p>
            <div className="flex flex-wrap gap-2">
              <Button variant="secondary" loading={send.isPending} onClick={() => input.current?.click()}><Upload className="size-4" />{draft.letterheadFileId ? "Replace" : "Upload letterhead"}</Button>
              {draft.letterheadFileId && <Button variant="ghost" className="text-danger" onClick={() => update((d) => { d.letterheadFileId = null; })}><Trash2 className="size-4" />Remove</Button>}
            </div>
            <input ref={input} type="file" accept="image/png,image/jpeg,image/webp,.png,.jpg,.jpeg,.webp" className="hidden" aria-label="Letterhead image"
              onChange={(e) => { pick(e.target.files?.[0]); e.target.value = ""; }} />
            {error && <Alert tone="error">{error}</Alert>}
          </div>
        </div>
      </Card>

      <Card title="Where it is used">
        <div className="space-y-4">
          <Toggle checked={lh.enabled} onChange={(v) => update((d) => { d.letterhead.enabled = v; })} label="Use the letterhead on documents"
            description={draft.letterheadFileId ? "Turn off to print plain documents without removing your letterhead." : "Upload a letterhead first."} disabled={!draft.letterheadFileId} />
          <fieldset className={clsx("grid gap-2 sm:grid-cols-2", (!lh.enabled || !draft.letterheadFileId) && "opacity-50")} disabled={!lh.enabled || !draft.letterheadFileId}>
            <legend className="label mb-2">Print it on</legend>
            {Object.entries(DOC_LABELS).map(([k, label]) => (
              <label key={k} className="flex items-center gap-2 rounded-lg px-2 py-1.5 text-sm hover:bg-cloud">
                <input type="checkbox" checked={lh.documents[k] !== false} onChange={(e) => update((d) => { d.letterhead.documents[k] = e.target.checked; })} />
                {label}{k === "QUOTATION" ? <span className="text-xs text-slate">(when quotations are added)</span> : null}
              </label>
            ))}
          </fieldset>
          <Toggle checked={lh.everyPage} onChange={(v) => update((d) => { d.letterhead.everyPage = v; })} label="Print it on every page"
            description="Off: only the first page carries it, and later pages use ordinary 15 mm margins." />
          <Toggle checked={lh.showBusinessDetails} onChange={(v) => update((d) => { d.letterhead.showBusinessDetails = v; })} label="Also print the business name and address"
            description="Leave off when your letterhead already shows them." />
          <p className="rounded-xl bg-cloud px-3 py-2 text-sm text-slate">On narrow receipt paper, the top of the letterhead (its header) prints as the receipt's header. A wide, short banner image is used whole.</p>
        </div>
      </Card>
    </>
  );
}

// ------------------------------------------------------------------ paper and margins

function PaperPicker({ value, onChange, sizes, thermal = true, label = "Paper size" }: { value: Paper; onChange: (p: Paper) => void; sizes: PaperSizeInfo[]; thermal?: boolean; label?: string }) {
  const info = sizes.find((s) => s.code === value.size);
  const group = (codes: (s: PaperSizeInfo) => boolean) => sizes.filter(codes);
  return (
    <div className="grid gap-4 sm:grid-cols-2">
      <Select label={label} value={value.size} onChange={(e) => onChange({ ...value, size: e.target.value, ...(e.target.value === "CUSTOM" ? { width: value.width ?? 100, height: value.height ?? 150, unit: value.unit ?? "MM" } : {}) })}>
        <optgroup label="International (ISO)">{group((s) => /^A\d$/.test(s.code)).map((s) => <option key={s.code} value={s.code}>{s.label} · {s.widthMm} × {s.heightMm} mm</option>)}</optgroup>
        <optgroup label="North American">{group((s) => ["LETTER", "LEGAL", "EXECUTIVE", "LEDGER", "TABLOID"].includes(s.code)).map((s) => <option key={s.code} value={s.code}>{s.label} · {s.widthMm} × {s.heightMm} mm</option>)}</optgroup>
        {thermal && <optgroup label="Receipt printers (thermal rolls)">{group((s) => s.thermal).map((s) => <option key={s.code} value={s.code}>{s.label}</option>)}</optgroup>}
        <optgroup label="Other"><option value="CUSTOM">Custom size…</option></optgroup>
      </Select>
      {!info?.thermal && (
        <Field label="Orientation">
          <div className="flex gap-2">
            {(["PORTRAIT", "LANDSCAPE"] as const).map((o) => (
              <button key={o} type="button" onClick={() => onChange({ ...value, orientation: o })} aria-pressed={value.orientation === o}
                className={clsx("flex-1 rounded-xl px-3 py-2 text-sm font-semibold ring-1", value.orientation === o ? "bg-navy text-white ring-navy" : "bg-white text-slate ring-line")}>
                {o === "PORTRAIT" ? "Portrait" : "Landscape"}
              </button>
            ))}
          </div>
        </Field>
      )}
      {value.size === "CUSTOM" && (
        <div className="grid grid-cols-3 gap-3 sm:col-span-2">
          <Input label="Width" type="number" min="0" step="any" value={value.width ?? ""} onChange={(e) => onChange({ ...value, width: e.target.value === "" ? null : Number(e.target.value) })} />
          <Input label="Height" type="number" min="0" step="any" value={value.height ?? ""} placeholder="Continuous"
            onChange={(e) => onChange({ ...value, height: e.target.value === "" ? null : Number(e.target.value) })} hint="Empty for a continuous roll" />
          <Select label="Unit" value={value.unit} onChange={(e) => onChange({ ...value, unit: e.target.value as Paper["unit"] })}>
            <option value="MM">Millimetres</option><option value="CM">Centimetres</option><option value="IN">Inches</option>
          </Select>
        </div>
      )}
    </div>
  );
}

function MarginsEditor({ value, onChange, error, hint }: { value: Margins; onChange: (m: Margins) => void; error?: boolean; hint: string }) {
  return (
    <div>
      <p className="label">Printable area (margins, mm)</p>
      <div className={clsx("grid grid-cols-2 gap-3 sm:grid-cols-4", error && "rounded-xl ring-2 ring-danger/40 p-2")}>
        {(["top", "right", "bottom", "left"] as const).map((k) => (
          <Input key={k} label={k[0].toUpperCase() + k.slice(1)} type="number" min="0" max="200" step="0.5" value={value[k]}
            onChange={(e) => onChange({ ...value, [k]: e.target.value === "" ? 0 : Number(e.target.value) })} />
        ))}
      </div>
      <p className="mt-1.5 text-xs text-slate">{hint}</p>
    </div>
  );
}

function SizeMode({ draft, update, sizes }: { draft: PrintSettings; update: Update; sizes: PaperSizeInfo[] }) {
  return (
    <Card title="Invoice and receipt paper" description="Use one paper size for both, or a different printer for each, for example A4 invoices and 80 mm receipts.">
      <div className="grid gap-2 sm:grid-cols-2">
        {([["SAME", "One size for invoices and receipts"], ["SEPARATE", "Separate sizes for invoices and receipts"]] as const).map(([m, label]) => (
          <label key={m} className={clsx("flex cursor-pointer items-center gap-3 rounded-xl px-3 py-3 text-sm ring-1", draft.paperMode === m ? "bg-navy/5 ring-navy" : "ring-line")}>
            <input type="radio" name="paperMode" checked={draft.paperMode === m} onChange={() => update((d) => { d.paperMode = m; })} />
            <span className="font-semibold text-navy">{label}</span>
          </label>
        ))}
      </div>
      {draft.paperMode === "SAME" && (
        <div className="mt-4"><PaperPicker label="Paper for invoices and receipts" value={draft.sharedPaper} sizes={sizes} onChange={(p) => update((d) => { d.sharedPaper = p; })} /></div>
      )}
    </Card>
  );
}

// ------------------------------------------------------------------ invoice, receipt, other

function InvoiceTab({ draft, update, sizes, error }: { draft: PrintSettings; update: Update; sizes: PaperSizeInfo[]; error?: string }) {
  const i = draft.invoice;
  return (
    <>
      <SizeMode draft={draft} update={update} sizes={sizes} />
      <Card title="Invoice layout">
        <div className="space-y-5">
          {draft.paperMode === "SEPARATE" && <PaperPicker label="Invoice paper" value={i.paper} sizes={sizes} onChange={(p) => update((d) => { d.invoice.paper = p; })} />}
          <MarginsEditor value={i.margins} onChange={(m) => update((d) => { d.invoice.margins = m; })} error={error?.startsWith("invoice")}
            hint="The top and bottom are deepened automatically to clear your letterhead's header and footer. Without a letterhead, margins deeper than 15 mm are reduced to 15 mm." />
          <div className="grid gap-4 sm:grid-cols-3">
            <Field label={`Content size: ${i.scale}%`}>
              <input type="range" min={70} max={130} step={5} value={i.scale} onChange={(e) => update((d) => { d.invoice.scale = Number(e.target.value); })} className="w-full" aria-label="Content size" />
            </Field>
            <Select label="Item column" value={i.itemColumn} onChange={(e) => update((d) => { d.invoice.itemColumn = e.target.value as typeof i.itemColumn; })}>
              <option value="NARROW">Narrow</option><option value="STANDARD">Standard</option><option value="WIDE">Wide (long descriptions)</option>
            </Select>
            <Select label="Footer" value={i.footer} onChange={(e) => update((d) => { d.invoice.footer = e.target.value as typeof i.footer; })}>
              <option value="BOTTOM">At the bottom of every page</option><option value="AFTER_CONTENT">After the totals</option>
            </Select>
          </div>
          <Toggle checked={i.pageNumbers} onChange={(v) => update((d) => { d.invoice.pageNumbers = v; })} label="Page numbers" description="“Page 1 of 2” on invoices longer than a page." />
          <Toggle checked={i.showBankDetails} onChange={(v) => update((d) => { d.invoice.showBankDetails = v; })} label="Payment details" description="Your bank details from the business profile." />
          <Toggle checked={i.showTerms} onChange={(v) => update((d) => { d.invoice.showTerms = v; })} label="Terms and conditions" />
          {i.showTerms && (
            <Field label="Terms and conditions"><textarea className="input" rows={3} maxLength={1000} value={draft.invoiceTerms ?? ""}
              onChange={(e) => update((d) => { d.invoiceTerms = e.target.value; })} placeholder="e.g. Goods remain our property until paid in full." /></Field>
          )}
          <Toggle checked={i.signature} onChange={(v) => update((d) => { d.invoice.signature = v; })} label="Signature area" />
          {i.signature && <Input label="Signature label" value={i.signatureLabel} maxLength={60} onChange={(e) => update((d) => { d.invoice.signatureLabel = e.target.value; })} />}
        </div>
      </Card>
    </>
  );
}

function ReceiptTab({ draft, update, sizes, error }: { draft: PrintSettings; update: Update; sizes: PaperSizeInfo[]; error?: string }) {
  const r = draft.receipt;
  const flag = (k: keyof PrintSettings["receipt"], label: string, description?: string) => (
    <Toggle checked={Boolean(r[k])} onChange={(v) => update((d) => { (d.receipt as Record<string, unknown>)[k] = v; })} label={label} description={description} />
  );
  return (
    <>
      <SizeMode draft={draft} update={update} sizes={sizes} />
      <Card title="Receipt layout" description="Thermal rolls get a compact layout that uses the full width, wraps long names and is exactly as long as the receipt.">
        <div className="space-y-5">
          {draft.paperMode === "SEPARATE" && <PaperPicker label="Receipt paper" value={r.paper} sizes={sizes} onChange={(p) => update((d) => { d.receipt.paper = p; })} />}
          <MarginsEditor value={r.margins} onChange={(m) => update((d) => { d.receipt.margins = m; })} error={error?.startsWith("receipt")}
            hint="Thermal printers usually need 2–4 mm at the sides." />
          <Select label="Layout" value={r.layout} onChange={(e) => update((d) => { d.receipt.layout = e.target.value as typeof r.layout; })}>
            <option value="DETAILED">Detailed (branch, closing line)</option><option value="COMPACT">Compact (less paper)</option>
          </Select>
          <div className="grid gap-4 sm:grid-cols-2">
            {flag("showBusinessHeader", "Business name and address", "Off if your letterhead header shows them.")}
            {flag("showCustomer", "Customer")}
            {flag("showCashier", "Cashier")}
            {flag("showItemDetails", "Item codes", "SKU and barcode under each item.")}
            {flag("showPaymentMethods", "How it was paid", "Cash, transfer, card, each with its amount.")}
            {flag("showReference", "Transaction references", "Transfer and card references.")}
            {flag("showTaxBreakdown", "VAT amount", "Off: shows “VAT included”.")}
            {flag("showBarcode", "Barcode of the invoice number")}
            {flag("showQr", "QR code", "Business, invoice number, total and time.")}
          </div>
          <Field label="Footer message"><input className="input" maxLength={300} value={draft.receiptFooter ?? ""} placeholder="Thank you for your patronage!"
            onChange={(e) => update((d) => { d.receiptFooter = e.target.value; })} /></Field>
        </div>
      </Card>
    </>
  );
}

function OtherTab({ draft, update, sizes, error }: { draft: PrintSettings; update: Update; sizes: PaperSizeInfo[]; error?: string }) {
  const o = draft.documents;
  return (
    <Card title="Other documents & reports" description="Purchase orders, statements, financial statements, business reports, stock lists and transfer notes. Wide reports turn to landscape on their own.">
      <div className="space-y-5">
        <PaperPicker value={o.paper} sizes={sizes} thermal={false} onChange={(p) => update((d) => { d.documents.paper = p; })} />
        <MarginsEditor value={o.margins} onChange={(m) => update((d) => { d.documents.margins = m; })} error={error?.startsWith("documents")}
          hint="Set the top and bottom to clear your letterhead's artwork." />
        <Toggle checked={o.pageNumbers} onChange={(v) => update((d) => { d.documents.pageNumbers = v; })} label="Page numbers" />
        <Toggle checked={o.showGeneratedBy} onChange={(v) => update((d) => { d.documents.showGeneratedBy = v; })} label="“InventryPro” in the footer"
          description="Reports always show who produced them and when." />
      </div>
    </Card>
  );
}

function describe(p: Paper, sizes: PaperSizeInfo[]): string {
  if (p.size === "CUSTOM") return `Custom ${p.width ?? "?"} × ${p.height ?? "continuous"} ${p.unit.toLowerCase()}`;
  const s = sizes.find((x) => x.code === p.size);
  if (!s) return p.size;
  return s.thermal ? s.label : `${s.label} ${p.orientation === "LANDSCAPE" ? "landscape" : "portrait"}`;
}

/** The picture this business's people see in the browser tab, in place of InventryPro's. */
function BrowserIcon() {
  const { me, reload } = useUserSession();
  const input = useRef<HTMLInputElement>(null);
  const id = me?.branding?.faviconFileId;
  const icon = usePrivateImage(id ? `/api/branding/favicon?v=${id}` : null);
  const save = useMutation({
    mutationFn: async (f: File | null) => {
      if (f && f.size > 2 * 1024 * 1024) throw new ApiError(413, "TOO_LARGE", "Choose a picture of up to 2 MB.");
      await (f ? upload<Branding>("/api/branding/favicon", f) : api<Branding>("DELETE", "/api/branding/favicon"));
      await reload();
    },
  });
  if (!me?.permissions.includes("org.manage")) return null;
  return (
    <section className="card p-5">
      <p className="text-xs font-semibold uppercase tracking-wide text-slate">Business settings</p>
      <p className="mt-1 font-semibold text-navy">Browser icon</p>
      <div className="mt-3 flex items-center gap-4">
        <img src={icon ?? "/favicon.svg"} alt="Current browser icon" className="size-12 rounded-lg object-contain ring-1 ring-line" />
        <div className="flex flex-wrap gap-2">
          <Button size="sm" variant="secondary" loading={save.isPending} onClick={() => input.current?.click()}>{id ? "Replace" : "Upload"}</Button>
          {id && <Button size="sm" variant="ghost" disabled={save.isPending} onClick={() => save.mutate(null)}>Remove</Button>}
        </div>
        <input ref={input} type="file" accept="image/png,image/jpeg,image/webp" className="hidden" aria-label="Browser icon" onChange={(e) => { const f = e.target.files?.[0]; if (f) save.mutate(f); e.target.value = ""; }} />
      </div>
      <p className="mt-2 text-sm text-slate">{id ? "Your staff see it on the browser tab." : "Your staff see InventryPro's icon until you add yours."} PNG, JPG or WebP, square looks best.</p>
      {save.isError && <div className="mt-2"><Alert tone="error">{errorMessage(save.error)}</Alert></div>}
    </section>
  );
}

export function SettingsHome(): ReactNode {
  return (
    <>
      <PageHeader title="Settings" description="How this business is set up." />
      <div className="grid gap-4 sm:grid-cols-2">
        <Link to="/app/settings/documents" className="card block p-5 transition hover:ring-navy/30">
          <p className="text-xs font-semibold uppercase tracking-wide text-slate">Business settings</p>
          <p className="mt-1 font-semibold text-navy">Document branding & print</p>
          <p className="mt-1 text-sm text-slate">Letterhead, paper sizes for invoices and receipts, margins, and what each document shows.</p>
        </Link>
        <Link to="/app/settings/orders" className="card block p-5 transition hover:ring-navy/30">
          <p className="text-xs font-semibold uppercase tracking-wide text-slate">Business settings</p>
          <p className="mt-1 font-semibold text-navy">Online orders</p>
          <p className="mt-1 text-sm text-slate">The account customers pay into when they order from a WhatsApp message.</p>
        </Link>
        <Link to="/app/team" className="card block p-5 transition hover:ring-navy/30">
          <p className="text-xs font-semibold uppercase tracking-wide text-slate">Business settings</p>
          <p className="mt-1 font-semibold text-navy">Team and branches</p>
          <p className="mt-1 text-sm text-slate">Staff, roles, branches, shops and warehouses.</p>
        </Link>
        <BrowserIcon />
      </div>
    </>
  );
}
