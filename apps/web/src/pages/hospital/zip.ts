/** Reads the files out of an ordinary zip without loading all of it at once. Folders and the hidden files a Mac adds are passed over. */
export async function unzip(zip: File, most = 4 * 1024 * 1024): Promise<{ files: { name: string; open: () => Promise<File> }[]; failed: [string, string][] }> {
  const bytes = async (from: number, to: number) => new DataView(await zip.slice(from, to).arrayBuffer());
  const tailAt = Math.max(0, zip.size - 65_557), tail = await bytes(tailAt, zip.size);
  let end = tail.byteLength - 22;
  while (end >= 0 && tail.getUint32(end, true) !== 0x06054b50) end--;
  if (end < 0) throw new Error("This is not a zip file, or it is damaged.");
  const count = tail.getUint16(end + 10, true), size = tail.getUint32(end + 12, true), at = tail.getUint32(end + 16, true);
  if (at === 0xffffffff || count === 0xffff) throw new Error("This zip is too large. Make several smaller ones.");
  const dir = await bytes(at, at + size), files: { name: string; open: () => Promise<File> }[] = [], failed: [string, string][] = [];
  for (let n = 0, p = 0; n < count; n++) {
    if (dir.getUint32(p, true) !== 0x02014b50) throw new Error("This zip file is damaged.");
    const flags = dir.getUint16(p + 8, true), how = dir.getUint16(p + 10, true), packed = dir.getUint32(p + 20, true), full = dir.getUint32(p + 24, true), long = dir.getUint16(p + 28, true), local = dir.getUint32(p + 42, true);
    const path = new TextDecoder().decode(new Uint8Array(dir.buffer, dir.byteOffset + p + 46, long));
    p += 46 + long + dir.getUint16(p + 30, true) + dir.getUint16(p + 32, true);
    const name = path.split("/").pop()!;
    if (!name || name.startsWith(".") || path.startsWith("__MACOSX/")) continue;
    if (flags & 1) failed.push([name, "Locked with a password"]);
    else if (how !== 0 && how !== 8) failed.push([name, "Packed in a way that cannot be read"]);
    else if (full > most) failed.push([name, "Larger than 4 MB"]);
    else files.push({ name, open: async () => {
      const head = await bytes(local, local + 30), start = local + 30 + head.getUint16(26, true) + head.getUint16(28, true), body = zip.slice(start, start + packed);
      const ext = name.split(".").pop()!.toLowerCase();
      const data = how === 0 ? body : await new Response(body.stream().pipeThrough(new DecompressionStream("deflate-raw"))).blob();
      return new File([data], name, { type: { pdf: "application/pdf", png: "image/png", webp: "image/webp", jpg: "image/jpeg", jpeg: "image/jpeg" }[ext] ?? "" });
    } });
  }
  return { files, failed };
}
