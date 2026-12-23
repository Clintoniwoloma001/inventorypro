package com.inventrypro.documents;

import com.inventrypro.common.ApiException;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Map;

/**
 * Checks uploaded letterheads by their content (not their name or the browser's claim), and prepares them for printing:
 * PNG and JPEG are kept exactly as uploaded; WebP, which PDFs cannot carry, becomes a lossless PNG.
 */
public final class LetterheadImages {
    public static final int MIN_WIDTH = 600;
    public static final int MIN_HEIGHT = 120;
    public static final long MAX_PIXELS = 40_000_000L;
    public static final int MAX_SIDE = 12_000;

    private LetterheadImages() {}

    public record Prepared(byte[] bytes, String contentType, String extension, int width, int height) {}

    public static Prepared prepare(byte[] bytes) {
        String format = sniff(bytes);
        if (format == null) throw bad("UNSUPPORTED_IMAGE", "Upload the letterhead as a PNG, JPG or WebP image.");
        int[] size = dimensions(bytes);
        int w = size[0], h = size[1];
        if (w < MIN_WIDTH || h < MIN_HEIGHT) {
            throw bad("IMAGE_TOO_SMALL", "The image is " + w + " × " + h + " pixels. Use at least " + MIN_WIDTH + " pixels wide so it prints sharply (1,240 × 1,754 for A4 at 150 dpi).");
        }
        if (w > MAX_SIDE || h > MAX_SIDE || (long) w * h > MAX_PIXELS) {
            throw bad("IMAGE_TOO_LARGE", "The image is " + w + " × " + h + " pixels, more than needed. Use at most 40 megapixels (for example 4,960 × 7,016 for A4 at 600 dpi).");
        }
        // Decode it in full: a file that only looks like an image is refused here.
        BufferedImage img = decode(bytes);
        if (img == null) throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG or JPG.");
        return switch (format) {
            case "png" -> new Prepared(bytes, "image/png", "png", w, h);
            case "jpeg" -> new Prepared(bytes, "image/jpeg", "jpg", w, h);
            default -> new Prepared(png(img), "image/png", "png", w, h);
        };
    }

