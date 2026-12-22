package com.inventrypro.documents;

import com.inventrypro.security.Can;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;

/** Document branding and print settings (owner and administrators), and every business document as a PDF. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DocumentController {
    private final DocumentSettingsService settings;
    private final DocumentService documents;

    public record SampleRequest(@NotNull @Pattern(regexp = "INVOICE|RECEIPT|REPORT") String kind, Integer lines, @NotNull PrintSettings settings) {}

    // ------------------------------------------------------------------ settings

    @GetMapping("/document-settings")
    @Can("org.manage")
    Map<String, Object> view() {
        return settings.view();
    }

    @PutMapping("/document-settings")
    @Can("org.manage")
    Map<String, Object> save(@RequestBody @NotNull PrintSettings s) {
        settings.save(s);
        return settings.view();
    }

    @PostMapping(path = "/document-settings/letterhead", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Can("org.manage")
    Map<String, Object> upload(@RequestPart("file") MultipartFile file) throws IOException {
        return settings.upload(file.getOriginalFilename(), file.getBytes());
    }

    /** The letterhead image itself, for the settings screen only. Never cached and never public. */
    @GetMapping("/document-settings/letterhead/{fileId}")
    @Can("org.manage")
    ResponseEntity<byte[]> letterhead(@PathVariable long fileId) {
        return image(settings.letterheadBytes(fileId));
    }

    /** A sample invoice, receipt or report with the settings on screen, saved or not. */
    @PostMapping("/documents/sample")
    @Can("org.manage")
    ResponseEntity<byte[]> sample(@Valid @RequestBody SampleRequest r) {
        return pdf(documents.sample(r), false);
    }

    // ------------------------------------------------------------------ documents

    @GetMapping("/documents/sales/{id}/{type:receipt|invoice}")
    @Can({"sales.view_all", "sales.view_own", "sales.create"})
    ResponseEntity<byte[]> sale(@PathVariable long id, @PathVariable String type, @RequestParam(defaultValue = "false") boolean download) {
        return pdf(documents.sale(id, type), download);
    }

    @GetMapping("/documents/purchase-orders/{id}")
    @Can("purchases.view")
    ResponseEntity<byte[]> purchaseOrder(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        return pdf(documents.purchaseOrder(id), download);
    }

    @GetMapping("/documents/transfers/{id}")
    @Can({"inventory.transfer", "inventory.view", "warehouse.manage"})
    ResponseEntity<byte[]> transfer(@PathVariable long id, @RequestParam(defaultValue = "false") boolean download) {
        return pdf(documents.transfer(id), download);
    }

    @PostMapping("/documents/report")
    @TenantUser
    ResponseEntity<byte[]> report(@RequestBody @NotNull Doc doc) {
        return pdf(documents.report(doc), false);
    }

    /** A stored image, never cached. */
    public static ResponseEntity<byte[]> image(byte[] bytes) {
        String type = LetterheadImages.sniff(bytes) == null ? "application/octet-stream" : "jpeg".equals(LetterheadImages.sniff(bytes)) ? "image/jpeg" : "image/png";
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.parseMediaType(type))
                .header("X-Content-Type-Options", "nosniff").body(bytes);
    }

    public static ResponseEntity<byte[]> pdf(DocumentService.Pdf p, boolean download) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, (download ? ContentDisposition.attachment() : ContentDisposition.inline()).filename(p.filename()).build().toString())
                .header("X-Content-Type-Options", "nosniff").body(p.bytes());
    }
}
