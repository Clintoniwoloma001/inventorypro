package com.inventrypro.billing;

import com.inventrypro.common.AppProperties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.security.GeneralSecurityException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Stand-in for Paystack on a developer machine. It follows the same initialise / webhook / verify sequence, but the
 * "customer" approves or declines on a clearly marked test page and no money moves.
 *
 * <p>It exists only under the dev and test profiles with APP_PAYMENTS_SANDBOX_ENABLED=true, and only takes payments
 * while Paystack is not switched on in the platform settings.
 */
@Component
@Profile({"dev", "test"})
@ConditionalOnProperty(name = "app.payments.sandbox-enabled", havingValue = "true")
public class SandboxGateway implements PaymentGateway {
    static final String SIGNING_KEY = "sandbox-webhook-signing-key";
    private final AppProperties props;
    private final Map<String, Verification> transactions = new ConcurrentHashMap<>();

    public SandboxGateway(AppProperties props) {
        this.props = props;
    }

    @Override
    public String name() {
        return "SANDBOX";
    }

    @Override
    public boolean configured() {
        return true;
    }

    @Override
    public boolean testMode() {
        return true;
    }

    @Override
    public Checkout initialize(String reference, String email, BigDecimal amount, String currency, String callbackUrl, boolean test) {
        transactions.put(reference, new Verification(Verification.Outcome.PENDING, reference, amount, currency, null, null, null, null, null, null));
        return new Checkout(props.webUrl() + "/sandbox-checkout?reference=" + reference);
    }

    @Override
    public Verification verify(String reference, boolean test) {
        return transactions.getOrDefault(reference, Verification.unresolved(reference, Verification.Outcome.ABANDONED, "Unknown test reference"));
    }

    @Override
    public Verification chargeSavedCard(String reference, String email, BigDecimal amount, String currency, String authorizationCode, boolean test) {
        transactions.put(reference, new Verification(Verification.Outcome.PENDING, reference, amount, currency, null, null, null, null, null, null));
        return decide(reference, !authorizationCode.contains("DECLINE"));
    }

    @Override
    public boolean signatureValid(byte[] body, String signature) {
        return signature != null && PaystackGateway.hmacMatches(body, signature, SIGNING_KEY);
    }

    /** Records the tester's decision. Amounts stay as they were at initialisation. */
    public Verification decide(String reference, boolean approve) {
        return transactions.computeIfPresent(reference, (r, t) -> t.outcome() != Verification.Outcome.PENDING ? t
                : new Verification(approve ? Verification.Outcome.SUCCESS : Verification.Outcome.FAILED, r, t.amount(), t.currency(),
                    "TEST-" + UUID.randomUUID().toString().substring(0, 12), "card", approve ? "Approved (test)" : "Declined (test)",
                    approve ? "AUTH_TEST_" + r : null, "4081", "visa"));
    }

    static String sign(byte[] body) {
        try {
            return PaystackGateway.hmac(body, SIGNING_KEY);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
