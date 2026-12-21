/**
 * Code 128 barcodes, drawn as SVG, for product labels. Every handheld and phone scanner reads Code 128, and it carries
 * any code the business uses: the 13-digit numbers InventryPro assigns as well as their own SKUs.
 */

// Bar and space widths for symbol values 0–106 (106 is the stop symbol, which has an extra final bar).
export const PATTERNS = [
  "212222", "222122", "222221", "121223", "121322", "131222", "122213", "122312", "132212", "221213",
  "221312", "231212", "112232", "122132", "122231", "113222", "123122", "123221", "223211", "221132",
  "221231", "213212", "223112", "312131", "311222", "321122", "321221", "312212", "322112", "322211",
  "212123", "212321", "232121", "111323", "131123", "131321", "112313", "132113", "132311", "211313",
  "231113", "231311", "112133", "112331", "132131", "113123", "113321", "133121", "313121", "211331",
  "231131", "213113", "213311", "213131", "311123", "311321", "331121", "312113", "312311", "332111",
  "314111", "221411", "431111", "111224", "111422", "121124", "121421", "141122", "141221", "112214",
  "112412", "122114", "122411", "142112", "142211", "241211", "221114", "413111", "241112", "134111",
  "111242", "121142", "121241", "114212", "124112", "124211", "411212", "421112", "421211", "212141",
  "214121", "412121", "111143", "111341", "131141", "114113", "114311", "411113", "411311", "113141",
  "114131", "311141", "411131", "211412", "211214", "211232", "2331112",
];

const START_B = 104;
const START_C = 105;
const CODE_B = 100; // switch from set C to set B
const STOP = 106;

/** True when every character can be encoded (printable ASCII). */
export function encodable(text: string) {
  return text.length > 0 && /^[\x20-\x7e]+$/.test(text);
}

/** The symbol values for a text, including start, checksum and stop. Digits are packed in pairs (set C) where possible. */
export function symbols(text: string): number[] {
  if (!encodable(text)) throw new Error("Barcodes can only contain letters, digits and common symbols.");
  const values: number[] = [];
  const numeric = /^\d+$/.test(text) && text.length >= 4;
  if (numeric) {
    values.push(START_C);
    const even = text.length - (text.length % 2);
    for (let i = 0; i < even; i += 2) values.push(Number(text.slice(i, i + 2)));
    if (even < text.length) {
      values.push(CODE_B);
      values.push(text.charCodeAt(even) - 32);
    }
  } else {
    values.push(START_B);
    for (const ch of text) values.push(ch.charCodeAt(0) - 32);
  }
  let sum = values[0];
  for (let i = 1; i < values.length; i++) sum += values[i] * i;
  values.push(sum % 103);
  values.push(STOP);
  return values;
}

/** Alternating bar/space module widths, starting with a bar. */
export function modules(text: string): number[] {
  return symbols(text).flatMap((v) => PATTERNS[v].split("").map(Number));
}

export interface BarRect {
  x: number;
  w: number;
}

/** Bars in module units, with a quiet zone of 10 modules on each side. */
export function bars(text: string) {
  const widths = modules(text);
  const out: BarRect[] = [];
  let x = 10;
  widths.forEach((w, i) => {
    if (i % 2 === 0) out.push({ x, w });
    x += w;
  });
  return { bars: out, width: x + 10 };
}

const esc = (s: string) => s.replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;").replace(/"/g, "&quot;");

export interface LabelData {
  name: string;
  code: string;
  price?: string;
  sku?: string;
}

/** Fits a product name onto at most two lines of a label. */
export function wrapName(name: string, maxChars: number): string[] {
  const words = name.trim().split(/\s+/);
  const lines: string[] = [];
  let line = "";
  for (const w of words) {
    if (!line) line = w;
    else if ((line + " " + w).length <= maxChars) line += " " + w;
    else {
      lines.push(line);
      line = w;
    }
  }
  if (line) lines.push(line);
  if (lines.length > 2) {
    const second = lines.slice(1).join(" ");
    return [lines[0], second.length > maxChars ? second.slice(0, maxChars - 1) + "…" : second];
  }
  return lines.map((l) => (l.length > maxChars ? l.slice(0, maxChars - 1) + "…" : l));
}

