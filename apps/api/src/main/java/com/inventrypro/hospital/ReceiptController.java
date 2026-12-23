package com.inventrypro.hospital;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import jakarta.validation.Valid;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Open to all staff, because anybody may collect items for a department; the service shows each person only what concerns them. */
@RestController
@RequestMapping("/api/hospital/receipts")
@TenantUser
@RequiredArgsConstructor
public class ReceiptController {
    private final ReceiptService receipts;

    @GetMapping
    PageResult list(@RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return receipts.list(status, page, size);
    }

    @GetMapping("/waiting")
    Map<String, Long> waiting() {
        return Map.of("count", receipts.waiting());
    }

    @GetMapping("/{type:SUPPLIER|TRANSFER|DEPARTMENT}/{id}")
    Row one(@PathVariable String type, @PathVariable long id) {
        return receipts.get(type, id);
    }

    @PostMapping("/{type:SUPPLIER|TRANSFER|DEPARTMENT}/{id}/confirm")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    Row confirm(@PathVariable String type, @PathVariable long id, @Valid @RequestBody ReceiptService.Confirmation f) {
        return receipts.confirm(type, id, f);
    }
}
