package com.inventrypro.documents;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import static org.assertj.core.api.Assertions.assertThat;

class LetterheadBandTest {
    private static int cut(double fraction, int[]... inked) throws Exception {
        BufferedImage page = new BufferedImage(1000, 1400, BufferedImage.TYPE_INT_RGB);
        var g = page.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 1000, 1400);
        g.setColor(Color.BLACK);
        for (int[] r : inked) g.fillRect(200, r[0], 300, r[1] - r[0]);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(page, "png", out);
        return ImageIO.read(new ByteArrayInputStream(LetterheadImages.topBand(out.toByteArray(), fraction))).getHeight();
    }

    @Test
    void neverCutsThroughThePrintedHeader() throws Exception {
        assertThat(cut(0.08, new int[] {60, 140}, new int[] {150, 180})).isBetween(181, 230);   // the name, then the address close below
        assertThat(cut(0.2, new int[] {60, 140})).isEqualTo(280);                                // already clear: cut where asked
        assertThat(cut(0.08, new int[] {60, 1400})).isEqualTo(112);                              // no gap anywhere: cut where asked
    }
}
