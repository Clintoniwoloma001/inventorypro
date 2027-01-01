package com.inventrypro.hospital.messages;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import com.inventrypro.common.BranchScope;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.hospital.money.PatientBillingService;
import com.inventrypro.notification.EmailOutbox;
import com.inventrypro.security.Principals;
import com.inventrypro.security.Tokens;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import com.inventrypro.whatsapp.PhoneNumbers;
import com.inventrypro.whatsapp.WhatsAppGateway;
import com.inventrypro.whatsapp.WhatsAppService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;

/**
 * Sends a patient their own papers: released laboratory results, signed scan reports, receipts and invoices, as PDFs on the
 * hospital's letterhead. By email the PDF is attached. By WhatsApp it goes through the hospital's own gateway, or as a link that
 * opens only with the patient's date of birth or phone number. Each sending is kept for good.
 */
@Service
@RequiredArgsConstructor
public class PatientMessageService {
    private static final Duration LINK_LIFE = Duration.ofDays(14);
    private static final int TRIES = 5;

    private final TenantDb db;
    private final Staff staff;
    private final Clinic clinic;
    private final DocumentService documents;
    private final PatientBillingService bills;
    private final EmailOutbox email;
    private final WhatsAppService whatsapp;
    private final WhatsAppGateway gateway;
    private final AuditService audit;
    private final AppProperties props;
    private final TransactionTemplate tx;

    public record Item(@NotNull @Pattern(regexp = "LAB|SCAN|RECEIPT|INVOICE") String kind, @NotNull Long id) {}

    public record SendForm(@NotEmpty @Size(max = 20) List<@Valid Item> items, @NotNull @Pattern(regexp = "EMAIL|WHATSAPP") String channel, @Size(max = 190) @jakarta.validation.constraints.Email String email, @Size(max = 40) String phone) {}

    private static final String LAB = """
            \nSELECT 'LAB' AS kind, o.id, o.order_no AS document_no, o.patient_id, (SELECT STRING_AGG(i.test_name, ', ' ORDER BY i.id) FROM lab_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id AND i.status = 'RELEASED') AS title,
                   (SELECT MAX(i.released_at) FROM lab_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id AND i.status = 'RELEASED') AS ready_at, o.branch_id, CAST(NULL AS DECIMAL(19,2)) AS amount
              FROM clinical_orders o WHERE o.tenant_id = :tenantId AND o.kind = 'LAB' AND EXISTS (SELECT 1 FROM lab_items i WHERE i.tenant_id = o.tenant_id AND i.order_id = o.id AND i.status = 'RELEASED')""";
    private static final String SCAN = """
            \nSELECT 'SCAN' AS kind, o.id, o.order_no AS document_no, o.patient_id, o.title, (SELECT MAX(r.created_at) FROM order_reports r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id) AS ready_at, o.branch_id, CAST(NULL AS DECIMAL(19,2)) AS amount
              FROM clinical_orders o WHERE o.tenant_id = :tenantId AND o.kind NOT IN ('LAB','MEDICATION','REFERRAL') AND o.status <> 'CANCELLED' AND EXISTS (SELECT 1 FROM order_reports r WHERE r.tenant_id = o.tenant_id AND r.order_id = o.id)""";
    private static final String RECEIPT = """
            \nSELECT 'RECEIPT' AS kind, b.id, b.bill_no AS document_no, b.patient_id, 'Receipt' AS title, (SELECT MAX(x.created_at) FROM patient_payments x WHERE x.tenant_id = b.tenant_id AND x.bill_id = b.id AND x.status = 'POSTED') AS ready_at, b.branch_id, b.paid AS amount
              FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status <> 'CANCELLED' AND b.paid > 0""";
    private static final String INVOICE = """
            \nSELECT 'INVOICE' AS kind, b.id, b.bill_no AS document_no, b.patient_id, 'Invoice' AS title, b.created_at AS ready_at, b.branch_id, b.total AS amount
              FROM patient_bills b WHERE b.tenant_id = :tenantId AND b.status IN ('OPEN','PART_PAID')""";

