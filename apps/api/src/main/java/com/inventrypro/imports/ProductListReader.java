package com.inventrypro.imports;

import com.inventrypro.common.ApiException;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.openpdf.text.pdf.PdfReader;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Turns a product or stock list (CSV, Word, Excel, PDF, or text pasted from WhatsApp) into rows of cells, and guesses what
 * each column holds. It only reads: people check and correct the result on screen before anything is saved.
 */
public final class ProductListReader {
    public static final int MAX_ROWS = 1000;
    private static final int MAX_COLUMNS = 20;
    private static final int MAX_PAGES = 200;

    /** What a column can hold, with the headings people use for it (lower case, letters and digits only). */
    private static final Map<String, List<String>> HEADINGS = Map.of(
            "name", List.of("name", "product", "productname", "item", "itemname", "items", "products", "description", "goods", "particulars"),
            "sku", List.of("sku", "code", "itemcode", "productcode", "itemno", "partno"),
            "barcode", List.of("barcode", "ean", "upc"),
            "category", List.of("category", "group", "type", "department"),
            "unit", List.of("unit", "uom", "units", "measure"),
            "quantity", List.of("quantity", "qty", "stock", "onhand", "instock", "stockqty", "count", "balance", "openingstock", "quantityinstock", "available"),
            "sellingPrice", List.of("sellingprice", "price", "saleprice", "salesprice", "retailprice", "unitprice", "sellprice", "selling", "sp", "rate"),
            "costPrice", List.of("costprice", "cost", "purchaseprice", "buyingprice", "unitcost", "buying", "cp"),
            "reorderLevel", List.of("reorderlevel", "reorder", "minimum", "minstock", "minimumstock", "lowstock", "alertlevel"));
    private static final List<String> SKIPPED = List.of("sn", "no", "sno", "serial", "serialno", "number", "total", "amount", "value", "remark", "remarks");

    /** The date, time and sender WhatsApp puts before each message in an export or a multi-message copy. */
    private static final Pattern WHATSAPP = Pattern.compile("^\\u200e?\\[?\\d{1,4}[/.-]\\d{1,2}[/.-]\\d{1,4},?\\s+\\d{1,2}:\\d{2}(?::\\d{2})?\\s*(?:[aApP]\\.?[mM]\\.?)?\\]?\\s*(?:-\\s*)?[^:]{1,60}:\\s*");
    private static final Pattern BULLET = Pattern.compile("^\\s*(?:[-*•▪●]\\s+|\\d{1,4}[.)]\\s+)");
    private static final Pattern NUMBER = Pattern.compile("(?i)(?:₦|ngn|n|#)?\\s?\\d[\\d,]*(?:\\.\\d+)?k?");

    public record Grid(List<String> columns, List<List<String>> rows, boolean truncated) {}

    private ProductListReader() {}

    // ------------------------------------------------------------------ sources

    public static Grid file(byte[] bytes) {
        if (bytes.length == 0) throw ApiException.badRequest("EMPTY_FILE", "That file is empty.");
        try {
            if (starts(bytes, 0x25, 0x50, 0x44, 0x46)) return pdf(bytes);
            if (starts(bytes, 0xD0, 0xCF, 0x11, 0xE0)) {
                throw ApiException.badRequest("OLD_FORMAT", "This is an old Word or Excel file. Open it, save it as .docx, .xlsx or CSV, and upload that.");
            }
            if (starts(bytes, 0x50, 0x4B)) return switch (officeKind(bytes)) {
                case "word" -> word(bytes);
                case "excel" -> excel(bytes);
                default -> throw unreadable();
            };
            for (int i = 0; i < Math.min(bytes.length, 4096); i++) if (bytes[i] == 0) throw unreadable();
            return grid(csv(decode(bytes)));
        } catch (ApiException e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            throw unreadable();
        }
    }

    /** A CSV file's cells as they are, with no guess at what the columns mean. */
    public static List<List<String>> table(byte[] bytes) {
        return csv(decode(bytes));
    }

