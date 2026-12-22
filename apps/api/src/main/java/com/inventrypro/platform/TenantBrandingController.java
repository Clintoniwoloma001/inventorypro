package com.inventrypro.platform;

import com.inventrypro.audit.AuditService;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.documents.DocumentService;
import com.inventrypro.documents.DocumentSettingsService;
import com.inventrypro.documents.PrintSettings;
import com.inventrypro.security.PlatformRole;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;
import java.util.Set;

/** A business's letterhead and print settings, set for it by the super administrator. The same screens as the owner's. */
@RestController
@RequestMapping("/api/platform/tenants/{tenantId}")
@RequiredArgsConstructor
@PlatformRole("SUPER_ADMIN")
public class TenantBrandingController {
    private static final Set<String> RIGHTS = Set.of("org.manage");
    private final DocumentSettingsService settings;
    private final DocumentService documents;
    private final ActingFor acting;
    private final AuditService audit;

    @GetMapping("/document-settings")
    Map<String, Object> view(@PathVariable long tenantId) {
        return acting.support(tenantId, RIGHTS, settings::view);
    }

    @PutMapping("/document-settings")
    Map<String, Object> save(@PathVariable long tenantId, @RequestBody @NotNull PrintSettings s) {
        acting.support(tenantId, RIGHTS, () -> settings.save(s));
        audit.platform("TENANT_BRANDING_SAVED", tenantId, "TENANT", tenantId, "Changed the letterhead and print settings of business " + tenantId, null);
        return acting.support(tenantId, RIGHTS, settings::view);
    }

    @PostMapping(path = "/document-settings/letterhead", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String, Object> upload(@PathVariable long tenantId, @RequestPart("file") MultipartFile file) throws IOException {
        byte[] bytes = file.getBytes();
        return acting.support(tenantId, RIGHTS, () -> settings.upload(file.getOriginalFilename(), bytes));
    }

    @GetMapping("/document-settings/letterhead/{fileId}")
    ResponseEntity<byte[]> letterhead(@PathVariable long tenantId, @PathVariable long fileId) {
        return DocumentController.image(acting.support(tenantId, RIGHTS, () -> settings.letterheadBytes(fileId)));
    }

    @PostMapping("/documents/sample")
    ResponseEntity<byte[]> sample(@PathVariable long tenantId, @Valid @RequestBody DocumentController.SampleRequest r) {
        return DocumentController.pdf(acting.support(tenantId, RIGHTS, () -> documents.sample(r)), false);
    }
}
