import { labelSvg, type LabelData } from "./barcode";

/**
 * Barcode labels, printed on label stock (50 × 30 mm rolls or A4 sticker sheets) through printHtml(). Business documents
 * (receipts, invoices, orders, reports) are PDFs made by the server with the business's paper size and letterhead: see pdf.ts.
 */

const esc = (v: unknown) =>
  String(v ?? "")
    .replace(/&/g, "&amp;")
    .replace(/</g, "&lt;")
    .replace(/>/g, "&gt;")
    .replace(/"/g, "&quot;");

function page(title: string, css: string, body: string) {
  return `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><title>${esc(title)}</title><style>${css}</style></head><body>${body}</body></html>`;
}

// ------------------------------------------------------------------ labels

export type LabelLayout = "roll" | "sheet";

/**
 * Labels to print. "roll" prints one 50 × 30 mm label per page for thermal label printers; "sheet" fills A4 pages in a
 * 3 × 8 grid for ordinary printers and sticker paper.
 */
export function labelsHtml(items: { label: LabelData; copies: number }[], layout: LabelLayout) {
  const all = items.flatMap(({ label, copies }) => Array.from({ length: Math.max(1, copies) }, () => labelSvg(label)));
  const imgs = all.map((svg) => `<div class="l"><img alt="" src="data:image/svg+xml;charset=utf-8,${encodeURIComponent(svg)}"></div>`).join("");
  const css =
    layout === "roll"
      ? `@page { size: 50mm 30mm; margin: 0; } body { margin: 0; } .l { width: 50mm; height: 30mm; page-break-after: always; break-after: page; } .l img { width: 50mm; height: 30mm; display: block; }`
      : `@page { size: A4; margin: 10mm 8mm; } body { margin: 0; } .g { display: grid; grid-template-columns: repeat(3, 63mm); grid-auto-rows: 34mm; gap: 2mm 3mm; justify-content: center; }
         .l { display: flex; align-items: center; justify-content: center; border: 1px dashed #ccc; break-inside: avoid; } .l img { width: 56mm; height: 33.6mm; display: block; }`;
  return page("Barcode labels", css, layout === "roll" ? imgs : `<div class="g">${imgs}</div>`);
}
