package com.inventrypro.hospital.specialty;

import com.inventrypro.common.ApiException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * What is written down at each step of maternity, gynaecology and fertility care. The server checks every entry against these and the
 * screens draw their forms from them. The limits only catch slips of the finger: they are not reference ranges and judge nothing.
 */
public final class RecordForms {
    private RecordForms() {}

    public enum Type { NUMBER, TEXT, LONG, CHOICE, YESNO, DATE }

    public record Field(String key, String label, Type type, String unit, BigDecimal min, BigDecimal max, List<String> choices, boolean required) {}

    /** {@code of} is what the entry belongs to. {@code witness} asks for a second member of staff. {@code stage} is where it takes a cycle. */
    public record Form(String kind, String label, String of, String does, boolean witness, String stage, List<Field> fields) {}

    private static Field n(String key, String label, String unit, double min, double max) {
        return new Field(key, label, Type.NUMBER, unit, BigDecimal.valueOf(min), BigDecimal.valueOf(max), null, false);
    }

    private static Field t(String key, String label) {
        return new Field(key, label, Type.TEXT, null, null, null, null, false);
    }

    private static Field l(String key, String label) {
        return new Field(key, label, Type.LONG, null, null, null, null, false);
    }

    private static Field c(String key, String label, String... choices) {
        return new Field(key, label, Type.CHOICE, null, null, null, List.of(choices), false);
    }

    private static Field y(String key, String label) {
        return new Field(key, label, Type.YESNO, null, null, null, null, false);
    }

    private static Field d(String key, String label) {
        return new Field(key, label, Type.DATE, null, null, null, null, false);
    }

    private static Field must(Field f) {
        return new Field(f.key, f.label, f.type, f.unit, f.min, f.max, f.choices, true);
    }

    private static final String MATERNITY = "maternity.care", FERTILITY = "fertility.care", LAB = "fertility.lab";
    private static final String[] URINE = {"Negative", "Trace", "+", "++", "+++"}, PRESENTING = {"Head", "Breech", "Shoulder", "Changing", "Not felt yet"}, LIQUOR = {"Membranes whole", "Clear", "Stained with meconium", "Blood stained", "None"};

    private static Field systolic() {
        return n("systolic", "Blood pressure, upper", "mmHg", 30, 300);
    }

    private static Field diastolic() {
        return n("diastolic", "Blood pressure, lower", "mmHg", 10, 200);
    }

