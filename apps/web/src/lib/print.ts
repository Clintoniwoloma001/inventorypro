/**
 * Prints a self-contained HTML document from a hidden frame, so receipts, invoices and labels print without the app
 * around them and without opening a pop-up.
 */
export function printHtml(html: string) {
  const frame = document.createElement("iframe");
  frame.setAttribute("aria-hidden", "true");
  frame.setAttribute("tabindex", "-1");
  frame.style.cssText = "position:fixed;right:0;bottom:0;width:0;height:0;border:0;visibility:hidden";
  document.body.appendChild(frame);
  const win = frame.contentWindow;
  const doc = frame.contentDocument;
  if (!win || !doc) {
    frame.remove();
    throw new Error("This browser cannot print from the app.");
  }
  doc.open();
  doc.write(html);
  doc.close();
  let removed = false;
  const cleanup = () => {
    if (removed) return;
    removed = true;
    setTimeout(() => frame.remove(), 500);
  };
  win.addEventListener("afterprint", cleanup);
  const images = Array.from(doc.images);
  Promise.all(images.map((i) => (i.complete ? null : new Promise((r) => ((i.onload = r), (i.onerror = r))))))
    .then(() => new Promise((r) => setTimeout(r, 80)))
    .then(() => {
      win.focus();
      win.print();
      // Some browsers never fire afterprint; tidy up eventually.
      setTimeout(cleanup, 60_000);
    });
}
