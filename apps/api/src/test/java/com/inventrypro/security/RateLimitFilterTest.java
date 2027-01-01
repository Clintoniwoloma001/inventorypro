package com.inventrypro.security;

import com.inventrypro.common.AppProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RateLimitFilterTest {
    private final RateLimitFilter filter;

    RateLimitFilterTest() {
        AppProperties.Security limits = new AppProperties.Security(null, null, null, null, false, null, 4, 5, 10);
        AppProperties props = mock(AppProperties.class, RETURNS_DEEP_STUBS);
        when(props.security()).thenReturn(limits);
        filter = new RateLimitFilter(props);
    }

    private int ask(String method, String path, String session) throws Exception {
        MockHttpServletRequest q = new MockHttpServletRequest(method, path);
        q.setRemoteAddr("10.0.0.1");
        if (session != null) q.addHeader("Authorization", "Bearer " + session);
        MockHttpServletResponse r = new MockHttpServletResponse();
        filter.doFilter(q, r, new MockFilterChain());
        return r.getStatus();
    }

    /** Waits out the last seconds of a minute, so that a test never straddles two windows. */
    private static void early() throws InterruptedException {
        long left = 60_000 - System.currentTimeMillis() % 60_000;
        if (left < 5_000) Thread.sleep(left + 50);
    }

    @Test
    void oneBusyPersonDoesNotStopTheOthersBehindTheSameAddress() throws Exception {
        early();
        for (int i = 0; i < 10; i++) assertThat(ask("GET", "/api/hospital/patients", "ada")).isEqualTo(200);
        assertThat(ask("GET", "/api/hospital/patients", "ada")).isEqualTo(429);
        for (int i = 0; i < 10; i++) assertThat(ask("GET", "/api/hospital/patients", "ben")).isEqualTo(200);
    }

    @Test
    void madeUpSessionsDoNotGetRoundTheAddressLimit() throws Exception {
        early();
        int refused = 0;
        for (int i = 0; i < 10 * RateLimitFilter.PEOPLE_PER_ADDRESS + 20; i++) if (ask("GET", "/api/hospital/patients", "fake" + i) == 429) refused++;
        assertThat(refused).isEqualTo(20);
    }

    @Test
    void signingInStaysLimitedByAddressWhateverIsSent() throws Exception {
        early();
        for (int i = 0; i < 5; i++) assertThat(ask("POST", "/api/auth/login", "x" + i)).isEqualTo(200);
        assertThat(ask("POST", "/api/auth/login", "another")).isEqualTo(429);
    }
}
