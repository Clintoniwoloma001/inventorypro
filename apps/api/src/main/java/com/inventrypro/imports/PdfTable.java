package com.inventrypro.imports;

import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.FinalText;
import org.openpdf.text.pdf.parser.ParsedText;
import org.openpdf.text.pdf.parser.ParsedTextImpl;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import org.openpdf.text.pdf.parser.TextAssembler;
import org.openpdf.text.pdf.parser.Vector;
import org.openpdf.text.pdf.parser.Word;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Rows and cells of a PDF, worked out from where the text sits on the page. A PDF has no notion of a table, and plain text
 * extraction runs neighbouring cells together ("200W" and "50" become "200W50"), which would import wrong quantities.
 */
final class PdfTable {
    private record Piece(String text, float x, float end, float y, float space) {}

    private static final class Cell {
        final StringBuilder text = new StringBuilder();
        float x, end;

        Cell(float x, float end) {
            this.x = x;
            this.end = end;
        }
    }

    private record Line(float y, List<Cell> cells) {}

    private PdfTable() {}

    /** One list per printed line. Lines of plain text come out as a single cell. */
    static List<List<String>> rows(PdfReader reader, int maxPages) throws IOException {
        List<List<String>> out = new ArrayList<>();
        List<Cell> columns = null;
        for (int page = 1; page <= Math.min(reader.getNumberOfPages(), maxPages); page++) {
            List<Line> lines = lines(pieces(reader, page));
            // The fullest line shows where the columns are; the same table usually continues on the next page.
            for (Line l : lines) if (l.cells().size() > 1 && (columns == null || l.cells().size() > columns.size())) columns = l.cells().stream().map(c -> new Cell(c.x, c.end)).toList();
            List<String> above = null;
            float lastY = 0;
            for (Line l : lines) {
                if (columns == null || l.cells().size() == 1 && (above == null || !continues(l.cells().getFirst(), columns, lastY - l.y()))) {
                    List<String> single = new ArrayList<>(l.cells().stream().map(c -> c.text.toString()).toList());
                    // A lone figure or name in a table still belongs to its column.
                    if (columns != null) single = place(l.cells(), columns);
                    out.add(single);
                    above = columns == null ? null : single;
                } else if (l.cells().size() == 1) {
                    int c = column(l.cells().getFirst(), columns);
                    above.set(c, (above.get(c) + " " + l.cells().getFirst().text).strip());
                } else {
                    above = place(l.cells(), columns);
                    out.add(above);
                }
                lastY = l.y();
            }
        }
        return out;
    }

    /** The rest of a name that wrapped inside its cell: words only, right under the line before, in the same column. */
    private static boolean continues(Cell c, List<Cell> columns, float drop) {
        Cell column = columns.get(column(c, columns));
        return drop > 0 && drop < 20 && Math.abs(column.x - c.x) < 4 && ProductListReader.number(c.text.toString()) == null;
    }

    private static List<String> place(List<Cell> cells, List<Cell> columns) {
        List<String> row = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) row.add("");
        for (int i = 0; i < cells.size(); i++) {
            int c = cells.size() == columns.size() ? i : column(cells.get(i), columns);
            row.set(c, (row.get(c) + " " + cells.get(i).text).strip());
        }
        return row;
    }

    /** The column a cell overlaps, or the nearest one. */
    private static int column(Cell cell, List<Cell> columns) {
        int best = 0;
        float least = Float.MAX_VALUE;
        for (int i = 0; i < columns.size(); i++) {
            Cell c = columns.get(i);
            float apart = Math.max(c.x, cell.x) - Math.min(c.end, cell.end);   // negative when they overlap
            if (apart < least) {
                least = apart;
                best = i;
            }
        }
        return best;
    }

    private static List<Line> lines(List<Piece> pieces) {
        List<Piece> sorted = new ArrayList<>(pieces);
        sorted.sort(Comparator.comparing((Piece p) -> -p.y()));
        List<List<Piece>> grouped = new ArrayList<>();
        for (Piece p : sorted) {
            if (grouped.isEmpty() || grouped.getLast().getFirst().y() - p.y() > 3) grouped.add(new ArrayList<>());
            grouped.getLast().add(p);
        }
        List<Line> out = new ArrayList<>();
        for (List<Piece> g : grouped) {
            g.sort(Comparator.comparing(Piece::x));
            List<Cell> cells = new ArrayList<>();
            for (Piece p : g) {
                Cell last = cells.isEmpty() ? null : cells.getLast();
                float gap = last == null ? 0 : p.x() - last.end, space = p.space() > 0 ? p.space() : 3;
                if (last == null || gap > space * 1.8f) {
                    cells.add(last = new Cell(p.x(), p.end()));
                } else if (gap > space * 0.3f) {
                    last.text.append(' ');
                }
                last.text.append(p.text());
                last.end = Math.max(last.end, p.end());
            }
            out.add(new Line(g.getFirst().y(), cells));
        }
        return out;
    }

    private static List<Piece> pieces(PdfReader reader, int page) throws IOException {
        List<Piece> out = new ArrayList<>();
        new PdfTextExtractor(reader, new TextAssembler() {
            private void add(ParsedTextImpl t) {
                String text = t.getText();
                if (text == null || text.isBlank()) return;
                Vector from = t.getStartPoint(), to = t.getEndPoint();
                float x = from.get(0), end = to.get(0), space = t.getSingleSpaceWidth();
                // Leading and trailing blanks are layout, not text.
                int lead = text.length() - text.stripLeading().length(), trail = text.length() - text.stripTrailing().length();
                out.add(new Piece(text.strip(), x + lead * space, Math.max(x, end - trail * space), from.get(1), space));
            }

            @Override public void process(ParsedText t, String context) {
                try {
                    add(t);
                } catch (RuntimeException e) {
                    // Embedded fonts (Chrome, Google Docs, Word) are only decoded word by word.
                    List<Word> words = t.getAsPartialWords();
                    if (words.isEmpty()) return;
                    String text = words.stream().map(Word::getText).collect(Collectors.joining(" ")).strip();
                    Word first = words.getFirst();
                    if (!text.isEmpty()) out.add(new Piece(text, first.getStartPoint().get(0), words.getLast().getEndPoint().get(0), first.getStartPoint().get(1), first.getSingleSpaceWidth()));
                }
            }
            @Override public void process(Word w, String context) { add(w); }
            @Override public void process(FinalText t, String context) {}
            @Override public void renderText(FinalText t) {}
            @Override public void renderText(ParsedTextImpl t) {}
            @Override public FinalText endParsingContext(String context) { return new FinalText(""); }
            @Override public String getWordId() { return ""; }
            @Override public void setPage(int p) {}
            @Override public void reset() {}
        }).getTextFromPage(page);
        return out;
    }
}
