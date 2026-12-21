package com.inventrypro.security;

import com.inventrypro.common.AppProperties;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.List;

@Configuration
@RequiredArgsConstructor
public class SecurityConfig implements WebMvcConfigurer {
    private final AppProperties props;
    private final AccessInterceptor access;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(access).addPathPatterns("/api/**");
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(props.security().bcryptStrength());
    }

    /**
     * Business calls authenticate with an Authorization header, which browsers never attach by themselves, so they are
     * not exposed to CSRF. Only the refresh and logout endpoints use a cookie; it is HttpOnly and SameSite, and those
     * endpoints also demand a custom header (see AuthCookies).
     */
    @Bean
    SecurityFilterChain chain(HttpSecurity http, JwtService jwt, SessionService sessions) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(c -> c.configurationSource(cors()))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .headers(h -> h
                        .frameOptions(f -> f.deny())
                        .contentTypeOptions(c -> {})
                        .httpStrictTransportSecurity(s -> s.includeSubDomains(true).maxAgeInSeconds(31_536_000))
                        .referrerPolicy(r -> r.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER))
                        .permissionsPolicyHeader(p -> p.policy("camera=(self), microphone=(), geolocation=()"))
                        .contentSecurityPolicy(c -> c.policyDirectives(
                                "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; script-src 'self'; frame-ancestors 'none'")))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers("/actuator/health/**", "/actuator/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Public API paths are repeated here so that a mistaken annotation alone cannot open an endpoint.
                        .requestMatchers("/api/public/**", "/api/auth/login", "/api/auth/refresh", "/api/auth/logout",
                                "/api/auth/password/forgot", "/api/auth/password/reset", "/api/auth/verify-email",
                                "/api/platform/auth/login", "/api/platform/auth/refresh", "/api/platform/auth/logout",
                                "/api/webhooks/**").permitAll()
                        .requestMatchers("/api/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((q, r, x) -> write(r, 401, "NOT_SIGNED_IN", "Sign in to continue."))
                        .accessDeniedHandler((q, r, x) -> write(r, 403, "NOT_PERMITTED", "This action is not available.")))
                .addFilterBefore(new JwtAuthFilter(jwt, sessions), UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(new RateLimitFilter(props), JwtAuthFilter.class);
        return http.build();
    }

    private static void write(HttpServletResponse r, int status, String code, String message) throws java.io.IOException {
        r.setStatus(status);
        r.setContentType(MediaType.APPLICATION_JSON_VALUE);
        r.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"" + message + "\",\"fields\":{},\"details\":{}}");
    }

    private UrlBasedCorsConfigurationSource cors() {
        CorsConfiguration c = new CorsConfiguration();
        c.setAllowedOrigins(props.corsOrigins());
        c.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
        c.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Requested-With"));
        c.setExposedHeaders(List.of("Content-Disposition", "Retry-After"));
        c.setAllowCredentials(true);
        c.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource s = new UrlBasedCorsConfigurationSource();
        s.registerCorsConfiguration("/api/**", c);
        return s;
    }
}
