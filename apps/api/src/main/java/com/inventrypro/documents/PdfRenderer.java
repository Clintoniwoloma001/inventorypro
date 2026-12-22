package com.inventrypro.documents;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import org.openpdf.text.Chunk;
import org.openpdf.text.Document;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.Image;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.Barcode128;
import org.openpdf.text.pdf.ColumnText;
import org.openpdf.text.pdf.PdfContentByte;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfPageEventHelper;
import org.openpdf.text.pdf.PdfTemplate;
import org.openpdf.text.pdf.PdfWriter;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;

/**
 * The one place documents become PDFs. Every page is the real paper size (A4 is 595 × 842 points; an 80 mm roll is
 * 227 points wide), the letterhead is drawn under the content on each page, and content stays inside the margins the
 * business set for its letterhead. Wide paper gets the full layout; narrow paper (thermal rolls, or anything under
 * 120 mm) gets a compact layout whose page is exactly as long as the content.
 */
public final class PdfRenderer {
    static final float MM = 72f / 25.4f;
    /** The longest page a PDF allows (200 inches); longer receipts continue on further pages. */
    static final float MAX_PAGE = 14_400f;

    static final Color NAVY = new Color(0x10, 0x1C, 0x32);
    static final Color GREEN = new Color(0x0F, 0x9C, 0x6D);
    static final Color SLATE = new Color(0x64, 0x74, 0x8B);
    static final Color LINE = new Color(0xE3, 0xE8, 0xEF);
    static final Color LIGHT = new Color(0xF4, 0xF7, 0xFA);
    static final Color RED = new Color(0xB4, 0x23, 0x23);

    private static final byte[] REGULAR = resource("/liberation/LiberationSans-Regular.ttf");
    private static final byte[] BOLD = resource("/liberation/LiberationSans-Bold.ttf");

    private PdfRenderer() {}

    /**
     * Everything the renderer needs. {@code showBusiness}: print the business name and address (off when the letterhead
     * already carries them). {@code bandFraction}: on narrow paper, how much of the top of the letterhead is its header.
     */
    public record Job(Doc doc, PrintSettings.Paper paper, PrintSettings.Margins margins, byte[] letterhead, boolean letterheadEveryPage,
                      double bandFraction, boolean showBusiness, Doc.Business business, int scale, boolean pageNumbers, String footerText,
                      boolean footerAtBottom, String itemColumn) {}

