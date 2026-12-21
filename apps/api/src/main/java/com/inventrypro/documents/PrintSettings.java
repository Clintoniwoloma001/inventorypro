package com.inventrypro.documents;

import com.inventrypro.common.ApiException;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A business's document branding and print settings. Stored per business in {@code document_settings}; a business that
 * never saved any gets {@link #defaults()}: no letterhead, A4 invoices and reports, 80 mm receipts.
 */
public record PrintSettings(
        Long letterheadFileId,
        Letterhead letterhead,
        String paperMode,
        Paper sharedPaper,
        Invoice invoice,
        Receipt receipt,
        Documents documents,
        String invoiceTerms,
        String receiptFooter) {

    /** Document types a letterhead can be applied to. */
    public static final List<String> DOCUMENT_TYPES = List.of("INVOICE", "RECEIPT", "SALES_REPORT", "PURCHASE_ORDER", "QUOTATION", "STATEMENT",
            "FINANCIAL_REPORT", "OTHER");

    public record Paper(PaperSize size, String orientation, BigDecimal width, BigDecimal height, String unit) {
        /** Page width and height in mm after orientation; height 0 means a continuous roll. */
        public double[] mm() {
            double w, h;
            if (size == PaperSize.CUSTOM) {
                double f = switch (unit == null ? "MM" : unit) { case "CM" -> 10; case "IN" -> 25.4; default -> 1; };
                w = width.doubleValue() * f;
                h = height == null ? 0 : height.doubleValue() * f;
            } else {
                w = size.widthMm;
                h = size.heightMm;
            }
            if (h > 0 && "LANDSCAPE".equals(orientation) != w > h) return new double[]{h, w};
            return new double[]{w, h};
        }

        public boolean compact() {
            return mm()[0] < 120;
        }

        public String describe() {
            if (size == PaperSize.CUSTOM) {
                double[] d = mm();
                return "Custom " + trim(d[0]) + " × " + (d[1] > 0 ? trim(d[1]) + " mm" : "continuous");
            }
            return size.label + (size.thermal() ? "" : " " + ("LANDSCAPE".equals(orientation) ? "landscape" : "portrait"));
        }
    }

    public record Margins(BigDecimal top, BigDecimal right, BigDecimal bottom, BigDecimal left) {
        static Margins of(double top, double right, double bottom, double left) {
            return new Margins(BigDecimal.valueOf(top), BigDecimal.valueOf(right), BigDecimal.valueOf(bottom), BigDecimal.valueOf(left));
        }
    }

    /** Whether the letterhead is used, on which documents, on every page or the first only, and whether business details still print. */
    public record Letterhead(boolean enabled, Map<String, Boolean> documents, boolean everyPage, boolean showBusinessDetails) {}

    public record Invoice(Paper paper, Margins margins, Integer scale, String itemColumn, String footer, boolean pageNumbers,
                          boolean showTerms, boolean showBankDetails, boolean signature, String signatureLabel) {}

    public record Receipt(Paper paper, Margins margins, String layout, boolean showBusinessHeader, boolean showCustomer, boolean showItemDetails,
                          boolean showPaymentMethods, boolean showReference, boolean showTaxBreakdown, boolean showCashier, boolean showQr,
                          boolean showBarcode) {}

    public record Documents(Paper paper, Margins margins, boolean pageNumbers, boolean showGeneratedBy) {}

    public static PrintSettings defaults() {
        Map<String, Boolean> all = new LinkedHashMap<>();
        DOCUMENT_TYPES.forEach(t -> all.put(t, true));
        Paper a4 = new Paper(PaperSize.A4, "PORTRAIT", null, null, "MM");
        return new PrintSettings(null, new Letterhead(true, all, true, false), "SEPARATE", a4,
                new Invoice(a4, Margins.of(14, 14, 14, 14), 100, "STANDARD", "BOTTOM", true, true, true, false, "Authorised signature"),
                new Receipt(new Paper(PaperSize.THERMAL_80, "PORTRAIT", null, null, "MM"), Margins.of(3, 3, 6, 3), "DETAILED", true, true, false,
                        true, true, true, true, false, true),
                new Documents(a4, Margins.of(14, 14, 14, 14), true, true), null, null);
    }

    /** The paper invoices and receipts actually use, honouring "same size for both". */
    public Paper invoicePaper() {
        return "SAME".equals(paperMode) ? sharedPaper : invoice.paper();
    }

    public Paper receiptPaper() {
        return "SAME".equals(paperMode) ? sharedPaper : receipt.paper();
    }

    public boolean letterheadOn(String documentType) {
        return letterheadFileId != null && letterhead.enabled() && Boolean.TRUE.equals(letterhead.documents().getOrDefault(documentType, Boolean.TRUE));
    }

    /** Fills gaps from the defaults and refuses values that would not print. */
    public PrintSettings validated() {
        PrintSettings d = defaults();
        String mode = paperMode == null ? d.paperMode : paperMode;
        if (!List.of("SAME", "SEPARATE").contains(mode)) throw bad("paperMode", "Choose one size for both, or separate sizes.");
        Letterhead l = letterhead == null ? d.letterhead : letterhead;
        Map<String, Boolean> docs = new LinkedHashMap<>(d.letterhead.documents());
        if (l.documents() != null) l.documents().forEach((k, v) -> {
            if (!DOCUMENT_TYPES.contains(k)) throw bad("letterhead", "Unknown document type " + k + ".");
            docs.put(k, Boolean.TRUE.equals(v));
        });
        l = new Letterhead(l.enabled(), docs, l.everyPage(), l.showBusinessDetails());
        Invoice i = invoice == null ? d.invoice : invoice;
        Receipt r = receipt == null ? d.receipt : receipt;
        Documents o = documents == null ? d.documents : documents;
        Paper shared = paper(sharedPaper == null ? d.sharedPaper : sharedPaper, "sharedPaper");
        Paper ip = paper(i.paper() == null ? d.invoice.paper() : i.paper(), "invoice.paper");
        Paper rp = paper(r.paper() == null ? d.receipt.paper() : r.paper(), "receipt.paper");
        Paper op = paper(o.paper() == null ? d.documents.paper() : o.paper(), "documents.paper");
        int scale = i.scale() == null ? 100 : i.scale();
        if (scale < 70 || scale > 130) throw bad("invoice.scale", "Content size must be between 70% and 130%.");
        if (!List.of("NARROW", "STANDARD", "WIDE").contains(i.itemColumn() == null ? "STANDARD" : i.itemColumn())) throw bad("invoice.itemColumn", "Choose narrow, standard or wide.");
        if (!List.of("BOTTOM", "AFTER_CONTENT").contains(i.footer() == null ? "BOTTOM" : i.footer())) throw bad("invoice.footer", "Choose where the footer goes.");
        if (!List.of("COMPACT", "DETAILED").contains(r.layout() == null ? "DETAILED" : r.layout())) throw bad("receipt.layout", "Choose compact or detailed.");
        Invoice iv = new Invoice(ip, margins(i.margins() == null ? d.invoice.margins() : i.margins(), ip, "invoice.margins"), scale,
                i.itemColumn() == null ? "STANDARD" : i.itemColumn(), i.footer() == null ? "BOTTOM" : i.footer(), i.pageNumbers(), i.showTerms(),
                i.showBankDetails(), i.signature(), i.signatureLabel() == null || i.signatureLabel().isBlank() ? "Authorised signature" : clip(i.signatureLabel(), 60));
        Receipt rv = new Receipt(rp, margins(r.margins() == null ? d.receipt.margins() : r.margins(), rp, "receipt.margins"), r.layout() == null ? "DETAILED" : r.layout(),
                r.showBusinessHeader(), r.showCustomer(), r.showItemDetails(), r.showPaymentMethods(), r.showReference(), r.showTaxBreakdown(),
                r.showCashier(), r.showQr(), r.showBarcode());
        Documents ov = new Documents(op, margins(o.margins() == null ? d.documents.margins() : o.margins(), op, "documents.margins"), o.pageNumbers(), o.showGeneratedBy());
        if ("SAME".equals(mode)) margins(rv.margins(), shared, "receipt.margins");
        return new PrintSettings(letterheadFileId, l, mode, shared, iv, rv, ov, clip(invoiceTerms, 1000), clip(receiptFooter, 300));
    }

    private static Paper paper(Paper p, String field) {
        if (p.size() == null) throw bad(field, "Choose a paper size.");
        String orientation = "LANDSCAPE".equals(p.orientation()) ? "LANDSCAPE" : "PORTRAIT";
        if (p.size() == PaperSize.CUSTOM) {
            String unit = p.unit() == null ? "MM" : p.unit();
            if (!List.of("MM", "CM", "IN").contains(unit)) throw bad(field, "Use millimetres, centimetres or inches.");
            if (p.width() == null) throw bad(field, "Enter the width of the custom paper.");
            Paper c = new Paper(PaperSize.CUSTOM, orientation, p.width(), p.height(), unit);
            double[] mm = c.mm();
            if (mm[0] < 40 || mm[0] > 1200) throw bad(field, "The width must be between 40 mm and 1,200 mm.");
            if (mm[1] != 0 && (mm[1] < 40 || mm[1] > 5000)) throw bad(field, "The height must be between 40 mm and 5,000 mm, or empty for a continuous roll.");
            return c;
        }
        return new Paper(p.size(), p.size().thermal() ? "PORTRAIT" : orientation, null, null, "MM");
    }

    private static Margins margins(Margins m, Paper p, String field) {
        double[] mm = p.mm();
        double t = val(m.top()), r = val(m.right()), b = val(m.bottom()), l = val(m.left());
        for (double v : new double[]{t, r, b, l}) if (v < 0 || v > 200) throw bad(field, "Margins must be between 0 and 200 mm.");
        if (mm[0] - l - r < 30) throw bad(field, "The left and right margins leave less than 30 mm to write in on " + p.describe() + ".");
        if (mm[1] > 0 && mm[1] - t - b < 40) throw bad(field, "The top and bottom margins leave less than 40 mm to write in on " + p.describe() + ".");
        return Margins.of(t, r, b, l);
    }

    private static double val(BigDecimal v) {
        return v == null ? 0 : v.doubleValue();
    }

    private static String clip(String s, int max) {
        if (s == null || s.isBlank()) return null;
        String t = s.trim();
        return t.length() > max ? t.substring(0, max) : t;
    }

    private static String trim(double v) {
        return BigDecimal.valueOf(v).stripTrailingZeros().toPlainString();
    }

    private static ApiException bad(String field, String message) {
        return ApiException.rule("INVALID_PRINT_SETTING", message, Map.of("field", field));
    }
}