/**
 * A complete label as a standalone SVG document: item name on top, the bars, then the code in digits, and the price
 * if given. Sized 50 × 30 mm, the most common thermal label, and scales cleanly to any size.
 */
export function labelSvg(label: LabelData, opts: { widthMm?: number; heightMm?: number } = {}): string {
  const wMm = opts.widthMm ?? 50;
  const hMm = opts.heightMm ?? 30;
  // Work in tenths of a millimetre so the drawing has round numbers.
  const W = wMm * 10;
  const H = hMm * 10;
  const pad = 18;
  const { bars: rects, width } = bars(label.code);
  const nameLines = wrapName(label.name, 30);
  const nameSize = 34;
  const top = pad + nameLines.length * (nameSize + 4);
  const footer = 40 + (label.price ? 44 : 0);
  const barH = Math.max(60, H - top - footer - pad);
  const unit = (W - 2 * pad) / width;
  const barsSvg = rects.map((r) => `<rect x="${(pad + r.x * unit).toFixed(2)}" y="${top + 6}" width="${(r.w * unit).toFixed(2)}" height="${barH}"/>`).join("");
  const name = nameLines
    .map((l, i) => `<text x="${W / 2}" y="${pad + (i + 1) * nameSize}" font-size="${nameSize}" font-weight="700" text-anchor="middle">${esc(l)}</text>`)
    .join("");
  const codeY = top + 6 + barH + 34;
  const price = label.price
    ? `<text x="${W / 2}" y="${codeY + 44}" font-size="40" font-weight="800" text-anchor="middle">${esc(label.price)}</text>`
    : "";
  return (
    `<svg xmlns="http://www.w3.org/2000/svg" width="${wMm}mm" height="${hMm}mm" viewBox="0 0 ${W} ${H}">` +
    `<rect width="${W}" height="${H}" fill="#fff"/>` +
    `<g fill="#000" font-family="Arial, Helvetica, sans-serif">${name}${barsSvg}` +
    `<text x="${W / 2}" y="${codeY}" font-size="30" letter-spacing="3" text-anchor="middle">${esc(label.code)}</text>${price}</g></svg>`
  );
}

function download(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export function safeFilename(s: string) {
  return s.replace(/[^A-Za-z0-9._-]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 80) || "label";
}

export function downloadLabelSvg(label: LabelData) {
  download(new Blob([labelSvg(label)], { type: "image/svg+xml" }), `${safeFilename(label.name)}-${safeFilename(label.code)}.svg`);
}

/** Renders the label to a PNG at 300 dpi, ready to print on any label printer or paste into a document. */
export async function labelPng(label: LabelData, dpi = 300): Promise<Blob> {
  const svg = labelSvg(label);
  const img = new Image();
  const url = URL.createObjectURL(new Blob([svg], { type: "image/svg+xml" }));
  try {
    await new Promise<void>((resolve, reject) => {
      img.onload = () => resolve();
      img.onerror = () => reject(new Error("Could not draw the label."));
      img.src = url;
    });
    const pxPerMm = dpi / 25.4;
    const canvas = document.createElement("canvas");
    canvas.width = Math.round(50 * pxPerMm);
    canvas.height = Math.round(30 * pxPerMm);
    const ctx = canvas.getContext("2d")!;
    ctx.fillStyle = "#fff";
    ctx.fillRect(0, 0, canvas.width, canvas.height);
    ctx.drawImage(img, 0, 0, canvas.width, canvas.height);
    return await new Promise<Blob>((resolve, reject) => canvas.toBlob((b) => (b ? resolve(b) : reject(new Error("Could not draw the label."))), "image/png"));
  } finally {
    URL.revokeObjectURL(url);
  }
}

export async function downloadLabelPng(label: LabelData) {
  download(await labelPng(label), `${safeFilename(label.name)}-${safeFilename(label.code)}.png`);
}
