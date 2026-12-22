package com.inventrypro.imports;

import com.inventrypro.common.ApiException;
import com.inventrypro.imports.ProductListReader.Grid;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.openpdf.text.Document;
import org.openpdf.text.Paragraph;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Lists as people really send them. */
class ProductListReaderTest {
    @Test
    void whatsappTextWithGreetingsSendersAndThousands() {
        Grid g = ProductListReader.text("""
                [22/12/2026, 9:14:05 AM] Ada Obi: Good morning, please add these
                [22/12/2026, 9:15 AM] Ada Obi: Rice 50kg, 10, 45,000, 52,000
                22/12/2026, 09:16 - Bayo Ade: Beans, 5 bags, ₦30,000, ₦35,500
                1. Garri, 20, 8k, 9k
                """);
        assertThat(g.columns()).containsExactly("name", "quantity", "costPrice", "sellingPrice");
        assertThat(g.rows()).containsExactly(List.of("Rice 50kg", "10", "45000", "52000"), List.of("Beans", "5 bags", "₦30000", "₦35500"), List.of("Garri", "20", "8k", "9k"));
    }

    @Test
    void commasWithoutSpacesAreSeparators() {
        assertThat(ProductListReader.text("Rice,10,500").rows()).containsExactly(List.of("Rice", "10", "500"));
    }

    @Test
    void csvWithHeadingsQuotesAndSemicolons() {
        Grid g = ProductListReader.file("Item,Qty,Selling Price (₦),Cost\n\"Cable, 2.5mm\",\"1,200\",350,300\n".getBytes(StandardCharsets.UTF_8));
        assertThat(g.columns()).containsExactly("name", "quantity", "sellingPrice", "costPrice");
        assertThat(g.rows()).containsExactly(List.of("Cable, 2.5mm", "1,200", "350", "300"));
        assertThat(ProductListReader.file("Name;Stock\nFan;4".getBytes(StandardCharsets.UTF_8)).rows()).containsExactly(List.of("Fan", "4"));
    }

    @Test
    void wordTablesAndPlainParagraphs() throws Exception {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            d.createParagraph().createRun().setText("Stock list");
            var t = d.createTable(2, 2);
            t.getRow(0).getCell(0).setText("Product");
            t.getRow(0).getCell(1).setText("Quantity");
            t.getRow(1).getCell(0).setText("Inverter 3kVA");
            t.getRow(1).getCell(1).setText("6");
            d.write(out);
            Grid g = ProductListReader.file(out.toByteArray());
            assertThat(g.columns()).containsExactly("name", "quantity");
            assertThat(g.rows()).containsExactly(List.of("Inverter 3kVA", "6"));
        }
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            d.createParagraph().createRun().setText("Socket, 12, 900");
            d.write(out);
            assertThat(ProductListReader.file(out.toByteArray()).rows()).containsExactly(List.of("Socket", "12", "900"));
        }
    }

    @Test
    void excelSheets() throws Exception {
        try (XSSFWorkbook b = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            var s = b.createSheet();
            s.createRow(0).createCell(0).setCellValue("Name");
            s.getRow(0).createCell(1).setCellValue("Price");
            s.createRow(1).createCell(0).setCellValue("Bulb");
            s.getRow(1).createCell(1).setCellValue(1500);
            b.write(out);
            assertThat(ProductListReader.file(out.toByteArray()).rows()).containsExactly(List.of("Bulb", "1500"));
        }
    }

    @Test
    void pdfTablesAndScans() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document d = new Document();
        PdfWriter.getInstance(d, out);
        d.open();
        PdfPTable t = new PdfPTable(4);
        for (String c : List.of("Product name", "Qty", "Cost price", "Selling price", "Solar panel 200W", "50", "60,000", "75,000",
                "Very long product name that wraps in its cell 5kVA", "", "1,000", "2,000")) t.addCell(c);
        d.add(t);
        d.close();
        Grid g = ProductListReader.file(out.toByteArray());
        assertThat(g.columns()).containsExactly("name", "quantity", "costPrice", "sellingPrice");
        assertThat(g.rows()).containsExactly(List.of("Solar panel 200W", "50", "60,000", "75,000"),
                List.of("Very long product name that wraps in its cell 5kVA", "", "1,000", "2,000"));

        ByteArrayOutputStream plain = new ByteArrayOutputStream();
        Document p = new Document();
        PdfWriter.getInstance(p, plain);
        p.open();
        p.add(new Paragraph("Rice 50kg, 10, 45,000, 52,000"));
        p.add(new Paragraph("Beans, 5, 30,000, 35,000"));
        p.close();
        assertThat(ProductListReader.file(plain.toByteArray()).rows()).containsExactly(List.of("Rice 50kg", "10", "45000", "52000"), List.of("Beans", "5", "30000", "35000"));

        ByteArrayOutputStream blank = new ByteArrayOutputStream();
        Document e = new Document();
        PdfWriter.getInstance(e, blank);
        e.open();
        e.add(new Paragraph(" "));
        e.close();
        assertThatThrownBy(() -> ProductListReader.file(blank.toByteArray())).isInstanceOf(ApiException.class).hasMessageContaining("scan");
    }

    @Test
    void otherFilesAndEmptyListsAreRefusedClearly() {
        assertThatThrownBy(() -> ProductListReader.file(new byte[] {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0})).hasMessageContaining(".docx");
        assertThatThrownBy(() -> ProductListReader.file(new byte[] {0x50, 0x4B, 3, 4, 9})).hasMessageContaining("could not be read");
        assertThatThrownBy(() -> ProductListReader.file(new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 0})).hasMessageContaining("could not be read");
        assertThatThrownBy(() -> ProductListReader.text("  \n ")).hasMessageContaining("No products");
    }

    @Test
    void figures() {
        assertThat(ProductListReader.number("₦45,000.50")).isEqualByComparingTo("45000.50");
        assertThat(ProductListReader.number("N 1,200")).isEqualByComparingTo("1200");
        assertThat(ProductListReader.number("45k")).isEqualByComparingTo("45000");
        assertThat(ProductListReader.number("50kg")).isEqualByComparingTo("50");
        assertThat(ProductListReader.number("10 bags")).isEqualByComparingTo("10");
        for (String s : List.of("", "Rice", "-5", "1/2", "Rice 50kg")) assertThat(ProductListReader.number(s)).as(s).isNull();
    }
}
