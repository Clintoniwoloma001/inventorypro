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

import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/**
 * Creates the first super administrator from PLATFORM_ADMIN_EMAIL and PLATFORM_ADMIN_PASSWORD, only while no
 * administrator exists. The password must be changed at first sign-in, after which the variables can be removed.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class BootstrapAdmin implements ApplicationRunner {
    private final AppProperties props;
    private final NamedParameterJdbcTemplate jdbc;
    private final PasswordEncoder encoder;

    @Override
    public void run(ApplicationArguments args) {
        if (jdbc.queryForObject("SELECT COUNT(*) FROM platform_admins", Map.of(), Long.class) > 0) return;
        var b = props.bootstrapAdmin();
        if (b == null || b.email() == null || b.email().isBlank() || b.password() == null || b.password().length() < 12) {
            log.warn("No platform administrator exists. Set PLATFORM_ADMIN_EMAIL and PLATFORM_ADMIN_PASSWORD (12+ characters) and restart to create one.");
            return;
        }
        jdbc.update("""
                INSERT INTO platform_admins (email, password_hash, full_name, role, status, must_change_password, created_at, updated_at)
                VALUES (:e, :h, 'Platform Owner', 'SUPER_ADMIN', 'ACTIVE', TRUE, :now, :now)""",
                SqlRows.bind(map("e", AuthService.normalise(b.email()), "h", encoder.encode(b.password()), "now", Clock.now())));
        log.info("Created the first super administrator. They must change the password at first sign-in.");
    }
}