    public static byte[] render(Job job) {
        try {
            return job.paper().compact() ? new Compact(job).render() : new Full(job).render();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ------------------------------------------------------------------ shared

    static float pt(double mm) {
        return (float) (mm * MM);
    }

    private static byte[] resource(String path) {
        try (InputStream in = PdfRenderer.class.getResourceAsStream(path)) {
            if (in == null) throw new IllegalStateException("Missing font " + path);
            return in.readAllBytes();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Fonts are made per document: an embedded font records which characters each document used. */
    static final class Fonts {
        final BaseFont regular, bold;
        final float base;

        Fonts(float base) {
            try {
                regular = BaseFont.createFont("LiberationSans-Regular.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, false, REGULAR, null);
                bold = BaseFont.createFont("LiberationSans-Bold.ttf", BaseFont.IDENTITY_H, BaseFont.EMBEDDED, false, BOLD, null);
            } catch (Exception e) {
                throw new IllegalStateException("Could not load fonts", e);
            }
            this.base = base;
        }

        Font f(float rel, boolean b, Color c) {
            return new Font(b ? bold : regular, base * rel, Font.NORMAL, c);
        }

        Font text() {
            return f(1, false, NAVY);
        }

        Font strong() {
            return f(1, true, NAVY);
        }

        Font muted() {
            return f(0.88f, false, SLATE);
        }

        Font small() {
            return f(0.8f, false, SLATE);
        }
    }

    static PdfPCell cell(Phrase p, int align) {
        PdfPCell c = new PdfPCell(p);
        c.setBorder(Rectangle.NO_BORDER);
        c.setHorizontalAlignment(align);
        c.setPadding(0);
        c.setPaddingBottom(2);
        c.setUseAscender(true);
        return c;
    }

    static PdfPCell blank() {
        return cell(new Phrase(""), Element.ALIGN_LEFT);
    }

    static int align(String a) {
        return "RIGHT".equals(a) ? Element.ALIGN_RIGHT : "CENTER".equals(a) ? Element.ALIGN_CENTER : Element.ALIGN_LEFT;
    }

    static String at(List<String> row, int i) {
        return row != null && row.size() > i && row.get(i) != null ? row.get(i) : "";
    }

    static Image barcode(PdfContentByte cb, String code, float height, float moduleWidth) {
        Barcode128 bc = new Barcode128();
        bc.setCode(code);
        bc.setBarHeight(height);
        bc.setX(moduleWidth);
        bc.setFont(null);
        return bc.createImageWithBarcode(cb, Color.BLACK, Color.BLACK);
    }

    static Image qr(PdfContentByte cb, String text, float size) {
        try {
            BitMatrix m = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
                    Map.of(EncodeHintType.MARGIN, 0, EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.CHARACTER_SET, "UTF-8"));
            int n = m.getWidth();
            PdfTemplate t = cb.createTemplate(n, n);
            t.setColorFill(Color.BLACK);
            for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) if (m.get(x, y)) t.rectangle(x, n - 1 - y, 1, 1);
            t.fill();
            Image img = Image.getInstance(t);
            img.scaleAbsolute(size, size);
            return img;
        } catch (Exception e) {
            throw new IllegalStateException("Could not draw the QR code", e);
        }
    }

    // ------------------------------------------------------------------ full layout (A-sizes, Letter, custom wide paper)

    private static final class Full extends PdfPageEventHelper {
        final Job job;
        final Fonts fonts;
        final float w, h, ml, mr, mt, mb, reserve;
        final Image letterhead;
        PdfTemplate total;
        PdfWriter writer;

        Full(Job job) throws IOException {
            this.job = job;
            double[] size = job.paper().mm();
            this.w = pt(size[0]);
            this.h = pt(size[1]);
            this.ml = pt(job.margins().left().doubleValue());
            this.mr = pt(job.margins().right().doubleValue());
            this.mt = pt(job.margins().top().doubleValue());
            this.mb = pt(job.margins().bottom().doubleValue());
            this.fonts = new Fonts(9.2f * job.scale() / 100f);
            // Page numbers and the footer sit just above the bottom margin, never in the letterhead's footer.
            this.reserve = job.pageNumbers() || (job.footerAtBottom() && job.footerText() != null) ? fonts.base * 2.2f : 0;
            this.letterhead = job.letterhead() == null ? null : image(job.letterhead());
        }

        byte[] render() {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document d = new Document(new Rectangle(w, h), ml, mr, mt, mb + reserve);
            writer = PdfWriter.getInstance(d, out);
            writer.setPageEvent(this);
            d.addTitle(job.doc().title());
            d.addCreator("InventryPro");
            if (job.business() != null) d.addAuthor(job.business().name());
            d.open();
            PdfContentByte cb = writer.getDirectContent();
            for (Doc.Block b : job.doc().blocks()) add(d, b, cb);
            if (!job.footerAtBottom() && job.footerText() != null) {
                Paragraph p = new Paragraph(job.footerText(), fonts.small());
                p.setAlignment(Element.ALIGN_CENTER);
                p.setSpacingBefore(18);
                d.add(p);
            }
            d.close();
            return out.toByteArray();
        }

        @Override
        public void onOpenDocument(PdfWriter writer, Document document) {
            total = writer.getDirectContent().createTemplate(24, fonts.base);
        }

        @Override
        public void onEndPage(PdfWriter writer, Document document) {
            int page = writer.getPageNumber();
            if (letterhead != null && (job.letterheadEveryPage() || page == 1)) {
                // Fit the artwork to the page width, keeping its proportions; if it is taller than the page, fit the height.
                float iw = w, ih = w * letterhead.getPlainHeight() / letterhead.getPlainWidth();
                if (ih > h) {
                    ih = h;
                    iw = h * letterhead.getPlainWidth() / letterhead.getPlainHeight();
                }
                try {
                    writer.getDirectContentUnder().addImage(letterhead, iw, 0, 0, ih, (w - iw) / 2, h - ih);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }
            if (letterhead != null && !job.letterheadEveryPage() && page == 1) {
                // Later pages are plain paper: use ordinary margins there.
                document.setMargins(ml, mr, pt(15), pt(15) + reserve);
            }
            PdfContentByte cb = writer.getDirectContent();
            float bottom = (letterhead != null && !job.letterheadEveryPage() && page > 1 ? pt(15) : mb) + fonts.base * 0.6f;
            if (job.footerAtBottom() && job.footerText() != null) {
                ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(job.footerText(), fonts.small()), ml, bottom, 0);
            }
            if (job.pageNumbers()) {
                float x = w - mr;
                ColumnText.showTextAligned(cb, Element.ALIGN_RIGHT, new Phrase("Page " + page + " of", fonts.small()), x - 14, bottom, 0);
                cb.addTemplate(total, x - 12, bottom);
            }
        }

        @Override
        public void onCloseDocument(PdfWriter writer, Document document) {
            total.beginText();
            total.setFontAndSize(fonts.regular, fonts.base * 0.8f);
            total.setColorFill(SLATE);
            total.showText(String.valueOf(writer.getPageNumber() - 1));
            total.endText();
        }

        void add(Document d, Doc.Block b, PdfContentByte cb) {
            switch (b.type()) {
                case "header" -> d.add(header(b, cb));
                case "parties" -> d.add(parties(b));
                case "kv" -> d.add(kv(b.rows(), 60));
                case "table" -> d.add(table(b));
                case "totals" -> d.add(totals(b));
                case "text" -> text(d, b);
                case "heading" -> {
                    Paragraph p = new Paragraph(b.text(), fonts.f(1.3f, true, NAVY));
                    p.setSpacingBefore(12);
                    p.setSpacingAfter(4);
                    d.add(p);
                }
                case "stats" -> d.add(stats(b));
                case "stamp" -> d.add(stamp(b));
                case "barcode" -> {
                    Image img = barcode(cb, b.text(), 26, 0.9f);
                    img.setAlignment(Image.ALIGN_RIGHT);
                    d.add(img);
                }
                case "qr" -> {
                    Image img = qr(cb, b.text(), pt(24));
                    img.setAlignment(Image.ALIGN_RIGHT);
                    d.add(img);
                }
                case "signature" -> d.add(signature(b));
                case "divider" -> d.add(divider());
                case "center" -> {
                    Paragraph p = new Paragraph(b.text(), fonts.muted());
                    p.setAlignment(Element.ALIGN_CENTER);
                    p.setSpacingBefore(6);
                    d.add(p);
                }
                case "spacer" -> {
                    Paragraph p = new Paragraph(" ", fonts.text());
                    p.setSpacingAfter(6);
                    d.add(p);
                }
                default -> { }
            }
        }

        PdfPTable header(Doc.Block b, PdfContentByte cb) {
            PdfPTable t = new PdfPTable(new float[]{55, 45});
            t.setWidthPercentage(100);
            PdfPCell left = blank();
            if (job.showBusiness() && job.business() != null) {
                Phrase p = new Phrase();
                p.add(new Chunk(job.business().name() + "\n", fonts.f(1.6f, true, NAVY)));
                p.add(new Chunk(String.join("\n", job.business().lines()), fonts.muted()));
                left = cell(p, Element.ALIGN_LEFT);
            }
            t.addCell(left);
            PdfPTable right = new PdfPTable(1);
            right.setWidthPercentage(100);
            PdfPCell title = cell(new Phrase(b.label(), fonts.f(2.1f, true, GREEN)), Element.ALIGN_RIGHT);
            title.setPaddingBottom(fonts.base * 0.6f);
            right.addCell(title);
            if (b.rows() != null && !b.rows().isEmpty()) {
                PdfPTable meta = new PdfPTable(new float[]{45, 55});
                meta.setWidthPercentage(100);
                for (List<String> r : b.rows()) {
                    meta.addCell(cell(new Phrase(at(r, 0), fonts.muted()), Element.ALIGN_RIGHT));
                    PdfPCell v = cell(new Phrase(at(r, 1), fonts.strong()), Element.ALIGN_RIGHT);
                    meta.addCell(v);
                }
                PdfPCell mc = new PdfPCell(meta);
                mc.setBorder(Rectangle.NO_BORDER);
                right.addCell(mc);
            }
            if (b.text() != null && !b.text().isBlank()) {
                PdfPCell bc = new PdfPCell(barcode(cb, b.text(), 24, 0.85f), false);
                bc.setBorder(Rectangle.NO_BORDER);
                bc.setHorizontalAlignment(Element.ALIGN_RIGHT);
                bc.setPaddingTop(4);
                right.addCell(bc);
            }
            PdfPCell rc = new PdfPCell(right);
            rc.setBorder(Rectangle.NO_BORDER);
            t.addCell(rc);
            PdfPCell rule = blank();
            rule.setColspan(2);
            rule.setBorder(Rectangle.BOTTOM);
            rule.setBorderColor(job.letterhead() == null ? NAVY : LINE);
            rule.setBorderWidth(job.letterhead() == null ? 2.2f : 0.8f);
            rule.setPaddingBottom(4);
            t.addCell(rule);
            t.setSpacingAfter(12);
            return t;
        }

        PdfPTable parties(Doc.Block b) {
            List<Doc.Party> ps = b.parties();
            PdfPTable t = new PdfPTable(Math.max(1, ps.size()));
            t.setWidthPercentage(100);
            for (Doc.Party p : ps) {
                Phrase ph = new Phrase();
                ph.add(new Chunk((p.label() == null ? "" : p.label().toUpperCase()) + "\n", fonts.f(0.75f, true, SLATE)));
                ph.add(new Chunk((p.title() == null ? "" : p.title()) + "\n", fonts.strong()));
                if (p.lines() != null) ph.add(new Chunk(String.join("\n", p.lines()), fonts.muted()));
                PdfPCell c = cell(ph, Element.ALIGN_LEFT);
                c.setBackgroundColor(LIGHT);
                c.setPadding(8);
                c.setBorder(Rectangle.BOX);
                c.setBorderColor(Color.WHITE);
                c.setBorderWidth(3);
                t.addCell(c);
            }
            t.setSpacingAfter(10);
            return t;
        }

        PdfPTable kv(List<List<String>> rows, float labelWidth) {
            PdfPTable t = new PdfPTable(new float[]{labelWidth, 100 - labelWidth});
            t.setWidthPercentage(100);
            if (rows != null) for (List<String> r : rows) {
                t.addCell(cell(new Phrase(at(r, 0), fonts.muted()), Element.ALIGN_LEFT));
                t.addCell(cell(new Phrase(at(r, 1), fonts.text()), Element.ALIGN_LEFT));
            }
            t.setSpacingAfter(8);
            return t;
        }

        PdfPTable table(Doc.Block b) {
            List<Doc.Column> cols = b.columns();
            float[] widths = new float[cols.size()];
            float grow = switch (job.itemColumn() == null ? "STANDARD" : job.itemColumn()) { case "NARROW" -> 0.7f; case "WIDE" -> 1.5f; default -> 1f; };
            for (int i = 0; i < cols.size(); i++) {
                Doc.Column c = cols.get(i);
                widths[i] = (c.weight() == null ? 1 : c.weight()) * (Boolean.TRUE.equals(c.main()) ? grow : 1);
            }
            PdfPTable t = new PdfPTable(widths);
            t.setWidthPercentage(100);
            t.setHeaderRows(1);
            t.setSplitLate(false);
            for (Doc.Column c : cols) {
                PdfPCell hc = cell(new Phrase(c.label() == null ? "" : c.label(), fonts.f(0.85f, true, Color.WHITE)), align(c.align()));
                hc.setBackgroundColor(NAVY);
                hc.setPadding(5);
                t.addCell(hc);
            }
            if (b.lines() != null) for (Doc.Line l : b.lines()) {
                boolean strong = "BOLD".equals(l.style()) || "TOTAL".equals(l.style());
                for (int i = 0; i < cols.size(); i++) {
                    Font f = "MUTED".equals(l.style()) ? fonts.muted() : strong ? fonts.strong() : fonts.text();
                    PdfPCell c = cell(new Phrase(at(l.cells(), i), f), align(cols.get(i).align()));
                    c.setPadding(5);
                    c.setBorder(Rectangle.BOTTOM);
                    c.setBorderColor(LINE);
                    if ("TOTAL".equals(l.style())) {
                        c.setBorder(Rectangle.TOP | Rectangle.BOTTOM);
                        c.setBorderColorTop(NAVY);
                        c.setBorderWidthTop(1.2f);
                    }
                    t.addCell(c);
                }
            }
            t.setSpacingAfter(8);
            return t;
        }

        PdfPTable totals(Doc.Block b) {
            PdfPTable t = new PdfPTable(new float[]{58, 42});
            t.setWidthPercentage(48);
            t.setHorizontalAlignment(Element.ALIGN_RIGHT);
            for (List<String> r : b.rows()) {
                String style = at(r, 2);
                Font f = switch (style) {
                    case "grand" -> fonts.f(1.35f, true, NAVY);
                    case "due" -> fonts.f(1.05f, true, RED);
                    case "muted" -> fonts.muted();
                    case "bold" -> fonts.strong();
                    default -> fonts.text();
                };
                PdfPCell l = cell(new Phrase(at(r, 0), f), Element.ALIGN_LEFT);
                PdfPCell v = cell(new Phrase(at(r, 1), f), Element.ALIGN_RIGHT);
                for (PdfPCell c : new PdfPCell[]{l, v}) {
                    c.setPaddingTop(3);
                    c.setPaddingBottom(3);
                    if ("grand".equals(style)) {
                        c.setBorder(Rectangle.TOP);
                        c.setBorderColor(NAVY);
                        c.setBorderWidth(1.5f);
                        c.setPaddingTop(5);
                    }
                    if ("due".equals(style)) c.setBackgroundColor(new Color(0xFD, 0xEC, 0xEC));
                    t.addCell(c);
                }
            }
            t.setSpacingAfter(10);
            return t;
        }

        void text(Document d, Doc.Block b) {
            if (b.label() != null) {
                Paragraph l = new Paragraph(b.label().toUpperCase(), fonts.f(0.75f, true, SLATE));
                l.setSpacingBefore(8);
                d.add(l);
            }
            Paragraph p = new Paragraph(b.text() == null ? "" : b.text(), fonts.text());
            p.setSpacingAfter(4);
            d.add(p);
        }

        PdfPTable stats(Doc.Block b) {
            List<Doc.Stat> s = b.stats();
            int n = Math.max(1, Math.min(4, s.size()));
            PdfPTable t = new PdfPTable(n);
            t.setWidthPercentage(100);
            for (Doc.Stat st : s) {
                Phrase p = new Phrase();
                p.add(new Chunk((st.label() == null ? "" : st.label()) + "\n", fonts.muted()));
                p.add(new Chunk((st.value() == null ? "" : st.value()) + "\n", fonts.f(1.45f, true, NAVY)));
                if (st.hint() != null) p.add(new Chunk(st.hint(), fonts.small()));
                PdfPCell c = cell(p, Element.ALIGN_LEFT);
                c.setBackgroundColor(LIGHT);
                c.setPadding(7);
                c.setBorder(Rectangle.BOX);
                c.setBorderColor(Color.WHITE);
                c.setBorderWidth(3);
                t.addCell(c);
            }
            for (int i = s.size() % n == 0 ? n : s.size() % n; i < n; i++) t.addCell(blank());
            t.setSpacingAfter(10);
            return t;
        }

        PdfPTable stamp(Doc.Block b) {
            Color c = "green".equals(b.tone()) ? GREEN : RED;
            PdfPTable t = new PdfPTable(1);
            t.setTotalWidth(Math.max(80, fonts.bold.getWidthPoint(b.text(), fonts.base * 1.2f) + 20));
            t.setLockedWidth(true);
            t.setHorizontalAlignment(Element.ALIGN_LEFT);
            PdfPCell cell = cell(new Phrase(b.text(), fonts.f(1.2f, true, c)), Element.ALIGN_CENTER);
            cell.setBorder(Rectangle.BOX);
            cell.setBorderColor(c);
            cell.setBorderWidth(1.5f);
            cell.setPadding(4);
            t.addCell(cell);
            t.setSpacingAfter(8);
            return t;
        }

        PdfPTable signature(Doc.Block b) {
            int n = Math.max(1, b.rows().size());
            PdfPTable t = new PdfPTable(n * 2 - 1);
            t.setWidthPercentage(100);
            t.setSpacingBefore(34);
            t.setKeepTogether(true);
            for (int i = 0; i < b.rows().size(); i++) {
                if (i > 0) t.addCell(blank());
                PdfPCell c = cell(new Phrase(at(b.rows().get(i), 0), fonts.muted()), Element.ALIGN_LEFT);
                c.setBorder(Rectangle.TOP);
                c.setBorderColor(NAVY);
                c.setBorderWidth(0.8f);
                c.setPaddingTop(4);
                t.addCell(c);
            }
            return t;
        }

        PdfPTable divider() {
            PdfPTable t = new PdfPTable(1);
            t.setWidthPercentage(100);
            PdfPCell c = blank();
            c.setBorder(Rectangle.BOTTOM);
            c.setBorderColor(LINE);
            t.addCell(c);
            t.setSpacingAfter(6);
            return t;
        }
    }

    // ------------------------------------------------------------------ compact layout (thermal rolls, narrow paper)

    private static final class Compact {
        final Job job;
        final Fonts fonts;
        final float w, ml, mr, mt, mb, inner;
        final double heightMm;

        Compact(Job job) {
            this.job = job;
            double[] size = job.paper().mm();
            this.w = pt(size[0]);
            this.heightMm = size[1];
            this.ml = pt(job.margins().left().doubleValue());
            this.mr = pt(job.margins().right().doubleValue());
            this.mt = pt(job.margins().top().doubleValue());
            this.mb = pt(job.margins().bottom().doubleValue());
            this.inner = w - ml - mr;
            // Smaller type on 57/58 mm rolls so a line still holds a name and an amount.
            this.fonts = new Fonts((size[0] < 65 ? 7.2f : 8.4f) * job.scale() / 100f);
        }

        byte[] render() throws IOException {
            // The layout is built once against a scratch writer to measure it, then the page is cut to fit.
            ByteArrayOutputStream scratch = new ByteArrayOutputStream();
            Document probe = new Document(new Rectangle(w, MAX_PAGE));
            PdfWriter pw = PdfWriter.getInstance(probe, scratch);
            probe.open();
            PdfPTable measured = body(pw.getDirectContent());
            float height = measured.getTotalHeight();
            probe.add(new Paragraph(" "));
            probe.close();

            float pageH = heightMm > 0 ? pt(heightMm) : Math.min(MAX_PAGE, Math.max(pt(50), mt + height + mb + 2));
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            Document d = new Document(new Rectangle(w, pageH), ml, mr, mt, mb);
            PdfWriter writer = PdfWriter.getInstance(d, out);
            d.addTitle(job.doc().title());
            d.addCreator("InventryPro");
            if (job.business() != null) d.addAuthor(job.business().name());
            d.open();
            d.add(body(writer.getDirectContent()));
            d.close();
            return out.toByteArray();
        }

        PdfPTable body(PdfContentByte cb) throws IOException {
            PdfPTable t = new PdfPTable(1);
            t.setTotalWidth(inner);
            t.setLockedWidth(true);
            t.setSplitLate(false);
            t.setSplitRows(true);
            if (job.letterhead() != null) {
                byte[] band = band(job.letterhead(), job.bandFraction());
                Image img = image(band);
                img.scaleAbsolute(inner, inner * img.getPlainHeight() / img.getPlainWidth());
                PdfPCell c = new PdfPCell(img, false);
                c.setBorder(Rectangle.NO_BORDER);
                c.setPaddingBottom(4);
                t.addCell(c);
            }
            for (Doc.Block b : job.doc().blocks()) add(t, b, cb);
            if (job.footerText() != null) row(t, new Phrase(job.footerText(), fonts.small()), Element.ALIGN_CENTER, 4);
            return t;
        }

        void row(PdfPTable t, Phrase p, int align, float padTop) {
            PdfPCell c = cell(p, align);
            c.setPaddingTop(padTop);
            t.addCell(c);
        }

        void nested(PdfPTable outer, PdfPTable inner) {
            PdfPCell c = new PdfPCell(inner);
            c.setBorder(Rectangle.NO_BORDER);
            c.setPadding(0);
            outer.addCell(c);
        }

        void rule(PdfPTable t) {
            PdfPCell c = blank();
            c.setBorder(Rectangle.BOTTOM);
            c.setBorderColor(Color.BLACK);
            c.setBorderWidth(0.6f);
            c.setPaddingBottom(3);
            t.addCell(c);
            PdfPCell gap = blank();
            gap.setFixedHeight(3);
            t.addCell(gap);
        }

        PdfPTable pairs(List<List<String>> rows, Font left, Font right) {
            PdfPTable t = new PdfPTable(new float[]{48, 52});
            t.setWidthPercentage(100);
            for (List<String> r : rows) {
                String style = at(r, 2);
                Font l = "grand".equals(style) ? fonts.f(1.25f, true, Color.BLACK) : "bold".equals(style) || "due".equals(style) ? fonts.f(1, true, Color.BLACK) : left;
                Font v = "grand".equals(style) ? fonts.f(1.25f, true, Color.BLACK) : "bold".equals(style) || "due".equals(style) ? fonts.f(1, true, Color.BLACK) : right;
                t.addCell(cell(new Phrase(at(r, 0), l), Element.ALIGN_LEFT));
                t.addCell(cell(new Phrase(at(r, 1), v), Element.ALIGN_RIGHT));
            }
            return t;
        }

        void add(PdfPTable t, Doc.Block b, PdfContentByte cb) {
            Font text = fonts.f(1, false, Color.BLACK), bold = fonts.f(1, true, Color.BLACK), small = fonts.f(0.9f, false, Color.BLACK);
            switch (b.type()) {
                case "header" -> {
                    if (job.showBusiness() && job.business() != null) {
                        row(t, new Phrase(job.business().name(), fonts.f(1.35f, true, Color.BLACK)), Element.ALIGN_CENTER, 0);
                        if (!job.business().lines().isEmpty()) row(t, new Phrase(String.join("\n", job.business().lines()), small), Element.ALIGN_CENTER, 0);
                    }
                    rule(t);
                    row(t, new Phrase(b.label(), bold), Element.ALIGN_CENTER, 0);
                    if (b.rows() != null && !b.rows().isEmpty()) nested(t, pairs(b.rows(), small, small));
                    rule(t);
                }
                case "kv" -> {
                    nested(t, pairs(b.rows(), small, small));
                    rule(t);
                }
                case "parties" -> {
                    for (Doc.Party p : b.parties()) {
                        Phrase ph = new Phrase();
                        ph.add(new Chunk((p.label() == null ? "" : p.label()) + ": ", bold));
                        ph.add(new Chunk(p.title() == null ? "" : p.title(), text));
                        if (p.lines() != null && !p.lines().isEmpty()) ph.add(new Chunk("\n" + String.join("\n", p.lines()), small));
                        row(t, ph, Element.ALIGN_LEFT, 1);
                    }
                    rule(t);
                }
                case "table" -> {
                    // Each line: the item in full (wrapping), then its details on the left and the amount on the right.
                    List<Doc.Column> cols = b.columns();
                    int last = cols.size() - 1;
                    if (b.lines() != null) for (Doc.Line l : b.lines()) {
                        boolean strong = "BOLD".equals(l.style()) || "TOTAL".equals(l.style());
                        if (cols.size() <= 2) {
                            nested(t, pairs(List.of(List.of(at(l.cells(), 0), at(l.cells(), last), strong ? "bold" : "")), text, text));
                            continue;
                        }
                        int main = 0;
                        for (int i = 0; i < cols.size(); i++) if (Boolean.TRUE.equals(cols.get(i).main())) main = i;
                        row(t, new Phrase(at(l.cells(), main), strong ? bold : text), Element.ALIGN_LEFT, 1);
                        StringBuilder detail = new StringBuilder();
                        for (int i = 0; i < last; i++) {
                            if (i == main || at(l.cells(), i).isBlank() || "—".equals(at(l.cells(), i))) continue;
                            if (i < main) continue;
                            if (!detail.isEmpty()) detail.append("  ");
                            detail.append(at(l.cells(), i));
                        }
                        PdfPTable two = new PdfPTable(new float[]{62, 38});
                        two.setWidthPercentage(100);
                        PdfPCell dc = cell(new Phrase(detail.toString(), small), Element.ALIGN_LEFT);
                        dc.setPaddingLeft(6);
                        two.addCell(dc);
                        two.addCell(cell(new Phrase(at(l.cells(), last), strong ? bold : text), Element.ALIGN_RIGHT));
                        nested(t, two);
                    }
                    rule(t);
                }
                case "totals" -> {
                    nested(t, pairs(b.rows(), text, text));
                    rule(t);
                }
                case "text" -> {
                    Phrase ph = new Phrase();
                    if (b.label() != null) ph.add(new Chunk(b.label() + "\n", bold));
                    ph.add(new Chunk(b.text() == null ? "" : b.text(), small));
                    row(t, ph, Element.ALIGN_LEFT, 2);
                }
                case "heading" -> row(t, new Phrase(b.text(), bold), Element.ALIGN_LEFT, 4);
                case "stats" -> {
                    nested(t, pairs(b.stats().stream().map(s -> List.of(s.label(), s.value())).toList(), small, bold));
                    rule(t);
                }
                case "stamp" -> {
                    PdfPCell c = cell(new Phrase(b.text(), fonts.f(1.3f, true, Color.BLACK)), Element.ALIGN_CENTER);
                    c.setBorder(Rectangle.BOX);
                    c.setBorderWidth(1.5f);
                    c.setPadding(3);
                    t.addCell(c);
                }
                case "barcode" -> {
                    Image img = barcode(cb, b.text(), 30, Math.max(0.6f, Math.min(1.0f, inner * 0.85f / (11f * b.text().length() + 35f))));
                    PdfPCell c = new PdfPCell(img, false);
                    c.setBorder(Rectangle.NO_BORDER);
                    c.setHorizontalAlignment(Element.ALIGN_CENTER);
                    c.setPaddingTop(4);
                    t.addCell(c);
                    row(t, new Phrase(b.text(), small), Element.ALIGN_CENTER, 1);
                }
                case "qr" -> {
                    PdfPCell c = new PdfPCell(qr(cb, b.text(), Math.min(inner * 0.5f, pt(26))), false);
                    c.setBorder(Rectangle.NO_BORDER);
                    c.setHorizontalAlignment(Element.ALIGN_CENTER);
                    c.setPaddingTop(4);
                    t.addCell(c);
                }
                case "signature" -> {
                    for (List<String> r : b.rows()) {
                        PdfPCell c = cell(new Phrase(at(r, 0), small), Element.ALIGN_LEFT);
                        c.setBorder(Rectangle.TOP);
                        c.setPaddingTop(2);
                        PdfPCell gap = blank();
                        gap.setFixedHeight(22);
                        t.addCell(gap);
                        t.addCell(c);
                    }
                }
                case "divider" -> rule(t);
                case "center" -> row(t, new Phrase(b.text(), small), Element.ALIGN_CENTER, 3);
                case "spacer" -> {
                    PdfPCell gap = blank();
                    gap.setFixedHeight(6);
                    t.addCell(gap);
                }
                default -> { }
            }
        }
    }

    /**
     * Images are prepared once and reused (the same letterhead goes on every document): turning a large PNG into PDF
     * image data is the slowest step of a document. Keyed by content, so a replaced letterhead is never reused.
     */
    private static final Map<String, Image> IMAGES = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Image> e) {
            return size() > 24;
        }
    });

