package com.inventrypro.hospital;

import com.inventrypro.hospital.ReportService.Column;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.VerticalAlignment;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFColor;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/** A spreadsheet of titled, bordered tables that opens ready to filter and prints across one page. */
final class ReportWorkbook implements AutoCloseable {
    private static final byte[] NAVY = {0x0f, 0x2a, 0x43}, BAND = {(byte) 0xf3, (byte) 0xf7, (byte) 0xf9}, LINE = {(byte) 0xd5, (byte) 0xde, (byte) 0xe5}, TOTAL = {(byte) 0xdd, (byte) 0xee, (byte) 0xf0};

    private final XSSFWorkbook wb = new XSSFWorkbook();
    private final ZoneId zone;
    private final BiFunction<Column, Object, String> words;
    private final java.util.Map<String, XSSFCellStyle> styles = new java.util.HashMap<>();

    ReportWorkbook(ZoneId zone, BiFunction<Column, Object, String> words) {
        this.zone = zone;
        this.words = words;
    }

    private XSSFCellStyle style(String type, String look) {
        return styles.computeIfAbsent(type + "/" + look, k -> {
            XSSFCellStyle s = wb.createCellStyle();
            XSSFFont f = wb.createFont();
            f.setFontName("Calibri");
            f.setFontHeightInPoints((short) ("title".equals(look) ? 16 : 11));
            f.setBold(!List.of("plain", "band", "note").contains(look));
            if ("head".equals(look)) f.setColor(new XSSFColor(new byte[] {(byte) 255, (byte) 255, (byte) 255}));
            if ("title".equals(look)) f.setColor(new XSSFColor(NAVY));
            s.setFont(f);
            s.setVerticalAlignment(VerticalAlignment.CENTER);
            byte[] fill = switch (look) {
                case "head" -> NAVY;
                case "band" -> BAND;
                case "total" -> TOTAL;
                default -> null;
            };
            if (fill != null) {
                s.setFillForegroundColor(new XSSFColor(fill));
                s.setFillPattern(FillPatternType.SOLID_FOREGROUND);
            }
            if (!List.of("title", "note").contains(look)) {
                XSSFColor line = new XSSFColor(LINE);
                s.setBorderBottom(BorderStyle.THIN);
                s.setBorderTop(BorderStyle.THIN);
                s.setBorderLeft(BorderStyle.THIN);
                s.setBorderRight(BorderStyle.THIN);
                s.setBottomBorderColor(line);
                s.setTopBorderColor(line);
                s.setLeftBorderColor(line);
                s.setRightBorderColor(line);
            }
            if (List.of("number", "money", "percent").contains(type)) s.setAlignment(HorizontalAlignment.RIGHT);
            if ("head".equals(look)) s.setWrapText(true);
            String format = switch (type) {
                case "money" -> "#,##0.00";
                case "percent" -> "0.0\"%\"";
                case "date" -> "dd mmm yyyy";
                case "time" -> "dd mmm yyyy hh:mm";
                default -> null;
            };
            if (format != null && !"head".equals(look)) s.setDataFormat(wb.createDataFormat().getFormat(format));
            return s;
        });
    }

    void sheet(String name, String title, String note, List<Column> columns, List<? extends Map<String, Object>> rows, Map<String, Object> totals) {
        var sheet = wb.createSheet(name);
        text(sheet.createRow(0).createCell(0), title, style("text", "title"));
        sheet.getRow(0).setHeightInPoints(26);
        text(sheet.createRow(1).createCell(0), note, style("text", "note"));
        var head = sheet.createRow(3);
        head.setHeightInPoints(32);
        for (int i = 0; i < columns.size(); i++) {
            Column c = columns.get(i);
            text(head.createCell(i), c.label(), style(c.type(), "head"));
            int longest = c.label().length() / 2 + 4;
            for (int r = 0; r < Math.min(rows.size(), 300); r++) longest = Math.max(longest, words.apply(c, rows.get(r).get(c.key())).length() + 2);
            sheet.setColumnWidth(i, Math.clamp(longest, i == 0 ? 14 : 10, 48) * 256);
        }
        int n = 4;
        for (Map<String, Object> row : rows) {
            var x = sheet.createRow(n);
            String look = n++ % 2 == 0 ? "plain" : "band";
            for (int i = 0; i < columns.size(); i++) value(x.createCell(i), columns.get(i), row.get(columns.get(i).key()), style(columns.get(i).type(), look));
        }
        if (rows.isEmpty()) text(sheet.createRow(n).createCell(0), "Nothing was recorded for this period.", style("text", "note"));
        else sheet.setAutoFilter(new CellRangeAddress(3, n - 1, 0, columns.size() - 1));
        if (!totals.isEmpty() && !rows.isEmpty()) {
            var x = sheet.createRow(n);
            for (int i = 0; i < columns.size(); i++) {
                Column c = columns.get(i);
                Object t = totals.get(c.key());
                value(x.createCell(i), c, t == null && i == 0 ? "Total" : t, style(c.type(), "total"));
            }
        }
        sheet.createFreezePane(0, 4);
        sheet.setDisplayGridlines(false);
        sheet.setRepeatingRows(new CellRangeAddress(3, 3, -1, -1));
        sheet.setFitToPage(true);
        var print = sheet.getPrintSetup();
        print.setPaperSize(org.apache.poi.ss.usermodel.PrintSetup.A4_PAPERSIZE);
        print.setLandscape(columns.size() > 6);
        print.setFitWidth((short) 1);
        print.setFitHeight((short) 0);
        sheet.getFooter().setRight("Page &P of &N");
    }

    private static void text(Cell c, String v, XSSFCellStyle s) {
        c.setCellValue(v);
        c.setCellStyle(s);
    }

    private void value(Cell c, Column col, Object v, XSSFCellStyle s) {
        c.setCellStyle(s);
        switch (v) {
            case null -> {}
            case LocalDate d -> c.setCellValue(d);
            case Instant t -> c.setCellValue(t.atZone(zone).toLocalDateTime());
            case Number q -> c.setCellValue(q.doubleValue());
            default -> c.setCellValue(words.apply(col, v));
        }
    }

    byte[] bytes() {
        try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            wb.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @Override
    public void close() {
        try {
            wb.close();
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
