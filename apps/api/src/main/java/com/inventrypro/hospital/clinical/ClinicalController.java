package com.inventrypro.hospital.clinical;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.billing.Feature;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.tenancy.Idempotency;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Visits, charts, medicines and wards. Whether a person may open one patient's chart is decided in {@link Clinic#chart}. */
@RestController
@RequestMapping("/api/hospital/clinical")
@RequiredArgsConstructor
@RequiresFeature(Feature.HOSPITAL_CLINICAL)
public class ClinicalController {
    private static final String KEY = "Idempotency-Key";
    private final VisitService visits;
    private final CareTeamService careTeam;
    private final ChartService chart;
    private final MedicationService medicines;
    private final OrderService orders;
    private final UsageService usage;
    private final Idempotency idempotency;

    record Reason(@NotBlank @Size(min = 3, max = 1000) String reason) {}

    record Text(@NotBlank @Size(max = 2000) String text) {}

    // ------------------------------------------------------------------ visits

    @GetMapping("/board")
    @Can({"clinical.queue", "clinical.chart"})
    Map<String, Object> board(@RequestParam(required = false) String category, @RequestParam(required = false) String q, @RequestParam(required = false) Long wardId, @RequestParam(required = false) Long departmentId, @RequestParam(required = false) Long clinicianId, @RequestParam(defaultValue = "false") boolean referred, @RequestParam(defaultValue = "false") boolean mine) {
        return visits.board(category, q, wardId, departmentId, clinicianId, referred, mine);
    }

    @GetMapping("/patients/{id}/team")
    @Can({"clinical.assign", "clinical.chart", "hospital.patients.manage"})
    Map<String, Object> team(@PathVariable long id) {
        return careTeam.team(id);
    }

    @PostMapping("/patients/{id}/team")
    @Can({"clinical.assign", "clinical.consult"})
    Map<String, Object> assign(@PathVariable long id, @Valid @RequestBody CareTeamService.AssignForm f) {
        return Map.of("id", careTeam.assign(id, f));
    }

    @PostMapping("/team/{id}/end")
    @Can({"clinical.assign", "clinical.consult"})
    void endAssignment(@PathVariable long id, @Valid @RequestBody Reason r) {
        careTeam.end(id, r.reason());
    }

    @GetMapping("/desk")
    @Can("clinical.queue")
    Map<String, Object> desk() {
        return visits.desk();
    }

    @GetMapping("/queue")
    @Can("clinical.queue")
    List<Row> queue(@RequestParam(required = false) @Pattern(regexp = "VITALS|DOCTOR|TESTS") String stage, @RequestParam(defaultValue = "false") boolean mine) {
        return visits.queue(stage, mine);
    }

    @PostMapping("/visits")
    @Can("clinical.queue")
    Row create(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody VisitService.VisitForm f) {
        return idempotency.run("H_VISIT", key, f, Row.class, () -> visits.create(f));
    }

    record Send(@NotNull @Pattern(regexp = "FRONT_DESK|VITALS|DOCTOR|TESTS") String stage, Long clinicianId, @Pattern(regexp = "RED|ORANGE|YELLOW|GREEN") String triage) {}

    @PostMapping("/visits/{id}/send")
    @Can("clinical.queue")
    Row send(@PathVariable long id, @Valid @RequestBody Send s) {
        return visits.send(id, s.stage(), s.clinicianId(), s.triage());
    }

    @PostMapping("/visits/{id}/cancel")
    @Can("clinical.queue")
    void cancel(@PathVariable long id, @Valid @RequestBody Reason r) {
        visits.cancel(id, r.reason());
    }

    @GetMapping("/visits/{id}")
    @Can("clinical.chart")
    Row visit(@PathVariable long id, @RequestParam(defaultValue = "5") int visits) {
        return this.visits.open(id, visits);
    }

    @PostMapping("/visits/{id}/start")
    @Can("clinical.consult")
    Row start(@PathVariable long id) {
        return visits.start(id);
    }

    record Saved(Instant at) {}

