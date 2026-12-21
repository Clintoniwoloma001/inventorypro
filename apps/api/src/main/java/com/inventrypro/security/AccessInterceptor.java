package com.inventrypro.security;

import com.inventrypro.billing.EntitlementService;
import com.inventrypro.common.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.stereotype.Component;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

/**
 * Enforces access on every controller method. The default is deny: a method without an access annotation is refused
 * here and also stops the application from starting (see {@link AccessAnnotationsValidator}).
 */
@Component
@RequiredArgsConstructor
public class AccessInterceptor implements HandlerInterceptor {
    static final List<Class<? extends Annotation>> ACCESS =
            List.of(PublicEndpoint.class, TenantUser.class, Can.class, PlatformRole.class);
    private static final Set<String> USABLE = Set.of("TRIALING", "ACTIVE", "PAST_DUE");
    private static final Set<String> READ_METHODS = Set.of("GET", "HEAD", "OPTIONS");

    private final EntitlementService entitlements;

    /** Method-level annotations replace class-level ones. */
    static <A extends Annotation> A find(HandlerMethod h, Class<A> type) {
        boolean methodDecides = ACCESS.contains(type)
                && ACCESS.stream().anyMatch(a -> AnnotatedElementUtils.hasAnnotation(h.getMethod(), a));
        A onMethod = AnnotatedElementUtils.findMergedAnnotation(h.getMethod(), type);
        if (onMethod != null || methodDecides) return onMethod;
        return AnnotatedElementUtils.findMergedAnnotation(h.getBeanType(), type);
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod h) || !h.getBeanType().getName().startsWith("com.inventrypro")) return true;
        if (find(h, PublicEndpoint.class) != null) return true;

        AuthPrincipal p = Principals.require();
        PlatformRole platform = find(h, PlatformRole.class);
        if (platform != null) {
            requirePlatform(p, platform, request);
            return true;
        }

        Can can = find(h, Can.class);
        if (can == null && find(h, TenantUser.class) == null) {
            throw ApiException.forbidden("NOT_PERMITTED", "This action is not available.");
        }
        if (!p.isTenantScoped()) throw ApiException.forbidden("NOT_PERMITTED", "Platform accounts cannot use business features.");

        boolean read = READ_METHODS.contains(request.getMethod());
        if (p.type() == AuthPrincipal.Type.SUPPORT && !read) {
            throw ApiException.forbidden("SUPPORT_READ_ONLY", "Support access is read-only.");
        }
        if (p.mustChangePassword() && !request.getRequestURI().startsWith("/api/auth/")) {
            throw ApiException.forbidden("PASSWORD_CHANGE_REQUIRED", "Change your password before continuing.");
        }
        if (find(h, AllowInactiveSubscription.class) == null) requireUsableTenant(p, read);
        if (can != null && Arrays.stream(can.value()).noneMatch(p::can)) {
            throw ApiException.forbidden("NOT_PERMITTED", "Your role does not allow this action.");
        }
        RequiresFeature feature = find(h, RequiresFeature.class);
        if (feature != null) entitlements.requireFeature(feature.value());
        return true;
    }

    private void requirePlatform(AuthPrincipal p, PlatformRole rule, HttpServletRequest request) {
        if (p.type() != AuthPrincipal.Type.PLATFORM_ADMIN) {
            throw ApiException.forbidden("NOT_PERMITTED", "This area is for platform administrators.");
        }
        if (p.mustChangePassword() && !request.getRequestURI().startsWith("/api/platform/auth/")) {
            throw ApiException.forbidden("PASSWORD_CHANGE_REQUIRED", "Change your password before continuing.");
        }
        if (rule.value().length > 0 && !"SUPER_ADMIN".equals(p.adminRole())
                && Arrays.stream(rule.value()).noneMatch(r -> r.equals(p.adminRole()))) {
            throw ApiException.forbidden("NOT_PERMITTED", "Your platform role does not allow this action.");
        }
    }

    private void requireUsableTenant(AuthPrincipal p, boolean read) {
        if (!"ACTIVE".equals(p.tenantStatus())) {
            throw ApiException.forbidden("TENANT_SUSPENDED", "This business account is suspended. Contact InventryPro support.");
        }
        if (!read && !USABLE.contains(String.valueOf(p.subscriptionStatus()))) {
            throw ApiException.paymentRequired("SUBSCRIPTION_INACTIVE",
                    "Your subscription is not active. Your records are safe and viewable; renew to record new transactions.");
        }
    }
}