    private static String source(String kind) {
        return switch (kind) {
            case "LAB" -> LAB;
            case "SCAN" -> SCAN;
            case "RECEIPT" -> RECEIPT;
            case "INVOICE" -> INVOICE;
            default -> LAB + " UNION ALL " + SCAN + " UNION ALL " + RECEIPT + " UNION ALL " + INVOICE;
        };
    }

    private static final String STATE = "CASE WHEN m.channel = 'EMAIL' THEN COALESCE((SELECT CASE b.status WHEN 'SENT' THEN 'SENT' WHEN 'FAILED' THEN 'FAILED' ELSE 'QUEUED' END FROM email_outbox b WHERE b.id = m.outbox_id AND b.tenant_id = m.tenant_id), m.status) ELSE m.status END";

    /** What can be sent and what has been. Names the test or scan, never its result. Bills from an old system show for one patient only, so that nobody is reminded in bulk of a debt they may have settled there. */
    @Transactional(readOnly = true)
    public List<Row> ready(String kind, String q, LocalDate from, LocalDate to, Long patientId, boolean unsent) {
        LocalDate b = to == null ? staff.today() : to, a = from == null ? b.minusDays(patientId == null ? 7 : 3650) : from;
        String like = Clinic.text(q) == null ? null : "%" + q.trim() + "%";
        return db.list("SELECT d.*, p.patient_no, p.full_name AS patient_name, p.phone, p.email, s.messages FROM (" + source(kind == null ? "" : kind) + """
                ) d JOIN patients p ON p.tenant_id = :tenantId AND p.id = d.patient_id
                  LEFT JOIN LATERAL (SELECT jsonb_agg(jsonb_build_object('channel', m.channel, 'to', m.sent_to, 'at', m.created_at, 'by', m.sent_by_name, 'opens', m.opens, 'status', """ + STATE + """
                 ) ORDER BY m.id DESC) AS messages FROM patient_messages m WHERE m.tenant_id = :tenantId AND m.kind = d.kind AND m.source_id = d.id) s ON TRUE
                 WHERE d.ready_at >= :a AND d.ready_at < :b AND (CAST(:p AS bigint) IS NULL OR d.patient_id = :p) AND (NOT :unsent OR s.messages IS NULL)
                   AND (d.patient_id = :p OR NOT EXISTS (SELECT 1 FROM patient_bills x WHERE x.tenant_id = :tenantId AND d.kind IN ('INVOICE','RECEIPT') AND x.id = d.id AND x.imported_from IS NOT NULL))
                   AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR p.phone ILIKE :like OR d.document_no ILIKE :like)""" + BranchScope.clause("d.branch_id") + " ORDER BY d.ready_at DESC LIMIT 300",
                BranchScope.params(map("a", clinic.at(a, java.time.LocalTime.MIN), "b", clinic.at(b.plusDays(1), java.time.LocalTime.MIN), "p", patientId, "unsent", unsent, "like", like)));
    }

    private Row find(Item i) {
        Row d = db.require("Document", "SELECT d.*, p.patient_no, p.full_name AS patient_name, p.phone, p.email, p.date_of_birth, p.sex FROM (" + source(i.kind()) + ") d JOIN patients p ON p.tenant_id = :tenantId AND p.id = d.patient_id WHERE d.id = :id", map("id", i.id()));
        Principals.requireBranch(d.lng("branchId"));
        return d;
    }

