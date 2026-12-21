package com.inventrypro.security;

import com.inventrypro.tenancy.TenantContext;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/** Turns a bearer token into a principal and fixes the tenant for the request. */
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {
    private final JwtService jwt;
    private final SessionService sessions;

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        String header = req.getHeader(HttpHeaders.AUTHORIZATION);
        try {
            if (header != null && header.startsWith("Bearer ")) {
                jwt.sessionId(header.substring(7)).flatMap(sessions::principal).ifPresent(p -> {
                    SecurityContextHolder.getContext().setAuthentication(UsernamePasswordAuthenticationToken.authenticated(p, null, List.of()));
                    TenantContext.set(p.tenantId());
                    if (p.tenantId() != null) MDC.put("tenant", String.valueOf(p.tenantId()));
                    MDC.put("actor", p.type() + ":" + (p.userId() != null ? p.userId() : p.adminId()));
                });
            }
            chain.doFilter(req, res);
        } finally {
            TenantContext.clear();
            SecurityContextHolder.clearContext();
            MDC.remove("tenant");
            MDC.remove("actor");
        }
    }
}
