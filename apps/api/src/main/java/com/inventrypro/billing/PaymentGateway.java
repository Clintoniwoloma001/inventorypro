package com.inventrypro.billing;

import java.math.BigDecimal;

/**
 * A subscription payment provider. {@link PaymentGateways} chooses the active one. Every call that touches money names
 * the mode (test or live) explicitly, so a payment started in test mode is always verified with the test credentials.
 */
public interface PaymentGateway {
    String name();

    /** Whether the provider is switched on and holds a secret key for its current mode. Never exposes the key. */
    boolean configured();

    /** The mode new payments start in. */
    boolean testMode();

    Checkout initialize(String reference, String email, BigDecimal amount, String currency, String callbackUrl, boolean test);

    /** Asks the provider for the true state of a transaction. This is the only evidence that activates a subscription. */
    Verification verify(String reference, boolean test);

    Verification chargeSavedCard(String reference, String email, BigDecimal amount, String currency, String authorizationCode, boolean test);

    boolean signatureValid(byte[] body, String signature);

    /** Identifies the provider account a saved card belongs to; a card saved under one cannot be charged under another. */
    default String account(boolean test) {
        return name() + ":" + (test ? "TEST" : "LIVE");
    }

    record Checkout(String authorizationUrl) {}

    record Verification(Outcome outcome, String reference, BigDecimal amount, String currency, String gatewayTransactionId, String channel,
                        String failureReason, String reusableAuthorization, String cardLast4, String cardBrand) {
        public enum Outcome { SUCCESS, FAILED, PENDING, ABANDONED }

        static Verification unresolved(String reference, Outcome outcome, String reason) {
            return new Verification(outcome, reference, null, null, null, null, reason, null, null, null);
        }
    }
}
