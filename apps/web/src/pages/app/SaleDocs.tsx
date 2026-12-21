import { useQuery } from "@tanstack/react-query";
import { FileText, ScanBarcode } from "lucide-react";
import { PdfButtons } from "../../components/PdfButtons";
import { PdfPreview } from "../../components/PdfPreview";
import { Button, Dialog, Spinner } from "../../components/ui";
import { get } from "../../lib/api";
import { money } from "../../lib/format";
import { pdfBlob, recordPdf } from "../../lib/pdf";
import { logPrint } from "./Till";
import type { Sale } from "../../lib/types";

export function useSale(id: number | null) {
  return useQuery({ queryKey: ["sale", id], queryFn: () => get<Sale>(`/api/sales/${id}`), enabled: id != null });
}

/** The receipt exactly as it prints: the same PDF, on the business's receipt paper and with its letterhead. */
export function ReceiptPreview({ sale }: { sale: Sale }) {
  const pdf = useQuery({
    queryKey: ["receipt-pdf", sale.id, sale.status],
    queryFn: () => pdfBlob(recordPdf(`/api/documents/sales/${sale.id}/receipt`, "receipt.pdf")),
    staleTime: 60_000,
  });
  return <PdfPreview blob={pdf.data} maxPages={1} maxWidth={320} className="max-h-[560px] overflow-auto" label={`Receipt ${sale.receiptNo ?? sale.invoiceNo}`} />;
}

/** Shown straight after checkout: the receipt, ready to print, and the way back to the next sale. */
export function ReceiptDialog({ saleId, onClose, onNewSale }: { saleId: number | null; onClose: () => void; onNewSale?: () => void }) {
  const sale = useSale(saleId);
  const s = sale.data;
  return (
    <Dialog open={saleId != null} onClose={onClose} title={s ? `Sale complete · ${s.invoiceNo}` : "Sale complete"} size="lg"
      footer={s && (
        <>
          <PdfButtons source={() => recordPdf(`/api/documents/sales/${s.id}/invoice`, `invoice-${s.invoiceNo}.pdf`)} printLabel="Invoice"
            printIcon={<FileText className="size-4" />} onPrint={() => logPrint(s.id, "INVOICE")} download={false} />
          <PdfButtons source={() => recordPdf(`/api/documents/sales/${s.id}/receipt`, `receipt-${s.receiptNo ?? s.invoiceNo}.pdf`)} printLabel="Print receipt"
            variant="navy" onPrint={() => logPrint(s.id, "RECEIPT")} />
          {onNewSale && <Button onClick={onNewSale} autoFocus><ScanBarcode className="size-4" />New sale</Button>}
        </>
      )}>
      {!s ? <Spinner /> : (
        <div className="grid gap-5 sm:grid-cols-[1fr_auto]">
          <div className="space-y-3">
            <div className="rounded-xl bg-emerald-50 p-4">
              <p className="text-sm text-emerald-600">Total</p>
              <p className="num font-display text-3xl font-extrabold text-navy">{money(s.total)}</p>
            </div>
            {Number(s.changeGiven) > 0 && (
              <div className="rounded-xl bg-gold-50 p-4">
                <p className="text-sm text-[#8a5f00]">Change to give</p>
                <p className="num font-display text-3xl font-extrabold text-navy">{money(s.changeGiven)}</p>
              </div>
            )}
            {Number(s.balance) > 0 && (
              <div className="rounded-xl bg-danger-50 p-4">
                <p className="text-sm text-danger">On {s.customerName}'s account</p>
                <p className="num font-display text-2xl font-extrabold text-navy">{money(s.balance)}</p>
              </div>
            )}
            <dl className="space-y-1 text-sm">
              <div className="flex justify-between"><dt className="text-slate">Receipt</dt><dd className="font-semibold">{s.receiptNo ?? "—"}</dd></div>
              <div className="flex justify-between"><dt className="text-slate">Items</dt><dd className="font-semibold">{s.lines.length}</dd></div>
              <div className="flex justify-between"><dt className="text-slate">Customer</dt><dd className="font-semibold">{s.customerName ?? "Walk-in"}</dd></div>
            </dl>
          </div>
          <ReceiptPreview sale={s} />
        </div>
      )}
    </Dialog>
  );
}
