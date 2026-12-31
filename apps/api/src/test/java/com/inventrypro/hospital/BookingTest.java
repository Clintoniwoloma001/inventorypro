package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Booking from a public link: limits hold, nobody is moved without agreeing, and nothing private is behind it. */
class BookingTest extends HospitalTest {
    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private Map<String, Object> form(long doctor, long type, String at, String name, String phone) {
        return m("doctorId", doctor, "typeId", type, "startsAt", at, "fullName", name, "phone", phone, "email", name.toLowerCase().replace(' ', '.') + "@patients.test", "complaint", "Headache", "returning", false);
    }

    @Test
    void the_daily_limit_holds_and_a_cancelled_clinic_asks_patients_to_choose() throws Exception {
        Hospital h = hospital();
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("desk", "OFFICE", "FRONT_DESK");
        LocalDate day = TODAY.plusDays(3);
        JsonNode setup = ok(h.get("owner", "/appointments/setup"));
        List<Map<String, Object>> week = new ArrayList<>();
        for (int d = 1; d <= 7; d++) week.add(m("weekday", d, "startTime", "09:00", "endTime", "12:00"));
        long doctor = ok(h.post("owner", "/appointments/doctors", m("employeeId", h.employee.get("doctor"), "specialtyId", setup.path("specialties").path(0).path("id").asLong(), "displayName", "Dr Staff", "publicBooking", true, "slotMinutes", 30, "maxPerDay", 2, "followRoster", false, "sessions", week))).asLong();
        ok(h.post("owner", "/appointments/links", m("name", "Website")));
        String url = ok(h.get("owner", "/appointments/links")).path(0).path("url").asText(), slug = url.substring(url.lastIndexOf('/') + 1), base = "/api/public/booking/" + slug;
        JsonNode page = ok(get(base, null));
        assertThat(page.toString()).doesNotContain("employee").doesNotContain("userId").doesNotContain("@staff.test");
        long type = page.path("types").path(0).path("id").asLong();
        JsonNode slots = ok(get(base + "/times?doctorId=" + doctor + "&from=" + day, null)).path("days").path(0).path("slots");
        assertThat(slots.size()).isEqualTo(6);

        // Six people press the button for two places at the same moment.
        List<Res> all = Collections.synchronizedList(new ArrayList<>());
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            int n = i;
            threads.add(Thread.ofVirtual().start(() -> {
                try {
                    all.add(postOnce(base, null, form(doctor, type, slots.path(n).path("startsAt").asText(), "Person " + (char) ('A' + n), "0803000000" + n)));
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
        }
        for (Thread t : threads) t.join();
        List<Res> booked = all.stream().filter(r -> r.status() == 200).toList(), full = all.stream().filter(r -> r.status() != 200).toList();
        assertThat(booked).hasSize(2);
        assertThat(full).allSatisfy(r -> {
            assertThat(r.body().path("code").asText()).isEqualTo("DAY_FULL");
            assertThat(r.body().path("message").asText()).contains("next free time");
            assertThat(r.body().toString()).contains(day.plusDays(1).toString());
        });

        // Staff may go beyond the limit, with a reason that is kept. The front desk alone may not.
        String extra = slots.path(5).path("startsAt").asText();
        Map<String, Object> urgent = m("fullName", "Urgent Case", "phone", "08030000099", "doctorId", doctor, "typeId", type, "startsAt", extra, "urgent", true, "exceptionReason", "Severe pain, seen by the nurse");
        assertThat(h.post("desk", "/appointments", urgent).body().path("code").asText()).isEqualTo("DAY_FULL");
        JsonNode over = ok(h.post("doctor", "/appointments", urgent));
        assertThat(over.path("capacityBefore").asInt()).isEqualTo(2);
        assertThat(over.path("capacityAfter").asInt()).isEqualTo(3);

        // The doctor cancels the day. Nobody is moved until they choose.
        String token = booked.getFirst().body().path("token").asText();
        Map<String, Object> block = m("doctorId", doctor, "kind", "BLOCKED", "fromDate", day.toString(), "toDate", day.toString(), "reason", "Called to theatre");
        assertThat(h.post("owner", "/appointments/exceptions", block).body().path("code").asText()).isEqualTo("PATIENTS_BOOKED");
        block.put("confirmed", true);
        assertThat(ok(h.post("owner", "/appointments/exceptions", block)).path("affected").asInt()).isEqualTo(3);
        JsonNode mine = ok(get("/api/public/appointment/" + token, null));
        assertThat(mine.path("status").asText()).isEqualTo("NEEDS_NEW_TIME");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM appointments WHERE tenant_id = :t AND appointment_date > :d", Map.of("t", h.id, "d", day), Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE tenant_id = :t AND subject LIKE 'Please choose a new time%'", Map.of("t", h.id), Long.class)).isEqualTo(2);
        String next = ok(get("/api/public/appointment/" + token + "/times?from=" + day, null)).path("next").path("startsAt").asText();
        JsonNode moved = ok(postOnce("/api/public/appointment/" + token + "/time", null, m("startsAt", next)));
        assertThat(moved.path("status").asText()).isEqualTo("CONFIRMED");
        // The old address leads to the new time.
        assertThat(ok(get("/api/public/appointment/" + token, null)).path("startsAt").asText()).isEqualTo(moved.path("startsAt").asText());

        // Arriving: the front desk links the record and the visit carries the complaint.
        long appointment = 0;
        for (JsonNode a : ok(h.get("desk", "/appointments?from=" + day + "&to=" + day.plusDays(5)))) if ("CONFIRMED".equals(a.path("status").asText())) appointment = a.path("id").asLong();
        long p = h.made(h.post("desk", "/patients", m("fullName", "Person Arrived", "phone", "08099990000")));
        JsonNode visit = ok(h.post("desk", "/clinical/visits", m("patientId", p, "appointmentId", appointment)));
        assertThat(visit.path("complaint").asText()).isEqualTo("Headache");
        assertThat(visit.path("clinicianName").asText()).isEqualTo("Staff doctor");
        assertThat(ok(h.get("desk", "/appointments/" + appointment)).path("status").asText()).isEqualTo("ARRIVED");

        // A link that is off, or made up, says nothing.
        assertStatus(get("/api/public/booking/not-a-real-link", null), 404);
        assertStatus(get("/api/public/appointment/" + "0".repeat(64), null), 404);
        assertStatus(get("/api/hospital/appointments", null), 401);
    }
}