    /** The paper itself, built from the record each time, so it always says what the record says. */
    private DocumentService.Pdf paper(Row d) {
        long id = d.lng("id");
        return switch (d.str("kind")) {
            case "RECEIPT", "INVOICE" -> documents.patientBill(bills.get(id), d.str("kind").toLowerCase());
            case "LAB" -> documents.labResult(d.with("doctor", db.require("Request", "SELECT clinician_name FROM clinical_orders WHERE tenant_id = :tenantId AND id = :id", map("id", id)).str("clinicianName")), db.list("""
                    \nSELECT i.test_name, i.released_at, s.specimen_no, s.specimen, s.collected_at, r.results, r.comments, r.interpretation, r.version_no, r.entered_by_name, r.verified_by_name, r.verified_at FROM lab_items i LEFT JOIN lab_specimens s ON s.tenant_id = i.tenant_id AND s.id = i.specimen_id
                      JOIN LATERAL (SELECT * FROM lab_results x WHERE x.tenant_id = i.tenant_id AND x.item_id = i.id AND x.verified_at IS NOT NULL ORDER BY x.version_no DESC LIMIT 1) r ON TRUE
                     WHERE i.tenant_id = :tenantId AND i.order_id = :id AND i.status = 'RELEASED' ORDER BY i.id""", map("id", id)));
            default -> documents.scanReport(d, db.require("Report", "SELECT r.*, o.clinician_name, o.indication FROM order_reports r JOIN clinical_orders o ON o.tenant_id = r.tenant_id AND o.id = r.order_id WHERE r.tenant_id = :tenantId AND r.order_id = :id ORDER BY r.version_no DESC LIMIT 1", map("id", id)));
        };
    }

    /** For printing at the desk. Opening a patient's result is recorded. */
    @Transactional
    public DocumentService.Pdf print(Item i) {
        Row d = find(i);
        DocumentService.Pdf pdf = paper(d);
        audit.record("PATIENT_PAPER_OPENED", "PATIENT", d.lng("patientId"), staff.actor() + " opened " + what(i.kind()) + " " + d.str("documentNo") + " to print");
        return pdf;
    }

    /** One at a time, so that one wrong address does not stop the rest. Nothing is said to be sent that was not. */
    public List<Map<String, Object>> send(SendForm f) {
        if (f.items().size() > 1 && (Clinic.text(f.email()) != null || Clinic.text(f.phone()) != null)) throw ApiException.badRequest("ONE_ADDRESS", "Another address can be used for one document at a time.");
        List<Map<String, Object>> out = new ArrayList<>();
        for (Item i : f.items()) {
            try {
                out.add("EMAIL".equals(f.channel()) ? tx.execute(s -> byEmail(find(i), f.email())) : byWhatsApp(i, f.phone()));
            } catch (ApiException e) {
                out.add(map("kind", i.kind(), "id", i.id(), "status", "FAILED", "error", e.getMessage()));
            }
        }
        return out;
    }

    private Map<String, Object> byEmail(Row d, String other) {
        String to = Clinic.text(other) != null ? other.trim() : Clinic.text(d.str("email"));
        if (to == null) throw ApiException.rule("NO_EMAIL", d.str("patientName") + " has no email address on their record.");
        DocumentService.Pdf pdf = paper(d);
        Row h = hospital();
        String name = h.str("name"), first = d.str("patientName").trim().split("\\s+")[0];
        String body = "<p style=\"margin:0 0 14px\">Dear " + esc(first) + ",</p><p style=\"margin:0 0 14px\">Your " + esc(what(d.str("kind"))) + " from " + esc(name) + " is attached as a PDF (" + esc(d.str("documentNo")) + ").</p>"
                + (money(d) ? "" : "<p style=\"margin:0 0 14px\">Please discuss it with your doctor, who knows your history.</p>") + "<p style=\"margin:0\">If this is not for you, please delete it and tell us" + (h.str("phone") == null ? "." : " on " + esc(h.str("phone")) + ".") + "</p>";
        long box = email.queueFile(TenantContext.require(), to, "Your " + what(d.str("kind")) + " from " + name, name, h.str("colour"), contact(h), body, pdf.filename(), pdf.bytes());
        long id = keep(d, "EMAIL", to, "QUEUED", box, null);
        return map("kind", d.str("kind"), "id", d.lng("id"), "messageId", id, "status", "QUEUED", "to", to);
    }

