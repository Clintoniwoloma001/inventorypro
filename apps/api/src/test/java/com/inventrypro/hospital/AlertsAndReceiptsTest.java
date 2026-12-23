package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.daily.DailyReportService;
import com.inventrypro.tenancy.TenantContext;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class AlertsAndReceiptsTest extends HospitalTest {
    @Autowired
    private DailyReportService daily;
    @Autowired
    private ReceiptService receipts;
    @Autowired
    private RefillReminder refills;

    private long told(Hospital h, String who, String event) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND user_id = :u AND event_type = :e", Map.of("t", h.id, "u", h.user.get(who), "e", event), Long.class);
    }

    private long mails(Hospital h, String like) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE tenant_id = :t AND subject LIKE :s", Map.of("t", h.id, "s", like), Long.class);
    }

    /** Moves permanent records in time, which only a database administrator could do. */
    private void rewrite(String sql) {
        jdbc.getJdbcOperations().execute("BEGIN; SET LOCAL session_replication_role = replica; " + sql + "; COMMIT");
    }

    private Hospital staffed() throws Exception {
        Hospital h = hospital();
        h.hire("store", "OFFICE", "HOSPITAL_STOREKEEPER");
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("matron", "WARD", "DEPARTMENT_HEAD");
        h.hire("clerk", "OFFICE", "HOSPITAL_EMPLOYEE");
        h.head("WARD", "matron");
        return h;
    }

    private long issue(Hospital h, long item, int quantity) throws Exception {
        return h.made(h.post("store", "/dispensing/department", Map.of("departmentId", h.department.get("WARD"), "warehouseId", h.store, "receivedByEmployeeId", h.employee.get("nurse"), "lines", List.of(Map.of("productId", item, "quantity", quantity)))));
    }

    @Test
    void aDepartmentConfirmsWhatTheStoreIssuedAndAShortageRaisesTheAlarm() throws Exception {
        Hospital h = staffed();
        long gloves = h.item("Gloves", "MEDICAL_CONSUMABLES", false, 100);
        h.open(gloves, 60, null, null);
        long id = issue(h, gloves, 20);
        assertThat(told(h, "nurse", "RECEIPT_TO_CONFIRM")).isEqualTo(1);
        assertThat(told(h, "matron", "RECEIPT_TO_CONFIRM")).isEqualTo(1);
        assertThat(told(h, "store", "RECEIPT_TO_CONFIRM")).isZero();
        assertThat(mails(h, "Confirm you received%")).isEqualTo(2);

        String path = "/receipts/DEPARTMENT/" + id;
        assertThat(h.get("nurse", "/receipts/waiting").body().path("count").asInt()).isEqualTo(1);
        assertThat(h.get("clerk", "/receipts/waiting").body().path("count").asInt()).isZero();
        assertStatus(h.get("clerk", path), 404);
        assertThat(h.post("store", path + "/confirm", Map.of()).code()).isEqualTo("SAME_PERSON");
        long line = h.get("nurse", path).body().path("lines").get(0).path("id").asLong();
        assertThat(h.post("nurse", path + "/confirm", Map.of("lines", List.of(Map.of("lineId", line, "received", 21)))).code()).isEqualTo("OVER_RECEIVED");
        assertThat(h.post("nurse", path + "/confirm", Map.of("lines", List.of(Map.of("lineId", line, "received", 15)))).code()).isEqualTo("REASON_REQUIRED");
        Res done = h.post("nurse", path + "/confirm", Map.of("lines", List.of(Map.of("lineId", line, "received", 15)), "notes", "One box was open and part empty"));
        assertStatus(done, 200);
        assertThat(done.body().path("complete").asBoolean()).isFalse();
        assertThat(done.body().path("shortages").get(0).path("received").asInt()).isEqualTo(15);
        assertThat(h.post("matron", path + "/confirm", Map.of()).code()).isEqualTo("ALREADY_CONFIRMED");
        assertThat(told(h, "store", "RECEIPT_CONFIRMED")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND event_type = 'LOSS_PREVENTION' AND title LIKE 'Goods missing%'", Map.of("t", h.id), Long.class)).isPositive();
        assertThatThrownBy(() -> jdbc.update("UPDATE receipt_confirmations SET complete = TRUE, shortages = NULL WHERE tenant_id = :t", Map.of("t", h.id))).isInstanceOf(Exception.class);
    }

    @Test
    void whatIsNotConfirmedIsRemindedOnce() throws Exception {
        Hospital h = staffed();
        long gauze = h.item("Gauze", "MEDICAL_CONSUMABLES", false, 50);
        h.open(gauze, 40, null, null);
        issue(h, gauze, 5);
        TenantContext.runAs(h.id, receipts::remind);
        assertThat(told(h, "nurse", "RECEIPT_TO_CONFIRM")).isEqualTo(1);
        rewrite("UPDATE dispensings SET created_at = created_at - INTERVAL '2 days' WHERE tenant_id = " + h.id);
        TenantContext.runAs(h.id, receipts::remind);
        TenantContext.runAs(h.id, receipts::remind);
        assertThat(told(h, "nurse", "RECEIPT_TO_CONFIRM")).isEqualTo(2);
    }

    @Test
    void runningOutAndSensitiveChangesAreAnnouncedAtOnce() throws Exception {
        Hospital h = staffed();
        long mask = h.item("Masks", "MEDICAL_CONSUMABLES", false, 20);
        h.open(mask, 30, null, null);
        issue(h, mask, 22);
        assertThat(told(h, "store", "LOW_STOCK")).isEqualTo(1);
        issue(h, mask, 8);
        assertThat(told(h, "store", "OUT_OF_STOCK")).isEqualTo(1);
        assertThat(mails(h, "Masks is out of stock")).isPositive();

        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        JsonNode rules = h.get("admin", "/attendance/rules").body();
        assertStatus(h.put("admin", "/attendance/rules", Map.of("lateGraceMinutes", 45, "earlyGraceMinutes", rules.path("earlyGraceMinutes").asInt(), "clockInEarlyMinutes", rules.path("clockInEarlyMinutes").asInt(),
                "missingOutAfterMinutes", rules.path("missingOutAfterMinutes").asInt(), "maxAccuracyM", rules.path("maxAccuracyM").asInt(), "allowUnscheduled", false)), 200);
        assertThat(mails(h, "Staff admin changed the attendance rules")).isEqualTo(1);
        assertThat(told(h, "admin", "AUDIT_ALERT")).isZero();
    }

    @Test
    void refillsDueAreAnnouncedOnceADayWithoutNamingAnybody() throws Exception {
        Hospital h = staffed();
        h.hire("pharmacist", "PHARM", "PHARMACIST");
        long drug = h.item("Lisinopril", "PHARMACEUTICALS", false, 30);
        h.open(drug, 100, null, null);
        long patient = h.made(h.post("owner", "/patients", Map.of("fullName", "Secret Name")));
        h.made(h.post("pharmacist", "/dispensing/patient", Map.of("patientId", patient, "warehouseId", h.store, "receivedByName", "A Son", "receivedByRelation", "Child",
                "lines", List.of(Map.of("productId", drug, "quantity", 5, "daysSupply", 5)))));
        TenantContext.runAs(h.id, refills::send);
        assertThat(told(h, "pharmacist", "REFILL_DUE")).isZero();
        assertThat(h.post("pharmacist", "/dispensing/patient", Map.of("patientId", patient, "warehouseId", h.store, "receivedByName", "A Son", "receivedByRelation", "Child",
                "lines", List.of(Map.of("productId", drug, "quantity", 5, "daysSupply", 5)))).code()).isEqualTo("EARLY_REFILL");
        h.made(h.post("pharmacist", "/dispensing/patient", Map.of("patientId", patient, "warehouseId", h.store, "receivedByName", "A Son", "receivedByRelation", "Child",
                "lines", List.of(Map.of("productId", drug, "quantity", 5, "daysSupply", 5, "earlyReason", "Secret Name is travelling")))));
        assertThat(mails(h, "%dispensed before the refill date")).isPositive();
        rewrite("UPDATE dispensing_lines SET next_refill_date = '" + TODAY + "' WHERE tenant_id = " + h.id);
        TenantContext.runAs(h.id, refills::send);
        TenantContext.runAs(h.id, refills::send);
        assertThat(told(h, "pharmacist", "REFILL_DUE")).isEqualTo(1);
        assertThat(mails(h, "1 patient is due a refill today")).isPositive();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_outbox WHERE tenant_id = :t AND html_body LIKE '%Secret Name%'", Map.of("t", h.id), Long.class)).isZero();
    }

    @Test
    void theDailyReportGoesOutOnceOnScheduleAndWheneverItIsAskedFor() throws Exception {
        Hospital h = staffed();
        long item = h.item("Syringes <5ml>", "MEDICAL_CONSUMABLES", false, 10);
        h.open(item, 5, null, null);
        issue(h, item, 5);
        JsonNode v = get("/api/daily-report", h.owner).body();
        assertThat(v.path("schedule").path("enabled").asBoolean()).isTrue();
        assertThat(v.path("report").path("sections").toString()).contains("Attendance", "Out of stock", "Syringes <5ml>", "Receipts not yet confirmed");
        assertStatus(get("/api/daily-report", h.t("store")), 403);
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        assertStatus(get("/api/daily-report", h.t("admin")), 200);
        assertStatus(post("/api/daily-report/send", h.t("nurse"), Map.of("onlyMe", true)), 403);

        assertStatus(post("/api/daily-report/send", h.owner, Map.of("onlyMe", false)), 200);
        assertThat(mails(h, "Daily report,%")).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT MIN(html_body) FROM email_outbox WHERE tenant_id = :t AND subject LIKE 'Daily report,%'", Map.of("t", h.id), String.class)).contains("Syringes &lt;5ml&gt;", "/hospital/daily-report?date=" + TODAY);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND event_type = 'DAILY_REPORT'", Map.of("t", h.id), Long.class)).isEqualTo(2);

        // A hospital that joined today gets no report for days before it existed; one that joined last week gets the latest, once.
        jdbc.update("DELETE FROM email_outbox WHERE tenant_id = :t", Map.of("t", h.id));
        jdbc.update("UPDATE tenants SET created_at = created_at - INTERVAL '7 days' WHERE id = :t", Map.of("t", h.id));
        TenantContext.runAs(h.id, daily::sendIfDue);
        TenantContext.runAs(h.id, daily::sendIfDue);
        assertThat(mails(h, "Daily report,%")).isEqualTo(2);

        assertStatus(put("/api/daily-report/schedule", h.owner, Map.of("enabled", true, "sendHour", 5)), 400);
        assertStatus(put("/api/daily-report/schedule", h.owner, Map.of("enabled", false, "sendHour", 7)), 200);
        jdbc.update("DELETE FROM daily_report_sends WHERE tenant_id = :t", Map.of("t", h.id));
        TenantContext.runAs(h.id, daily::sendIfDue);
        assertThat(mails(h, "Daily report,%")).isEqualTo(2);
    }

    @Test
    void aBusinessHasItsOwnReportAndOnlyWhenItAsks() throws Exception {
        Business b = register("STARTER");
        JsonNode v = get("/api/daily-report", b.token()).body();
        assertThat(v.path("schedule").path("enabled").asBoolean()).isFalse();
        assertThat(v.path("report").path("sections").toString()).contains("Gross profit", "Money owed").doesNotContain("Attendance");
    }
}
