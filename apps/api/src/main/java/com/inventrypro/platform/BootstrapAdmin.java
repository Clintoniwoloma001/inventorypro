package com.inventrypro.platform;

import com.inventrypro.common.AppProperties;
import com.inventrypro.common.Clock;
import com.inventrypro.common.SqlRows;
import com.inventrypro.org.AuthService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Makes sure the platform owner from PLATFORM_ADMIN_EMAIL and PLATFORM_ADMIN_PASSWORD can sign in at /admin.
 *
 * <ul>
 *   <li>No administrator with that email: one is created as a super administrator. Changing PLATFORM_ADMIN_EMAIL
 *       therefore gives the platform a new owner sign-in on the next start; earlier administrators are kept.</li>
 *   <li>The administrator exists: nothing changes, unless PLATFORM_ADMIN_RESET=true, which sets the password back to
 *       PLATFORM_ADMIN_PASSWORD, re-enables and unlocks the account (turn it off again afterwards).</li>
 *   <li>PLATFORM_ADMIN_MUST_CHANGE_PASSWORD (default true) asks for a new password at first sign-in.</li>
 * </ul>
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BootstrapAdmin implements ApplicationRunner {
    static final int MIN_LENGTH = 8;
    private final AppProperties props;
    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder encoder;

    @Override
    public void run(ApplicationArguments args) {
        var b = props.bootstrapAdmin();
        boolean none = jdbc.queryForObject("SELECT COUNT(*) FROM platform_admins", Map.of(), Long.class) == 0;
        if (b == null || b.email() == null || b.email().isBlank() || b.password() == null || b.password().length() < MIN_LENGTH) {
            if (none) log.warn("No platform administrator exists. Set PLATFORM_ADMIN_EMAIL and PLATFORM_ADMIN_PASSWORD ({}+ characters) and restart to create one.", MIN_LENGTH);
            return;
        }
        String email = AuthService.normalise(b.email());
        List<Long> found = jdbc.queryForList("SELECT id FROM platform_admins WHERE email = :e", Map.of("e", email), Long.class);
        if (found.isEmpty()) {
            jdbc.update("""
                    INSERT INTO platform_admins (email, password_hash, full_name, role, status, must_change_password, created_at, updated_at)
                    VALUES (:e, :h, 'Platform Owner', 'SUPER_ADMIN', 'ACTIVE', :m, :now, :now)""",
                    SqlRows.bind(map("e", email, "h", encoder.encode(b.password()), "m", b.mustChangePassword(), "now", Clock.now())));
            log.info("Created the platform super administrator {}.", email);
        } else if (b.reset()) {
            jdbc.update("""
                    UPDATE platform_admins SET password_hash = :h, status = 'ACTIVE', role = 'SUPER_ADMIN', must_change_password = :m,
                           failed_attempts = 0, locked_until = NULL, updated_at = :now WHERE id = :id""",
                    SqlRows.bind(map("h", encoder.encode(b.password()), "m", b.mustChangePassword(), "now", Clock.now(), "id", found.getFirst())));
            log.warn("PLATFORM_ADMIN_RESET is on: the password of {} was set back to PLATFORM_ADMIN_PASSWORD. Turn the reset off again.", email);
        }
    }
}
