package com.inventrypro.org;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Clock;
import com.inventrypro.common.SqlRows;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.security.RequestInfo;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** "Request a demo" on the Hospital OS page. Kept for InventryPro's administrators; nothing is sent to the address given. */
@RestController
@RequestMapping("/api/public/demo-requests")
@RequiredArgsConstructor
@PublicEndpoint
public class DemoRequestController {
    private final NamedParameterJdbcTemplate jdbc;

    record Form(@NotBlank @Size(max = 120) String fullName, @NotBlank @Size(max = 160) String organisation, @NotBlank @Email @Size(max = 190) String email,
                @Pattern(regexp = "|[+0-9 ()-]{7,40}", message = "Enter a valid phone number") String phone, @Pattern(regexp = "|1-25|26-100|101-250|250\\+") String staffCount, @Size(max = 1000) String message) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    void create(@Valid @RequestBody Form f) {
        // Sending the form twice does not make two requests.
        jdbc.update("""
                INSERT INTO demo_requests (full_name, organisation, email, phone, staff_count, message, ip_address, created_at, updated_at)
                SELECT :n, :o, CAST(:e AS varchar), :p, :s, :m, :ip, :now, :now WHERE NOT EXISTS (SELECT 1 FROM demo_requests WHERE email = :e AND status = 'NEW')""",
                SqlRows.bind(map("n", f.fullName().trim(), "o", f.organisation().trim(), "e", f.email().trim().toLowerCase(), "p", f.phone(), "s", f.staffCount(), "m", f.message(), "ip", RequestInfo.current().ip(), "now", Clock.now())));
    }
}
