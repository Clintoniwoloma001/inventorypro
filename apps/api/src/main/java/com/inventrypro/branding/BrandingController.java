package com.inventrypro.branding;

import com.inventrypro.common.Row;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.security.Can;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** The organisation's own branding. */
@RestController
@RequestMapping("/api/branding")
@RequiredArgsConstructor
public class BrandingController {
    private final BrandingService branding;

    @GetMapping
    @TenantUser
    Map<String, Object> view() {
        Row b = branding.current();
        return b == null ? Map.of() : b;
    }

    @PutMapping
    @Can("org.manage")
    Row save(@Valid @RequestBody BrandingService.BrandingForm f) {
        return branding.save(f);
    }

    @PostMapping(path = "/{image:logo|favicon}", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Can("org.manage")
    Row upload(@PathVariable String image, @RequestPart("file") MultipartFile file) throws IOException {
        return branding.upload("favicon".equals(image), file.getOriginalFilename(), file.getBytes());
    }

    @DeleteMapping("/{image:logo|favicon}")
    @Can("org.manage")
    Row remove(@PathVariable String image) {
        return branding.removeImage("favicon".equals(image));
    }

    @GetMapping("/{image:logo|favicon}")
    @TenantUser
    ResponseEntity<byte[]> image(@PathVariable String image) {
        return DocumentController.image(branding.image("favicon".equals(image)));
    }
}
