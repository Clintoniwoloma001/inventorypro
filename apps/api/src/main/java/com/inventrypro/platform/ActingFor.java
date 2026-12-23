package com.inventrypro.platform;

import com.inventrypro.billing.Product;
import com.inventrypro.common.ApiException;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantContext;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Runs work inside one business for someone who does not belong to it, with no more rights than the work needs. */
@Component
@RequiredArgsConstructor
public class ActingFor {
    private final NamedParameterJdbcTemplate jdbc;
    private final com.inventrypro.security.SessionService sessions;

    /**
     * As InventryPro support, for the signed-in administrator, with only the permissions given. The business's own
     * activity log shows the administrator's name as platform support.
     */
    public <T> T support(long tenantId, Set<String> permissions, Supplier<T> work) {
        String product = jdbc.queryForList("SELECT product FROM tenants WHERE id = :t", Map.of("t", tenantId), String.class).stream()
                .findFirst().orElseThrow(() -> ApiException.notFound("Business"));
        AuthPrincipal a = Principals.require();
        AuthPrincipal support = new AuthPrincipal(AuthPrincipal.Type.SUPPORT, a.sessionId(), tenantId, null, a.adminId(), null, a.name() + " (InventryPro)", a.email(), true, true,
                Set.of(), permissions, a.adminRole(), false, null, null, Product.valueOf(product));
        return as(new UsernamePasswordAuthenticationToken(support, null, List.of()), tenantId, work);
    }

    /** As a member of the public (a customer), even if the browser happens to be signed in to some business. */
    public <T> T visitor(long tenantId, Supplier<T> work) {
        return as(null, tenantId, work);
    }

    /** Somebody's rights as they stand now. Used only to fill the demo hospital through its own staff. */
    AuthPrincipal principal(long tenantId, long userId) {
        String session = sessions.openUser(tenantId, userId).sessionId();
        AuthPrincipal p = sessions.principal(session).orElseThrow(() -> ApiException.notFound("User"));
        jdbc.update("DELETE FROM auth_sessions WHERE id = :s", Map.of("s", session));
        return p;
    }

    <T> T user(AuthPrincipal p, Supplier<T> work) {
        return as(new UsernamePasswordAuthenticationToken(p, null, List.of()), p.tenantId(), work);
    }

    private static <T> T as(UsernamePasswordAuthenticationToken who, long tenantId, Supplier<T> work) {
        SecurityContext before = SecurityContextHolder.getContext();
        SecurityContext acting = SecurityContextHolder.createEmptyContext();
        acting.setAuthentication(who);
        SecurityContextHolder.setContext(acting);
        try {
            return TenantContext.callAs(tenantId, work);
        } finally {
            SecurityContextHolder.setContext(before);
        }
    }
}
