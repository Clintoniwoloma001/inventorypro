package com.inventrypro.hospital.transfer;

import com.inventrypro.common.ApiException;
import com.inventrypro.imports.ProductListReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipInputStream;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.DateUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

/** The rows of a CSV, Excel or Word file exactly as they are, headings first. Which column means what is for the person to confirm. */
final class SheetReader {
    private static final int MAX_ROWS = 20_000, MAX_COLUMNS = 80;

    private SheetReader() {}

    static List<List<String>> read(byte[] bytes) {
        if (bytes.length == 0) throw ApiException.badRequest("EMPTY_FILE", "That file is empty.");
        List<List<String>> rows;
        try {
            boolean zip = bytes.length > 1 && bytes[0] == 0x50 && bytes[1] == 0x4B;
            for (int i = 0; !zip && i < Math.min(bytes.length, 4096); i++) if (bytes[i] == 0) throw unreadable();
            rows = zip ? (word(bytes) ? document(bytes) : excel(bytes)) : ProductListReader.table(bytes);
        } catch (IOException | RuntimeException e) {
            throw e instanceof ApiException a ? a : unreadable();
        }
        rows = rows.stream().map(r -> r.stream().limit(MAX_COLUMNS).map(c -> c == null ? "" : c.trim()).toList()).filter(r -> r.stream().anyMatch(c -> !c.isEmpty())).toList();
        if (rows.size() < 2) throw ApiException.badRequest("EMPTY_FILE", "That file has no rows under its headings.");
        if (rows.size() > MAX_ROWS + 1) throw ApiException.badRequest("TOO_LONG", "A file can have up to 20,000 rows. Split it and bring in the parts one after the other; nobody is added twice.");
        return rows;
    }

    private static List<List<String>> excel(byte[] bytes) throws IOException {
        DataFormatter format = new DataFormatter(Locale.UK);
        List<List<String>> rows = new ArrayList<>();
        try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            for (var row : book.getSheetAt(0)) {
                List<String> cells = new ArrayList<>();
                for (int c = 0; c < Math.min(row.getLastCellNum(), MAX_COLUMNS); c++) cells.add(text(row.getCell(c), format));
                rows.add(cells);
                if (rows.size() > MAX_ROWS + 1) break;
            }
        }
        return rows;
    }

    private static boolean word(byte[] bytes) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var e = zip.getNextEntry(); e != null; e = zip.getNextEntry()) {
                if (e.getName().startsWith("word/")) return true;
                if (e.getName().startsWith("xl/")) return false;
            }
        }
        return false;
    }

    /** The list in a Word document: its largest table, with any table of the same width after it, since long lists are often split over pages. Failing that, lines separated by tabs or commas. */
    private static List<List<String>> document(byte[] bytes) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes))) {
            List<List<List<String>>> tables = doc.getTables().stream().map(t -> t.getRows().stream().map(r -> r.getTableCells().stream().map(c -> c.getText().replaceAll("\\s+", " ").trim()).toList()).toList()).filter(t -> !t.isEmpty()).toList();
            if (tables.isEmpty()) {
                List<String> lines = doc.getParagraphs().stream().map(p -> p.getText().trim()).filter(l -> !l.isEmpty()).toList();
                List<List<String>> rows = lines.stream().anyMatch(l -> l.indexOf('\t') >= 0) ? lines.stream().map(l -> List.of(l.split("\t+"))).toList() : lines.isEmpty() ? List.of() : ProductListReader.table(String.join("\n", lines).getBytes(StandardCharsets.UTF_8));
                if (rows.stream().noneMatch(r -> r.size() > 1)) throw ApiException.badRequest("NO_TABLE", "No list was found in that document. Put the list in a table, with a heading over each column.");
                return rows;
            }
            List<List<String>> main = tables.stream().max(Comparator.comparingInt(List::size)).orElseThrow();
            int wide = width(main);
            List<String> head = null;
            List<List<String>> rows = new ArrayList<>();
            for (var t : tables) {
                if (width(t) != wide) continue;
                for (var r : t) {
                    if (head == null) head = r;
                    else if (r.equals(head)) continue;
                    rows.add(r);
                }
            }
            return rows;
        }
    }

    private static int width(List<List<String>> table) {
        return table.stream().mapToInt(List::size).max().orElse(0);
    }

    private static String text(Cell c, DataFormatter format) {
        if (c == null) return "";
        CellType t = c.getCellType() == CellType.FORMULA ? c.getCachedFormulaResultType() : c.getCellType();
        if (t == CellType.NUMERIC && DateUtil.isCellDateFormatted(c)) {
            var at = c.getLocalDateTimeCellValue();
            return at.toLocalTime().equals(LocalTime.MIDNIGHT) ? at.toLocalDate().toString() : at.withNano(0).toString();
        }
        if (c.getCellType() != CellType.FORMULA) return format.formatCellValue(c);
        return t == CellType.NUMERIC ? java.math.BigDecimal.valueOf(c.getNumericCellValue()).stripTrailingZeros().toPlainString() : t == CellType.STRING ? c.getStringCellValue() : "";
    }

    private static ApiException unreadable() {
        return ApiException.badRequest("UNREADABLE_FILE", "This file could not be read. Use a CSV, Excel (.xlsx) or Word (.docx) file. Save an older .xls or .doc file in the newer format first.");
    }
}
