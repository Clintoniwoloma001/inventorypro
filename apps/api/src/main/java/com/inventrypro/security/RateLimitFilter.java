package com.inventrypro.security;

import com.inventrypro.common.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Fixed-window limits, strict per client address on credential endpoints. Ordinary requests are counted per signed-in
 * session, because the whole staff of a hospital or shop often shares one address; the address has a higher ceiling of
 * its own, so made-up sessions gain nothing. Counters are per instance; when running
 * several API instances also set a limit at the proxy (deploy/nginx). Account lockout is stored in MySQL and is global.
 */
public class RateLimitFilter extends OncePerRequestFilter {
    private record Window(long minute, AtomicInteger count) {}

    /** How many busy people one address may hold before it is limited as a whole. */
    static final int PEOPLE_PER_ADDRESS = 15;

    private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
    private final int authLimit;
    private final int apiLimit;

    public RateLimitFilter(AppProperties props) {
        authLimit = props.security().authRequestsPerMinute();
        apiLimit = props.security().apiRequestsPerMinute();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest r) {
        return !r.getRequestURI().startsWith("/api/") || "OPTIONS".equals(r.getMethod());
    }

    private static boolean sensitive(HttpServletRequest r) {
        String u = r.getRequestURI();
        return "POST".equals(r.getMethod()) && (u.startsWith("/api/public/register") || u.startsWith("/api/public/demo-requests") || u.endsWith("/auth/login")
                || u.contains("/auth/password/") || u.endsWith("/auth/verify-email"));
    }

    /** Orders and payment pictures from customers, who are not signed in. */
    private static boolean shop(HttpServletRequest r) {
        return "POST".equals(r.getMethod()) && (r.getRequestURI().startsWith("/api/public/shop/") || r.getRequestURI().startsWith("/api/public/orders/") || r.getRequestURI().startsWith("/api/public/booking/") || r.getRequestURI().startsWith("/api/public/jobs/") || r.getRequestURI().startsWith("/api/public/appointment/"));
    }

    private int count(String key, long minute) {
        return windows.compute(key, (k, v) -> v == null || v.minute != minute ? new Window(minute, new AtomicInteger()) : v).count.incrementAndGet();
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        long minute = System.currentTimeMillis() / 60_000;
        boolean auth = sensitive(req), shop = shop(req);
        String address = req.getRemoteAddr(), session = auth || shop ? null : req.getHeader("Authorization");
        boolean over;
        if (auth || shop) over = count((auth ? "auth|" : "shop|") + address, minute) > authLimit;
        else if (session == null) over = count("api|" + address, minute) > apiLimit;
        else over = count("address|" + address, minute) > (long) apiLimit * PEOPLE_PER_ADDRESS || count("session|" + Tokens.sha256(session), minute) > apiLimit;
        if (windows.size() > 50_000) windows.values().removeIf(x -> x.minute != minute);
        if (over) {
            res.setStatus(429);
            res.setHeader("Retry-After", String.valueOf(60 - (System.currentTimeMillis() / 1000) % 60));
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            res.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many attempts. Wait a minute and try again.\",\"fields\":{},\"details\":{}}");
            return;
        }
        chain.doFilter(req, res);
    }
}
