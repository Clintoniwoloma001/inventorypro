package com.inventrypro.org;

import com.inventrypro.billing.PlanService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.platform.PlatformSettings;
import com.inventrypro.security.AuthCookies;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.security.SessionService;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
@PublicEndpoint
public class PublicController {
    private final ProvisioningService provisioning;
    private final PlanService plans;
    private final SessionService sessions;
    private final AuthCookies cookies;
    private final PlatformSettings settings;

    @GetMapping("/plans")
    List<Row> plans(@org.springframework.web.bind.annotation.RequestParam(defaultValue = "BUSINESS") com.inventrypro.billing.Product product) {
        return plans.listPublic(product);
    }

    @GetMapping("/info")
    Map<String, Object> info() {
        return Map.of("supportEmail", settings.get("brand.support_email", ""), "supportPhone", settings.get("brand.support_phone", ""),
                "registrationOpen", Boolean.parseBoolean(settings.get("registration.enabled", "true")));
    }

    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    AuthController.TokenResponse register(@Valid @RequestBody ProvisioningService.Registration r, HttpServletResponse res) {
        if (!Boolean.parseBoolean(settings.get("registration.enabled", "true"))) {
            throw ApiException.rule("REGISTRATION_CLOSED", "New registrations are paused. Contact InventryPro support.");
        }
        if (r.administrator().password() == null) throw ApiException.badRequest("WEAK_PASSWORD", "Choose a password.");
        var p = provisioning.provision(r, "SELF_SERVICE");
        var s = sessions.openUser(p.tenantId(), p.ownerId());
        cookies.set(res, AuthCookies.USER, s.refreshToken());
        return new AuthController.TokenResponse(s.accessToken(), s.expiresInSeconds());
    }
}
