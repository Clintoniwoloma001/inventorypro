package com.inventrypro.documents;

import com.inventrypro.common.Row;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.inventrypro.documents.Doc.Block;
import static com.inventrypro.documents.Doc.Column;
import static com.inventrypro.documents.Doc.Line;
import static com.inventrypro.documents.Doc.Party;

/**
 * The business documents, as blocks. Built from the records on the server (never from what a browser sends), so a
 * receipt or invoice always shows what was actually sold. Which details appear follows the business's print settings.
 */
public final class DocumentTemplates {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", Locale.UK);

    private DocumentTemplates() {}

    // ------------------------------------------------------------------ formatting

    record Fmt(String symbol, ZoneId zone) {
        static Fmt of(Row org, String timezone) {
            String c = org.str("currency") == null ? "NGN" : org.str("currency");
            String s = switch (c) { case "NGN" -> "₦"; case "USD" -> "$"; case "GBP" -> "£"; case "EUR" -> "€"; case "GHS" -> "GH₵"; case "KES" -> "KSh "; default -> c + " "; };
            return new Fmt(s, ZoneId.of(timezone == null ? "Africa/Lagos" : timezone));
        }

        String money(Object v) {
            BigDecimal d = v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
            DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.UK));
            return (d.signum() < 0 ? "−" : "") + symbol + f.format(d.abs());
        }

        String qty(Object v) {
            BigDecimal d = v == null ? BigDecimal.ZERO : new BigDecimal(v.toString()).stripTrailingZeros();
            return d.scale() <= 0 ? d.setScale(0).toPlainString() : d.toPlainString();
        }

        String day(LocalDate d) {
            return d == null ? "" : DAY.format(d);
        }

        String time(Instant i) {
            return i == null ? "" : TIME.format(i.atZone(zone));
        }
    }

    static Doc.Business business(Row org) {
        List<String> lines = new ArrayList<>();
        String address = Stream.of(org.str("addressLine"), org.str("city"), org.str("state")).filter(s -> s != null && !s.isBlank()).collect(Collectors.joining(", "));
        if (!address.isBlank()) lines.add(address);
        String contact = Stream.of(org.str("phone"), org.str("email")).filter(s -> s != null && !s.isBlank()).collect(Collectors.joining(" · "));
        if (!contact.isBlank()) lines.add(contact);
        List<String> tax = new ArrayList<>();
        if (org.str("taxIdentificationNumber") != null) tax.add("TIN: " + org.str("taxIdentificationNumber"));
        if (org.bool("vatRegistered") && org.str("vatRegistrationNumber") != null) tax.add("VAT No: " + org.str("vatRegistrationNumber"));
        if (!tax.isEmpty()) lines.add(String.join(" · ", tax));
        String name = org.str("legalName") != null && !org.str("legalName").isBlank() ? org.str("legalName") : org.str("name");
        return new Doc.Business(name, lines);
    }

    private static String method(String m) {
        return switch (m == null ? "" : m) { case "BANK_TRANSFER" -> "Transfer"; case "CASH" -> "Cash"; case "CARD" -> "Card"; case "CHEQUE" -> "Cheque"; default -> m; };
    }

    private static List<String> kv(String k, String v) {
        return List.of(k, v == null ? "" : v);
    }

    private static List<String> total(String k, String v, String style) {
        return List.of(k, v, style == null ? "" : style);
    }

    @SuppressWarnings("unchecked")
    private static List<Row> list(Row r, String key) {
        Object v = r.get(key);
        return v instanceof List<?> l ? (List<Row>) l : List.of();
    }

    // ------------------------------------------------------------------ receipt

    public static Doc receipt(Row s, Row org, PrintSettings.Receipt o, String footer, Fmt f) {
        boolean detailed = !"COMPACT".equals(o.layout());
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        if (s.str("receiptNo") != null) meta.add(kv("Receipt", s.str("receiptNo")));
        meta.add(kv("Invoice", s.str("invoiceNo")));
        meta.add(kv("Date", f.time(s.instant("createdAt"))));
        if (detailed) meta.add(kv("Branch", s.str("branchName")));
        if (o.showCashier()) meta.add(kv("Cashier", s.str("cashierName")));
        if (o.showCustomer()) meta.add(kv("Customer", s.str("customerName") == null ? "Walk-in customer" : s.str("customerName")));
        blocks.add(Block.of("header").label("INVOICE".equals(s.str("channel")) ? "INVOICE" : "SALES RECEIPT").rows(meta));
        if ("CANCELLED".equals(s.str("status"))) blocks.add(Block.of("stamp").text("CANCELLED").tone("red"));

        List<Line> lines = new ArrayList<>();
        for (Row l : list(s, "lines")) {
            String name = l.str("productName") + (o.showItemDetails() ? "\n" + Stream.of(l.str("sku"), l.str("barcode")).filter(Objects::nonNull).collect(Collectors.joining(" · ")) : "");
            String detail = f.qty(l.get("quantity")) + " " + l.str("unitCode") + " × " + f.money(l.get("unitPrice"))
                    + (l.dec("discountAmount").signum() > 0 ? " − " + f.money(l.get("discountAmount")) : "");
            BigDecimal amount = l.dec("netAmount").add(l.bool("taxInclusive") ? l.dec("taxAmount") : BigDecimal.ZERO);
            lines.add(new Line(List.of(name, detail, f.money(amount)), null));
        }
        blocks.add(Block.of("table").table(List.of(Column.main("Item", 6), Column.left("Qty × price", 4), Column.right("Amount", 3)), lines));

        List<List<String>> totals = new ArrayList<>();
        totals.add(total("Subtotal", f.money(s.dec("netTotal").add(s.dec("discountTotal"))), null));
        if (s.dec("discountTotal").signum() > 0) totals.add(total("Discount", "−" + f.money(s.get("discountTotal")), null));
        if (s.dec("taxTotal").signum() > 0) {
            totals.add(o.showTaxBreakdown() ? total("VAT", f.money(s.get("taxTotal")), null) : total("VAT included", "", "muted"));
        }
        totals.add(total("TOTAL", f.money(s.get("total")), "grand"));
        blocks.add(Block.of("totals").rows(totals));

        List<List<String>> pays = new ArrayList<>();
        if (o.showPaymentMethods()) {
            for (Row p : list(s, "payments")) {
                if (!"POSTED".equals(p.str("status")) && !"REVERSED".equals(p.str("status"))) continue;
                String ref = o.showReference() && p.str("reference") != null ? " (" + p.str("reference") + ")" : "";
                pays.add(total(method(p.str("method")) + ref, f.money(p.get("amount")), null));
            }
        }
        if (s.dec("amountTendered").compareTo(s.dec("paidAtSale")) > 0) pays.add(total("Cash given", f.money(s.get("amountTendered")), null));
        if (s.dec("changeGiven").signum() > 0) pays.add(total("Change", f.money(s.get("changeGiven")), "bold"));
        if (s.dec("balance").signum() > 0 && !"CANCELLED".equals(s.str("status"))) {
            pays.add(total("Balance due", f.money(s.get("balance")), "due"));
            if (s.date("dueDate") != null) pays.add(total("Due by", f.day(s.date("dueDate")), null));
        }
        if (!pays.isEmpty()) blocks.add(Block.of("totals").rows(pays));
        if (o.showBarcode()) blocks.add(Block.of("barcode").text(s.str("invoiceNo")));
        if (o.showQr()) blocks.add(Block.of("qr").text(org.str("name") + " | " + s.str("invoiceNo") + " | " + f.money(s.get("total")) + " | " + f.time(s.instant("createdAt"))));
        blocks.add(Block.of("center").text((footer == null || footer.isBlank() ? "Thank you for your patronage!" : footer) + (detailed ? "\nGoods sold in good condition." : "")));
        return new Doc("RECEIPT", "Receipt " + (s.str("receiptNo") == null ? s.str("invoiceNo") : s.str("receiptNo")), null, s.str("invoiceNo"), blocks, null);
    }

    // ------------------------------------------------------------------ invoice

    public static Doc invoice(Row s, Row org, PrintSettings.Invoice o, String terms, Fmt f) {
        String title = org.bool("vatRegistered") ? "TAX INVOICE" : "INVOICE";
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        meta.add(kv("Invoice no.", s.str("invoiceNo")));
        meta.add(kv("Date", f.day(s.date("saleDate"))));
        if (s.date("dueDate") != null) meta.add(kv("Due date", f.day(s.date("dueDate"))));
        meta.add(kv("Branch", s.str("branchName")));
        blocks.add(Block.of("header").label(title).rows(meta).text(s.str("invoiceNo")));
        List<String> bill = Stream.of(Stream.of(s.str("customerAddress"), s.str("customerCity"), s.str("customerState")).filter(Objects::nonNull).collect(Collectors.joining(", ")),
                s.str("customerPhone"), s.str("customerEmail"), s.str("customerTin") == null ? null : "TIN: " + s.str("customerTin")).filter(x -> x != null && !x.isBlank()).toList();
        String status = "CANCELLED".equals(s.str("status")) ? "Cancelled" : s.dec("balance").signum() <= 0 ? "Paid" : "OVERDUE".equals(s.str("paymentStatus")) ? "Overdue" : "Awaiting payment";
        blocks.add(Block.of("parties").parties(List.of(new Party("Bill to", s.str("customerName") == null ? "Walk-in customer" : s.str("customerName"), bill),
                new Party("Status", status, List.of("Prepared by " + (s.str("cashierName") == null ? "" : s.str("cashierName")))))));
        if ("CANCELLED".equals(s.str("status"))) blocks.add(Block.of("stamp").text("CANCELLED").tone("red"));
        else if (s.dec("balance").signum() <= 0) blocks.add(Block.of("stamp").text("PAID").tone("green"));

        List<Line> lines = new ArrayList<>();
        int i = 1;
        for (Row l : list(s, "lines")) {
            String vat = l.dec("taxRate").signum() > 0 ? l.dec("taxRate").stripTrailingZeros().toPlainString() + "%" : "STANDARD".equals(l.str("taxTreatment")) ? "0%" : titleCase(l.str("taxTreatment"));
            lines.add(new Line(List.of(String.valueOf(i++), l.str("productName") + "\n" + l.str("sku"), f.qty(l.get("quantity")) + " " + l.str("unitCode"),
                    f.money(l.get("unitPrice")), l.dec("discountAmount").signum() > 0 ? f.money(l.get("discountAmount")) : "—", vat, f.money(l.get("netAmount"))), null));
        }
        blocks.add(Block.of("table").table(List.of(Column.left("#", 1), Column.main("Item", 9), Column.right("Qty", 3), Column.right("Unit price", 4),
                Column.right("Discount", 3), Column.right("VAT", 2), Column.right("Amount", 4)), lines));
        List<List<String>> totals = new ArrayList<>();
        totals.add(total("Subtotal", f.money(s.dec("netTotal").add(s.dec("discountTotal"))), null));
        if (s.dec("discountTotal").signum() > 0) totals.add(total("Discount", "−" + f.money(s.get("discountTotal")), null));
        totals.add(total("Net amount", f.money(s.get("netTotal")), null));
        totals.add(total("VAT", f.money(s.get("taxTotal")), null));
        totals.add(total("Total", f.money(s.get("total")), "grand"));
        for (Row p : list(s, "payments")) {
            if ("POSTED".equals(p.str("status"))) totals.add(total("Paid " + f.day(p.date("paymentDate")) + " · " + method(p.str("method")), "−" + f.money(p.get("amount")), "muted"));
        }
        if (!"CANCELLED".equals(s.str("status"))) totals.add(total("Balance due", f.money(s.get("balance")), "due"));
        blocks.add(Block.of("totals").rows(totals));
        if (o.showBankDetails() && org.str("bankDetails") != null) blocks.add(Block.of("text").label("Payment details").text(org.str("bankDetails")));
        String notes = Stream.of(s.str("notes"), o.showTerms() ? terms : null).filter(x -> x != null && !x.isBlank()).collect(Collectors.joining("\n\n"));
        if (!notes.isBlank()) blocks.add(Block.of("text").label("Terms and notes").text(notes));
        if (o.signature()) blocks.add(Block.of("signature").rows(List.of(List.of(o.signatureLabel()), List.of("Customer's signature"))));
        return new Doc("INVOICE", title + " " + s.str("invoiceNo"), null, s.str("invoiceNo"), blocks, null);
    }

    // ------------------------------------------------------------------ results and reports for the patient

    private static List<Block> patientTop(Row d, String title, Fmt f) {
        List<Block> b = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>(List.of(kv("Number", d.str("documentNo")), kv("Ready", f.time(d.instant("readyAt")))));
        b.add(Block.of("header").label(title).rows(meta));
        List<List<String>> who = new ArrayList<>(List.of(kv("Patient", d.str("patientName")), kv("Patient no.", d.str("patientNo"))));
        if (d.date("dateOfBirth") != null) who.add(kv("Date of birth", f.day(d.date("dateOfBirth"))));
        if (d.str("sex") != null) who.add(kv("Sex", d.str("sex").charAt(0) + d.str("sex").substring(1).toLowerCase()));
        b.add(Block.of("kv").rows(who));
        return b;
    }

    static Doc labResult(Row d, List<Row> tests, Fmt f) {
        List<Block> blocks = patientTop(d, "LABORATORY RESULT", f);
        if (d.str("doctor") != null) blocks.add(Block.of("kv").rows(List.of(kv("Asked for by", d.str("doctor")))));
        for (Row t : tests) {
            blocks.add(Block.of("heading").text(t.str("testName")));
            List<Line> lines = new ArrayList<>();
            for (com.fasterxml.jackson.databind.JsonNode r : (com.fasterxml.jackson.databind.JsonNode) t.get("results")) {
                String unit = r.path("unit").asText("").replace("null", ""), flag = r.path("flag").isTextual() ? r.path("flag").asText() : null;
                boolean low = r.path("low").isNumber(), high = r.path("high").isNumber();
                String range = low && high ? f.qty(r.get("low").decimalValue()) + " to " + f.qty(r.get("high").decimalValue()) : low ? "from " + f.qty(r.get("low").decimalValue()) : high ? "up to " + f.qty(r.get("high").decimalValue()) : "";
                lines.add(new Line(List.of(r.path("label").asText(), (r.path("value").asText() + " " + unit).trim(), range, flag == null ? "" : flag.equals("LOW") ? "Low" : "High"), flag == null ? null : "BOLD"));
            }
            blocks.add(Block.of("table").table(List.of(Column.main("Test", 5), Column.left("Result", 3), Column.left("Laboratory's range", 3), Column.left("", 1)), lines));
            List<List<String>> by = new ArrayList<>();
            if (t.str("specimen") != null) by.add(kv("Specimen", t.str("specimen") + ", " + t.str("specimenNo") + ", taken " + f.time(t.instant("collectedAt"))));
            if (t.str("interpretation") != null) by.add(kv("Interpretation", t.str("interpretation")));
            if (t.str("comments") != null) by.add(kv("Comments", t.str("comments")));
            by.add(kv("Checked and released by", t.str("verifiedByName") + ", " + f.time(t.instant("verifiedAt"))));
            if (t.integer("versionNo") > 1) by.add(kv("Note", "This is a corrected result (version " + t.integer("versionNo") + "). It replaces the earlier one."));
            blocks.add(Block.of("kv").rows(by));
        }
        blocks.add(Block.of("center").text("Please discuss these results with your doctor."));
        return new Doc("REPORT", "Laboratory result " + d.str("documentNo"), null, d.str("documentNo"), blocks, null);
    }

    static Doc scanReport(Row d, Row r, Fmt f) {
        List<Block> blocks = patientTop(d, "REPORT", f);
        List<List<String>> about = new ArrayList<>(List.of(kv("Examination", d.str("title"))));
        if (r.str("clinicianName") != null) about.add(kv("Asked for by", r.str("clinicianName")));
        if (r.str("indication") != null) about.add(kv("Reason", r.str("indication")));
        blocks.add(Block.of("kv").rows(about));
        blocks.add(Block.of("heading").text("Findings"));
        blocks.add(Block.of("text").text(r.str("findings")));
        if (r.str("conclusion") != null) {
            blocks.add(Block.of("heading").text("Conclusion"));
            blocks.add(Block.of("text").text(r.str("conclusion")));
        }
        List<List<String>> by = new ArrayList<>(List.of(kv("Reported by", r.str("authorName") + ", " + f.time(r.instant("createdAt")))));
        if (r.integer("versionNo") > 1) by.add(kv("Note", "This is a corrected report (version " + r.integer("versionNo") + "). It replaces the earlier one."));
        blocks.add(Block.of("kv").rows(by));
        blocks.add(Block.of("center").text("Please discuss this report with your doctor."));
        return new Doc("REPORT", "Report " + d.str("documentNo"), null, d.str("documentNo"), blocks, null);
    }

    static Doc payslip(Row l, Fmt f) {
        List<Block> blocks = new ArrayList<>();
        blocks.add(Block.of("header").label("PAYSLIP").rows(List.of(kv("Month", java.time.format.DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK).format(l.date("month"))), kv("Payroll", l.str("runNo")))));
        List<List<String>> who = new ArrayList<>(List.of(kv("Name", l.str("employeeName")), kv("Staff ID", l.str("employeeNo"))));
        if (l.str("jobTitle") != null) who.add(kv("Job", l.str("jobTitle")));
        if (l.str("departmentName") != null) who.add(kv("Department", l.str("departmentName")));
        if (l.str("accountNo") != null) who.add(kv("Paid to", (l.str("bankName") == null ? "" : l.str("bankName") + " ") + "•••" + l.str("accountNo").substring(Math.max(0, l.str("accountNo").length() - 4))));
        blocks.add(Block.of("kv").rows(who));
        List<Line> earn = new ArrayList<>(List.of(new Line(List.of("Basic salary", f.money(l.get("basic"))), null)));
        for (com.fasterxml.jackson.databind.JsonNode a : (com.fasterxml.jackson.databind.JsonNode) l.get("allowances")) earn.add(new Line(List.of(a.path("name").asText(), f.money(a.path("amount").decimalValue())), null));
        blocks.add(Block.of("table").table(List.of(Column.main("Earnings", 6), Column.right("Amount", 3)), earn));
        List<Line> less = new ArrayList<>();
        if (l.dec("tax").signum() > 0) less.add(new Line(List.of("PAYE tax", f.money(l.get("tax"))), null));
        if (l.dec("pensionEmployee").signum() > 0) less.add(new Line(List.of("Pension (your part)", f.money(l.get("pensionEmployee"))), null));
        if (l.dec("loan").signum() > 0) less.add(new Line(List.of("Loan repayment", f.money(l.get("loan"))), null));
        for (com.fasterxml.jackson.databind.JsonNode a : (com.fasterxml.jackson.databind.JsonNode) l.get("deductions")) less.add(new Line(List.of(a.path("name").asText(), f.money(a.path("amount").decimalValue())), null));
        if (!less.isEmpty()) blocks.add(Block.of("table").table(List.of(Column.main("Deductions", 6), Column.right("Amount", 3)), less));
        blocks.add(Block.of("totals").rows(List.of(total("Gross pay", f.money(l.get("gross")), null), total("Deductions", "−" + f.money(l.dec("gross").subtract(l.dec("net"))), null), total("NET PAY", f.money(l.get("net")), "grand"))));
        if (l.dec("pensionEmployer").signum() > 0) blocks.add(Block.of("text").text("The hospital also pays " + f.money(l.get("pensionEmployer")) + " into your pension."));
        return new Doc("REPORT", "Payslip " + l.str("runNo"), null, l.str("runNo"), blocks, null);
    }

    // ------------------------------------------------------------------ patient bills

    /** The patient's name and number, what was billed and the final amount. */
    public static Doc patientReceipt(Row b, Row org, PrintSettings.Receipt o, String footer, Fmt f) {
        List<Block> blocks = new ArrayList<>();
        List<Row> paid = list(b, "payments").stream().filter(p -> "POSTED".equals(p.str("status"))).toList();
        List<List<String>> meta = new ArrayList<>();
        if (!paid.isEmpty()) meta.add(kv("Receipt", paid.stream().map(p -> p.str("receiptNo")).collect(Collectors.joining(", "))));
        meta.add(kv("Bill", b.str("billNo")));
        meta.add(kv("Date", f.time(paid.isEmpty() ? b.instant("createdAt") : paid.get(paid.size() - 1).instant("createdAt"))));
        meta.add(kv("Patient", b.str("patientName")));
        meta.add(kv("Patient no.", b.str("patientNo")));
        if (b.str("payerName") != null) meta.add(kv("Payer", b.str("payerName")));
        if (o.showCashier()) meta.add(kv("Served by", paid.isEmpty() ? b.str("createdByName") : paid.get(paid.size() - 1).str("receivedByName")));
        blocks.add(Block.of("header").label(paid.isEmpty() ? "PATIENT BILL" : "PATIENT RECEIPT").rows(meta));
        if ("CANCELLED".equals(b.str("status"))) blocks.add(Block.of("stamp").text("CANCELLED").tone("red"));
        List<Line> lines = new ArrayList<>();
        for (Row l : list(b, "lines")) lines.add(new Line(List.of(l.str("description"), f.qty(l.get("quantity")) + (l.str("unitCode") == null ? "" : " " + l.str("unitCode")) + " × " + f.money(l.get("unitPrice")), f.money(l.get("amount"))), null));
        blocks.add(Block.of("table").table(List.of(Column.main("Item", 6), Column.left("Qty × price", 4), Column.right("Amount", 3)), lines));
        List<List<String>> totals = new ArrayList<>();
        if (b.dec("discount").signum() > 0) {
            totals.add(total("Subtotal", f.money(b.get("subtotal")), null));
            totals.add(total("Discount", "−" + f.money(b.get("discount")), null));
        }
        totals.add(total("TOTAL", f.money(b.get("total")), "grand"));
        for (Row p : paid) {
            totals.add(total(method(p.str("method")) + (o.showReference() && p.str("reference") != null ? " (" + p.str("reference") + ")" : ""), f.money(p.get("amount")), null));
            if (p.dec("tendered") != null && p.dec("tendered").compareTo(p.dec("amount")) > 0) {
                totals.add(total("Cash given", f.money(p.get("tendered")), null));
                totals.add(total("Change", f.money(p.dec("tendered").subtract(p.dec("amount"))), "bold"));
            }
        }
        if (b.dec("balance").signum() > 0 && !"CANCELLED".equals(b.str("status"))) totals.add(total("Balance due", f.money(b.get("balance")), "due"));
        blocks.add(Block.of("totals").rows(totals));
        if (o.showBarcode()) blocks.add(Block.of("barcode").text(b.str("billNo")));
        blocks.add(Block.of("center").text(footer == null || footer.isBlank() ? "Thank you. We wish you good health." : footer));
        return new Doc("RECEIPT", "Receipt " + b.str("billNo"), null, b.str("billNo"), blocks, null);
    }

    public static Doc patientInvoice(Row b, Row org, PrintSettings.Invoice o, String terms, Fmt f) {
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        meta.add(kv("Invoice no.", b.str("billNo")));
        meta.add(kv("Date", f.day(b.date("billedOn"))));
        if (b.date("dueOn") != null) meta.add(kv("Due date", f.day(b.date("dueOn"))));
        if (b.str("authorisation") != null) meta.add(kv("Authorisation", b.str("authorisation")));
        blocks.add(Block.of("header").label("INVOICE").rows(meta).text(b.str("billNo")));
        List<Party> parties = new ArrayList<>();
        parties.add(new Party("Patient", b.str("patientName"), Stream.of("Patient no. " + b.str("patientNo"), b.str("patientPhone"), b.str("patientAddress")).filter(x -> x != null && !x.isBlank()).toList()));
        if (b.str("payerName") != null) parties.add(new Party("Bill to", b.str("payerName"), List.of()));
        boolean cancelled = "CANCELLED".equals(b.str("status"));
        parties.add(new Party("Status", cancelled ? "Cancelled" : b.dec("balance").signum() <= 0 ? "Paid" : "Awaiting payment", List.of("Prepared by " + b.str("createdByName"))));
        blocks.add(Block.of("parties").parties(parties));
        if (cancelled) blocks.add(Block.of("stamp").text("CANCELLED").tone("red"));
        else if (b.dec("balance").signum() <= 0) blocks.add(Block.of("stamp").text("PAID").tone("green"));
        List<Line> lines = new ArrayList<>();
        int i = 1;
        for (Row l : list(b, "lines")) lines.add(new Line(List.of(String.valueOf(i++), l.str("description"), f.qty(l.get("quantity")) + (l.str("unitCode") == null ? "" : " " + l.str("unitCode")), f.money(l.get("unitPrice")), f.money(l.get("amount"))), null));
        blocks.add(Block.of("table").table(List.of(Column.left("#", 1), Column.main("Item", 10), Column.right("Qty", 3), Column.right("Unit price", 4), Column.right("Amount", 4)), lines));
        List<List<String>> totals = new ArrayList<>();
        totals.add(total("Subtotal", f.money(b.get("subtotal")), null));
        if (b.dec("discount").signum() > 0) totals.add(total("Discount", "−" + f.money(b.get("discount")), null));
        totals.add(total("Total", f.money(b.get("total")), "grand"));
        for (Row p : list(b, "payments")) if ("POSTED".equals(p.str("status"))) totals.add(total("Paid " + f.day(p.date("paidOn")) + " · " + method(p.str("method")), "−" + f.money(p.get("amount")), "muted"));
        if (!cancelled) totals.add(total("Balance due", f.money(b.get("balance")), "due"));
        blocks.add(Block.of("totals").rows(totals));
        if (o.showBankDetails() && org.str("bankDetails") != null) blocks.add(Block.of("text").label("Payment details").text(org.str("bankDetails")));
        String notes = Stream.of(b.str("notes"), o.showTerms() ? terms : null).filter(x -> x != null && !x.isBlank()).collect(Collectors.joining("\n\n"));
        if (!notes.isBlank()) blocks.add(Block.of("text").label("Terms and notes").text(notes));
        if (o.signature()) blocks.add(Block.of("signature").rows(List.of(List.of(o.signatureLabel()), List.of("Patient or relative"))));
        return new Doc("INVOICE", "Invoice " + b.str("billNo"), null, b.str("billNo"), blocks, null);
    }

    // ------------------------------------------------------------------ purchase order and transfer note

    public static Doc purchaseOrder(Row po, Fmt f) {
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        meta.add(kv("Order no.", po.str("orderNo")));
        meta.add(kv("Date", f.day(po.date("orderDate"))));
        if (po.date("expectedDate") != null) meta.add(kv("Deliver by", f.day(po.date("expectedDate"))));
        meta.add(kv("Status", titleCase(po.str("status"))));
        blocks.add(Block.of("header").label("PURCHASE ORDER").rows(meta).text(po.str("orderNo")));
        List<String> sup = Stream.of(Stream.of(po.str("supplierAddress"), po.str("supplierCity"), po.str("supplierState")).filter(Objects::nonNull).collect(Collectors.joining(", ")),
                po.str("supplierPhone"), po.str("supplierEmail")).filter(x -> x != null && !x.isBlank()).toList();
        blocks.add(Block.of("parties").parties(List.of(new Party("Supplier", po.str("supplierName"), sup),
                new Party("Deliver to", po.str("warehouseName") + " · " + po.str("branchName"), po.str("branchAddress") == null ? List.of() : List.of(po.str("branchAddress"))))));
        List<Line> lines = new ArrayList<>();
        int i = 1;
        for (Row l : list(po, "lines")) {
            lines.add(new Line(List.of(String.valueOf(i++), l.str("productName") + "\n" + l.str("sku"), f.qty(l.get("quantity")) + " " + l.str("unitCode"),
                    f.money(l.get("unitPrice")), l.dec("taxRate") != null && l.dec("taxRate").signum() > 0 ? l.dec("taxRate").stripTrailingZeros().toPlainString() + "%" : "—",
                    f.money(l.get("netAmount"))), null));
        }
        blocks.add(Block.of("table").table(List.of(Column.left("#", 1), Column.main("Item", 10), Column.right("Qty", 3), Column.right("Unit price", 4),
                Column.right("VAT", 2), Column.right("Amount", 4)), lines));
        blocks.add(Block.of("totals").rows(List.of(total("Net amount", f.money(po.get("netTotal")), null), total("VAT", f.money(po.get("taxTotal")), null),
                total("Total", f.money(po.get("total")), "grand"))));
        if (po.str("notes") != null) blocks.add(Block.of("text").label("Notes").text(po.str("notes")));
        String auth = (po.str("approvedByName") == null ? "Awaiting approval" : po.str("approvedByName"))
                + (po.get("paymentTermsDays") != null ? "\nPayment terms: " + po.get("paymentTermsDays") + " days" : "");
        blocks.add(Block.of("text").label("Authorised by").text(auth));
        blocks.add(Block.of("text").text("Please quote the order number on your invoice and delivery note."));
        blocks.add(Block.of("signature").rows(List.of(List.of("Authorised signature"), List.of("Supplier's acknowledgement"))));
        return new Doc("PURCHASE_ORDER", "Purchase order " + po.str("orderNo"), null, po.str("orderNo"), blocks, null);
    }

    /** Until the business has checked its account, the receipt says so: an uploaded picture does not prove a payment. */
    public static Doc orderReceipt(Row s, String footer, Fmt f) {
        boolean paid = List.of("CONFIRMED", "DELIVERED").contains(s.str("status"));
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        meta.add(kv("Order", s.str("orderNo")));
        meta.add(kv("Date", f.time(s.instant("createdAt"))));
        meta.add(kv("Customer", s.str("customerName")));
        meta.add(kv("Phone", "+" + s.str("customerPhone")));
        if (s.str("deliveryAddress") != null) meta.add(kv("Deliver to", s.str("deliveryAddress")));
        blocks.add(Block.of("header").label("ORDER RECEIPT").rows(meta));
        blocks.add("CANCELLED".equals(s.str("status")) ? Block.of("stamp").text("CANCELLED").tone("red")
                : paid ? Block.of("stamp").text("PAID").tone("green") : Block.of("stamp").text("PAYMENT BEING CONFIRMED").tone("red"));
        List<Line> lines = new ArrayList<>();
        for (Row l : list(s, "lines")) {
            lines.add(new Line(List.of(l.str("name"), f.qty(l.get("quantity")) + " " + l.str("unitCode") + " × " + f.money(l.get("unitPrice")), f.money(l.get("amount"))), null));
        }
        blocks.add(Block.of("table").table(List.of(Column.main("Item", 6), Column.left("Qty × price", 4), Column.right("Amount", 3)), lines));
        blocks.add(Block.of("totals").rows(List.of(total("TOTAL", f.money(s.get("total")), "grand"))));
        blocks.add(Block.of("center").text((paid ? "" : "Payment receipt uploaded " + f.time(s.instant("proofAt")) + ". We will confirm it and call you to arrange delivery.\n")
                + (footer == null || footer.isBlank() ? "Thank you for your patronage!" : footer)));
        return new Doc("RECEIPT", "Receipt " + s.str("orderNo"), null, s.str("orderNo"), blocks, null);
    }

    public static Doc transfer(Row t, Fmt f) {
        List<Block> blocks = new ArrayList<>();
        List<List<String>> meta = new ArrayList<>();
        meta.add(kv("Transfer no.", t.str("transferNo")));
        if (t.date("dispatchedOn") != null) meta.add(kv("Sent", f.day(t.date("dispatchedOn"))));
        if (t.date("receivedOn") != null) meta.add(kv("Received", f.day(t.date("receivedOn"))));
        meta.add(kv("Status", titleCase(t.str("status"))));
        blocks.add(Block.of("header").label("STOCK TRANSFER").rows(meta).text(t.str("transferNo")));
        blocks.add(Block.of("parties").parties(List.of(new Party("From", t.str("fromName"), List.of()), new Party("To", t.str("toName"), List.of(t.str("toBranchName"))))));
        List<Line> lines = new ArrayList<>();
        int i = 1;
        for (Row l : list(t, "lines")) {
            lines.add(new Line(List.of(String.valueOf(i++), l.str("name") + "\n" + l.str("sku"),
                    l.get("requestedQuantity") == null ? "—" : f.qty(l.get("requestedQuantity")) + " " + l.str("unitCode"),
                    "REQUESTED".equals(t.str("status")) ? "—" : f.qty(l.get("quantity")) + " " + l.str("unitCode"),
                    l.get("receivedQuantity") == null ? "" : f.qty(l.get("receivedQuantity")) + " " + l.str("unitCode")), null));
        }
        blocks.add(Block.of("table").table(List.of(Column.left("#", 1), Column.main("Item", 10), Column.right("Asked for", 3), Column.right("Sent", 3),
                Column.right("Received", 3)), lines));
        if (t.str("notes") != null) blocks.add(Block.of("text").label("Notes").text(t.str("notes")));
        if (t.str("receiptNotes") != null) blocks.add(Block.of("text").label("On arrival").text(t.str("receiptNotes")));
        blocks.add(Block.of("signature").rows(List.of(List.of("Sent by" + (t.str("dispatchedByName") == null ? "" : ": " + t.str("dispatchedByName"))),
                List.of("Received by" + (t.str("receivedByName") == null ? "" : ": " + t.str("receivedByName"))))));
        return new Doc("TRANSFER", "Stock transfer " + t.str("transferNo"), null, t.str("transferNo"), blocks, null);
    }

    // ------------------------------------------------------------------ samples for the settings preview

    public static Row sampleSale(Row org, int lines) {
        List<Row> ls = new ArrayList<>();
        String[] names = {"Mono Solar Panel 450W", "Lithium Battery 200Ah 51.2V wall-mount with Bluetooth monitoring and 10-year warranty", "Hybrid Inverter 5kVA",
                "MC4 Connector Pair", "Solar Cable 6mm² (red)", "Charge Controller 60A MPPT"};
        BigDecimal net = BigDecimal.ZERO;
        for (int i = 0; i < lines; i++) {
            BigDecimal price = BigDecimal.valueOf(15000L + (i % 6) * 37500L);
            BigDecimal qty = BigDecimal.valueOf(1 + i % 3);
            BigDecimal amount = price.multiply(qty);
            net = net.add(amount);
            ls.add(new Row().with("productName", names[i % names.length]).with("sku", "SKU-" + String.format("%06d", i + 1)).with("barcode", "20000000" + String.format("%05d", i + 1))
                    .with("unitCode", "PCS").with("quantity", qty).with("unitPrice", price).with("discountAmount", BigDecimal.ZERO).with("taxRate", new BigDecimal("7.5"))
                    .with("taxTreatment", "STANDARD").with("taxInclusive", false).with("netAmount", amount).with("taxAmount", amount.multiply(new BigDecimal("0.075"))));
        }
        BigDecimal tax = net.multiply(new BigDecimal("0.075")).setScale(2, java.math.RoundingMode.HALF_UP);
        BigDecimal total = net.add(tax);
        BigDecimal cash = total.min(new BigDecimal("50000"));
        return new Row().with("invoiceNo", "INV-SAMPLE").with("receiptNo", "RCT-SAMPLE").with("channel", "POS").with("status", "COMPLETED")
                .with("createdAt", Instant.now()).with("saleDate", LocalDate.now()).with("dueDate", LocalDate.now().plusDays(14)).with("branchName", "Head office")
                .with("cashierName", "Ada Okafor").with("customerName", "Sunrise Installers Ltd").with("customerAddress", "12 Allen Avenue").with("customerCity", "Ikeja")
                .with("customerState", "Lagos").with("customerPhone", "+234 803 111 2222").with("paymentStatus", "PART_PAID")
                .with("netTotal", net).with("discountTotal", BigDecimal.ZERO).with("taxTotal", tax).with("total", total).with("paidAtSale", total.subtract(BigDecimal.TEN.pow(3)))
                .with("amountTendered", total.subtract(BigDecimal.TEN.pow(3)).add(new BigDecimal("500"))).with("changeGiven", new BigDecimal("500"))
                .with("balance", BigDecimal.TEN.pow(3)).with("lines", ls)
                .with("payments", List.of(new Row().with("method", "CASH").with("amount", cash).with("status", "POSTED").with("paymentDate", LocalDate.now()),
                        new Row().with("method", "BANK_TRANSFER").with("amount", total.subtract(BigDecimal.TEN.pow(3)).subtract(cash)).with("reference", "TRF-88213")
                                .with("status", "POSTED").with("paymentDate", LocalDate.now())))
                .with("organisation", org);
    }

    public static Doc sampleReport(int rows) {
        List<Line> lines = new ArrayList<>();
        for (int i = 1; i <= rows; i++) {
            lines.add(new Line(List.of(LocalDate.now().minusDays(rows - i).format(DAY), i % 2 == 0 ? "Lekki Shop" : "Head office", String.valueOf(3 + i % 7),
                    "₦" + String.format(Locale.UK, "%,d.00", 120000 + i * 7350), "₦" + String.format(Locale.UK, "%,d.00", 18000 + i * 950)), null));
        }
        lines.add(new Line(List.of("Total", "", "", "₦" + String.format(Locale.UK, "%,d.00", rows * 120000 + 7350 * rows * (rows + 1) / 2), ""), "TOTAL"));
        return new Doc("SALES_REPORT", "Sales by day", "Sample report: what your reports look like", "SAMPLE", List.of(
                Block.of("stats").stats(List.of(new Doc.Stat("Sales", "₦7,233,890.00", "6 sales"), new Doc.Stat("Gross profit", "₦1,336,800.00", "19.9%"),
                        new Doc.Stat("Money received", "₦6,771,765.00", null))),
                Block.of("table").table(List.of(Column.left("Day", 3), Column.main("Branch", 4), Column.right("Sales", 2), Column.right("Amount", 4), Column.right("Profit", 3)), lines)),
                null);
    }

    static String titleCase(String s) {
        if (s == null || s.isBlank()) return "";
        String t = s.replace('_', ' ').toLowerCase(Locale.UK);
        return Character.toUpperCase(t.charAt(0)) + t.substring(1);
    }
}
