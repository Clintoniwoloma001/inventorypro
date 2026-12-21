// Renders the PWA, Apple and favicon PNGs from the SVG masters in public/. Run with: npm run icons
import sharp from "sharp";
import { mkdir } from "node:fs/promises";

const out = new URL("../public/icons/", import.meta.url);
await mkdir(out, { recursive: true });
const mark = new URL("../public/favicon.svg", import.meta.url).pathname;
const maskable = new URL("../public/maskable.svg", import.meta.url).pathname;
const jobs = [
  [mark, "icon-192.png", 192],
  [mark, "icon-512.png", 512],
  [maskable, "maskable-192.png", 192],
  [maskable, "maskable-512.png", 512],
  [maskable, "apple-touch-icon.png", 180],
  [mark, "favicon-32.png", 32],
];
for (const [src, name, size] of jobs) {
  await sharp(src, { density: 512 }).resize(size, size).png().toFile(new URL(name, out).pathname);
  console.log("wrote", name);
}