    static Image image(byte[] bytes) throws IOException {
        String key = sha(bytes);
        Image cached = IMAGES.get(key);
        if (cached != null) return Image.getInstance(cached);
        try {
            Image img = Image.getInstance(bytes);
            IMAGES.put(key, img);
            return Image.getInstance(img);
        } catch (org.openpdf.text.BadElementException e) {
            throw new IOException(e);
        }
    }

    private static final Map<String, byte[]> BANDS = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, byte[]> e) {
            return size() > 24;
        }
    });

    static byte[] band(byte[] letterhead, double fraction) {
        return BANDS.computeIfAbsent(sha(letterhead) + ":" + Math.round(fraction * 1000), k -> LetterheadImages.topBand(letterhead, fraction));
    }

    private static final Map<String, java.util.Optional<LetterheadImages.Clear>> CLEAR = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, java.util.Optional<LetterheadImages.Clear>> e) {
            return size() > 200;
        }
    });

    /** Where this letterhead leaves room to write; null when that cannot be told. */
    static LetterheadImages.Clear clearSpace(byte[] letterhead) {
        return CLEAR.computeIfAbsent(sha(letterhead), k -> java.util.Optional.ofNullable(LetterheadImages.clearSpace(letterhead))).orElse(null);
    }

    private static String sha(byte[] b) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(b));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
