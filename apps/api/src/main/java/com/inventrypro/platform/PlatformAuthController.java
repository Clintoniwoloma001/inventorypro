package com.inventrypro.platform;

import com.inventrypro.common.ApiException;
import com.inventrypro.org.AuthController;
import com.inventrypro.security.AuthCookies;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.security.JwtService;
import com.inventrypro.security.PlatformRole;
import com.inventrypro.security.Principals;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.security.SessionService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/platform/auth")
@RequiredArgsConstructor
public class PlatformAuthController {
    private final PlatformAuthService auth;
    private final SessionService sessions;
    private final AuthCookies cookies;
    private final JwtService jwt;

    record ChangeRequest(@NotBlank String currentPassword, @NotBlank @Size(max = 200) String newPassword) {}

    @PostMapping("/login")
    @PublicEndpoint
    AuthController.TokenResponse login(@Valid @RequestBody AuthController.LoginRequest r, HttpServletResponse res) {
        var s = auth.login(r.email(), r.password());
        cookies.set(res, AuthCookies.ADMIN, s.refreshToken());
        return new AuthController.TokenResponse(s.accessToken(), s.expiresInSeconds());
    }

    @PostMapping("/refresh")
    @PublicEndpoint
    ResponseEntity<AuthController.TokenResponse> refresh(HttpServletRequest req, HttpServletResponse res) {
        // No session cookie means no administrator is signed in on this browser: a normal answer (204), not an error.
        String token = cookies.read(req, AuthCookies.ADMIN).orElse(null);
        if (token == null) return ResponseEntity.noContent().build();
        try {
            var s = sessions.refresh(token, AuthPrincipal.Type.PLATFORM_ADMIN);
            if (s.refreshToken() != null) cookies.set(res, AuthCookies.ADMIN, s.refreshToken());
            return ResponseEntity.ok(new AuthController.TokenResponse(s.accessToken(), s.expiresInSeconds()));
        } catch (ApiException e) {
            cookies.clear(res, AuthCookies.ADMIN);
            throw e;
        }
    }

    @PostMapping("/logout")
    @PublicEndpoint
    void logout(HttpServletRequest req, HttpServletResponse res) {
        cookies.read(req, AuthCookies.ADMIN).ifPresent(t -> {
            try {
                jwt.sessionId(sessions.refresh(t, AuthPrincipal.Type.PLATFORM_ADMIN).accessToken()).ifPresent(id -> sessions.revoke(id, "LOGOUT"));
            } catch (ApiException alreadyEnded) {
                // Nothing left to revoke.
            }
        });
        Principals.current().filter(p -> p.type() == AuthPrincipal.Type.PLATFORM_ADMIN).ifPresent(p -> sessions.revoke(p.sessionId(), "LOGOUT"));
        cookies.clear(res, AuthCookies.ADMIN);
    }

    @GetMapping("/me")
    @PlatformRole
    Map<String, Object> me() {
        AuthPrincipal p = Principals.require();
        return Map.of("id", p.adminId(), "name", p.name(), "email", p.email(), "role", p.adminRole(), "mustChangePassword", p.mustChangePassword());
    }

    @PostMapping("/password")
    @PlatformRole
    void change(@Valid @RequestBody ChangeRequest r) {
        auth.changePassword(r.currentPassword(), r.newPassword());
    }
}