    @PutMapping("/visits/{id}/draft")
    @Can("clinical.consult")
    Saved draft(@PathVariable long id, @RequestBody Map<String, Object> draft) {
        return new Saved(visits.draft(id, draft));
    }

    @PostMapping("/visits/{id}/finish")
    @Can("clinical.consult")
    Map<?, ?> finish(@PathVariable long id, @RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody VisitService.FinishForm f) {
        return idempotency.run("H_FINISH_" + id, key, f, Map.class, () -> visits.finish(id, f));
    }

    // ------------------------------------------------------------------ admissions, wards and theatre

    @PostMapping("/admissions")
    @Can({"clinical.queue", "clinical.consult"})
    DocRef admit(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody VisitService.AdmissionForm f) {
        return idempotency.run("H_ADMIT", key, f, DocRef.class, () -> visits.admit(f));
    }

    record Move(@NotNull Long wardId, Long bedId, @Size(max = 500) String reason) {}

    @PostMapping("/admissions/{id}/move")
    @Can({"clinical.queue", "clinical.nursing"})
    void move(@PathVariable long id, @Valid @RequestBody Move m) {
        visits.move(id, m.wardId(), m.bedId(), m.reason());
    }

    @PostMapping("/admissions/{id}/discharge")
    @Can("clinical.consult")
    Map<String, Object> discharge(@PathVariable long id, @Valid @RequestBody VisitService.DischargeForm f) {
        return visits.discharge(id, f);
    }

    @GetMapping("/wards")
    @Can({"clinical.queue", "clinical.chart", "clinical.settings"})
    List<Row> wards(@RequestParam(defaultValue = "false") boolean mine) {
        return visits.wards(mine);
    }

    @PostMapping("/wards")
    @Can("clinical.settings")
    long addWard(@Valid @RequestBody VisitService.WardForm f) {
        return visits.ward(null, f);
    }

    @PutMapping("/wards/{id}")
    @Can("clinical.settings")
    void ward(@PathVariable long id, @Valid @RequestBody VisitService.WardForm f) {
        visits.ward(id, f);
    }

    record Assign(@NotNull Long employeeId, LocalDate fromDate, LocalDate toDate) {}

    @PostMapping("/wards/{id}/staff")
    @Can("clinical.settings")
    void assign(@PathVariable long id, @Valid @RequestBody Assign a) {
        visits.assign(id, a.employeeId(), a.fromDate(), a.toDate());
    }

    @PostMapping("/ward-staff/{id}/end")
    @Can("clinical.settings")
    void unassign(@PathVariable long id) {
        visits.unassign(id);
    }

    @GetMapping("/procedures")
    @Can("clinical.theatre")
    List<Row> procedures(@RequestParam(defaultValue = "OPEN") String view) {
        return visits.procedures(view);
    }

    @PostMapping("/procedures")
    @Can("clinical.theatre")
    DocRef schedule(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody VisitService.ProcedureForm f) {
        return idempotency.run("H_PROCEDURE", key, f, DocRef.class, () -> visits.schedule(f));
    }

    @PostMapping("/procedures/{id}/step")
    @Can("clinical.theatre")
    void step(@PathVariable long id, @Valid @RequestBody VisitService.ProcedureStep f) {
        visits.step(id, f);
    }

    // ------------------------------------------------------------------ the chart

    @GetMapping("/patients/{id}/chart")
    @Can("clinical.chart")
    Row chart(@PathVariable long id, @RequestParam(defaultValue = "10") int visits) {
        return chart.chart(id, visits);
    }

    @GetMapping("/patients/{id}/timeline")
    @Can("clinical.chart")
    List<Row> timeline(@PathVariable long id, @RequestParam(required = false) String kind, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return chart.timeline(id, kind, from, to);
    }

    @PostMapping("/patients/{id}/emergency-access")
    @Can("clinical.chart")
    Map<String, Object> emergency(@PathVariable long id, @Valid @RequestBody Reason r) {
        return map("until", chart.breakGlass(id, r.reason()));
    }

