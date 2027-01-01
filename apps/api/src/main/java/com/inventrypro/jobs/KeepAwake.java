package com.inventrypro.jobs;

import com.inventrypro.common.AppProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;

/**
 * The live server is stopped after five minutes without a visitor, which would cut a long bulk message short. While there
 * are messages to send, it visits its own public address once a minute; when they are done it may sleep again.
 */
@Component
@RequiredArgsConstructor
public class KeepAwake {
    private static final Duration EVERY = Duration.ofMinutes(1);
    private final AppProperties props;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private Instant last = Instant.EPOCH;

    /** Called by one scheduled job only. Failure does not matter: the next minute tries again. */
    public void ping() {
        String url = props.apiUrl();
        if (url == null || !url.startsWith("https://") || last.plus(EVERY).isAfter(Instant.now())) return;
        last = Instant.now();
        http.sendAsync(HttpRequest.newBuilder(URI.create(url.replaceAll("/+$", "") + "/api/public/info")).timeout(Duration.ofSeconds(20)).build(), HttpResponse.BodyHandlers.discarding())
                .exceptionally(e -> null);
    }
}