    public static final List<Form> ALL = List.of(
            new Form("ANTENATAL", "Antenatal visit", "PREGNANCY", MATERNITY, false, null, List.of(systolic(), diastolic(), n("weight", "Weight", "kg", 20, 350), n("fundal", "Height of the womb", "cm", 5, 60), n("fetalHeart", "Baby's heart rate", "/min", 30, 260),
                    c("presentation", "Presenting part", PRESENTING), c("movements", "Baby's movements", "Felt", "Less than before", "Not felt", "Too early"), c("protein", "Protein in urine", URINE), c("glucose", "Sugar in urine", URINE), c("swelling", "Swelling", "None", "Feet", "Hands and face", "All over"),
                    n("pcv", "PCV", "%", 5, 70), l("complaint", "What she reports"), l("findings", "Findings"), l("plan", "Advice and plan"))),
            new Form("OBSTETRIC_SCAN", "Pregnancy scan", "PREGNANCY", MATERNITY, false, null, List.of(n("babies", "Number of babies", null, 0, 9), n("weeks", "Size by scan, weeks", "weeks", 3, 44), n("days", "And days", "days", 0, 6), n("fetalHeart", "Baby's heart rate", "/min", 30, 260), c("presentation", "Presenting part", PRESENTING),
                    t("placenta", "Placenta"), t("liquor", "Fluid round the baby"), n("weight", "Estimated weight", "g", 1, 8000), must(l("report", "Report")))),
            new Form("LABOUR_START", "Start of labour", "PREGNANCY", MATERNITY, false, null, List.of(must(c("onset", "How labour began", "By itself", "Induced", "Not in labour, planned caesarean")), c("membranes", "Waters", "Whole", "Broken"), d("membranesOn", "Waters broke on"), t("presentation", "Presenting part"), l("reason", "Reason, if induced or planned"), l("plan", "Plan"))),
            new Form("LABOUR_CHECK", "Labour check", "PREGNANCY", MATERNITY, false, null, List.of(n("dilation", "Neck of the womb open", "cm", 0, 10), n("descent", "Head above the brim", "fifths", 0, 5), n("contractions", "Contractions in 10 minutes", null, 0, 10), n("lasting", "Each lasting", "seconds", 0, 180), n("fetalHeart", "Baby's heart rate", "/min", 30, 260),
                    c("liquor", "Waters", LIQUOR), c("moulding", "Moulding", "None", "+", "++", "+++"), systolic(), diastolic(), n("pulse", "Pulse", "/min", 20, 250), n("temperature", "Temperature", "°C", 30, 44), n("urine", "Urine passed", "ml", 0, 3000), t("medicines", "Medicines and fluids"), l("note", "Note"))),
            new Form("DELIVERY", "Birth", "PREGNANCY", MATERNITY, false, null, List.of(must(c("mode", "How the baby was born", "Normal birth", "Vacuum", "Forceps", "Assisted breech", "Planned caesarean", "Emergency caesarean")), c("placenta", "Placenta", "Complete", "Not complete", "Removed by hand"), n("bloodLoss", "Blood lost", "ml", 0, 10000),
                    c("perineum", "Perineum", "Whole", "First-degree tear", "Second-degree tear", "Third-degree tear", "Fourth-degree tear", "Episiotomy", "Not applicable"), t("anaesthesia", "Anaesthesia"), t("medicines", "Medicines given"), t("attendants", "Who attended"), l("problems", "Problems"), l("note", "Note"))),
            new Form("POSTNATAL_MOTHER", "Mother's check after birth", "PREGNANCY", MATERNITY, false, null, List.of(systolic(), diastolic(), n("pulse", "Pulse", "/min", 20, 250), n("temperature", "Temperature", "°C", 30, 44), c("womb", "Womb", "Firm", "Soft", "Tender"), c("bleeding", "Bleeding", "Normal", "Heavy", "Bad smell", "Stopped"), t("wound", "Wound or stitches"),
                    c("breasts", "Breasts", "Comfortable", "Engorged", "Sore", "Infected"), t("feeding", "Feeding"), t("mood", "Mood"), t("familyPlanning", "Family planning discussed"), l("note", "Findings and plan"))),
            new Form("POSTNATAL_BABY", "Baby's check after birth", "PREGNANCY", MATERNITY, false, null, List.of(n("baby", "Baby number", null, 1, 9), n("weight", "Weight", "g", 100, 9000), n("temperature", "Temperature", "°C", 30, 44), n("breathing", "Breathing rate", "/min", 5, 150), c("feeding", "Feeding", "Breast", "Breast and formula", "Formula", "Poor", "Tube"),
                    c("cord", "Cord", "Clean", "Red", "Discharge", "Fallen off"), c("skin", "Skin colour", "Normal", "Yellow", "Pale", "Blue"), y("passedUrine", "Passed urine"), y("passedStool", "Passed stool"), l("note", "Findings and plan"))),

            new Form("GYNAE_HISTORY", "Gynaecology history", "PATIENT", MATERNITY, false, null, List.of(n("firstPeriod", "Age at first period", "years", 6, 25), d("lastPeriod", "Last period began"), n("cycle", "Days from one period to the next", "days", 10, 200), n("bleeding", "Days of bleeding", "days", 1, 60), c("regular", "Periods", "Regular", "Irregular", "Stopped"),
                    c("pain", "Pain with periods", "None", "Mild", "Moderate", "Severe"), c("flow", "Flow", "Light", "Normal", "Heavy"), n("pregnancies", "Times pregnant", null, 0, 30), n("births", "Births", null, 0, 25), t("contraception", "Contraception now"), l("surgery", "Operations"), l("note", "Other history"))),
            new Form("GYNAE_SCAN", "Pelvic scan", "PATIENT", MATERNITY, false, null, List.of(c("route", "Scan", "Through the abdomen", "Through the vagina"), t("womb", "Womb"), n("endometrium", "Lining of the womb", "mm", 0, 60), t("rightOvary", "Right ovary"), t("leftOvary", "Left ovary"), must(l("report", "Report")))),
            new Form("CERVICAL_SCREEN", "Cervical screening", "PATIENT", MATERNITY, false, null, List.of(must(c("test", "Test", "Smear", "HPV test", "Looking with acetic acid", "Colposcopy")), t("result", "Result"), l("plan", "Plan"))),
            new Form("CONTRACEPTION", "Family planning", "PATIENT", MATERNITY, false, null, List.of(must(c("action", "What was done", "Started", "Continued", "Changed", "Removed or stopped")), must(t("method", "Method")), t("batch", "Batch number"), d("until", "Lasts until"), l("note", "Counselling and note"))),
            new Form("GYNAE_PROCEDURE", "Gynaecology procedure", "PATIENT", MATERNITY, false, null, List.of(must(t("name", "Procedure")), t("anaesthesia", "Anaesthesia"), must(l("findings", "Findings")), l("plan", "Plan"))),

            new Form("SEMEN", "Semen analysis", "FILE", LAB, false, null, List.of(t("abstinence", "Days since last ejaculation"), n("volume", "Volume", "ml", 0, 30), n("count", "Concentration", "million/ml", 0, 1000), n("motility", "Moving", "%", 0, 100), n("progressive", "Moving forward", "%", 0, 100), n("normal", "Normal shape", "%", 0, 100), l("note", "Comment"))),
            new Form("FERTILITY_TEST", "Fertility test", "FILE", FERTILITY, false, null, List.of(must(t("name", "Test")), must(l("report", "Result")))),
            new Form("FOLLICLE_SCAN", "Follicle scan", "CYCLE", FERTILITY, false, "MONITORING", List.of(t("right", "Right follicles, mm"), t("left", "Left follicles, mm"), n("endometrium", "Lining of the womb", "mm", 0, 60), n("oestradiol", "Oestradiol", "pg/mL", 0, 50000), n("lh", "LH", "IU/L", 0, 500), n("progesterone", "Progesterone", "ng/mL", 0, 300),
                    l("medicines", "Medicines and doses until the next scan"), l("plan", "Plan"))),
            new Form("TRIGGER", "Trigger injection", "CYCLE", FERTILITY, false, "TRIGGERED", List.of(must(t("medicine", "Medicine and dose")), l("note", "Note"))),
            new Form("EGG_COLLECTION", "Egg collection", "CYCLE", FERTILITY, true, "COLLECTED", List.of(n("follicles", "Follicles drained", null, 0, 100), must(n("eggs", "Eggs collected", null, 0, 100)), t("anaesthesia", "Anaesthesia"), l("problems", "Problems"), l("note", "Note"))),
            new Form("INSEMINATION", "Insemination in the womb", "CYCLE", FERTILITY, true, "TRANSFERRED", List.of(n("volume", "Volume", "ml", 0, 10), n("moving", "Moving sperm", "million", 0, 1000), l("note", "Note"))),
            new Form("FERTILISATION", "Fertilisation check", "CYCLE", LAB, true, "LABORATORY", List.of(must(c("method", "Method", "IVF", "ICSI", "Both")), n("mature", "Mature eggs", null, 0, 100), must(n("treated", "Eggs inseminated or injected", null, 0, 100)), must(n("fertilised", "Fertilised normally", null, 0, 100)), l("note", "Note"))),
            new Form("TRANSFER", "Embryo transfer", "CYCLE", FERTILITY, true, "TRANSFERRED", List.of(n("endometrium", "Lining of the womb", "mm", 0, 60), c("ease", "How it went", "Easy", "Difficult"), t("catheter", "Catheter"), t("doneBy", "Done by"), l("medicines", "Support medicines"), l("note", "Note"))),
            new Form("PREGNANCY_TEST", "Pregnancy test", "CYCLE", FERTILITY, false, "TESTED", List.of(must(c("result", "Result", "Positive", "Negative", "Not certain")), n("hcg", "Beta hCG", "mIU/mL", 0, 1000000), l("note", "Note"))),
            new Form("EARLY_SCAN", "Early pregnancy scan", "CYCLE", FERTILITY, false, "TESTED", List.of(n("sacs", "Sacs", null, 0, 9), n("heartbeats", "Heartbeats seen", null, 0, 9), must(l("report", "Report")))));