    @GetMapping("/access")
    @Can("clinical.access_review")
    List<Row> access(@RequestParam(required = false) String review) {
        return chart.grants(review);
    }

    record Review(boolean justified, @Size(max = 500) String note) {}

    @PostMapping("/access/{id}/review")
    @Can("clinical.access_review")
    void review(@PathVariable long id, @Valid @RequestBody Review r) {
        chart.review(id, r.justified(), r.note());
    }

    @GetMapping("/patients/{id}/access-log")
    @Can("clinical.access_review")
    List<Row> accessLog(@PathVariable long id) {
        return chart.accessLog(id);
    }

    @PostMapping("/patients/{id}/allergies")
    @Can({"clinical.consult", "clinical.nursing"})
    long allergy(@PathVariable long id, @Valid @RequestBody ChartService.AllergyForm f) {
        return chart.allergy(id, f);
    }

    @PostMapping("/patients/{id}/history")
    @Can({"clinical.consult", "clinical.nursing"})
    long history(@PathVariable long id, @Valid @RequestBody ChartService.HistoryForm f) {
        return chart.history(id, f);
    }

    record Settle(@NotNull @Pattern(regexp = "ACTIVE|RESOLVED|ENTERED_IN_ERROR") String status, @NotBlank @Size(min = 3, max = 500) String reason) {}

    @PostMapping("/{what:allergy|history}/{id}/status")
    @Can({"clinical.consult", "clinical.nursing"})
    void settle(@PathVariable String what, @PathVariable long id, @Valid @RequestBody Settle s) {
        chart.settle(what, id, s.status(), s.reason());
    }

    @GetMapping("/observation-types")
    @Can({"clinical.chart", "clinical.settings"})
    List<Row> observationTypes() {
        return chart.observationTypes();
    }

    @PutMapping("/observation-types")
    @Can("clinical.settings")
    void observationType(@Valid @RequestBody ChartService.ObservationTypeForm f) {
        chart.observationType(f);
    }

    @PostMapping("/vitals")
    @Can({"clinical.nursing", "clinical.consult"})
    long vitals(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody ChartService.VitalsForm f) {
        return idempotency.run("H_VITALS", key, f, Long.class, () -> chart.vitals(f));
    }

    record Correct(@NotNull BigDecimal value, @NotBlank @Size(min = 5, max = 255) String reason) {}

    @PostMapping("/vitals/{id}/correct")
    @Can({"clinical.nursing", "clinical.consult"})
    void correct(@PathVariable long id, @Valid @RequestBody Correct c) {
        chart.correct(id, c.value(), c.reason());
    }

    @GetMapping("/patients/{id}/vitals")
    @Can("clinical.chart")
    List<Row> trend(@PathVariable long id) {
        return chart.trend(id);
    }

    @PostMapping("/notes")
    @Can({"clinical.consult", "clinical.nursing"})
    long note(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody ChartService.NoteForm f) {
        return idempotency.run("H_NOTE", key, f, Long.class, () -> chart.sign(f));
    }

    record Amend(@NotEmpty Map<@Size(max = 40) String, @Size(max = 8000) String> content, @NotBlank @Size(min = 5, max = 500) String reason) {}

    @PostMapping("/notes/{id}/amend")
    @Can({"clinical.consult", "clinical.nursing"})
    int amend(@PathVariable long id, @Valid @RequestBody Amend a) {
        return chart.amend(id, a.content(), a.reason());
    }

    @GetMapping("/notes/{id}/versions")
    @Can("clinical.chart")
    List<Row> versions(@PathVariable long id) {
        return chart.versions(id);
    }

    @GetMapping("/templates")
    @Can({"clinical.chart", "clinical.settings"})
    List<Row> templates() {
        return chart.templates();
    }

    @PostMapping("/templates")
    @Can("clinical.settings")
    long addTemplate(@Valid @RequestBody ChartService.TemplateForm f) {
        return chart.template(null, f);
    }

    @PutMapping("/templates/{id}")
    @Can("clinical.settings")
    void template(@PathVariable long id, @Valid @RequestBody ChartService.TemplateForm f) {
        chart.template(id, f);
    }

