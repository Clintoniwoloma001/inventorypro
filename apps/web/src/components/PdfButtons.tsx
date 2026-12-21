import { Download, Printer } from "lucide-react";
import { useState, type ReactNode } from "react";
import { errorMessage } from "../lib/api";
import { downloadPdf, printPdf, type PdfSource } from "../lib/pdf";
import { useToast } from "./kit";
import { Button } from "./ui";

/** Print or download a business document: the same PDF, with the business's paper size, margins and letterhead. */
export function PdfButtons({ source, printLabel = "Print", printIcon, variant = "secondary", onPrint, download = true, size }: {
  source: () => PdfSource | Promise<PdfSource>; printLabel?: string; printIcon?: ReactNode; variant?: "secondary" | "navy" | "primary" | "ghost"; onPrint?: () => void;
  download?: boolean; size?: "sm" | "md" | "lg";
}) {
  const toast = useToast();
  const [busy, setBusy] = useState<"print" | "download" | null>(null);
  const run = async (what: "print" | "download") => {
    setBusy(what);
    try {
      if (what === "print") {
        onPrint?.();
        await printPdf(source());
      } else {
        await downloadPdf(source());
      }
    } catch (e) {
      toast({ tone: "error", title: what === "print" ? "Could not print" : "Could not download", body: errorMessage(e) });
    } finally {
      setBusy(null);
    }
  };
  return (
    <>
      <Button variant={variant} size={size} loading={busy === "print"} onClick={() => run("print")}>{printIcon ?? <Printer className="size-4" />}{printLabel}</Button>
      {download && <Button variant="ghost" size={size} loading={busy === "download"} onClick={() => run("download")} aria-label={`Download ${printLabel.toLowerCase()} as PDF`}
        title="Download PDF"><Download className="size-4" />PDF</Button>}
    </>
  );
}
