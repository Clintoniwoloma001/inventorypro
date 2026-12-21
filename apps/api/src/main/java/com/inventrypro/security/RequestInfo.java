package com.inventrypro.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/** Client details for sessions and audit records. */
public record RequestInfo(String ip, String userAgent) {
    public static RequestInfo current() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes a) return of(a.getRequest());
        return new RequestInfo(null, null);
    }

    public static RequestInfo of(HttpServletRequest r) {
        String ua = r.getHeader("User-Agent");
        return new RequestInfo(r.getRemoteAddr(), ua != null && ua.length() > 255 ? ua.substring(0, 255) : ua);
    }
}
