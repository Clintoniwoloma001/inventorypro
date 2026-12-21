package com.inventrypro.billing;

import com.inventrypro.common.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

/**
 * Chooses the provider for new payments: Paystack as soon as a super administrator has switched it on with keys.
 * On a developer machine, until then, the local test checkout stands in. Elsewhere there is no stand-in, and checkout
 * explains that online payment is not set up.
 */
@Component
@RequiredArgsConstructor
public class PaymentGateways {
    private final PaystackGateway paystack;
    private final ObjectProvider<SandboxGateway> sandbox;

    public PaymentGateway active() {
        SandboxGateway local = sandbox.getIfAvailable();
        return paystack.configured() || local == null ? paystack : local;
    }

    /** The provider that handled an existing payment. */
    public PaymentGateway named(String name) {
        if (paystack.name().equalsIgnoreCase(name)) return paystack;
        SandboxGateway local = sandbox.getIfAvailable();
        if (local != null && local.name().equalsIgnoreCase(name)) return local;
        throw ApiException.notFound("Payment provider");
    }
}
