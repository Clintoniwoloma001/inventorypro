package com.inventrypro.hospital.recruitment;

import com.inventrypro.common.ApiException;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;

/** The words of a CV, and the few facts that can be taken from them: name, email, phone and years of work. A scanned picture has no words, and then a person reads it. */
final class CvReader {
    private static final int MAX_PAGES = 30, MAX_TEXT = 60_000;
    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]{1,64}@[A-Za-z0-9-]{1,63}(?:\\.[A-Za-z0-9-]{2,20}){1,4}");
    private static final Pattern PHONE = Pattern.compile("(?<![0-9])(?:\\+?234|0)[ -]?[789][01][0-9](?:[ -]?[0-9]){7}(?![0-9])");
    private static final Pattern STATED = Pattern.compile("(\\d{1,2})\\s*\\+?\\s*(?:years?|yrs?)\\b[^.\\n]{0,40}\\bexperience|experience\\b[^.\\n]{0,20}?\\b(\\d{1,2})\\s*\\+?\\s*(?:years?|yrs?)\\b", Pattern.CASE_INSENSITIVE);
    private static final String MONTH = "(?:(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?,?\\s+|(\\d{1,2})\\s*/\\s*)?";
    private static final Pattern RANGE = Pattern.compile("\\b" + MONTH + "((?:19|20)\\d{2})\\s*(?:-|–|—|to|until)\\s*(?:" + MONTH + "((?:19|20)\\d{2})|(present|date|now|today|current))\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern WORK = Pattern.compile("(?i)^\\W*(?:(?:work|professional|clinical|employment|career|relevant|job)\\s+)*(?:experience|history|employment)\\b.{0,20}$");
    private static final Pattern OTHER = Pattern.compile("(?i)^\\W*(?:education|academic|qualifications?|educational|training|certifications?|skills?|referees?|references?|hobbies|interests?|languages?|schools?|awards?|publications?|personal|bio|volunteer).{0,40}$");
    private static final List<String> MONTHS = List.of("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec");

    private CvReader() {}

    /** {@code text} is null when the file holds no readable words. */
    record Cv(String type, String text, String name, String email, String phone, Double years) {}

    static Cv read(byte[] bytes, YearMonth now) {
        boolean pdf = bytes.length > 5 && new String(bytes, 0, 5, StandardCharsets.ISO_8859_1).equals("%PDF-");
        boolean zip = bytes.length > 4 && bytes[0] == 0x50 && bytes[1] == 0x4B;
        if (!pdf && !zip) throw ApiException.rule("UNSUPPORTED_FILE", "Send the CV as a PDF or Word (.docx) file.");
        String text;
        try {
            text = pdf ? pdf(bytes) : word(bytes);
        } catch (IOException | RuntimeException e) {
            // A Word file that does not open is some other kind of zip file; a PDF that does not open may still open for a person.
            if (zip) throw ApiException.rule("UNSUPPORTED_FILE", "Send the CV as a PDF or Word (.docx) file.");
            text = "";
        }
        text = text.replace("\u0000", "").replace('\u00a0', ' ').replaceAll("[\\t ]+", " ").replaceAll("\\n\\s*\\n+", "\n").trim();
        if (text.length() > MAX_TEXT) text = text.substring(0, MAX_TEXT);
        if (text.chars().filter(Character::isLetter).count() < 80) return new Cv(pdf ? "pdf" : "docx", null, null, null, null, null);
        Matcher e = EMAIL.matcher(text), p = PHONE.matcher(text);
        return new Cv(pdf ? "pdf" : "docx", text, name(text), e.find() ? e.group() : null, p.find() ? p.group().trim() : null, years(text, now));
    }

    private static String pdf(byte[] bytes) throws IOException {
        PdfReader reader = new PdfReader(bytes);
        try {
            PdfTextExtractor words = new PdfTextExtractor(reader);
            StringBuilder out = new StringBuilder();
            for (int i = 1; i <= Math.min(reader.getNumberOfPages(), MAX_PAGES) && out.length() < MAX_TEXT; i++) out.append(words.getTextFromPage(i)).append('\n');
            return out.toString();
        } finally {
            reader.close();
        }
    }

    private static String word(byte[] bytes) throws IOException {
        try (XWPFDocument doc = new XWPFDocument(new ByteArrayInputStream(bytes)); XWPFWordExtractor words = new XWPFWordExtractor(doc)) {
            return words.getText();
        }
    }

    /** The first short line made only of words, which on nearly every CV is the person's name. */
    private static String name(String text) {
        for (String line : text.lines().limit(12).toList()) {
            String s = line.trim().replaceAll("(?i)^name\\s*:\\s*", "");
            if (s.length() < 5 || s.length() > 60 || !s.matches("[\\p{L}.,'’ -]+") || s.matches("(?i).*\\b(curriculum|vitae|resume|résumé|profile|address|state|road|street|hospital|nurse|officer|personal|data|summary|objective)\\b.*")) continue;
            if (s.split("\\s+").length >= 2 && s.split("\\s+").length <= 5) return s.equals(s.toUpperCase(Locale.ROOT)) ? title(s) : s;
        }
        return null;
    }

    private static String title(String s) {
        return Pattern.compile("(?<![\\p{L}'’])\\p{L}|(?<=\\bo['’])\\p{L}").matcher(s.toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ")).replaceAll(m -> m.group().toUpperCase(Locale.ROOT));
    }

    /** From the dates of each job, counting months worked in two places once; without dates, from what the CV says. Null when it says neither. */
    static Double years(String text, YearMonth now) {
        List<String> lines = text.lines().map(String::trim).toList();
        boolean sections = lines.stream().anyMatch(l -> WORK.matcher(l).matches()), work = !sections;
        List<YearMonth[]> jobs = new ArrayList<>();
        for (String line : lines) {
            if (WORK.matcher(line).matches()) work = true;
            else if (OTHER.matcher(line).matches()) work = false;
            if (!work || !sections && line.matches("(?i).*\\b(university|college|school|polytechnic|b\\.?sc|degree|diploma|waec|ssce|neco)\\b.*")) continue;
            Matcher m = RANGE.matcher(line);
            while (m.find()) {
                YearMonth a = month(m.group(1), m.group(2), m.group(3), 1), b = m.group(7) != null ? now : month(m.group(4), m.group(5), m.group(6), m.group(4) == null && m.group(5) == null ? 1 : 12);
                if (b.isAfter(now)) b = now;
                if (!a.isAfter(b) && a.getYear() >= 1950) jobs.add(new YearMonth[] {a, b});
            }
        }
        if (jobs.isEmpty()) {
            Matcher m = STATED.matcher(text);
            int most = 0;
            while (m.find()) most = Math.max(most, Integer.parseInt(m.group(1) != null ? m.group(1) : m.group(2)));
            return most == 0 || most > 50 ? null : (double) most;
        }
        jobs.sort(Comparator.comparing(j -> j[0]));
        long months = 0;
        YearMonth until = null;
        for (YearMonth[] j : jobs) {
            YearMonth from = until != null && until.isAfter(j[0]) ? until : j[0];
            if (j[1].isAfter(from)) months += java.time.temporal.ChronoUnit.MONTHS.between(from, j[1]);
            if (until == null || j[1].isAfter(until)) until = j[1];
        }
        return Math.round(months / 1.2) / 10.0;
    }

    private static YearMonth month(String word, String digits, String year, int fallback) {
        int m = word != null ? MONTHS.indexOf(word.toLowerCase(Locale.ROOT)) + 1 : digits != null ? Integer.parseInt(digits) : fallback;
        return YearMonth.of(Integer.parseInt(year), m < 1 || m > 12 ? fallback : m);
    }
}
