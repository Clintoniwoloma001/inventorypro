package com.inventrypro.branding;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.EntitlementService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.files.StoredFileService;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * How one organisation's workspace looks: name, logo, favicon, colours, sidebar and sign-in page. It serves both products.
 * The printed letterhead is set separately, with the document settings.
 */
@Service
@RequiredArgsConstructor
public class BrandingService {
    public static final String LOGO = "BRAND_LOGO";
    public static final String FAVICON = "BRAND_FAVICON";
    /** Web addresses that must never be taken by an organisation's sign-in page. */
    private static final Set<String> RESERVED = Set.of("admin", "app", "api", "login", "hospital", "business", "inventrypro", "support", "demo-request");

    private final TenantDb db;
    private final NamedParameterJdbcTemplate jdbc;
    private final StoredFileService files;
    private final EntitlementService entitlements;
    private final AuditService audit;

    public record BrandingForm(
            @NotBlank @Pattern(regexp = "[a-z0-9][a-z0-9-]{1,58}[a-z0-9]", message = "Use 3 to 60 small letters, digits and hyphens") String slug,
            @Size(max = 160) String displayName,
            @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}", message = "Choose a colour such as #0B2A4A") String primaryColour,
            @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}", message = "Choose a colour such as #0E7C86") String secondaryColour,
            @NotBlank @Pattern(regexp = "#[0-9A-Fa-f]{6}", message = "Choose a colour such as #2BA8A2") String accentColour,
            @NotBlank @Pattern(regexp = "DARK|LIGHT|BRAND") String sidebarStyle,
            @Size(max = 120) String loginHeading, @Size(max = 400) String loginMessage, @Size(max = 160) String headerText,
            @Size(max = 300) String footerText, @Size(max = 300) String contactLine) {}

    private static final String COLUMNS = "b.slug, b.display_name, b.logo_file_id, b.favicon_file_id, b.primary_colour, b.secondary_colour, b.accent_colour, "
            + "b.sidebar_style, b.login_heading, b.login_message, b.header_text, b.footer_text, b.contact_line";

    /** The signed-in organisation's branding, or null when it uses InventryPro's own look. */
    @Transactional(readOnly = true)
    public Row current() {
        return db.one("SELECT " + COLUMNS + " FROM tenant_branding b WHERE b.tenant_id = :tenantId", map()).orElse(null);
    }

    /** What the sign-in page of one organisation shows to anybody who has its address: no ids, nothing private. */
    public Row publicLogin(String slug) {
        return jdbc.query("""
                SELECT b.slug, COALESCE(b.display_name, t.name) AS name, b.primary_colour, b.secondary_colour, b.accent_colour, b.login_heading, b.login_message,
                       b.contact_line, b.footer_text, b.logo_file_id IS NOT NULL AS has_logo, b.favicon_file_id IS NOT NULL AS has_favicon, t.product
                  FROM tenant_branding b JOIN tenants t ON t.id = b.tenant_id WHERE b.slug = :s AND t.status = 'ACTIVE'""",
                map("s", slug.toLowerCase(Locale.ROOT)), SqlRows.MAPPER).stream().findFirst().orElseThrow(() -> ApiException.notFound("That sign-in page"));
    }

    /** The logo or favicon on the public sign-in page. */
    public byte[] publicImage(String slug, boolean favicon) {
        String column = favicon ? "favicon_file_id" : "logo_file_id";
        Row r = jdbc.query("SELECT b.tenant_id, b." + column + " AS file_id FROM tenant_branding b JOIN tenants t ON t.id = b.tenant_id WHERE b.slug = :s AND t.status = 'ACTIVE' AND b."
                + column + " IS NOT NULL", map("s", slug.toLowerCase(Locale.ROOT)), SqlRows.MAPPER).stream().findFirst().orElseThrow(() -> ApiException.notFound("Image"));
        return TenantContext.callAs(r.lng("tenantId"), () -> files.read(r.lng("fileId"), favicon ? FAVICON : LOGO));
    }

    @Transactional(readOnly = true)
    public byte[] image(boolean favicon) {
        Row b = current();
        Long id = b == null ? null : b.lng(favicon ? "faviconFileId" : "logoFileId");
        if (id == null) throw ApiException.notFound("Image");
        return files.read(id, favicon ? FAVICON : LOGO);
    }

    @Transactional
    public Row save(BrandingForm f) {
        requireIncluded();
        if (RESERVED.contains(f.slug())) throw ApiException.rule("SLUG_RESERVED", "That web address is reserved. Choose another.");
        ensure();
        try {
            db.update("""
                    UPDATE tenant_branding SET slug = :slug, display_name = :name, primary_colour = :p, secondary_colour = :s, accent_colour = :a, sidebar_style = :side,
                           login_heading = :lh, login_message = :lm, header_text = :h, footer_text = :f, contact_line = :c, updated_at = :now WHERE tenant_id = :tenantId""",
                    map("slug", f.slug(), "name", blank(f.displayName()), "p", f.primaryColour(), "s", f.secondaryColour(), "a", f.accentColour(), "side", f.sidebarStyle(),
                            "lh", blank(f.loginHeading()), "lm", blank(f.loginMessage()), "h", blank(f.headerText()), "f", blank(f.footerText()),
                            "c", blank(f.contactLine()), "now", Clock.now()));
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("SLUG_IN_USE", "Another organisation already uses that web address. Choose another.");
        }
        audit.record("BRANDING_UPDATED", "ORGANISATION", TenantContext.require(), "Updated branding", null, Map.of("branding", f));
        return current();
    }

    @Transactional
    public Row upload(boolean favicon, String name, byte[] bytes) {
        requireIncluded();
        BrandImages.Prepared img = favicon ? BrandImages.favicon(bytes) : BrandImages.logo(bytes);
        ensure();
        Row before = current();
        var stored = files.save(favicon ? FAVICON : LOGO, name, "image/png", "png", img.bytes());
        String column = favicon ? "favicon_file_id" : "logo_file_id";
        db.update("UPDATE tenant_branding SET " + column + " = :f, updated_at = :now WHERE tenant_id = :tenantId", map("f", stored.id(), "now", Clock.now()));
        Long old = before.lng(favicon ? "faviconFileId" : "logoFileId");
        if (old != null) files.delete(old);
        audit.record("BRANDING_UPDATED", "ORGANISATION", TenantContext.require(), "Uploaded a new " + (favicon ? "browser icon" : "logo"));
        return current();
    }

    @Transactional
    public Row removeImage(boolean favicon) {
        requireIncluded();
        Row before = current();
        Long old = before == null ? null : before.lng(favicon ? "faviconFileId" : "logoFileId");
        if (old != null) {
            db.update("UPDATE tenant_branding SET " + (favicon ? "favicon_file_id" : "logo_file_id") + " = NULL, updated_at = :now WHERE tenant_id = :tenantId", map("now", Clock.now()));
            files.delete(old);
            audit.record("BRANDING_UPDATED", "ORGANISATION", TenantContext.require(), "Removed the " + (favicon ? "browser icon" : "logo"));
        }
        return current();
    }

    /** Gives the tenant a branding row with a free web address made from its name. */
    @Transactional
    public void ensure() {
        if (current() != null) return;
        String name = db.require("Account", "SELECT name FROM tenants WHERE id = :tenantId", map()).str("name");
        String base = name.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("^-+|-+$", "");
        if (base.length() > 45) base = base.substring(0, 45).replaceAll("-+$", "");
        if (base.length() < 3 || RESERVED.contains(base)) base = "org-" + base;
        base = base.replaceAll("-+$", "");
        String slug = jdbc.queryForObject("SELECT COUNT(*) FROM tenant_branding WHERE slug = :s", map("s", base), Long.class) == 0 ? base : base + "-" + TenantContext.require();
        db.insert("tenant_branding", map("slug", slug, "updated_at", Clock.now()));
    }

    /** Branding is a plan feature for hospitals; InventryPro's own staff may always set it. */
    private void requireIncluded() {
        AuthPrincipal p = Principals.current().orElse(null);
        if (p != null && p.type() == AuthPrincipal.Type.USER && p.hospital()) entitlements.requireFeature(Feature.HOSPITAL_BRANDING);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
