package com.inventrypro.hospital.recruitment;

import static com.inventrypro.common.SqlRows.map;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * How many of an advert's own requirements a CV shows. Each required one counts three times a helpful one, and the years asked for
 * count as one required item, in part when there are fewer. Nothing else about the person is looked at, and every point can be
 * traced to a line of the CV. It is a reading aid: nobody is turned away by it.
 */
final class JobMatch {
    private static final int MUST = 3, NICE = 1;
    /** Different ways the same thing is written on CVs here. */
    private static final List<Set<String>> SAME = List.of(
            Set.of("registered nurse", "rn", "nmcn", "nursing and midwifery council"), Set.of("registered midwife", "rm", "nmcn midwife"), Set.of("mbbs", "mb bs", "mbchb", "mb chb", "bachelor of medicine", "medical doctor"),
            Set.of("mdcn", "medical and dental council"), Set.of("bnsc", "bsc nursing", "b nsc", "bn sc", "bachelor of nursing", "bachelor of nursing science"), Set.of("bpharm", "b pharm", "bachelor of pharmacy", "pharmd", "pharm d"),
            Set.of("pcn", "pharmacy council", "pharmacists council"), Set.of("mlscn", "medical laboratory science council"), Set.of("bmls", "bsc medical laboratory science", "bachelor of medical laboratory science"),
            Set.of("bls", "basic life support"), Set.of("acls", "advanced cardiac life support", "advanced cardiovascular life support"), Set.of("icu", "intensive care", "critical care"), Set.of("emr", "electronic medical records", "electronic medical record", "electronic health records", "ehr"),
            Set.of("ms office", "microsoft office", "ms word", "microsoft word", "ms excel", "microsoft excel"), Set.of("nysc", "national youth service"), Set.of("ivf", "in vitro fertilisation", "in vitro fertilization"), Set.of("bsc", "b sc", "bachelor of science"), Set.of("hnd", "higher national diploma"),
            Set.of("ob gyn", "obs and gynae", "obstetrics and gynaecology", "obstetrics and gynecology", "o and g"), Set.of("theatre", "perioperative", "operating room"), Set.of("ican", "institute of chartered accountants of nigeria"));

    private JobMatch() {}

    record Requirement(String name, String kind, boolean must, String also) {}

    record Result(int percent, Map<String, Object> detail) {}

    static Result match(List<Requirement> wanted, int minYears, String cv, String note, Double cvYears, Double statedYears) {
        List<String> lines = new ArrayList<>(cv.lines().toList());
        if (note != null) note.lines().forEach(lines::add);
        List<String> plain = lines.stream().map(JobMatch::plain).toList();
        String whole = plain(String.join(" ", lines));
        double got = 0, of = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (Requirement r : wanted) {
            int weight = r.must() ? MUST : NICE;
            String shown = null;
            for (String word : words(r)) {
                int at = -1;
                for (int i = 0; i < plain.size() && at < 0; i++) if (plain.get(i).contains(word)) at = i;
                if (at >= 0) shown = lines.get(at).trim();
                else if (whole.contains(word)) shown = word.trim(); // Split over two lines.
                if (shown != null) break;
            }
            of += weight;
            if (shown != null) got += weight;
            items.add(map("name", r.name(), "kind", r.kind(), "must", r.must(), "found", shown != null, "where", shown == null ? null : shown.length() > 200 ? shown.substring(0, 200) : shown));
        }
        Double years = cvYears != null ? cvYears : statedYears;
        if (minYears > 0) {
            of += MUST;
            if (years != null) got += MUST * Math.min(1, years / minYears);
        }
        int percent = of == 0 ? 0 : (int) Math.round(100 * got / of);
        return new Result(percent, map("items", items, "minYears", minYears, "years", years, "yearsFrom", cvYears != null ? "CV" : statedYears != null ? "FORM" : null, "missingRequired", items.stream().filter(i -> (boolean) i.get("must") && !(boolean) i.get("found")).count() + (minYears > 0 && (years == null || years < minYears) ? 1 : 0)));
    }

    private static Set<String> words(Requirement r) {
        Set<String> out = new LinkedHashSet<>();
        out.add(plain(r.name()));
        if (r.also() != null) for (String s : r.also().split("[,;\\n]")) if (!s.isBlank()) out.add(plain(s));
        for (String w : List.copyOf(out)) for (Set<String> group : SAME) if (group.contains(w.trim())) group.forEach(g -> out.add(" " + g + " "));
        out.remove("  ");
        return out;
    }

    /** Lower case words with one space around each, so only whole words match. */
    private static String plain(String s) {
        return " " + s.toLowerCase(Locale.ROOT).replace("&", " and ").replaceAll("(?<=\\b\\p{L}{1,2})\\.(?=\\p{L})", "").replaceAll("[^\\p{L}\\p{N}+#]+", " ").trim() + " ";
    }
}
