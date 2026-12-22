package com.inventrypro.orders;

import com.inventrypro.common.ApiException;
import com.inventrypro.documents.DocumentController;
import com.inventrypro.platform.ActingFor;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;
import java.util.function.Supplier;

/**
 * What a customer reaches from a link in a WhatsApp message, without signing in. The unguessable token in the address
 * decides which business and which order; nothing else in the request can.
 */
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
@PublicEndpoint
public class PublicShopController {
    private final OnlineOrderService orders;
    private final Idempotency idempotency;
    private final ActingFor acting;
    private final NamedParameterJdbcTemplate jdbc;

    @GetMapping("/shop/{token}")
    Map<String, Object> shop(@PathVariable String token) {
        return in("product_links", token, () -> orders.shop(token));
    }

    @PostMapping("/shop/{token}/orders")
    OnlineOrderService.Placed place(@PathVariable String token, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody OnlineOrderService.OrderForm f) {
        return in("product_links", token, () -> idempotency.run("ONLINE_ORDER", key, f, OnlineOrderService.Placed.class, () -> orders.place(token, f)));
    }

    @GetMapping("/orders/{token}")
    Map<String, Object> order(@PathVariable String token) {
        return in("online_orders", token, () -> orders.customerView(token));
    }

    @PostMapping("/orders/{token}/proof")
    Map<String, Object> proof(@PathVariable String token, @RequestPart("file") MultipartFile file) throws IOException {
        byte[] bytes = file.getBytes();
        return in("online_orders", token, () -> orders.proof(token, file.getOriginalFilename(), bytes));
    }

    @GetMapping("/orders/{token}/receipt")
    ResponseEntity<byte[]> receipt(@PathVariable String token, @RequestParam(defaultValue = "false") boolean download) {
        return DocumentController.pdf(in("online_orders", token, () -> orders.customerReceipt(token)), download);
    }

    @GetMapping("/orders/{token}/letterhead")
    ResponseEntity<byte[]> letterhead(@PathVariable String token) {
        return DocumentController.image(in("online_orders", token, () -> orders.customerLetterhead(token)));
    }

    private <T> T in(String table, String token, Supplier<T> work) {
        Long tenant = jdbc.queryForList("""
                SELECT x.tenant_id FROM %s x JOIN tenants t ON t.id = x.tenant_id JOIN subscriptions s ON s.tenant_id = t.id
                 WHERE x.token = :token AND t.status = 'ACTIVE' AND s.status IN ('TRIALING', 'ACTIVE', 'PAST_DUE')""".formatted(table), Map.of("token", token), Long.class)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Page"));
        return acting.visitor(tenant, work);
    }
}
