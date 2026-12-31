package com.inventrypro.hospital.booking;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/hospital/appointments")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class AppointmentController {
    private final BookingService bookings;
    private final ScheduleService schedules;
    private final Idempotency idempotency;

    @GetMapping
    @Can("appointments.view")
    List<Row> list(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long doctorId, @RequestParam(required = false) String status, @RequestParam(required = false) String q, @RequestParam(defaultValue = "false") boolean mine) {
        return bookings.list(from, to, doctorId, status, q, mine);
    }

    @GetMapping("/{id:\\d+}")
    @Can("appointments.view")
    Row get(@PathVariable long id) {
        return bookings.row(id);
    }

    @PostMapping
    @Can("appointments.manage")
    Row book(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody BookingService.StaffForm f) {
        return idempotency.run("H_BOOK", key, f, Row.class, () -> bookings.book(f));
    }

    record Move(@NotNull Instant startsAt, Long doctorId, @Size(max = 500) String reason, @Size(max = 500) String exceptionReason) {}

    @PostMapping("/{id}/move")
    @Can("appointments.manage")
    Row move(@PathVariable long id, @Valid @RequestBody Move m) {
        return bookings.move(id, m.startsAt(), m.doctorId(), m.reason(), m.exceptionReason());
    }

    record Close(@NotNull @Pattern(regexp = "CANCELLED|NO_SHOW") String status, @Size(max = 500) String reason) {}

    @PostMapping("/{id}/close")
    @Can("appointments.manage")
    void close(@PathVariable long id, @Valid @RequestBody Close c) {
        bookings.close(id, c.status(), c.reason());
    }

    @GetMapping("/{id}/matches")
    @Can("appointments.manage")
    List<Row> matches(@PathVariable long id) {
        return bookings.matches(id);
    }

    record Link(@NotNull Long patientId) {}

    @PostMapping("/{id}/patient")
    @Can("appointments.manage")
    void link(@PathVariable long id, @Valid @RequestBody Link l) {
        bookings.link(id, l.patientId());
    }

    @GetMapping("/need-time")
    @Can("appointments.view")
    List<Row> needTime() {
        return bookings.needTime();
    }

    @GetMapping("/follow-ups")
    @Can("appointments.view")
    List<Row> followUps() {
        return bookings.followUpsDue();
    }

    @GetMapping("/waiting")
    @Can("appointments.view")
    List<Row> waiting() {
        return bookings.waiting();
    }

    record Waiting(@NotNull @Pattern(regexp = "WAITING|CONTACTED|BOOKED|CLOSED") String status) {}

    @PostMapping("/waiting/{id}")
    @Can("appointments.manage")
    void waiting(@PathVariable long id, @Valid @RequestBody Waiting w) {
        bookings.waiting(id, w.status());
    }

    // ------------------------------------------------------------------ schedules

    @GetMapping("/doctors")
    @Can({"appointments.view", "clinical.queue"})
    List<Row> doctors(@RequestParam(required = false) LocalDate date) {
        return schedules.doctors(date);
    }

    @GetMapping("/doctors/{id}/times")
    @Can("appointments.view")
    Map<String, Object> times(@PathVariable long id, @RequestParam(required = false) LocalDate from) {
        return bookings.times(id, from, false);
    }

    @PostMapping("/doctors")
    @Can("appointments.settings")
    long addDoctor(@Valid @RequestBody ScheduleService.DoctorForm f) {
        return schedules.save(null, f);
    }

    @PutMapping("/doctors/{id}")
    @Can("appointments.settings")
    void doctor(@PathVariable long id, @Valid @RequestBody ScheduleService.DoctorForm f) {
        schedules.save(id, f);
    }

    @GetMapping("/exceptions")
    @Can("appointments.view")
    List<Row> exceptions() {
        return schedules.exceptions();
    }

    @PostMapping("/exceptions")
    @Can("appointments.settings")
    Map<String, Object> exception(@Valid @RequestBody BookingService.ExceptionForm f) {
        return bookings.exception(f);
    }

    @DeleteMapping("/exceptions/{id}")
    @Can("appointments.settings")
    void removeException(@PathVariable long id) {
        bookings.removeException(id);
    }

    @GetMapping("/setup")
    @Can("appointments.view")
    Map<String, Object> setup() {
        return schedules.setup();
    }

    @PostMapping("/specialties")
    @Can("appointments.settings")
    long addSpecialty(@Valid @RequestBody ScheduleService.SpecialtyForm f) {
        return schedules.specialty(null, f);
    }

    @PutMapping("/specialties/{id}")
    @Can("appointments.settings")
    void specialty(@PathVariable long id, @Valid @RequestBody ScheduleService.SpecialtyForm f) {
        schedules.specialty(id, f);
    }

    @PostMapping("/types")
    @Can("appointments.settings")
    long addType(@Valid @RequestBody ScheduleService.TypeForm f) {
        return schedules.type(null, f);
    }

    @PutMapping("/types/{id}")
    @Can("appointments.settings")
    void type(@PathVariable long id, @Valid @RequestBody ScheduleService.TypeForm f) {
        schedules.type(id, f);
    }

    @GetMapping("/links")
    @Can("appointments.view")
    List<Row> links() {
        return bookings.links();
    }

    @PostMapping("/links")
    @Can("appointments.settings")
    long addLink(@Valid @RequestBody BookingService.LinkForm f) {
        return bookings.link(null, f);
    }

    @PutMapping("/links/{id}")
    @Can("appointments.settings")
    void link(@PathVariable long id, @Valid @RequestBody BookingService.LinkForm f) {
        bookings.link(id, f);
    }
}
