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
 * Fixed-window limits per client address, strict on credential endpoints. Counters are per instance; when running
 * several API instances also set a limit at the proxy (deploy/nginx). Account lockout is stored in MySQL and is global.
 */
public class RateLimitFilter extends OncePerRequestFilter {
    private record Window(long minute, AtomicInteger count) {}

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
        return "POST".equals(r.getMethod()) && (r.getRequestURI().startsWith("/api/public/shop/") || r.getRequestURI().startsWith("/api/public/orders/") || r.getRequestURI().startsWith("/api/public/booking/") || r.getRequestURI().startsWith("/api/public/appointment/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        long minute = System.currentTimeMillis() / 60_000;
        boolean auth = sensitive(req), shop = shop(req);
        Window w = windows.compute((auth ? "auth|" : shop ? "shop|" : "api|") + req.getRemoteAddr(),
                (k, v) -> v == null || v.minute != minute ? new Window(minute, new AtomicInteger()) : v);
        if (windows.size() > 50_000) windows.values().removeIf(x -> x.minute != minute);
        if (w.count.incrementAndGet() > (auth || shop ? authLimit : apiLimit)) {
            res.setStatus(429);
            res.setHeader("Retry-After", String.valueOf(60 - (System.currentTimeMillis() / 1000) % 60));
            res.setContentType(MediaType.APPLICATION_JSON_VALUE);
            res.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many attempts. Wait a minute and try again.\",\"fields\":{},\"details\":{}}");
            return;
        }
        chain.doFilter(req, res);
    }
}