    @GetMapping("/codes")
    @Can({"clinical.chart", "clinical.settings"})
    List<Row> codes(@RequestParam(required = false) String q) {
        return chart.codes(q);
    }

    @PostMapping("/codes")
    @Can("clinical.settings")
    long code(@Valid @RequestBody ChartService.CodeForm f) {
        return chart.code(f);
    }

    @PostMapping("/patients/{id}/diagnoses")
    @Can("clinical.consult")
    long diagnose(@PathVariable long id, @RequestParam(required = false) Long visitId, @Valid @RequestBody ChartService.DiagnosisForm f) {
        return chart.diagnose(id, visitId, f);
    }

    record Diagnosis(@Pattern(regexp = "ACTIVE|CHRONIC|RESOLVED|HISTORICAL|RULED_OUT") String status, @Pattern(regexp = "PROVISIONAL|CONFIRMED") String certainty, @Size(max = 500) String reason) {}

    @PostMapping("/diagnoses/{id}")
    @Can("clinical.consult")
    void diagnosis(@PathVariable long id, @Valid @RequestBody Diagnosis d) {
        chart.diagnosis(id, d.status(), d.certainty(), d.reason());
    }

    @GetMapping("/patients/{id}/plans")
    @Can("clinical.chart")
    List<Row> plans(@PathVariable long id) {
        return chart.plans(id);
    }

    @PostMapping("/plans")
    @Can({"clinical.nursing", "clinical.consult"})
    long addPlan(@Valid @RequestBody ChartService.PlanForm f) {
        return chart.plan(null, f);
    }

    @PutMapping("/plans/{id}")
    @Can({"clinical.nursing", "clinical.consult"})
    void plan(@PathVariable long id, @Valid @RequestBody ChartService.PlanForm f) {
        chart.plan(id, f);
    }

    @PostMapping("/escalations")
    @Can({"clinical.nursing", "clinical.consult"})
    long escalate(@Valid @RequestBody ChartService.EscalateForm f) {
        return chart.escalate(f);
    }

    @PostMapping("/escalations/{id}/answer")
    @Can("clinical.consult")
    void answer(@PathVariable long id, @Valid @RequestBody Text t) {
        chart.answer(id, t.text());
    }

    // ------------------------------------------------------------------ identity

    @GetMapping("/patients/{id}/identity")
    @Can({"hospital.patients.view", "hospital.patients.manage"})
    Row identity(@PathVariable long id) {
        return chart.identity(id);
    }

    @PostMapping("/patients/{id}/identifiers")
    @Can("hospital.patients.manage")
    long identifier(@PathVariable long id, @Valid @RequestBody ChartService.IdentifierForm f) {
        return chart.identifier(id, f);
    }

    @PostMapping("/patients/{id}/consents")
    @Can({"hospital.patients.manage", "clinical.consult"})
    long consent(@PathVariable long id, @Valid @RequestBody ChartService.ConsentForm f) {
        return chart.consent(id, f);
    }

    @PostMapping("/duplicates/find")
    @Can("hospital.patients.manage")
    List<Row> duplicates() {
        return chart.duplicates();
    }

    record Resolve(Long keepId, @NotBlank @Size(min = 5, max = 500) String note) {}

    @PostMapping("/duplicates/{id}")
    @Can("hospital.patients.manage")
    void resolve(@PathVariable long id, @Valid @RequestBody Resolve r) {
        chart.resolve(id, r.keepId(), r.note());
    }

    // ------------------------------------------------------------------ medicines

    @GetMapping("/medicines")
    @Can({"clinical.prescribe", "clinical.chart", "hospital.dispensing.create", "clinical.settings"})
    List<Row> medicines(@RequestParam(required = false) String q, @RequestParam(required = false) Long warehouseId, @RequestParam(defaultValue = "40") int limit) {
        return medicines.medicines(q, warehouseId, Math.clamp(limit, 1, 200));
    }

