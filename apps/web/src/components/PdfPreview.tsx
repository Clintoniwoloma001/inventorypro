import clsx from "clsx";
import { useEffect, useRef, useState } from "react";

/**
 * Draws the actual PDF (not a mock-up) so the preview matches what prints, on phones too, where browsers will not show
 * a PDF inside a page. pdf.js loads only when a preview is shown. Each page is labelled with its real size.
 */
export function PdfPreview({ blob, maxPages = 3, maxWidth = 560, className, label = "Document preview" }: {
  blob: Blob | null | undefined; maxPages?: number; maxWidth?: number; className?: string; label?: string;
}) {
  const host = useRef<HTMLDivElement>(null);
  const [info, setInfo] = useState<{ pages: number; error?: string } | null>(null);
  useEffect(() => {
    if (!blob || !host.current) return;
    let cancelled = false;
    const el = host.current;
    (async () => {
      const pdfjs = await import("pdfjs-dist/legacy/build/pdf.mjs");
      const worker = (await import("pdfjs-dist/legacy/build/pdf.worker.min.mjs?url")).default;
      pdfjs.GlobalWorkerOptions.workerSrc = worker;
      const doc = await pdfjs.getDocument({ data: new Uint8Array(await blob.arrayBuffer()) }).promise;
      if (cancelled) return;
      const pages: HTMLElement[] = [];
      for (let i = 1; i <= Math.min(doc.numPages, maxPages); i++) {
        const page = await doc.getPage(i);
        const base = page.getViewport({ scale: 1 });
        const avail = Math.min(maxWidth, el.clientWidth || maxWidth);
        const fit = Math.min(avail / base.width, 1.4);
        const dpr = Math.min(window.devicePixelRatio || 1, 2);
        let scale = fit * dpr;
        if (base.height * scale > 14_000) scale = 14_000 / base.height;
        const vp = page.getViewport({ scale });
        const canvas = document.createElement("canvas");
        canvas.width = Math.floor(vp.width);
        canvas.height = Math.floor(vp.height);
        canvas.style.width = `${Math.floor(vp.width / dpr)}px`;
        canvas.className = "block bg-white shadow-md ring-1 ring-line";
        await page.render({ canvas, canvasContext: canvas.getContext("2d")!, viewport: vp }).promise;
        const fig = document.createElement("figure");
        fig.className = "flex flex-col items-center gap-1.5";
        const cap = document.createElement("figcaption");
        cap.className = "text-xs text-slate";
        cap.textContent = `Page ${i} of ${doc.numPages} · ${mm(base.width)} × ${mm(base.height)} mm`;
        fig.append(canvas, cap);
        pages.push(fig);
      }
      if (cancelled) return;
      el.replaceChildren(...pages);
      setInfo({ pages: doc.numPages });
    })().catch((e) => !cancelled && setInfo({ pages: 0, error: e instanceof Error ? e.message : String(e) }));
    return () => {
      cancelled = true;
    };
  }, [blob, maxPages, maxWidth]);
  return (
    <div className={clsx("rounded-xl bg-cloud p-4", className)} role="img" aria-label={label}>
      <div ref={host} className="flex flex-col items-center gap-5" />
      {!blob && <p className="py-10 text-center text-sm text-slate">Preparing the preview…</p>}
      {info?.error && <p className="py-4 text-center text-sm text-danger">The preview could not be drawn: {info.error}</p>}
      {info && info.pages > maxPages && <p className="mt-3 text-center text-xs text-slate">Showing {maxPages} of {info.pages} pages. Download the PDF to see them all.</p>}
    </div>
  );
}

const mm = (pt: number) => {
  const v = (pt / 72) * 25.4;
  return Math.abs(v - Math.round(v)) < 0.06 ? String(Math.round(v)) : v.toFixed(1);
};
