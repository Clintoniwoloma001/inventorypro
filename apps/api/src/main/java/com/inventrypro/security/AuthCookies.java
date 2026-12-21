package com.inventrypro.security;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.AppProperties;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Arrays;
import java.util.Optional;

/** Refresh-token cookie handling. Tenant and platform sessions use separate cookies on separate paths. */
@Component
@RequiredArgsConstructor
public class AuthCookies {
    public static final String USER = "ip_refresh";
    public static final String ADMIN = "ip_admin_refresh";
    private final AppProperties props;

    public void set(HttpServletResponse res, String name, String value) {
        write(res, name, value, props.security().refreshTokenTtl());
    }

    public void clear(HttpServletResponse res, String name) {
        write(res, name, "", Duration.ZERO);
    }

    private void write(HttpServletResponse res, String name, String value, Duration age) {
        res.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(name, value).httpOnly(true)
                .secure(props.security().cookieSecure()).sameSite(props.security().cookieSameSite())
                .path(ADMIN.equals(name) ? "/api/platform/auth" : "/api/auth").maxAge(age).build().toString());
    }

    /** A cross-site form cannot add this header, and a cross-site script would need a CORS grant to do so. */
    public Optional<String> read(HttpServletRequest req, String name) {
        if (req.getHeader("X-Requested-With") == null) {
            throw ApiException.forbidden("CSRF_HEADER_MISSING", "The request is missing a required header.");
        }
        return req.getCookies() == null ? Optional.empty() : Arrays.stream(req.getCookies())
                .filter(c -> c.getName().equals(name)).map(Cookie::getValue).filter(v -> !v.isBlank()).findFirst();
    }
}