    @GetMapping("/pharmacies")
    @Can({"clinical.prescribe", "hospital.dispensing.create"})
    List<Row> pharmacies() {
        return medicines.pharmacies();
    }

    @GetMapping("/choices")
    @Can({"clinical.queue", "clinical.chart"})
    List<Row> choices(@RequestParam @Pattern(regexp = "IMAGING|PROCEDURE|REFERRAL|OTHER|COMPLAINT") String kind) {
        return medicines.choices(kind);
    }

    @PutMapping("/medicines/{productId}")
    @Can({"clinical.settings", "clinical.returns"})
    void details(@PathVariable long productId, @Valid @RequestBody MedicationService.DetailsForm f) {
        medicines.details(productId, f);
    }

    @GetMapping("/medicine-rules")
    @Can({"clinical.settings", "clinical.prescribe", "clinical.returns"})
    List<Row> rules() {
        return medicines.rules();
    }

    @PostMapping("/medicine-rules")
    @Can("clinical.settings")
    long addRule(@Valid @RequestBody MedicationService.RuleForm f) {
        return medicines.rule(null, f);
    }

    @PutMapping("/medicine-rules/{id}")
    @Can("clinical.settings")
    void rule(@PathVariable long id, @Valid @RequestBody MedicationService.RuleForm f) {
        medicines.rule(id, f);
    }

    @PostMapping("/prescriptions/check")
    @Can("clinical.prescribe")
    List<List<MedicationService.Alert>> check(@Valid @RequestBody MedicationService.PrescriptionForm f) {
        return medicines.check(f);
    }

    @PostMapping("/prescriptions")
    @Can("clinical.prescribe")
    DocRef prescribe(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody MedicationService.PrescriptionForm f) {
        return idempotency.run("H_PRESCRIBE", key, f, DocRef.class, () -> medicines.prescribe(f));
    }

    @PostMapping("/prescription-lines/{id}/stop")
    @Can("clinical.prescribe")
    void stop(@PathVariable long id, @Valid @RequestBody Reason r) {
        medicines.stop(id, r.reason());
    }

    @GetMapping("/pharmacy")
    @Can("hospital.dispensing.create")
    List<Row> pharmacy(@RequestParam(defaultValue = "WAITING") String view, @RequestParam(required = false) String q, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to) {
        return medicines.queue(view, q, from, to);
    }

    @GetMapping("/pharmacy/{id}")
    @Can("hospital.dispensing.create")
    Row prescription(@PathVariable long id) {
        return medicines.prescription(id);
    }

    record Act(@NotNull @Pattern(regexp = "ACCEPT|CLARIFY|UNAVAILABLE|REJECT|CLOSE_SHORT|NOTE") String action, @Size(max = 500) String note) {}

    @PostMapping("/prescription-lines/{id}/act")
    @Can("hospital.dispensing.create")
    void act(@PathVariable long id, @Valid @RequestBody Act a) {
        medicines.act(id, a.action(), a.note());
    }

    record Match(@NotNull Long productId) {}

    @PostMapping("/prescription-lines/{id}/match")
    @Can("hospital.dispensing.create")
    void match(@PathVariable long id, @Valid @RequestBody Match m) {
        medicines.match(id, m.productId());
    }

    @PostMapping("/pharmacy/{id}/dispense")
    @Can("hospital.dispensing.create")
    DocRef dispense(@PathVariable long id, @RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody MedicationService.DispenseForm f) {
        return idempotency.run("H_DISPENSE_" + id, key, f, DocRef.class, () -> medicines.dispense(id, f));
    }

    @GetMapping("/round")
    @Can("clinical.chart")
    Map<String, Object> round(@RequestParam(required = false) Long wardId, @RequestParam(required = false) Long admissionId, @RequestParam(required = false) LocalDate date) {
        return medicines.round(wardId, admissionId, date);
    }

    @PostMapping("/prescription-lines/{id}/give")
    @Can("clinical.nursing")
    Row give(@PathVariable long id, @RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody MedicationService.GiveForm f) {
        return idempotency.run("H_GIVE_" + id, key, f, Row.class, () -> medicines.give(id, f));
    }

