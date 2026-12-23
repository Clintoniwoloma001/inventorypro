package com.inventrypro.branding;

import com.inventrypro.common.ApiException;
import com.inventrypro.documents.LetterheadImages;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;

/** Checks an uploaded logo by its content and saves it afresh as a PNG of a sensible size, so nothing but the picture is kept. */
final class BrandImages {
    static final int MAX_BYTES = 2 * 1024 * 1024;

    private BrandImages() {}

    record Prepared(byte[] bytes, int width, int height) {}

    static Prepared logo(byte[] bytes) {
        return prepare(bytes, 48, 800);
    }

    static Prepared favicon(byte[] bytes) {
        Prepared p = prepare(bytes, 32, 256);
        if (Math.abs(p.width() - p.height()) > Math.max(p.width(), p.height()) * 0.1) throw bad("IMAGE_NOT_SQUARE", "The browser icon must be square, for example 256 × 256 pixels.");
        return p;
    }

    private static Prepared prepare(byte[] bytes, int min, int max) {
        if (bytes.length > MAX_BYTES) throw bad("IMAGE_TOO_LARGE", "Use an image of up to 2 MB.");
        if (LetterheadImages.sniff(bytes) == null) throw bad("UNSUPPORTED_IMAGE", "Upload a PNG, JPG or WebP image.");
        BufferedImage img;
        try {
            var readers = ImageIO.getImageReaders(ImageIO.createImageInputStream(new ByteArrayInputStream(bytes)));
            if (!readers.hasNext()) throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG.");
            var reader = readers.next();
            reader.setInput(ImageIO.createImageInputStream(new ByteArrayInputStream(bytes)));
            // The size is read from the header first, so a small file that unpacks to a huge picture is never decoded.
            if ((long) reader.getWidth(0) * reader.getHeight(0) > 25_000_000L) throw bad("IMAGE_TOO_LARGE", "The image has too many pixels. Use at most 5,000 × 5,000.");
            img = reader.read(0);
            reader.dispose();
        } catch (IOException | IllegalArgumentException e) {
            throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG.");
        }
        if (img == null) throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG.");
        if (Math.max(img.getWidth(), img.getHeight()) < min) throw bad("IMAGE_TOO_SMALL", "The image is too small to show clearly. Use at least " + min + " pixels.");
        double scale = Math.min(1, (double) max / Math.max(img.getWidth(), img.getHeight()));
        int w = Math.max(1, (int) Math.round(img.getWidth() * scale)), h = Math.max(1, (int) Math.round(img.getHeight() * scale));
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        var g = out.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img, 0, 0, w, h, null);
        g.dispose();
        try {
            var b = new ByteArrayOutputStream();
            ImageIO.write(out, "png", b);
            return new Prepared(b.toByteArray(), w, h);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException bad(String code, String message) {
        return ApiException.rule(code, message);
    }
}
