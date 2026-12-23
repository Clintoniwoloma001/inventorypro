package com.inventrypro.branding;

import com.inventrypro.common.Row;
import com.inventrypro.security.PublicEndpoint;
import java.time.Duration;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** The look of an organisation's sign-in page, shown before anybody has signed in. */
@RestController
@RequestMapping("/api/public/branding/{slug:[a-z0-9-]{3,60}}")
@RequiredArgsConstructor
@PublicEndpoint
public class PublicBrandingController {
    private final BrandingService branding;

    @GetMapping
    Row view(@PathVariable String slug) {
        return branding.publicLogin(slug);
    }

    @GetMapping("/{image:logo|favicon}")
    ResponseEntity<byte[]> image(@PathVariable String slug, @PathVariable String image) {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(10)).cachePublic()).contentType(MediaType.IMAGE_PNG)
                .header("X-Content-Type-Options", "nosniff").body(branding.publicImage(slug, "favicon".equals(image)));
    }
}
