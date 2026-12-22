package com.inventrypro.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;
import java.util.List;

/** All environment-specific configuration. Values come from environment variables; see docs/ENVIRONMENT_VARIABLES.md. */
@ConfigurationProperties("app")
public record AppProperties(
        String webUrl,
        String apiUrl,
        @DefaultValue List<String> corsOrigins,
        Security security,
        Payments payments,
        Storage storage,
        Mail mail,
        BootstrapAdmin bootstrapAdmin,
        @DefaultValue Push push,
        @DefaultValue Whatsapp whatsapp,
        @DefaultValue("true") boolean jobsEnabled) {

    public record Security(
            String jwtSecret,
            String encryptionKey,
            @DefaultValue("15m") Duration accessTokenTtl,
            @DefaultValue("12h") Duration refreshTokenTtl,
            @DefaultValue("true") boolean cookieSecure,
            @DefaultValue("Strict") String cookieSameSite,
            @DefaultValue("12") int bcryptStrength,
            @DefaultValue("20") int authRequestsPerMinute,
            @DefaultValue("600") int apiRequestsPerMinute) {}

    public record Payments(@DefaultValue("false") boolean sandboxEnabled, Paystack paystack) {
        public record Paystack(String secretKey, @DefaultValue("https://api.paystack.co") String baseUrl) {}
    }

    public record Storage(
            @DefaultValue("local") String provider,
            @DefaultValue("./storage") String localPath,
            @DefaultValue("8MB") org.springframework.util.unit.DataSize maxFileSize,
            S3 s3) {
        public record S3(String endpoint, String region, String bucket, String accessKey, String secretKey,
                         @DefaultValue("false") boolean pathStyle) {}
    }

    public record Mail(@DefaultValue("false") boolean enabled, @DefaultValue("no-reply@localhost") String from) {}

    /**
     * The platform owner's sign-in. {@code reset} puts the password back to the configured one on the next start (for a
     * forgotten password); {@code mustChangePassword} asks for a new password at first sign-in.
     */
    public record BootstrapAdmin(String email, String password, @DefaultValue("false") boolean reset,
                                 @DefaultValue("true") boolean mustChangePassword) {}

    /**
     * Web Push. {@code subject} is the contact push services use for abuse reports: a mailto: or https: URL (Apple
     * rejects others). Only endpoints on {@code allowedHosts} (or their subdomains) are accepted, so a subscription
     * cannot make the server call an arbitrary address.
     */
    public record Push(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("mailto:no-reply@localhost") String subject,
            @DefaultValue({"fcm.googleapis.com", "android.googleapis.com", "push.services.mozilla.com", "push.apple.com", "notify.windows.com"})
            List<String> allowedHosts) {}

    /**
     * WhatsApp gateways. Businesses type in their gateway's address, so only public HTTPS addresses are called unless
     * {@code allowPrivateHosts} is on (development, for a gateway running on the same machine).
     */
    public record Whatsapp(@DefaultValue("false") boolean allowPrivateHosts) {}
}
