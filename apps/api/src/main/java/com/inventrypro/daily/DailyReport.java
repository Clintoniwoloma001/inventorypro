package com.inventrypro.daily;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.web.util.HtmlUtils;

/** One day in one organisation. The screen and the email are both drawn from this. */
public record DailyReport(LocalDate date, String organisation, List<Section> sections) {
    /** {@code attention} marks a figure somebody should act on. */
    public record Figure(String label, String value, boolean attention) {}

    public record Section(String title, List<Figure> figures, List<Listing> lists) {
        Section(String title) {
            this(title, new ArrayList<>(), new ArrayList<>());
        }

        Section figure(String label, Object value, boolean attention) {
            figures.add(new Figure(label, String.valueOf(value), attention));
            return this;
        }

        /** Counts that matter only when they are not zero are highlighted then. */
        Section watch(String label, long value) {
            return figure(label, value, value > 0);
        }

        Section list(String title, List<String> items, long total) {
            if (!items.isEmpty()) lists.add(new Listing(title, items, Math.max(0, total - items.size())));
            return this;
        }
    }

    public record Listing(String title, List<String> items, long more) {}

    /** Tables and inline styles, because that is what mail programs draw reliably. */
    String html() {
        StringBuilder b = new StringBuilder();
        for (Section s : sections) {
            b.append("<h2 style=\"font-size:16px;margin:24px 0 8px;color:#101C32\">").append(e(s.title())).append("</h2><table role=\"presentation\" width=\"100%\" cellspacing=\"0\" cellpadding=\"0\" style=\"border-collapse:collapse\">");
            for (Figure f : s.figures()) {
                b.append("<tr><td style=\"padding:7px 0;border-bottom:1px solid #E2E8F0;font-size:14px;color:#475569\">").append(e(f.label()))
                        .append("</td><td align=\"right\" style=\"padding:7px 0;border-bottom:1px solid #E2E8F0;font-size:14px;font-weight:700;color:").append(f.attention() ? "#B42318" : "#101C32").append("\">").append(e(f.value())).append("</td></tr>");
            }
            b.append("</table>");
            for (Listing l : s.lists()) {
                b.append("<p style=\"margin:12px 0 4px;font-size:14px;font-weight:700\">").append(e(l.title())).append("</p><ul style=\"margin:0;padding-left:20px;font-size:14px\">");
                for (String i : l.items()) b.append("<li style=\"margin:2px 0\">").append(e(i)).append("</li>");
                if (l.more() > 0) b.append("<li style=\"margin:2px 0;color:#64748B\">and ").append(l.more()).append(" more</li>");
                b.append("</ul>");
            }
        }
        return b.toString();
    }

    private static String e(String s) {
        return HtmlUtils.htmlEscape(s);
    }
}
