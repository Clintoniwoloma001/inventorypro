package com.inventrypro.billing;

import com.inventrypro.security.PublicEndpoint;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/** Public, but every call must carry a valid provider signature over the raw body. */
@RestController
@RequiredArgsConstructor
public class WebhookController {
    private final WebhookService service;

    @PostMapping("/api/webhooks/payments/{provider}")
    @PublicEndpoint
    void receive(@PathVariable String provider, @RequestBody byte[] body,
                 @RequestHeader(value = "x-paystack-signature", required = false) String signature) {
        service.receive(provider, body, signature);
    }
}
