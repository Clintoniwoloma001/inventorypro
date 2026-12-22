import { apiFile, type Realm } from "./api";

/**
 * Business documents are PDFs made by the server with the business's paper size, margins and letterhead. Printing and
 * downloading use the same PDF, so what prints is what was previewed.
 */

export type DocKind = "SALES_REPORT" | "INVENTORY_REPORT" | "FINANCIAL_REPORT" | "STATEMENT" | "OTHER";

export interface DocColumn { label: string; align?: "LEFT" | "RIGHT" | "CENTER"; weight?: number; main?: boolean }
export interface DocLine { cells: string[]; style?: "BOLD" | "TOTAL" | "MUTED" }
export interface DocBlock {
  type: "parties" | "kv" | "table" | "totals" | "text" | "heading" | "stats" | "stamp" | "signature" | "divider" | "center" | "spacer";
  text?: string; label?: string; tone?: string; rows?: string[][]; columns?: DocColumn[]; lines?: DocLine[];
  stats?: { label: string; value: string; hint?: string | null }[]; parties?: { label: string; title: string; lines: string[] }[];
}
/** A report or statement laid out on screen; the server adds the business heading and letterhead. */
export interface DocSpec { kind: DocKind; title: string; subtitle?: string; reference?: string; orientation?: "PORTRAIT" | "LANDSCAPE"; blocks: DocBlock[] }

export interface PdfSource { method: "GET" | "POST"; path: string; body?: unknown; filename: string; realm?: Realm }

/** A document the server builds from a record (receipt, invoice, purchase order, transfer note). */
export const recordPdf = (path: string, filename: string): PdfSource => ({ method: "GET", path, filename });
/** A report or statement from this screen. */
export const reportPdf = (doc: DocSpec): PdfSource => ({ method: "POST", path: "/api/documents/report", body: doc, filename: `${slug(doc.title)}.pdf` });

type Source = PdfSource | Promise<PdfSource>;

async function load(source: Source) {
  const src = await source;
  const r = await apiFile(src.method, src.path, { body: src.body, realm: src.realm });
  return { blob: r.blob, filename: r.filename ?? src.filename };
}

const isMobile = () => /Android|iPhone|iPad|iPod/i.test(navigator.userAgent) || (navigator.maxTouchPoints > 1 && /Macintosh/.test(navigator.userAgent));

/**
 * Prints the PDF. On computers it prints from a hidden frame; phones and tablets cannot print a frame, so the PDF opens
 * in a new tab where the system's print or share button works. The tab is opened during the tap, before the PDF
 * arrives, so pop-up blockers allow it.
 */
export async function printPdf(src: Source) {
  const tab = isMobile() ? window.open("", "_blank") : null;
  let file: { blob: Blob; filename: string };
  try {
    file = await load(src);
  } catch (e) {
    tab?.close();
    throw e;
  }
  const url = URL.createObjectURL(file.blob);
  if (tab) {
    tab.location.href = url;
    setTimeout(() => URL.revokeObjectURL(url), 120_000);
    return;
  }
  const frame = document.createElement("iframe");
  frame.setAttribute("aria-hidden", "true");
  frame.style.cssText = "position:fixed;right:0;bottom:0;width:1px;height:1px;border:0;opacity:0";
  frame.src = url;
  frame.onload = () => {
    setTimeout(() => {
      try {
        frame.contentWindow?.focus();
        frame.contentWindow?.print();
      } catch {
        window.open(url, "_blank");
      }
    }, 150);
    setTimeout(() => {
      frame.remove();
      URL.revokeObjectURL(url);
    }, 120_000);
  };
  document.body.appendChild(frame);
}

export async function downloadPdf(src: Source) {
  const file = await load(src);
  const url = URL.createObjectURL(file.blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = file.filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 30_000);
}

/** The PDF itself (for previews). */
export async function pdfBlob(src: Source) {
  return (await load(src)).blob;
}

/**
 * Turns the tables (and headings) shown on screen into document blocks, so a statement prints exactly the figures on
 * screen without a second, hand-written print layout. Right-aligned columns stay right-aligned; bold or ruled rows print
 * as totals.
 */
export function blocksFromElement(el: HTMLElement | null): DocBlock[] {
  if (!el) return [];
  const out: DocBlock[] = [];
  const nodes: Element[] = el.tagName === "TABLE" ? [el] : Array.from(el.querySelectorAll("h2, h3, table"));
  nodes.forEach((node) => {
    if (node.tagName !== "TABLE") {
      const text = (node as HTMLElement).innerText.trim();
      if (text) out.push({ type: "heading", text });
      return;
    }
    const table = node as HTMLTableElement;
    const rows = Array.from(table.rows).filter((r) => r.offsetParent !== null || r.cells.length);
    if (rows.length === 0) return;
    const head = table.tHead?.rows[0] ?? null;
    const body = rows.filter((r) => r !== head && r.parentElement?.tagName !== "THEAD");
    const width = Math.max(...rows.map((r) => Array.from(r.cells).reduce((n, c) => n + (c.colSpan || 1), 0)));
    const sample = body.find((r) => r.cells.length === width) ?? body[0];
    const columns: DocColumn[] = Array.from({ length: width }, (_, i) => {
      const cell = sample?.cells[i] ?? head?.cells[i];
      const right = cell ? getComputedStyle(cell).textAlign === "right" || cell.classList.contains("num") : false;
      return { label: head?.cells[i]?.innerText.trim() ?? "", align: right ? "RIGHT" : "LEFT", weight: i === 0 ? 3 : 1, main: i === 0 };
    });
    const lines: DocLine[] = body.map((r) => {
      const cells: string[] = [];
      Array.from(r.cells).forEach((c) => {
        cells.push(c.innerText.replace(/\s+\n/g, "\n").trim());
        for (let k = 1; k < (c.colSpan || 1); k++) cells.push("");
      });
      while (cells.length < width) cells.push("");
      const weight = Number(getComputedStyle(r.cells[0] ?? r).fontWeight) || 400;
      const ruled = r.className.includes("border-t") || Array.from(r.cells).some((c) => c.className.includes("border-t"));
      return { cells, style: ruled ? "TOTAL" : weight >= 600 ? "BOLD" : undefined };
    });
    out.push({ type: "table", columns, lines });
  });
  return out;
}

export function slug(s: string) {
  return s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/(^-|-$)/g, "").slice(0, 60) || "document";
}
