// @vitest-environment node
import { expect, it } from "vitest";
import { unzip } from "./zip";

/** A zip as any computer makes it: each file, then the list of them, then where the list is. */
async function zip(files: [string, Uint8Array<ArrayBuffer>, boolean][]) {
  const parts: Uint8Array<ArrayBuffer>[] = [], list: Uint8Array<ArrayBuffer>[] = [];
  let at = 0;
  for (const [name, data, pack] of files) {
    const n = new TextEncoder().encode(name), body = pack ? new Uint8Array(await new Response(new Blob([data]).stream().pipeThrough(new CompressionStream("deflate-raw"))).arrayBuffer()) : data;
    const head = new DataView(new ArrayBuffer(30)), dir = new DataView(new ArrayBuffer(46));
    head.setUint32(0, 0x04034b50, true); head.setUint16(26, n.length, true);
    dir.setUint32(0, 0x02014b50, true); dir.setUint16(10, pack ? 8 : 0, true); dir.setUint32(20, body.length, true); dir.setUint32(24, data.length, true); dir.setUint16(28, n.length, true); dir.setUint32(42, at, true);
    parts.push(new Uint8Array(head.buffer), n, body); list.push(new Uint8Array(dir.buffer), n);
    at += 30 + n.length + body.length;
  }
  const end = new DataView(new ArrayBuffer(22));
  end.setUint32(0, 0x06054b50, true); end.setUint16(10, files.length, true); end.setUint32(12, list.reduce((s, x) => s + x.length, 0), true); end.setUint32(16, at, true);
  const blob = new Blob([...parts, ...list, new Uint8Array(end.buffer)]);
  return Object.assign(blob, { name: "files.zip" }) as unknown as File;
}

it("opens the files in a zip and passes over what is not a file", async () => {
  const text = new TextEncoder().encode("%PDF-1.4 a result a result a result");
  const z = await unzip(await zip([["scans/", new Uint8Array(), false], ["scans/P-1__Blood test.pdf", text, true], ["P-2__Scan.PDF", text, false], ["__MACOSX/scans/._x.pdf", text, false], ["big.pdf", new Uint8Array(200), false]]), 100);
  expect(z.files.map((f) => f.name)).toEqual(["P-1__Blood test.pdf", "P-2__Scan.PDF"]);
  expect(z.failed).toEqual([["big.pdf", "Larger than 4 MB"]]);
  for (const f of z.files) { const one = await f.open(); expect(one.size).toBe(text.length); expect(one.type).toBe("application/pdf"); }
  await expect(unzip(Object.assign(new Blob(["not a zip at all, just words"]), { name: "x.zip" }) as unknown as File)).rejects.toThrow("not a zip");
});
