package com.inventrypro.platform;

import com.inventrypro.common.PageResult;
import com.inventrypro.security.PlatformRole;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.Map;

/** One business's own records, read-only, for platform staff; and deleting a business. */
@RestController
@RequestMapping("/api/platform/tenants/{id}")
@RequiredArgsConstructor
@PlatformRole({"SUPER_ADMIN", "SUPPORT"})
public class TenantDataController {
    private final TenantDataService data;
    private final TenantEraser eraser;

    public record Deletion(@NotBlank @Size(max = 200) String confirmName, @NotBlank @Size(min = 3, max = 255) String reason) {}

    @GetMapping("/insights")
    Map<String, Object> insights(@PathVariable long id, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return data.insights(id, from, to);
    }

    @GetMapping("/data/{section}")
    PageResult section(@PathVariable long id, @PathVariable String section, @RequestParam(defaultValue = "") String q,
                       @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "25") int size) {
        return data.section(id, section, q, from, to, page, size);
    }

    @GetMapping("/sales/{saleId}")
    Map<String, Object> sale(@PathVariable long id, @PathVariable long saleId) {
        return data.sale(id, saleId);
    }

    @PostMapping("/delete")
    @PlatformRole("SUPER_ADMIN")
    void delete(@PathVariable long id, @Valid @RequestBody Deletion d) {
        eraser.erase(id, d.confirmName(), d.reason());
    }
}