    public static Grid text(String text) {
        return grid(lines(text));
    }

    private static ApiException unreadable() {
        return ApiException.badRequest("UNREADABLE_FILE", "This file could not be read. Use a CSV, Word (.docx), Excel (.xlsx) or PDF file, or paste the list as text.");
    }

    private static boolean starts(byte[] b, int... magic) {
        for (int i = 0; i < magic.length; i++) if (b.length <= i || (b[i] & 0xff) != magic[i]) return false;
        return true;
    }

    private static String officeKind(byte[] bytes) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            int seen = 0;
            for (ZipEntry e; (e = zip.getNextEntry()) != null && seen++ < 200; ) {
                if (e.getName().startsWith("word/")) return "word";
                if (e.getName().startsWith("xl/")) return "excel";
            }
        }
        return "";
    }

    private static Grid word(byte[] bytes) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<List<String>> rows = new ArrayList<>();
            for (XWPFTable t : doc.getTables()) t.getRows().forEach(r -> rows.add(r.getTableCells().stream().map(c -> c.getText()).toList()));
            if (!rows.isEmpty()) return grid(rows);
            return text(doc.getParagraphs().stream().map(XWPFParagraph::getText).collect(Collectors.joining("\n")));
        }
    }

    private static Grid excel(byte[] bytes) throws IOException {
        DataFormatter format = new DataFormatter(Locale.UK);
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            var evaluator = book.getCreationHelper().createFormulaEvaluator();
            List<List<String>> rows = new ArrayList<>();
            for (var row : book.getSheetAt(0)) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < Math.min(row.getLastCellNum(), MAX_COLUMNS); c++) {
                    Cell cell = row.getCell(c);
                    cells.add(cell == null ? "" : format.formatCellValue(cell, evaluator));
                }
                rows.add(cells);
                if (rows.size() > MAX_ROWS + 20) break;
            }
            return grid(rows);
        }
    }

    private static Grid pdf(byte[] bytes) throws IOException {
        PdfReader reader = new PdfReader(bytes);
        try {
            List<List<String>> rows = PdfTable.rows(reader, MAX_PAGES);
            if (rows.isEmpty()) {
                throw ApiException.badRequest("SCANNED_PDF", "This PDF has no text in it; it is probably a scan or a photo. Paste the list as text, or upload a CSV or Word file.");
            }
            if (rows.stream().anyMatch(r -> r.size() > 1)) return grid(rows);
            return text(rows.stream().map(List::getFirst).collect(Collectors.joining("\n")));
        } finally {
            reader.close();
        }
    }

    private static String decode(byte[] b) {
        int skip = starts(b, 0xEF, 0xBB, 0xBF) ? 3 : 0;
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b, skip, b.length - skip)).toString();
        } catch (CharacterCodingException e) {
            return new String(b, Charset.forName("windows-1252"));   // Excel's "CSV" on Windows
        }
    }

    // ------------------------------------------------------------------ text to cells

    /** A real CSV file: quoted cells may hold commas and line breaks. */
    static List<List<String>> csv(String s) {
        String first = s.lines().filter(l -> !l.isBlank()).findFirst().orElse("");
        char sep = ',';
        for (char c : new char[] {';', '\t', '|'}) if (first.chars().filter(x -> x == c).count() > first.chars().filter(x -> x == ',').count()) sep = c;
        List<List<String>> rows = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < s.length() && s.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"' && cell.toString().isBlank()) {
                cell.setLength(0);
                quoted = true;
            } else if (c == sep) {
                row.add(cell.toString());
                cell.setLength(0);
            } else if (c == '\n' || c == '\r') {
                row.add(cell.toString());
                cell.setLength(0);
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
            }
        }
        row.add(cell.toString());
        rows.add(row);
        return rows;
    }

    /** Typed or pasted lines: "Rice 50kg, 10, 45,000", with or without WhatsApp's date and sender, or numbers at the end. */
    static List<List<String>> lines(String text) {
        List<List<String>> rows = new ArrayList<>();
        for (String raw : text.split("\\R")) {
            String l = BULLET.matcher(WHATSAPP.matcher(raw.replace('\u00a0', ' ').replace("\u200e", "")).replaceFirst("")).replaceFirst("").strip();
            if (l.isEmpty()) continue;
            String sep = l.contains("\t") ? "\t" : l.contains("|") ? "\\|" : l.contains(";") ? ";" : null;
            if (sep != null) {
                rows.add(Arrays.asList(l.replaceAll("^\\||\\|$", "").split(sep, -1)));
                continue;
            }
            // A comma inside a number (45,000) is not a separator: when fields are separated by ", " or the number has a naira sign.
            String joined = l.contains(", ") ? l.replaceAll("(?<=\\d),(?=\\d{3}(?!\\d))", "") : l.replaceAll("(?<=₦\\d{1,3}),(?=\\d{3}(?!\\d))", "");
            if (joined.contains(",")) rows.add(Arrays.asList(joined.split(",", -1)));
            else rows.add(numbersAtTheEnd(l));
        }
        return rows;
    }

    /** "Solar panel 200W 50 600 1,000" (how tables in PDFs come out): the name, then each number at the end; or a heading line. */
    private static List<String> numbersAtTheEnd(String line) {
        String[] words = line.trim().split("\\s+");
        List<String> headings = headingWords(words);
        if (headings != null) return headings;
        int from = words.length;
        while (from > 1 && NUMBER.matcher(words[from - 1]).matches()) from--;
        List<String> out = new ArrayList<>();
        out.add(String.join(" ", Arrays.copyOfRange(words, 0, from)));
        out.addAll(Arrays.asList(words).subList(from, words.length));
        return out;
    }

    /** "Product name Qty Cost price Selling price" as separate headings, or null when the line is anything else. */
    private static List<String> headingWords(String[] words) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < words.length; ) {
            int used = 0;
            for (int n = Math.min(3, words.length - i); n > 0 && used == 0; n--) {
                String phrase = String.join(" ", Arrays.copyOfRange(words, i, i + n));
                if (field(phrase) != null || SKIPPED.contains(plain(phrase))) {
                    out.add(phrase);
                    used = n;
                }
            }
            if (used == 0) return null;
            i += used;
        }
        return out.size() > 1 ? out : null;
    }

    // ------------------------------------------------------------------ cells to columns

    private static Grid grid(List<List<String>> raw) {
        List<List<String>> rows = new ArrayList<>();
        for (List<String> r : raw) {
            List<String> cells = r.stream().limit(MAX_COLUMNS).map(c -> c == null ? "" : clip(c.replaceAll("\\s+", " ").strip())).toList();
            if (cells.stream().anyMatch(c -> !c.isEmpty())) rows.add(cells);
        }
        // Column headings may come after a title or two.
        List<String> columns = null;
        for (int i = 0; i < Math.min(rows.size(), 10) && columns == null; i++) {
            List<String> guess = rows.get(i).stream().map(ProductListReader::field).toList();
            if (guess.contains("name") && guess.stream().filter(java.util.Objects::nonNull).count() >= 2 || rows.get(i).size() == 1 && "name".equals(guess.getFirst())) {
                columns = distinct(guess);
                List<String> heading = rows.get(i);
                rows = new ArrayList<>(rows.subList(i + 1, rows.size()));
                rows.removeIf(heading::equals);   // repeated at the top of each PDF page
            }
        }
        // Without headings, greetings and titles are lines with no figure in them.
        if (columns == null && rows.stream().anyMatch(r -> r.stream().anyMatch(ProductListReader::isNumber))) {
            rows.removeIf(r -> r.stream().noneMatch(ProductListReader::isNumber));
        }
        if (rows.isEmpty()) throw ApiException.badRequest("NOTHING_FOUND", "No products were found. Put one product on each line, for example: Rice 50kg, 10, 45000");
        boolean truncated = rows.size() > MAX_ROWS;
        if (truncated) rows = rows.subList(0, MAX_ROWS);
        int width = Math.max(rows.stream().mapToInt(List::size).max().orElse(1), columns == null ? 0 : columns.size());
        if (columns == null) columns = guess(rows, width);
        List<String> named = new ArrayList<>(columns);
        while (named.size() < width) named.add("");
        List<List<String>> even = new ArrayList<>();
        for (List<String> r : rows) {
            List<String> cells = new ArrayList<>(r);
            while (cells.size() < width) cells.add("");
            even.add(cells);
        }
        return new Grid(named, even, truncated);
    }

    /** No headings: the first wordy column is the name; figures are quantity, then prices (the higher one is the selling price). */
    private static List<String> guess(List<List<String>> rows, int width) {
        List<String> out = new ArrayList<>();
        List<Integer> figures = new ArrayList<>();
        for (int c = 0; c < width; c++) {
            int col = c;
            long filled = rows.stream().filter(r -> r.size() > col && !r.get(col).isEmpty()).count();
            long numeric = rows.stream().filter(r -> r.size() > col && isNumber(r.get(col))).count();
            if (filled > 0 && numeric * 2 > filled) figures.add(c);
            out.add(filled > 0 && numeric * 2 <= filled ? out.contains("name") ? out.contains("category") ? "" : "category" : "name" : "");
        }
        if (!out.contains("name")) {
            out.set(0, "name");
            figures.remove(Integer.valueOf(0));
        }
        // A running number before the name is not a figure about the product.
        figures.removeIf(c -> c < out.indexOf("name"));
        if (!figures.isEmpty()) out.set(figures.get(0), "quantity");
        if (figures.size() == 2) out.set(figures.get(1), "sellingPrice");
        if (figures.size() > 2) {
            int a = figures.get(1), b = figures.get(2);
            long higher = rows.stream().filter(r -> r.size() > b && isNumber(r.get(a)) && isNumber(r.get(b)) && number(r.get(b)).compareTo(number(r.get(a))) >= 0).count();
            boolean costFirst = higher * 2 >= rows.size();
            out.set(a, costFirst ? "costPrice" : "sellingPrice");
            out.set(b, costFirst ? "sellingPrice" : "costPrice");
        }
        if (figures.size() > 3) out.set(figures.get(3), "reorderLevel");
        return out;
    }

    private static List<String> distinct(List<String> fields) {
        List<String> out = new ArrayList<>();
        for (String f : fields) out.add(f == null || out.contains(f) ? "" : f);
        return out;
    }

    private static String plain(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("\\(.*?\\)", "").replaceAll("[^a-z0-9]", "");
    }

    private static String field(String heading) {
        String h = plain(heading);
        return HEADINGS.entrySet().stream().filter(e -> e.getValue().contains(h)).map(Map.Entry::getKey).findFirst().orElse(null);
    }

    private static String clip(String s) {
        return s.length() > 300 ? s.substring(0, 300) : s;
    }

    // ------------------------------------------------------------------ figures

    private static boolean isNumber(String s) {
        return number(s) != null;
    }

    private static final Pattern FIGURE = Pattern.compile("(?i)^(?:₦|ngn|n|#)?(\\d+(?:\\.\\d+)?|\\.\\d+)(k)?(?:\\p{L}{0,12}\\.?)?$");

    /** "₦45,000", "N45000.50", "45k" or "10 bags" as a number; null when it is not one. */
    public static java.math.BigDecimal number(String s) {
        if (s == null) return null;
        String t = s.replaceAll("[,\\s]", "").replaceAll("(?i)(/-|only)$", "");
        Matcher m = FIGURE.matcher(t);
        if (!m.matches() || m.group(1).length() > 15) return null;
        java.math.BigDecimal n = new java.math.BigDecimal(m.group(1));
        // "45k" is 45,000, but "50kg" is 50.
        return m.group(2) != null && t.toLowerCase(Locale.ROOT).endsWith("k") ? n.movePointRight(3) : n;
    }
}