    /** Through the gateway when the hospital has one. Otherwise, or if the gateway refuses files, a protected link. */
    private Map<String, Object> byWhatsApp(Item i, String other) {
        record Ready(Row d, String phone, DocumentService.Pdf pdf, String name, WhatsAppGateway.Connection c) {}
        Ready r = tx.execute(s -> {
            Row d = find(i);
            String raw = Clinic.text(other) != null ? other : d.str("phone"), phone = whatsapp.number(raw);
            if (phone == null) throw ApiException.rule("NO_PHONE", d.str("patientName") + (raw == null ? " has no phone number on their record." : "'s phone number cannot be used on WhatsApp."));
            WhatsAppGateway.Connection c = whatsapp.connected();
            if (c != null && demo()) c = null;
            return new Ready(d, phone, c == null ? null : paper(d), hospital().str("name"), c);
        });
        Row d = r.d();
        String hello = "Hello " + d.str("patientName").trim().split("\\s+")[0] + ", this is " + r.name() + ". Your " + what(d.str("kind")) + " (" + d.str("documentNo") + ") ";
        if (r.c() != null) {
            WhatsAppGateway.Result sent = gateway.sendFile(r.c(), r.phone(), hello + "is attached.", r.pdf().filename(), "application/pdf", r.pdf().bytes());
            if (sent.ok()) {
                long id = tx.execute(s -> keep(d, "WHATSAPP", r.phone(), "SENT", null, null));
                return map("kind", i.kind(), "id", i.id(), "messageId", id, "status", "SENT", "to", r.phone());
            }
        }
        String token = Tokens.random();
        long id = tx.execute(s -> keep(d, "WHATSAPP", r.phone(), "READY", null, token));
        String text = hello + "is ready. Open it here: " + props.webUrl().replaceAll("/+$", "") + "/document/" + token + " It asks for " + (asks(d).equals("BIRTH") ? "your date of birth" : "the last 4 digits of your phone number on our record") + " and works for 14 days.";
        if (r.c() != null) {
            WhatsAppGateway.Result sent = gateway.sendText(r.c(), r.phone(), text);
            tx.executeWithoutResult(s -> db.update("UPDATE patient_messages SET status = :s, error = :e, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", sent.ok() ? "SENT" : "FAILED", "e", Clinic.cut(sent.error(), 300), "now", Clock.now(), "id", id)));
            return map("kind", i.kind(), "id", i.id(), "messageId", id, "status", sent.ok() ? "SENT" : "FAILED", "error", sent.error(), "to", r.phone());
        }
        return map("kind", i.kind(), "id", i.id(), "messageId", id, "status", "READY", "to", r.phone(), "link", WhatsAppService.link(r.phone(), text));
    }

    private long keep(Row d, String channel, String to, String status, Long outbox, String token) {
        long id = db.insertDoc("patient_messages", map("patient_id", d.lng("patientId"), "kind", d.str("kind"), "source_id", d.lng("id"), "document_no", d.str("documentNo"), "title", Clinic.cut(d.str("title"), 200), "channel", channel, "sent_to", to, "status", status, "outbox_id", outbox,
                "token_hash", token == null ? null : Tokens.sha256(token), "expires_at", token == null ? null : Clock.now().plus(LINK_LIFE), "sent_by_name", staff.actor()));
        audit.record("PATIENT_PAPER_SENT", "PATIENT", d.lng("patientId"), staff.actor() + " sent " + what(d.str("kind")) + " " + d.str("documentNo") + " to " + d.str("patientNo") + " by " + (channel.equals("EMAIL") ? "email" : "WhatsApp"));
        return id;
    }

    /** With click to chat the person presses Send on their own WhatsApp, and says so here. */
    @Transactional
    public void handedOver(long id) {
        db.updateOne("UPDATE patient_messages SET status = 'SENT', updated_at = :now WHERE tenant_id = :tenantId AND id = :id AND channel = 'WHATSAPP' AND status IN ('READY','SENT')", map("now", Clock.now(), "id", id), "NOT_FOUND", "Message was not found.");
    }

    // ------------------------------------------------------------------ the patient, without signing in

    private Row linked(String token) {
        return db.one("SELECT m.*, p.date_of_birth, p.phone FROM patient_messages m JOIN patients p ON p.tenant_id = m.tenant_id AND p.id = m.patient_id WHERE m.tenant_id = :tenantId AND m.token_hash = :h AND m.expires_at > :now FOR UPDATE OF m", map("h", Tokens.sha256(token), "now", Clock.now()))
                .orElseThrow(() -> ApiException.notFound("Document"));
    }

    private static String asks(Row p) {
        return p.date("dateOfBirth") != null ? "BIRTH" : "PHONE";
    }

    /** Says only which hospital and what to type: nothing about the patient or the document. */
    @Transactional
    public Map<String, Object> gate(String token) {
        Row m = linked(token), h = hospital();
        return map("hospital", h.str("name"), "phone", h.str("phone"), "colour", h.str("colour"), "asks", asks(m), "locked", m.integer("tries") >= TRIES);
    }

    /** Wrong answers are counted, and five of them close the link for good. */
    @Transactional
    public Map<String, Object> open(String token, String answer) {
        Row m = linked(token);
        int tries = m.integer("tries");
        if (tries >= TRIES) return map("ok", false, "left", 0);
        String a = answer == null ? "" : answer.trim(), digits = a.replaceAll("[^0-9]", ""), phone = m.str("phone") == null ? "" : m.str("phone").replaceAll("[^0-9]", "");
        boolean right = "BIRTH".equals(asks(m)) ? a.equals(m.date("dateOfBirth").toString()) : phone.length() >= 4 && digits.equals(phone.substring(phone.length() - 4));
        if (!right) {
            db.update("UPDATE patient_messages SET tries = tries + 1, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", m.lng("id")));
            return map("ok", false, "left", TRIES - tries - 1);
        }
        DocumentService.Pdf pdf = paper(db.require("Document", "SELECT d.*, p.patient_no, p.full_name AS patient_name, p.date_of_birth, p.sex FROM (" + source(m.str("kind")) + ") d JOIN patients p ON p.tenant_id = :tenantId AND p.id = d.patient_id WHERE d.id = :id", map("id", m.lng("sourceId"))));
        db.update("UPDATE patient_messages SET tries = 0, opens = opens + 1, opened_at = COALESCE(opened_at, :now), updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("now", Clock.now(), "id", m.lng("id")));
        return map("ok", true, "name", pdf.filename(), "pdf", Base64.getEncoder().encodeToString(pdf.bytes()));
    }

    // ------------------------------------------------------------------

    private Row hospital() {
        return db.require("Hospital", "SELECT o.name, o.phone, o.email, o.address_line, o.city, (SELECT b.primary_colour FROM tenant_branding b WHERE b.tenant_id = o.tenant_id) AS colour FROM organisations o WHERE o.tenant_id = :tenantId", map());
    }

    private boolean demo() {
        return db.count("SELECT COUNT(*) FROM tenants WHERE id = :tenantId AND is_demo", map()) > 0;
    }

    private static String contact(Row h) {
        return java.util.stream.Stream.of(h.str("addressLine"), h.str("city"), h.str("phone"), h.str("email")).filter(s -> s != null && !s.isBlank()).collect(java.util.stream.Collectors.joining(" · "));
    }

    private static boolean money(Row d) {
        return List.of("RECEIPT", "INVOICE").contains(d.str("kind"));
    }

    private static String what(String kind) {
        return switch (kind) {
            case "LAB" -> "laboratory result";
            case "SCAN" -> "scan report";
            case "RECEIPT" -> "receipt";
            default -> "invoice";
        };
    }

    private static String esc(String s) {
        return HtmlUtils.htmlEscape(s == null ? "" : s);
    }
}