    @PostMapping("/losses")
    @Can({"clinical.nursing", "hospital.dispensing.create"})
    List<?> lose(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody MedicationService.LossForm f) {
        return idempotency.run("H_LOSS", key, f, List.class, () -> medicines.lose(f));
    }

    @GetMapping("/losses")
    @Can({"clinical.returns", "hospital.reports.view"})
    List<Row> losses(@RequestParam(required = false) String status) {
        return medicines.losses(status);
    }

    record Inspect(boolean restock, @NotBlank @Size(min = 3, max = 500) String note) {}

    @PostMapping("/losses/{id}/inspect")
    @Can("clinical.returns")
    void inspect(@PathVariable long id, @Valid @RequestBody Inspect i) {
        medicines.inspect(id, i.restock(), i.note());
    }

    @GetMapping("/prescription-lines/{id}/trace")
    @Can({"clinical.chart", "hospital.dispensing.create", "accountability.review"})
    Row trace(@PathVariable long id) {
        return medicines.trace(id);
    }

    // ------------------------------------------------------------------ imaging and other requests

    @PostMapping("/patients/{id}/orders")
    @Can("clinical.consult")
    DocRef order(@PathVariable long id, @RequestParam(required = false) Long visitId, @RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody OrderService.OrderForm f) {
        return idempotency.run("H_ORDER_" + id, key, f, DocRef.class, () -> orders.place(id, visitId, f));
    }

    @GetMapping("/services")
    @Can("clinical.reports")
    List<Row> services(@RequestParam(defaultValue = "WAITING") String view) {
        return orders.queue(view);
    }

    record OrderAct(@NotNull @Pattern(regexp = "ACCEPT|START|REJECT|CANCEL") String action, @Size(max = 500) String note) {}

    @PostMapping("/orders/{id}/act")
    @Can({"clinical.reports", "clinical.consult"})
    void orderAct(@PathVariable long id, @Valid @RequestBody OrderAct a) {
        orders.act(id, a.action(), a.note());
    }

    record Report(@NotBlank @Size(max = 8000) String findings, @Size(max = 2000) String conclusion, @Size(max = 500) String reason) {}

    @PostMapping("/orders/{id}/report")
    @Can("clinical.reports")
    void report(@PathVariable long id, @Valid @RequestBody Report r) {
        orders.report(id, r.findings(), r.conclusion(), r.reason());
    }

    @PostMapping("/orders/{id}/reviewed")
    @Can("clinical.consult")
    void reviewed(@PathVariable long id) {
        orders.review(id);
    }

    @GetMapping("/results/unread")
    @Can("clinical.consult")
    List<Row> unread() {
        return orders.unread();
    }

    // ------------------------------------------------------------------ items used

    @PostMapping("/usage")
    @Can("hospital.stock.use")
    DocRef use(@RequestHeader(value = KEY, required = false) String key, @Valid @RequestBody UsageService.UseForm f) {
        return idempotency.run("H_USE", key, f, DocRef.class, () -> usage.use(f));
    }

    @GetMapping("/usage")
    @Can({"hospital.stock.use", "hospital.reports.view", "clinical.analytics"})
    List<Row> used(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long productId, @RequestParam(required = false) Long patientId) {
        return usage.recent(from, to, warehouseId, productId, patientId);
    }

    @GetMapping("/usage/analysis")
    @Can({"hospital.stock.use", "hospital.reports.view", "clinical.analytics"})
    Map<String, Object> analysis(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long productId) {
        return usage.analysis(from, to, warehouseId, productId);
    }

    @GetMapping("/usage/expected")
    @Can({"hospital.stock.use", "clinical.settings"})
    List<Row> expected(@RequestParam(required = false) Long labTestId, @RequestParam(required = false) String procedureName) {
        return usage.expected(labTestId, procedureName);
    }

    @PutMapping("/usage/expected")
    @Can({"clinical.settings", "lab.verify"})
    void profile(@Valid @RequestBody UsageService.ProfileForm f) {
        usage.profile(f);
    }
}