    private static final Map<String, Form> BY_KIND = ALL.stream().collect(Collectors.toMap(Form::kind, Function.identity()));

    public static Form of(String kind) {
        Form f = BY_KIND.get(kind);
        if (f == null) throw ApiException.badRequest("KIND", "That kind of entry does not exist.");
        return f;
    }

    public static List<Form> belongingTo(String... of) {
        return ALL.stream().filter(f -> Arrays.asList(of).contains(f.of())).toList();
    }

    /** Puts the form's own words in place of the codes in a row of the patient's history. */
    public static void describe(com.inventrypro.common.Row r) {
        Form f = of(r.str("title"));
        r.put("title", f.label());
        String d = r.str("detail");
        if (d != null) for (Field x : f.fields()) d = d.replaceAll("(^|, )" + x.key() + " ", "$1" + java.util.regex.Matcher.quoteReplacement(x.label()) + " ");
        r.put("detail", d);
    }

    /** The entry as it is kept: known fields only, each of its own type and in the form's order. */
    public static Map<String, Object> clean(Form form, Map<String, Object> given) {
        Map<String, Object> in = given == null ? Map.of() : given, out = new LinkedHashMap<>();
        for (String k : in.keySet()) if (form.fields().stream().noneMatch(f -> f.key().equals(k))) throw ApiException.badRequest("FIELD", "“" + k + "” is not part of this form.");
        for (Field f : form.fields()) {
            Object v = value(f, in.get(f.key()));
            if (v != null) out.put(f.key(), v);
            else if (f.required()) throw ApiException.rule("REQUIRED", "Fill in “" + f.label() + "”.");
        }
        if (out.isEmpty()) throw ApiException.rule("EMPTY", "Fill in at least one thing.");
        return out;
    }