    /** A customer's picture of a payment: small ones are fine, and it is saved afresh so nothing but the picture is kept. */
    public static Prepared screenshot(byte[] bytes) {
        if (sniff(bytes) == null) throw bad("UNSUPPORTED_IMAGE", "Upload a screenshot or photo as a PNG, JPG or WebP image.");
        int[] size = dimensions(bytes);
        if (size[0] < 150 || size[1] < 150) throw bad("IMAGE_TOO_SMALL", "That picture is too small to read. Upload the full screenshot.");
        if ((long) size[0] * size[1] > MAX_PIXELS) throw bad("IMAGE_TOO_LARGE", "That picture is too large. Upload a screenshot instead.");
        BufferedImage img = decode(bytes);
        if (img == null) throw bad("UNREADABLE_IMAGE", "That picture could not be read. Take the screenshot again.");
        // Scaled down and saved as JPEG: a phone photo would otherwise be many megabytes.
        double scale = Math.min(1, 2000.0 / Math.max(img.getWidth(), img.getHeight()));
        int w = (int) Math.round(img.getWidth() * scale), h = (int) Math.round(img.getHeight() * scale);
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img, 0, 0, w, h, java.awt.Color.WHITE, null);
        g.dispose();
        try {
            var bytesOut = new java.io.ByteArrayOutputStream();
            ImageIO.write(out, "jpg", bytesOut);
            return new Prepared(bytesOut.toByteArray(), "image/jpeg", "jpg", w, h);
        } catch (java.io.IOException e) {
            throw bad("UNREADABLE_IMAGE", "That picture could not be read. Take the screenshot again.");
        }
    }

    /** The top part of a letterhead (its printed header) for narrow documents such as receipts. */
    public static byte[] topBand(byte[] bytes, double fraction) {
        BufferedImage img = onWhite(decode(bytes));
        if (img == null) return bytes;
        // A wide, short image is already just a header (a banner or logo strip): use all of it.
        if ((double) img.getHeight() / img.getWidth() < 0.4) return bytes;
        int h = Math.max(1, Math.min(img.getHeight(), (int) Math.round(img.getHeight() * fraction)));
        h = clearOf(img, h);
        BufferedImage band = new BufferedImage(img.getWidth(), h, BufferedImage.TYPE_INT_RGB);
        var g = band.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, band.getWidth(), h);
        g.drawImage(img.getSubimage(0, 0, img.getWidth(), h), 0, 0, null);
        g.dispose();
        return png(band);
    }

    /** Moves a cut that would run through the printed header down to the first clear gap below it. */
    private static int clearOf(BufferedImage img, int from) {
        int gap = Math.max(4, img.getHeight() / 33), limit = (int) (img.getHeight() * 0.45), blank = 0;
        for (int y = Math.max(0, from - gap); y < limit; y++) {
            blank = blankRow(img, y) ? blank + 1 : 0;
            if (blank >= gap && y + 1 >= from) return y + 1;
        }
        return from;
    }

    /** One plain colour across, leaving out the edges where a page border may run. */
    private static boolean blankRow(BufferedImage img, int y) {
        int edge = img.getWidth() / 20, first = img.getRGB(edge, y);
        for (int x = edge; x < img.getWidth() - edge; x += 2) {
            if (differs(img.getRGB(x, y), first, 24)) return false;
        }
        return true;
    }

    /**
     * Where a letterhead leaves room to write, as fractions of its height: {@code top} is where the printed header ends,
     * {@code bottom} where the footer starts, and {@code end} where the last of the artwork ends.
     */
    public record Clear(double top, double bottom, double end) {}

    /** The tallest empty stretch across the image; null when there is no clear one (then the margins set by hand apply). */
    public static Clear clearSpace(byte[] bytes) {
        BufferedImage img = onWhite(decode(bytes));
        if (img == null) return null;
        int h = img.getHeight(), paper = paperColour(img), start = 0, bestStart = 0, best = 0, end = 0;
        for (int y = 0; y <= h; y++) {
            if (y < h && empty(img, y, paper)) continue;
            if (y - start > best) {
                best = y - start;
                bestStart = start;
            }
            start = y + 1;
            if (y < h) end = y + 1;
        }
        if (h < 0.4 * img.getWidth()) return new Clear(1, 1, 1);   // a banner: all of it is header
        return best < h * 0.25 ? null : new Clear((double) bestStart / h, (double) (bestStart + best) / h, (double) end / h);
    }

    /** The colour most of the page has, usually white. */
    private static int paperColour(BufferedImage img) {
        java.util.Map<Integer, int[]> seen = new java.util.HashMap<>();
        int step = Math.max(1, Math.min(img.getWidth(), img.getHeight()) / 150);
        for (int y = 0; y < img.getHeight(); y += step) for (int x = 0; x < img.getWidth(); x += step) {
            int c = img.getRGB(x, y);
            seen.computeIfAbsent(c & 0xF0F0F0, k -> new int[] {0, c})[0]++;
        }
        return seen.values().stream().max(java.util.Comparator.comparingInt(n -> n[0])).map(n -> n[1]).orElse(0xFFFFFF);
    }

    /** Nothing printed across this row. Faint watermarks, and borders at the very edges, do not count as print. */
    private static boolean empty(BufferedImage img, int y, int paper) {
        int edge = img.getWidth() / 20;
        for (int x = edge; x < img.getWidth() - edge; x++) if (differs(img.getRGB(x, y), paper, 60)) return false;
        return true;
    }

    private static boolean differs(int a, int b, int by) {
        for (int shift = 0; shift <= 16; shift += 8) if (Math.abs(((a >> shift) & 0xFF) - ((b >> shift) & 0xFF)) > by) return true;
        return false;
    }

    /** As it prints: transparent parts show the paper. Their hidden colour is often black or noise. */
    private static BufferedImage onWhite(BufferedImage img) {
        if (img == null || !img.getColorModel().hasAlpha()) return img;
        BufferedImage out = new BufferedImage(img.getWidth(), img.getHeight(), BufferedImage.TYPE_INT_RGB);
        var g = out.createGraphics();
        g.drawImage(img, 0, 0, java.awt.Color.WHITE, null);
        g.dispose();
        return out;
    }

    public static String sniff(byte[] b) {
        if (b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "png";
        if (b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return "jpeg";
        if (b.length > 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F' && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "webp";
        return null;
    }

    static int[] dimensions(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG or JPG.");
            ImageReader r = readers.next();
            try {
                r.setInput(in);
                return new int[]{r.getWidth(0), r.getHeight(0)};
            } finally {
                r.dispose();
            }
        } catch (IOException e) {
            throw bad("UNREADABLE_IMAGE", "The image could not be read. Export it again as PNG or JPG.");
        }
    }

    private static BufferedImage decode(byte[] bytes) {
        try {
            return ImageIO.read(new ByteArrayInputStream(bytes));
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    private static byte[] png(BufferedImage img) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(img, "png", out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ApiException bad(String code, String message) {
        return ApiException.rule(code, message, Map.of("field", "file"));
    }
}
