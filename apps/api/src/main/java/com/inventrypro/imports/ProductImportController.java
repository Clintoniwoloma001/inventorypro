package com.inventrypro.imports;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.Row;
import com.inventrypro.common.SqlRows;
import com.inventrypro.platform.ActingFor;
import com.inventrypro.security.Can;
import com.inventrypro.security.PlatformRole;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Product and stock lists: read a file or pasted text, check it, save it. For a business's own people and for platform staff. */
@RestController
@RequiredArgsConstructor
public class ProductImportController {
    private static final String OWN = "/api/catalog/import", PLATFORM = "/api/platform/tenants/{tenantId}/import";
    private final ProductImportService imports;
    private final Idempotency idempotency;
    private final AuditService audit;
    private final NamedParameterJdbcTemplate jdbc;
    private final ActingFor acting;

    public record Text(@NotBlank @Size(max = 300_000) String text) {}

    // ------------------------------------------------------------------ the business itself

    @PostMapping(OWN + "/file")
    @Can("products.manage")
    ProductListReader.Grid file(@RequestPart("file") MultipartFile file) throws IOException {
        return ProductListReader.file(file.getBytes());
    }

    @PostMapping(OWN + "/text")
    @Can("products.manage")
    ProductListReader.Grid text(@Valid @RequestBody Text t) {
        return ProductListReader.text(t.text());
    }

    @PostMapping(OWN + "/check")
    @Can("products.manage")
    List<ProductImportService.Checked> check(@Valid @RequestBody ProductImportService.Request r) {
        return imports.check(r);
    }

    @PostMapping(OWN)
    @Can("products.manage")
    ProductImportService.Result save(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ProductImportService.Request r) {
        return idempotency.run("PRODUCT_IMPORT", key, r, ProductImportService.Result.class, () -> imports.save(r));
    }

    // ------------------------------------------------------------------ platform staff, for a business

    @GetMapping(PLATFORM + "/stores")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    List<Row> stores(@PathVariable long tenantId) {
        return jdbc.query("""
                SELECT w.id, w.name || CASE WHEN w.kind = 'WAREHOUSE' THEN ' (warehouse)' ELSE '' END AS name FROM warehouses w JOIN branches b ON b.tenant_id = w.tenant_id AND b.id = w.branch_id
                 WHERE w.tenant_id = :t AND w.status = 'ACTIVE' AND b.status = 'ACTIVE' ORDER BY w.kind, w.is_default DESC, w.name""", Map.of("t", tenantId), SqlRows.MAPPER);
    }

    @PostMapping(PLATFORM + "/file")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    ProductListReader.Grid platformFile(@PathVariable long tenantId, @RequestPart("file") MultipartFile file) throws IOException {
        return ProductListReader.file(file.getBytes());
    }

    @PostMapping(PLATFORM + "/text")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    ProductListReader.Grid platformText(@PathVariable long tenantId, @Valid @RequestBody Text t) {
        return ProductListReader.text(t.text());
    }

    @PostMapping(PLATFORM + "/check")
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    List<ProductImportService.Checked> platformCheck(@PathVariable long tenantId, @Valid @RequestBody ProductImportService.Request r) {
        return onBehalfOf(tenantId, () -> imports.check(r));
    }

    @PostMapping(PLATFORM)
    @PlatformRole({"SUPER_ADMIN", "SUPPORT"})
    ProductImportService.Result platformSave(@PathVariable long tenantId, @RequestHeader(value = "Idempotency-Key", required = false) String key,
                                             @Valid @RequestBody ProductImportService.Request r) {
        ProductImportService.Result out = onBehalfOf(tenantId, () -> idempotency.run("PRODUCT_IMPORT", key, r, ProductImportService.Result.class, () -> imports.save(r)));
        audit.platform("TENANT_PRODUCTS_IMPORTED", tenantId, "TENANT", tenantId, "Imported a product list for business " + tenantId + ": " + out.created() + " new, "
                + out.updated() + " updated, stock changed for " + out.stocked(), null);
        return out;
    }

    private <T> T onBehalfOf(long tenantId, Supplier<T> work) {
        return acting.support(tenantId, Set.of("products.view", "products.manage", "products.view_cost", "inventory.adjust", "inventory.import"), work);
    }
}
