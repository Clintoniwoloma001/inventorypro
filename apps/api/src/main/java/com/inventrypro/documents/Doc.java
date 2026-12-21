package com.inventrypro.documents;

import java.util.List;

/**
 * A document as a list of blocks, independent of paper. The renderer lays the same blocks out on A4 or an 80 mm roll,
 * with the business's letterhead and margins. Receipts, invoices, purchase orders and transfer notes are built on the
 * server from the records; reports and statements are sent by the screen that shows them.
 *
 * <p>Block types: header (title in {@code label}, meta in {@code rows}, barcode text in {@code text}), parties, kv,
 * table, totals ({@code rows} of label, value, style), text, heading, stats, stamp, barcode, qr, signature ({@code rows}
 * of labels), divider, center, spacer.
 */
public record Doc(String kind, String title, String subtitle, String reference, List<Block> blocks, String orientation) {

    public record Block(String type, String text, String label, String tone, List<List<String>> rows, List<Column> columns,
                        List<Line> lines, List<Stat> stats, List<Party> parties) {
        public static Block of(String type) {
            return new Block(type, null, null, null, null, null, null, null, null);
        }

        public Block text(String t) {
            return new Block(type, t, label, tone, rows, columns, lines, stats, parties);
        }

        public Block label(String l) {
            return new Block(type, text, l, tone, rows, columns, lines, stats, parties);
        }

        public Block tone(String t) {
            return new Block(type, text, label, t, rows, columns, lines, stats, parties);
        }

        public Block rows(List<List<String>> r) {
            return new Block(type, text, label, tone, r, columns, lines, stats, parties);
        }

        public Block table(List<Column> c, List<Line> l) {
            return new Block(type, text, label, tone, rows, c, l, stats, parties);
        }

        public Block stats(List<Stat> s) {
            return new Block(type, text, label, tone, rows, columns, lines, s, parties);
        }

        public Block parties(List<Party> p) {
            return new Block(type, text, label, tone, rows, columns, lines, stats, p);
        }
    }

    /** align: LEFT, RIGHT or CENTER. weight: relative width. main: the column that grows (item descriptions). */
    public record Column(String label, String align, Integer weight, Boolean main) {
        public static Column left(String label, int weight) {
            return new Column(label, "LEFT", weight, false);
        }

        public static Column right(String label, int weight) {
            return new Column(label, "RIGHT", weight, false);
        }

        public static Column main(String label, int weight) {
            return new Column(label, "LEFT", weight, true);
        }
    }

    /** style: null, BOLD, TOTAL or MUTED. */
    public record Line(List<String> cells, String style) {}

    public record Stat(String label, String value, String hint) {}

    public record Party(String label, String title, List<String> lines) {}

    /** The business, for documents printed without a letterhead (or with business details shown beside it). */
    public record Business(String name, List<String> lines) {}
}
