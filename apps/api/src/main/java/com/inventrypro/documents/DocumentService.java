package com.inventrypro.documents;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.inventory.TransferService;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.purchasing.PurchaseService;
import com.inventrypro.sales.SaleService;
import com.inventrypro.security.Principals;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turns a business's documents into PDFs with its own print settings and letterhead. Downloading and printing use the
 * same PDF, so what prints is exactly what was previewed.
 */
@Service
@RequiredArgsConstructor
public class DocumentService {
    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);
    /** Kinds a screen may send as content. Receipts, invoices and orders are only ever built from the records. */
    static final Map<String, Set<String>> REPORT_KINDS = Map.of(
            "SALES_REPORT", Set.of("reports.sales"),
            "INVENTORY_REPORT", Set.of("reports.inventory", "inventory.view"),
            "FINANCIAL_REPORT", Set.of("accounting.view", "reports.accounting"),
            "STATEMENT", Set.of("customers.balances", "suppliers.view", "accounting.view"),
            "OTHER", Set.of("hospital.reports.view", "hospital.attendance.view", "hospital.shifts.manage", "hospital.dispensing.view", "reports.sales", "reports.inventory", "reports.procurement", "reports.accounting", "audit.view"));

    private final DocumentSettingsService settings;
    private final SaleService sales;
    private final PurchaseService purchases;
    private final TransferService transfers;
    private final OrgSettings org;

    public record Pdf(byte[] bytes, String filename) {}

    @Transactional(readOnly = true)
    public Pdf sale(long id, String type) {
        Row s = sales.get(id);
        Row o = (Row) s.get("organisation");
        PrintSettings ps = settings.current();
        DocumentTemplates.Fmt f = fmt(o);
        if ("receipt".equals(type)) {
            Doc d = DocumentTemplates.receipt(s, o, ps.receipt(), ps.receiptFooter(), f);
            return new Pdf(render(d, "RECEIPT", "RECEIPT", ps, o, null), "receipt-" + (s.str("receiptNo") == null ? s.str("invoiceNo") : s.str("receiptNo")) + ".pdf");
        }
        Doc d = DocumentTemplates.invoice(s, o, ps.invoice(), ps.invoiceTerms(), f);
        return new Pdf(render(d, "INVOICE", "INVOICE", ps, o, o.str("name") + " · " + s.str("invoiceNo")), "invoice-" + s.str("invoiceNo") + ".pdf");
    }

    @Transactional(readOnly = true)
    public Pdf purchaseOrder(long id) {
        Row po = purchases.get(id);
        Row o = (Row) po.get("organisation");
        PrintSettings ps = settings.current();
        Doc d = DocumentTemplates.purchaseOrder(po, fmt(o));
        return new Pdf(render(d, "DOCUMENTS", "PURCHASE_ORDER", ps, o, o.str("name") + " · " + po.str("orderNo")), "purchase-order-" + po.str("orderNo") + ".pdf");
    }

    @Transactional(readOnly = true)
    public Pdf transfer(long id) {
        Row t = transfers.get(id);
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        Doc d = DocumentTemplates.transfer(t, fmt(o));
        return new Pdf(render(d, "DOCUMENTS", "OTHER", ps, o, o.str("name") + " · " + t.str("transferNo")), "transfer-" + t.str("transferNo") + ".pdf");
    }

    /** A report or statement laid out by the screen that shows it, printed with the business's settings. */
    @Transactional(readOnly = true)
    public Pdf report(Doc in) {
        Set<String> need = REPORT_KINDS.get(in.kind());
        if (need == null) throw ApiException.rule("DOCUMENT_KIND", "That kind of document cannot be printed this way.");
        if (need.stream().noneMatch(Principals::can)) throw ApiException.forbidden("NOT_PERMITTED", "Your role cannot print this document.");
        Doc doc = withHeader(checked(in));
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        String letterheadType = "INVENTORY_REPORT".equals(doc.kind()) ? "OTHER" : doc.kind();
        return new Pdf(render(doc, "DOCUMENTS", letterheadType, ps, o, generatedBy(ps)), slug(doc.title()) + ".pdf");
    }

    /** What a customer gets for an online order: their receipt, on the business's letterhead. */
    @Transactional(readOnly = true)
    public Pdf orderReceipt(Row order) {
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        Doc d = DocumentTemplates.orderReceipt(order, ps.receiptFooter(), fmt(o));
        return new Pdf(render(d, "RECEIPT", "RECEIPT", ps, o, null), "receipt-" + order.str("orderNo") + ".pdf");
    }

    /** What a hospital charged a patient: an invoice to pay, or a receipt for what was paid. */
    @Transactional(readOnly = true)
    public Pdf patientBill(Row bill, String type) {
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        boolean receipt = "receipt".equals(type);
        Doc d = receipt ? DocumentTemplates.patientReceipt(bill, o, ps.receipt(), ps.receiptFooter(), fmt(o)) : DocumentTemplates.patientInvoice(bill, o, ps.invoice(), ps.invoiceTerms(), fmt(o));
        String group = receipt ? "RECEIPT" : "INVOICE";
        return new Pdf(render(d, group, group, ps, o, receipt ? null : o.str("name") + " · " + bill.str("billNo")), type + "-" + bill.str("billNo") + ".pdf");
    }

    /** A patient's released laboratory results, for the patient. */
    @Transactional(readOnly = true)
    public Pdf labResult(Row order, List<Row> tests) {
        return clinicalPaper(order, "LABORATORY RESULT", "laboratory-result", o -> DocumentTemplates.labResult(order, tests, fmt(o)));
    }

    /** A signed report of a scan or another service. */
    @Transactional(readOnly = true)
    public Pdf scanReport(Row order, Row report) {
        return clinicalPaper(order, "REPORT", "scan-report", o -> DocumentTemplates.scanReport(order, report, fmt(o)));
    }

    private Pdf clinicalPaper(Row order, String title, String file, java.util.function.Function<Row, Doc> make) {
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        return new Pdf(render(make.apply(o), "DOCUMENTS", "OTHER", ps, o, o.str("name") + " · " + order.str("documentNo")), file + "-" + order.str("documentNo") + ".pdf");
    }

    /** One person's pay for one month. */
    @Transactional(readOnly = true)
    public Pdf payslip(Row line) {
        Row o = sales.organisationHeader();
        PrintSettings ps = settings.current();
        return new Pdf(render(DocumentTemplates.payslip(line, fmt(o)), "DOCUMENTS", "OTHER", ps, o, o.str("name") + " · " + line.str("runNo")), "payslip-" + line.str("runNo") + "-" + line.str("employeeNo") + ".pdf");
    }

    /** The top of the letterhead, when receipts use it; null when they do not. */
    @Transactional(readOnly = true)
    public byte[] receiptLetterhead() {
        PrintSettings ps = settings.current();
        byte[] letterhead = ps.letterheadOn("RECEIPT") ? letterhead(ps) : null;
        return letterhead == null ? null : PdfRenderer.band(letterhead, band(ps, letterhead));
    }

    /** The letterhead's image; null when its file is gone, because a document without it is better than no document. */
    private byte[] letterhead(PrintSettings ps) {
        try {
            return settings.letterheadBytes(ps.letterheadFileId());
        } catch (com.inventrypro.files.FileStorage.MissingFile e) {
            log.warn("The letterhead file {} is missing from storage; printing without it", ps.letterheadFileId());
            return null;
        }
    }

    /**
     * Margins that keep the content between the letterhead's header and footer. The ones set by hand still apply where
     * they are deeper. The letterhead is drawn as {@link PdfRenderer} draws it: across the page, from the top.
     */
    static PrintSettings.Margins fit(PrintSettings.Margins m, PrintSettings.Paper paper, byte[] letterhead) {
        LetterheadImages.Clear c = PdfRenderer.clearSpace(letterhead);
        double[] page = paper.mm();
        if (c == null || page[1] <= 0) return m;
        int[] px = LetterheadImages.dimensions(letterhead);
        double height = Math.min(page[1], page[0] * px[1] / px[0]), gap = 4;
        boolean fullPage = height > page[1] * 0.75;
        double top = Math.max(m.top().doubleValue(), (fullPage ? c.top() : c.end()) * height + gap);
        double bottom = fullPage && c.bottom() < 1 ? Math.max(m.bottom().doubleValue(), page[1] - c.bottom() * height + gap) : m.bottom().doubleValue();
        return page[1] - top - bottom < 40 ? m : PrintSettings.Margins.of(top, m.right().doubleValue(), bottom, m.left().doubleValue());
    }

    /** How much of the top of the letterhead is its header, for narrow receipts. */
    private static double band(PrintSettings ps, byte[] letterhead) {
        LetterheadImages.Clear c = letterhead == null ? null : PdfRenderer.clearSpace(letterhead);
        if (c != null && c.top() > 0 && c.top() < 0.5) return c.top() + 0.01;
        double[] mm = ps.invoicePaper().mm();
        double band = mm[1] > 0 ? ps.invoice().margins().top().doubleValue() / mm[1] : 0.18;
        return Math.max(0.06, Math.min(0.45, band));
    }

    public Pdf sample(DocumentController.SampleRequest r) {
        return sample(r.kind(), r.lines() == null ? (r.kind().equals("REPORT") ? 40 : 4) : r.lines(), r.settings());
    }

    /** A sample with settings that may not be saved yet, for the preview and test print. */
    @Transactional(readOnly = true)
    public Pdf sample(String kind, int lines, PrintSettings unsaved) {
        PrintSettings ps = unsaved.validated();
        if (ps.letterheadFileId() != null) letterhead(ps);   // refuses another business's file
        Row o = sales.organisationHeader();
        DocumentTemplates.Fmt f = fmt(o);
        Row sale = DocumentTemplates.sampleSale(o, Math.max(1, Math.min(lines, 120)));
        return switch (kind) {
            case "RECEIPT" -> new Pdf(render(DocumentTemplates.receipt(sale, o, ps.receipt(), ps.receiptFooter(), f), "RECEIPT", "RECEIPT", ps, o, null), "sample-receipt.pdf");
            case "INVOICE" -> new Pdf(render(DocumentTemplates.invoice(sale, o, ps.invoice(), ps.invoiceTerms(), f), "INVOICE", "INVOICE", ps, o,
                    o.str("name") + " · INV-SAMPLE"), "sample-invoice.pdf");
            case "REPORT" -> new Pdf(render(withHeader(DocumentTemplates.sampleReport(Math.max(5, Math.min(lines, 200)))), "DOCUMENTS", "SALES_REPORT", ps, o,
                    generatedBy(ps)), "sample-report.pdf");
            default -> throw ApiException.rule("DOCUMENT_KIND", "Choose an invoice, a receipt or a report.");
        };
    }

    byte[] render(Doc doc, String group, String letterheadType, PrintSettings ps, Row o, String footer) {
        PrintSettings.Paper paper;
        PrintSettings.Margins margins;
        int scale = 100;
        boolean pageNumbers;
        boolean footerAtBottom = true;
        String itemColumn = "STANDARD";
        switch (group) {
            case "INVOICE" -> {
                paper = ps.invoicePaper();
                margins = ps.invoice().margins();
                scale = ps.invoice().scale();
                pageNumbers = ps.invoice().pageNumbers();
                footerAtBottom = "BOTTOM".equals(ps.invoice().footer());
                itemColumn = ps.invoice().itemColumn();
            }
            case "RECEIPT" -> {
                paper = ps.receiptPaper();
                margins = ps.receipt().margins();
                pageNumbers = !paper.compact();
            }
            default -> {
                paper = ps.documents().paper();
                if (doc.orientation() != null && !paper.size().thermal() && paper.size() != PaperSize.CUSTOM) {
                    paper = new PrintSettings.Paper(paper.size(), "LANDSCAPE".equals(doc.orientation()) ? "LANDSCAPE" : "PORTRAIT", null, null, "MM");
                }
                margins = ps.documents().margins();
                pageNumbers = ps.documents().pageNumbers();
            }
        }
        byte[] letterhead = ps.letterheadOn(letterheadType) ? letterhead(ps) : null;
        boolean on = letterhead != null;
        if (on && !paper.compact()) margins = fit(margins, paper, letterhead);
        if (!on && !paper.compact()) {
            // Margins this deep are there for the letterhead's artwork; without it, use ordinary ones.
            margins = new PrintSettings.Margins(min(margins.top(), 15), margins.right(), min(margins.bottom(), 15), margins.left());
        }
        double band = band(ps, letterhead);
        boolean showBusiness = !on || ps.letterhead().showBusinessDetails();
        if ("RECEIPT".equals(group) && !ps.receipt().showBusinessHeader()) showBusiness = false;
        return PdfRenderer.render(new PdfRenderer.Job(doc, paper, margins, letterhead, ps.letterhead().everyPage(), band, showBusiness,
                DocumentTemplates.business(o), scale, pageNumbers, footer, footerAtBottom, itemColumn));
    }

    private Doc withHeader(Doc d) {
        List<Doc.Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        if (d.subtitle() != null && !d.subtitle().isBlank()) meta.add(List.of("", d.subtitle()));
        blocks.add(Doc.Block.of("header").label(d.title()).rows(meta));
        blocks.addAll(d.blocks());
        return new Doc(d.kind(), d.title(), d.subtitle(), d.reference(), blocks, d.orientation());
    }

    private String generatedBy(PrintSettings ps) {
        String who = Principals.current().map(p -> p.name()).orElse("InventryPro");
        String when = fmt(sales.organisationHeader()).time(Clock.now());
        return "Generated by " + who + " on " + when + (ps.documents().showGeneratedBy() ? " · InventryPro" : "");
    }

    private DocumentTemplates.Fmt fmt(Row o) {
        return DocumentTemplates.Fmt.of(o, org.current().getTimezone());
    }

    /** Limits on what a screen may send, so one request cannot tie up the server. */
    static Doc checked(Doc d) {
        if (d.title() == null || d.title().isBlank() || d.title().length() > 200) throw bad("Give the document a title of up to 200 characters.");
        if (d.blocks() == null || d.blocks().isEmpty() || d.blocks().size() > 120) throw bad("A document has between 1 and 120 blocks.");
        Set<String> types = Set.of("parties", "kv", "table", "totals", "text", "heading", "stats", "stamp", "signature", "divider", "center", "spacer");
        int rows = 0;
        for (Doc.Block b : d.blocks()) {
            if (b == null || !types.contains(b.type())) throw bad("Unknown block " + (b == null ? "" : b.type()) + ".");
            if (b.text() != null && b.text().length() > 5000) throw bad("Text blocks hold up to 5,000 characters.");
            if ("table".equals(b.type())) {
                if (b.columns() == null || b.columns().isEmpty() || b.columns().size() > 16) throw bad("A table has between 1 and 16 columns.");
                rows += b.lines() == null ? 0 : b.lines().size();
                if (b.lines() != null) for (Doc.Line l : b.lines()) {
                    if (l.cells() == null || l.cells().size() > 16) throw bad("A table row has at most 16 cells.");
                    for (String c : l.cells()) if (c != null && c.length() > 500) throw bad("A table cell holds up to 500 characters.");
                }
            }
            if (b.rows() != null) rows += b.rows().size();
        }
        if (rows > 6000) throw bad("A document can have at most 6,000 rows.");
        return d;
    }

    private static BigDecimal min(BigDecimal v, double cap) {
        return v.doubleValue() > cap ? BigDecimal.valueOf(cap) : v;
    }

    private static String slug(String s) {
        String t = s.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
        return t.isEmpty() ? "document" : t.length() > 60 ? t.substring(0, 60) : t;
    }

    private static ApiException bad(String m) {
        return ApiException.rule("INVALID_DOCUMENT", m);
    }
}