    private static Object value(Field f, Object v) {
        if (v == null || v instanceof String s && s.isBlank()) return null;
        String s = String.valueOf(v).trim();
        switch (f.type()) {
            case NUMBER -> {
                BigDecimal n;
                try {
                    n = new BigDecimal(s);
                } catch (NumberFormatException e) {
                    throw ApiException.rule("NUMBER", "“" + f.label() + "” must be a number.");
                }
                if (n.compareTo(f.min()) < 0 || n.compareTo(f.max()) > 0 || n.scale() > 4) throw ApiException.rule("OUT_OF_RANGE", "Check “" + f.label() + "”: " + s + " does not look right.");
                return n;
            }
            case YESNO -> {
                if (!s.equals("true") && !s.equals("false")) throw ApiException.rule("YES_OR_NO", "Answer yes or no to “" + f.label() + "”.");
                return Boolean.valueOf(s);
            }
            case DATE -> {
                try {
                    return LocalDate.parse(s).toString();
                } catch (java.time.DateTimeException e) {
                    throw ApiException.rule("DATE", "Check the date in “" + f.label() + "”.");
                }
            }
            case CHOICE -> {
                if (!f.choices().contains(s)) throw ApiException.rule("CHOICE", "Choose one of the answers for “" + f.label() + "”.");
                return s;
            }
            default -> {
                int most = f.type() == Type.LONG ? 4000 : 300;
                if (s.length() > most) throw ApiException.rule("TOO_LONG", "“" + f.label() + "” can have up to " + most + " letters.");
                return s;
            }
        }
    }
}
