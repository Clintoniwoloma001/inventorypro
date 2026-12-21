package com.inventrypro.documents;

/** Paper sizes, portrait dimensions in millimetres. Thermal rolls have a width and continuous length. */
public enum PaperSize {
    A0("A0", 841, 1189), A1("A1", 594, 841), A2("A2", 420, 594), A3("A3", 297, 420), A4("A4", 210, 297), A5("A5", 148, 210),
    A6("A6", 105, 148), A7("A7", 74, 105),
    LETTER("Letter", 215.9, 279.4), LEGAL("Legal", 215.9, 355.6), EXECUTIVE("Executive", 184.15, 266.7),
    LEDGER("Ledger", 431.8, 279.4), TABLOID("Tabloid", 279.4, 431.8),
    THERMAL_57("57 mm thermal roll", 57, 0), THERMAL_58("58 mm thermal roll", 58, 0), THERMAL_76("76 mm thermal roll", 76, 0),
    THERMAL_80("80 mm thermal roll", 80, 0),
    CUSTOM("Custom size", 0, 0);

    public final String label;
    public final double widthMm;
    /** 0 for continuous rolls. */
    public final double heightMm;

    PaperSize(String label, double widthMm, double heightMm) {
        this.label = label;
        this.widthMm = widthMm;
        this.heightMm = heightMm;
    }

    public boolean thermal() {
        return name().startsWith("THERMAL_");
    }
}
