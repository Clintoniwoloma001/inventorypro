package com.inventrypro.documents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.inventrypro.files.DatabaseFileStorage;
import com.inventrypro.files.FileStorage;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/** Documents stay between the letterhead's header and footer without anyone measuring them. */
class LetterheadFitTest extends IntegrationTest {
    /** Tall header and footer on a transparent page whose hidden pixels are noise, as design tools export them. */
    private static byte[] tall(int w, int h) throws Exception {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) img.setRGB(x, y, (x / 8 + y / 8) % 3 == 0 ? 0x00808080 : 0);
        var g = img.createGraphics();
        g.setColor(new Color(0, 24, 59));
        g.fillRect(0, 0, w, h / 20);
        g.fillRect(w / 4, h / 10, w / 2, h / 10);
        g.fillRect(w / 4, h * 30 / 100, w / 2, h * 3 / 100);   // the header ends at 33%
        g.fillRect(w / 10, h * 81 / 100, w / 3, h / 10);       // the footer starts at 81%
        g.fillRect(0, h * 95 / 100, w, h);
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    private static final PrintSettings.Margins ORDINARY = PrintSettings.Margins.of(14, 14, 14, 14);

    private static PrintSettings.Paper paper(PaperSize s) {
        return new PrintSettings.Paper(s, "PORTRAIT", null, null, "MM");
    }

    @Test
    void marginsClearTheArtwork() throws Exception {
        PrintSettings.Margins m = DocumentService.fit(ORDINARY, paper(PaperSize.A4), tall(832, 1176));
        assertThat(m.top().doubleValue()).isCloseTo(0.33 * 297 + 4, within(2.0));
        assertThat(m.bottom().doubleValue()).isCloseTo(0.19 * 297 + 4, within(2.0));
        assertThat(m.left().doubleValue()).isEqualTo(14);
        // The same on other paper, and deeper margins set by hand are kept.
        assertThat(DocumentService.fit(ORDINARY, paper(PaperSize.A5), tall(832, 1176)).top().doubleValue()).isCloseTo(0.33 * 210 + 4, within(2.0));
        assertThat(DocumentService.fit(PrintSettings.Margins.of(120, 14, 14, 14), paper(PaperSize.A4), tall(832, 1176)).top().doubleValue()).isEqualTo(120);
        // A banner across the top is all header.
        BufferedImage banner = new BufferedImage(1200, 200, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(banner, "png", out);
        PrintSettings.Margins b = DocumentService.fit(ORDINARY, paper(PaperSize.A4), out.toByteArray());
        assertThat(b.top().doubleValue()).isCloseTo(39, within(0.5));
        assertThat(b.bottom().doubleValue()).isEqualTo(14);
        // Art all over the page leaves nothing to measure: the margins set by hand stand.
        BufferedImage full = new BufferedImage(800, 1130, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < 1130; y++) for (int x = 0; x < 800; x++) full.setRGB(x, y, (x / 20 + y / 20) % 2 == 0 ? 0xFFFFFF : 0);
        out.reset();
        ImageIO.write(full, "png", out);
        assertThat(DocumentService.fit(ORDINARY, paper(PaperSize.A4), out.toByteArray())).isEqualTo(ORDINARY);
    }

    @Test
    void savedLetterheadsPrintAndALostFileDoesNotStopDocuments() throws Exception {
        Business a = register("BUSINESS");
        var up = mvc.perform(MockMvcRequestBuilders.multipart("/api/document-settings/letterhead").file(new MockMultipartFile("file", "l.png", "image/png", tall(832, 1176)))
                .header("Authorization", "Bearer " + a.token()).header("X-Requested-With", "XMLHttpRequest")).andReturn();
        JsonNode file = json.readTree(up.getResponse().getContentAsString());
        ObjectNode s = (ObjectNode) get("/api/document-settings", a.token()).body().path("settings");
        s.put("letterheadFileId", file.path("fileId").asLong());
        assertStatus(put("/api/document-settings", a.token(), s), 200);
        for (String kind : new String[] {"INVOICE", "RECEIPT", "REPORT"}) {
            Res r = post("/api/documents/sample", a.token(), Map.of("kind", kind, "settings", s));
            assertThat(new PdfReader(r.raw().getResponse().getContentAsByteArray()).getNumberOfPages()).isPositive();
        }
        storage.delete(jdbc.queryForObject("SELECT storage_key FROM stored_files WHERE id = :id", Map.of("id", file.path("fileId").asLong()), String.class));
        assertThat(post("/api/documents/sample", a.token(), Map.of("kind", "INVOICE", "settings", s)).status()).isEqualTo(200);
        assertThat(get("/api/document-settings/letterhead/" + file.path("fileId").asLong(), a.token()).code()).isEqualTo("FILE_MISSING");
    }

    @org.springframework.beans.factory.annotation.Autowired
    private FileStorage storage;

    @Test
    void filesCanLiveInTheDatabase() throws Exception {
        Business a = register("BUSINESS");
        FileStorage db = new DatabaseFileStorage(jdbc);
        String key = "tenants/" + a.tenantId() + "/letterhead/x.png";
        byte[] bytes = tall(600, 848);
        db.put(key, bytes, "image/png");
        assertThat(ImageIO.read(new ByteArrayInputStream(db.get(key))).getWidth()).isEqualTo(600);
        db.delete(key);
        assertThatThrownBy(() -> db.get(key)).isInstanceOf(FileStorage.MissingFile.class);
        assertThatThrownBy(() -> db.put("../x", bytes, "image/png")).isInstanceOf(IllegalArgumentException.class);
    }
}
