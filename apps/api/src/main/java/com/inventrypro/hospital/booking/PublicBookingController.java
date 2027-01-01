package com.inventrypro.hospital.booking;

import com.inventrypro.common.ApiException;
import com.inventrypro.platform.ActingFor;
import com.inventrypro.security.PublicEndpoint;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * What a patient or a job applicant reaches from a hospital's website without signing in. The link in the address decides which hospital, and
 * the unguessable token which appointment. Only {@link BookingService} is behind it: no chart, stock or staff record.
 */
@RestController
@RequestMapping("/api/public")
@RequiredArgsConstructor
@PublicEndpoint
public class PublicBookingController {
    private final BookingService bookings;
    private final com.inventrypro.hospital.messages.PatientMessageService papers;
    private final com.inventrypro.hospital.recruitment.RecruitmentService recruitment;
    private final Idempotency idempotency;
    private final ActingFor acting;
    private final NamedParameterJdbcTemplate jdbc;

    @GetMapping("/booking/{slug}")
    Map<String, Object> page(@PathVariable String slug) {
        return in("booking_links", "slug", slug, () -> bookings.page(slug));
    }

    @GetMapping("/booking/{slug}/times")
    Map<String, Object> times(@PathVariable String slug, @RequestParam long doctorId, @RequestParam(required = false) LocalDate from) {
        return in("booking_links", "slug", slug, () -> bookings.times(slug, doctorId, from));
    }

    @PostMapping("/booking/{slug}")
    Map<?, ?> book(@PathVariable String slug, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody BookingService.PublicForm f) {
        return in("booking_links", "slug", slug, () -> idempotency.run("H_PUBLIC_BOOK", key, f, Map.class, () -> bookings.publicBook(slug, f)));
    }

    @PostMapping("/booking/{slug}/wait")
    void wait(@PathVariable String slug, @Valid @RequestBody BookingService.WaitForm f) {
        in("booking_links", "slug", slug, () -> {
            bookings.wait(slug, f);
            return true;
        });
    }

    @GetMapping("/appointment/{token}")
    Map<String, Object> mine(@PathVariable String token) {
        return in("appointments", "token", token, () -> bookings.mine(token));
    }

    @GetMapping("/appointment/{token}/times")
    Map<String, Object> myTimes(@PathVariable String token, @RequestParam(required = false) LocalDate from) {
        return in("appointments", "token", token, () -> bookings.myTimes(token, from));
    }

    record Choose(@NotNull Instant startsAt) {}

    @PostMapping("/appointment/{token}/time")
    Map<String, Object> choose(@PathVariable String token, @Valid @RequestBody Choose c) {
        return in("appointments", "token", token, () -> bookings.choose(token, c.startsAt()));
    }

    @PostMapping("/appointment/{token}/cancel")
    Map<String, Object> cancel(@PathVariable String token) {
        return in("appointments", "token", token, () -> bookings.cancel(token));
    }

    record Answer(@jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Size(max = 20) String answer) {}

    /** A paper the hospital sent a patient. The token opens nothing by itself: the patient answers a question first. */
    @GetMapping("/document/{token}")
    Map<String, Object> document(@PathVariable String token) {
        return in("patient_messages", "token_hash", com.inventrypro.security.Tokens.sha256(token), () -> papers.gate(token));
    }

    @PostMapping("/document/{token}")
    Map<String, Object> openDocument(@PathVariable String token, @Valid @RequestBody Answer a) {
        return in("patient_messages", "token_hash", com.inventrypro.security.Tokens.sha256(token), () -> papers.open(token, a.answer()));
    }

    // ------------------------------------------------------------------ job adverts

    @GetMapping("/careers/{slug}")
    Map<String, Object> careers(@PathVariable String slug) {
        return in("hospital_profiles", "careers_slug", slug, () -> recruitment.careers(slug));
    }

    @GetMapping("/jobs/{slug}")
    Map<String, Object> advert(@PathVariable String slug) {
        return in("job_openings", "slug", slug, () -> recruitment.advert(slug));
    }

    @PostMapping(path = "/jobs/{slug}/apply", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    Map<String, Object> apply(@PathVariable String slug, @Valid @org.springframework.web.bind.annotation.ModelAttribute com.inventrypro.hospital.recruitment.RecruitmentService.ApplyForm f, @org.springframework.web.bind.annotation.RequestPart("file") org.springframework.web.multipart.MultipartFile file) throws java.io.IOException {
        byte[] cv = file.getBytes();
        return in("job_openings", "slug", slug, () -> recruitment.apply(slug, f, file.getOriginalFilename(), cv));
    }

    private <T> T in(String table, String column, String value, Supplier<T> work) {
        Long tenant = jdbc.queryForList("""
                \nSELECT x.tenant_id FROM %s x JOIN tenants t ON t.id = x.tenant_id AND t.product = 'HOSPITAL' JOIN subscriptions s ON s.tenant_id = t.id
                 WHERE x.%s = :v AND t.status = 'ACTIVE' AND s.status IN ('TRIALING', 'ACTIVE', 'PAST_DUE')""".formatted(table, column), Map.of("v", value), Long.class)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("Page"));
        return acting.visitor(tenant, work);
    }
}
