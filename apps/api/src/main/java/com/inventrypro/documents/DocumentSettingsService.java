package com.inventrypro.documents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

import static com.inventrypro.common.SqlRows.map;

/**
 * Reads and saves a business's print settings and letterhead. The business is always the signed-in one (TenantDb adds
 * it to every statement); nothing here accepts a business id from the request.
 */
@Service
@RequiredArgsConstructor
public class DocumentSettingsService {
    public static final String LETTERHEAD = "LETTERHEAD";

    private final TenantDb db;
    private final ObjectMapper json;
    private final StoredFileService files;
    private final AuditService audit;

    @Transactional(readOnly = true)
    public PrintSettings current() {
        Row r = db.one("SELECT * FROM document_settings WHERE tenant_id = :tenantId", map()).orElse(null);
        Row org = db.require("Business profile", "SELECT invoice_terms, receipt_footer FROM organisations WHERE tenant_id = :tenantId", map());
        PrintSettings d = PrintSettings.defaults();
        if (r == null) {
            return new PrintSettings(null, d.letterhead(), d.paperMode(), d.sharedPaper(), d.invoice(), d.receipt(), d.documents(),
                    org.str("invoiceTerms"), org.str("receiptFooter"));
        }
        return new PrintSettings(r.lng("letterheadFileId"), read(r, "letterhead", PrintSettings.Letterhead.class), r.str("paperMode"),
                read(r, "sharedPaper", PrintSettings.Paper.class), read(r, "invoice", PrintSettings.Invoice.class),
                read(r, "receipt", PrintSettings.Receipt.class), read(r, "documents", PrintSettings.Documents.class),
                org.str("invoiceTerms"), org.str("receiptFooter")).validated();
    }

    /** Settings with the letterhead's details, for the settings screen. */
    @Transactional(readOnly = true)
    public Map<String, Object> view() {
        PrintSettings s = current();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("settings", s);
        out.put("letterheadFile", s.letterheadFileId() == null ? null : fileInfo(s.letterheadFileId()));
        out.put("paperSizes", java.util.Arrays.stream(PaperSize.values()).map(p -> map("code", p.name(), "label", p.label, "widthMm", p.widthMm,
                "heightMm", p.heightMm, "thermal", p.thermal())).toList());
        out.put("documentTypes", PrintSettings.DOCUMENT_TYPES);
        return out;
    }

    @Transactional
    public PrintSettings save(PrintSettings in) {
        PrintSettings s = in.validated();
        PrintSettings before = current();
        Row dims = null;
        if (s.letterheadFileId() != null) {
            dims = db.one("SELECT letterhead_width_px, letterhead_height_px FROM document_settings WHERE tenant_id = :tenantId AND letterhead_file_id = :f",
                    map("f", s.letterheadFileId())).orElse(null);
            if (dims == null) {
                // A newly uploaded letterhead: it must be this business's, and still be an image we accept.
                byte[] bytes = files.read(s.letterheadFileId(), LETTERHEAD);
                LetterheadImages.Prepared p = LetterheadImages.prepare(bytes);
                dims = new Row().with("letterheadWidthPx", p.width()).with("letterheadHeightPx", p.height());
            }
        }
        Map<String, Object> cols = map("letterhead_file_id", s.letterheadFileId(), "letterhead_width_px", dims == null ? null : dims.get("letterheadWidthPx"),
                "letterhead_height_px", dims == null ? null : dims.get("letterheadHeightPx"), "letterhead", write(s.letterhead()), "paper_mode", s.paperMode(),
                "shared_paper", write(s.sharedPaper()), "invoice", write(s.invoice()), "receipt", write(s.receipt()), "documents", write(s.documents()),
                "updated_at", Clock.now(), "updated_by", Principals.userIdOrNull());
        if (db.count("SELECT COUNT(*) FROM document_settings WHERE tenant_id = :tenantId", map()) == 0) {
            cols.put("created_at", Clock.now());
            db.insert("document_settings", cols);
        } else {
            StringBuilder set = new StringBuilder();
            cols.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
            db.update("UPDATE document_settings SET " + set.substring(0, set.length() - 2) + " WHERE tenant_id = :tenantId", cols);
        }
        // Receipt footer and invoice terms live with the business profile, as before.
        db.update("UPDATE organisations SET invoice_terms = :t, receipt_footer = :f, updated_at = :now WHERE tenant_id = :tenantId",
                map("t", s.invoiceTerms(), "f", s.receiptFooter(), "now", Clock.now()));
        if (before.letterheadFileId() != null && !Objects.equals(before.letterheadFileId(), s.letterheadFileId())) files.delete(before.letterheadFileId());
        audit.record("DOCUMENT_SETTINGS_SAVED", "ORGANISATION", null, summary(before, s), null, map("before", before, "after", s));
        return s;
    }

    /** Stores an uploaded letterhead. It is used only once the settings are saved with it (the screen previews it first). */
    @Transactional
    public Map<String, Object> upload(String originalName, byte[] bytes) {
        if (bytes == null || bytes.length == 0) throw ApiException.rule("EMPTY_FILE", "Choose an image to upload.");
        LetterheadImages.Prepared p = LetterheadImages.prepare(bytes);
        StoredFileService.Stored f = files.save(LETTERHEAD, originalName, p.contentType(), p.extension(), p.bytes());
        audit.record("LETTERHEAD_UPLOADED", "FILE", f.id(), "Uploaded a letterhead (" + p.width() + " × " + p.height() + " px), not yet in use");
        return map("fileId", f.id(), "width", p.width(), "height", p.height(), "contentType", p.contentType(), "sizeBytes", f.sizeBytes());
    }

    public byte[] letterheadBytes(long fileId) {
        return files.read(fileId, LETTERHEAD);
    }

    private Map<String, Object> fileInfo(long id) {
        Row f = files.find(id, LETTERHEAD);
        Row dims = db.one("SELECT letterhead_width_px, letterhead_height_px FROM document_settings WHERE tenant_id = :tenantId", map()).orElse(new Row());
        return map("fileId", id, "name", f.str("originalName"), "contentType", f.str("contentType"), "sizeBytes", f.get("sizeBytes"),
                "uploadedAt", f.get("createdAt"), "width", dims.get("letterheadWidthPx"), "height", dims.get("letterheadHeightPx"));
    }

    private static String summary(PrintSettings a, PrintSettings b) {
        StringBuilder s = new StringBuilder("Saved document branding and print settings");
        if (!Objects.equals(a.letterheadFileId(), b.letterheadFileId())) {
            s.append(b.letterheadFileId() == null ? ": letterhead removed" : a.letterheadFileId() == null ? ": letterhead added" : ": letterhead replaced");
        }
        s.append(" (invoices ").append(b.invoicePaper().describe()).append(", receipts ").append(b.receiptPaper().describe()).append(")");
        return s.toString();
    }

    private <T> T read(Row r, String col, Class<T> type) {
        Object v = r.get(col);
        if (v == null) return null;
        try {
            return json.readValue(v.toString(), type);
        } catch (Exception e) {
            return null;
        }
    }

    private Object write(Object o) {
        try {
            return com.inventrypro.common.SqlRows.jsonb(json.writeValueAsString(o));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
