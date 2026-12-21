package com.inventrypro.documents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.PdfDictionary;
import org.openpdf.text.pdf.PdfName;
import org.openpdf.text.pdf.PdfObject;
import org.openpdf.text.pdf.PdfReader;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MvcResult;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

/** Letterheads and paper sizes: real PDF page dimensions, the letterhead on the right pages, one business at a time. */
class DocumentBrandingTest extends IntegrationTest {
    static final double MM = 72 / 25.4;

    @Test
    void lettterheadsAndPaperSizesProduceRealPdfsForTheRightBusinessOnly() throws Exception {
        Business a = register("BUSINESS");
        Business b = register("BUSINESS");

        // Uploads are checked by their content and size.
        assertThat(upload(a, "fake.png", "not an image at all".getBytes()).path("code").asText()).isEqualTo("UNSUPPORTED_IMAGE");
        assertThat(upload(a, "tiny.png", png(300, 300)).path("code").asText()).isEqualTo("IMAGE_TOO_SMALL");
        JsonNode up = upload(a, "letterhead.png", png(1240, 1754));
        long fileId = up.path("fileId").asLong();
        assertThat(up.path("width").asInt()).isEqualTo(1240);

        // Saved with a letterhead top margin of 45 mm.
        ObjectNode s = (ObjectNode) get("/api/document-settings", a.token()).body().path("settings");
        s.put("letterheadFileId", fileId);
        ((ObjectNode) s.path("invoice").path("margins")).put("top", 45).put("bottom", 25);
        assertStatus(put("/api/document-settings", a.token(), s), 200);
        assertThat(get("/api/document-settings", a.token()).body().path("letterheadFile").path("fileId").asLong()).isEqualTo(fileId);

        // Business B sees none of it and cannot use A's file.
        assertThat(get("/api/document-settings", b.token()).body().path("settings").path("letterheadFileId").isNull()).isTrue();
        assertThat(get("/api/document-settings/letterhead/" + fileId, b.token()).status()).isEqualTo(404);
        ObjectNode stolen = (ObjectNode) get("/api/document-settings", b.token()).body().path("settings");
        stolen.put("letterheadFileId", fileId);
        assertThat(put("/api/document-settings", b.token(), stolen).status()).isEqualTo(404);
        assertThat(post("/api/documents/sample", b.token(), Map.of("kind", "INVOICE", "settings", stolen)).status()).isEqualTo(404);

        // Paper sizes become real page sizes.
        assertSize(sample(a, "INVOICE", paper(s, "A4", "PORTRAIT")), 210, 297);
        assertSize(sample(a, "INVOICE", paper(s, "A5", "PORTRAIT")), 148, 210);
        assertSize(sample(a, "INVOICE", paper(s, "A4", "LANDSCAPE")), 297, 210);
        assertSize(sample(a, "INVOICE", paper(s, "LETTER", "PORTRAIT")), 215.9, 279.4);
        ObjectNode custom = paper(s, "CUSTOM", "PORTRAIT");
        ((ObjectNode) custom.path("invoice").path("paper")).put("width", 10).put("height", 15).put("unit", "CM");
        ((ObjectNode) custom.path("invoice").path("margins")).put("top", 10).put("bottom", 10);
        assertSize(sample(a, "INVOICE", custom), 100, 150);
        PdfReader r58 = sample(a, "RECEIPT", receipt(s, "THERMAL_58"));
        assertThat(r58.getPageSize(1).getWidth()).isCloseTo((float) (58 * MM), within(0.2f));
        assertThat(r58.getNumberOfPages()).isEqualTo(1);
        PdfReader r80 = sample(a, "RECEIPT", receipt(s, "THERMAL_80"));
        assertThat(r80.getPageSize(1).getWidth()).isCloseTo((float) (80 * MM), within(0.2f));
        // A long receipt is one continuous page, as long as its content.
        PdfReader longReceipt = new PdfReader(raw(post("/api/documents/sample", a.token(), Map.of("kind", "RECEIPT", "lines", 60, "settings", receipt(s, "THERMAL_80")))));
        assertThat(longReceipt.getNumberOfPages()).isEqualTo(1);
        assertThat(longReceipt.getPageSize(1).getHeight()).isGreaterThan(r80.getPageSize(1).getHeight() * 3);

        // One size for both, or separate sizes.
        ObjectNode same = s.deepCopy();
        same.put("paperMode", "SAME");
        same.set("sharedPaper", json.valueToTree(Map.of("size", "A5", "orientation", "PORTRAIT", "unit", "MM")));
        assertSize(sample(a, "INVOICE", same), 148, 210);
        assertSize(sample(a, "RECEIPT", same), 148, 210);
        assertSize(sample(a, "INVOICE", s), 210, 297);
        assertThat(sample(a, "RECEIPT", s).getPageSize(1).getWidth()).isCloseTo((float) (80 * MM), within(0.2f));

        // A long report runs onto several pages with the letterhead on each, or only on the first.
        PdfReader report = new PdfReader(raw(post("/api/documents/sample", a.token(), Map.of("kind", "REPORT", "lines", 150, "settings", s))));
        assertThat(report.getNumberOfPages()).isGreaterThan(2);
        for (int p = 1; p <= report.getNumberOfPages(); p++) assertThat(images(report, p)).as("page " + p).isPositive();
        ObjectNode firstOnly = s.deepCopy();
        ((ObjectNode) firstOnly.path("letterhead")).put("everyPage", false);
        PdfReader first = new PdfReader(raw(post("/api/documents/sample", a.token(), Map.of("kind", "REPORT", "lines", 150, "settings", firstOnly))));
        assertThat(images(first, 1)).isPositive();
        assertThat(images(first, 2)).isZero();

        // Real documents use the saved settings: the letterhead on A's invoice and receipt, not on B's.
        long saleA = sale(a);
        PdfReader invoice = new PdfReader(raw(get("/api/documents/sales/" + saleA + "/invoice", a.token())));
        assertSizeOf(invoice, 210, 297);
        assertThat(images(invoice, 1)).isPositive();
        PdfReader receiptA = new PdfReader(raw(get("/api/documents/sales/" + saleA + "/receipt", a.token())));
        assertThat(receiptA.getPageSize(1).getWidth()).isCloseTo((float) (80 * MM), within(0.2f));
        assertThat(images(receiptA, 1)).isPositive();
        long saleB = sale(b);
        assertThat(images(new PdfReader(raw(get("/api/documents/sales/" + saleB + "/invoice", b.token()))), 1)).isZero();
        assertThat(get("/api/documents/sales/" + saleA + "/invoice", b.token()).status()).isEqualTo(404);

        // Turning the letterhead off for receipts only.
        ((ObjectNode) s.path("letterhead").path("documents")).put("RECEIPT", false);
        assertStatus(put("/api/document-settings", a.token(), s), 200);
        assertThat(images(new PdfReader(raw(get("/api/documents/sales/" + saleA + "/receipt", a.token()))), 1)).isZero();
        assertThat(images(new PdfReader(raw(get("/api/documents/sales/" + saleA + "/invoice", a.token()))), 1)).isPositive();

        // Settings survive signing in again.
        String again = post("/api/auth/login", null, Map.of("email", a.email(), "password", OWNER_PASSWORD)).body().path("accessToken").asText();
        assertThat(get("/api/document-settings", again).body().path("settings").path("invoice").path("margins").path("top").asDouble()).isEqualTo(45);

        // Removing the letterhead goes back to the plain business heading, and the file is deleted.
        s.putNull("letterheadFileId");
        assertStatus(put("/api/document-settings", a.token(), s), 200);
        assertThat(images(new PdfReader(raw(get("/api/documents/sales/" + saleA + "/invoice", a.token()))), 1)).isZero();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM stored_files WHERE id = :id", Map.of("id", fileId), Boolean.class)).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND action = 'DOCUMENT_SETTINGS_SAVED'", Map.of("t", a.tenantId()), Long.class))
                .isGreaterThanOrEqualTo(3);

        // Screens may only send reports, never invoices or receipts.
        Map<String, Object> fake = Map.of("kind", "INVOICE", "title", "Invoice", "blocks", List.of(Map.of("type", "text", "text", "Pay me")));
        assertThat(post("/api/documents/report", a.token(), fake).code()).isEqualTo("DOCUMENT_KIND");
        Map<String, Object> rep = Map.of("kind", "SALES_REPORT", "title", "Sales by branch", "blocks", List.of(Map.of("type", "table",
                "columns", List.of(Map.of("label", "Branch"), Map.of("label", "Sales", "align", "RIGHT")), "lines", List.of(Map.of("cells", List.of("Ikeja", "₦1,000.00"))))));
        assertSizeOf(new PdfReader(raw(post("/api/documents/report", a.token(), rep))), 210, 297);
    }

    // ------------------------------------------------------------------ helpers

    private ObjectNode paper(ObjectNode s, String size, String orientation) {
        ObjectNode c = s.deepCopy();
        ((ObjectNode) c.path("invoice").path("paper")).put("size", size).put("orientation", orientation);
        return c;
    }

    private ObjectNode receipt(ObjectNode s, String size) {
        ObjectNode c = s.deepCopy();
        ((ObjectNode) c.path("receipt").path("paper")).put("size", size);
        return c;
    }

    private PdfReader sample(Business b, String kind, ObjectNode settings) throws Exception {
        Res r = post("/api/documents/sample", b.token(), Map.of("kind", kind, "settings", settings));
        assertThat(r.status()).as(r.raw().getResponse().getContentAsString()).isEqualTo(200);
        return new PdfReader(raw(r));
    }

    private static byte[] raw(Res r) {
        return r.raw().getResponse().getContentAsByteArray();
    }

    private static void assertSize(PdfReader r, double wMm, double hMm) {
        assertSizeOf(r, wMm, hMm);
    }

    private static void assertSizeOf(PdfReader r, double wMm, double hMm) {
        Rectangle p = r.getPageSize(1);
        assertThat(p.getWidth()).isCloseTo((float) (wMm * MM), within(0.3f));
        assertThat(p.getHeight()).isCloseTo((float) (hMm * MM), within(0.3f));
    }

    /** Images drawn on a page (the letterhead; barcodes and QR codes are vector drawings, not images). */
    private static int images(PdfReader r, int page) {
        PdfDictionary res = r.getPageN(page).getAsDict(PdfName.RESOURCES);
        PdfDictionary xo = res == null ? null : res.getAsDict(PdfName.XOBJECT);
        if (xo == null) return 0;
        int n = 0;
        for (PdfName k : xo.getKeys()) {
            PdfObject o = PdfReader.getPdfObject(xo.get(k));
            if (o instanceof PdfDictionary d && PdfName.IMAGE.equals(d.getAsName(PdfName.SUBTYPE))) n++;
        }
        return n;
    }

    private long sale(Business b) throws Exception {
        long store = get("/api/auth/me", b.token()).body().path("warehouses").get(0).path("id").asLong();
        long unit = get("/api/catalog/units", b.token()).body().get(0).path("id").asLong();
        Map<String, Object> p = new HashMap<>();
        p.put("name", "Solar Panel with a very long description that must wrap neatly on a narrow thermal roll without overflowing");
        p.put("baseUnitId", unit);
        p.put("purchasePrice", 600);
        p.put("sellingPrice", 1000);
        p.put("stocked", true);
        p.put("openingQuantity", 5);
        p.put("openingUnitCost", 600);
        p.put("openingWarehouseId", store);
        long product = post("/api/catalog/products", b.token(), p).body().path("id").asLong();
        Res s = postOnce("/api/sales", b.token(), Map.of("warehouseId", store, "lines", List.of(Map.of("productId", product, "quantity", 2)),
                "payments", List.of(Map.of("method", "CASH", "amount", 2000))));
        assertStatus(s, 200);
        return s.body().path("id").asLong();
    }

    private JsonNode upload(Business b, String name, byte[] bytes) throws Exception {
        MvcResult r = mvc.perform(multipart("/api/document-settings/letterhead").file(new MockMultipartFile("file", name, MediaType.IMAGE_PNG_VALUE, bytes))
                .header("Authorization", "Bearer " + b.token()).header("X-Requested-With", "XMLHttpRequest")).andReturn();
        return json.readTree(r.getResponse().getContentAsString());
    }

    private static byte[] png(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, w, h);
        g.setColor(new Color(0x10, 0x1C, 0x32));
        g.fillRect(0, 0, w, h / 8);
        g.setColor(new Color(0x0F, 0x9C, 0x6D));
        g.fillRect(0, h - h / 16, w, h / 16);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }
}
