package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.io.ByteArrayOutputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;
import org.openpdf.text.Document;
import org.openpdf.text.Paragraph;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMultipartHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/** Job adverts, applications from outside, what is read from a CV, and the way to the staff register. Also what a stay, a consultation and blood add to a bill. */
class RecruitmentTest extends HospitalTest {
    private static final String R = "/recruitment";
    private static final String[] GOOD = {"CURRICULUM VITAE", "AMINA BELLO", "Phone: 0803 123 4567, amina.bello@example.com", "Professional summary: a caring nurse who works well in busy teams.", "WORK EXPERIENCE", "Staff Nurse, Hope Clinic, Jan 2018 - Dec 2020, intensive care",
            "Senior Nurse, City Hospital, June 2020 to Dec 2023", "EDUCATION", "B.N.Sc, University of Ibadan, 2012 - 2017", "Registered with the Nursing and Midwifery Council"};

    private static Map<String, Object> m(Object... kv) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) out.put((String) kv[i], kv[i + 1]);
        return out;
    }

    private JsonNode ok(Res r) {
        if (r.status() / 100 != 2) throw new AssertionError(r.status() + ": " + r.body());
        return r.body();
    }

    private static byte[] word(String... lines) throws Exception {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String l : lines) d.createParagraph().createRun().setText(l);
            d.write(out);
            return out.toByteArray();
        }
    }

    private static byte[] pdf(String... lines) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document d = new Document();
        PdfWriter.getInstance(d, out);
        d.open();
        for (String l : lines) d.add(new Paragraph(l));
        d.close();
        return out.toByteArray();
    }

    private Res send(MockMultipartHttpServletRequestBuilder b, byte[] cv) throws Exception {
        var r = mvc.perform(b.file(new MockMultipartFile("file", "cv", "application/octet-stream", cv))).andReturn();
        String body = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), body.isEmpty() ? json.nullNode() : json.readTree(body), r);
    }

    private Res apply(String slug, String mail, byte[] cv, String... more) throws Exception {
        var b = MockMvcRequestBuilders.multipart("/api/public/jobs/" + slug + "/apply");
        Map<String, String> f = new LinkedHashMap<>(Map.of("fullName", "Ben Eze", "email", mail, "phone", "08031112222", "consent", "true"));
        for (int i = 0; i < more.length; i += 2) f.put(more[i], more[i + 1]);
        f.forEach(b::param);
        return send(b, cv);
    }

    private Res visit(String path) throws Exception {
        var r = mvc.perform(MockMvcRequestBuilders.get("/api/public" + path)).andReturn();
        String body = r.getResponse().getContentAsString();
        return new Res(r.getResponse().getStatus(), body.isEmpty() ? json.nullNode() : json.readTree(body), r);
    }

    private Map<String, Object> advert(Hospital h, int years) {
        return m("title", "Intensive care nurse", "branchId", h.branch, "employmentType", "FULL_TIME", "positions", 2, "summary", "Look after patients in intensive care.", "minYears", years, "requirements",
                List.of(m("name", "Registered nurse", "kind", "LICENCE", "must", true), m("name", "BNSc", "kind", "QUALIFICATION", "must", true), m("name", "ICU", "kind", "SKILL", "must", true), m("name", "Dialysis", "kind", "SKILL", "must", false, "also", "renal unit")));
    }

    @Test
    void from_advert_to_staff_register() throws Exception {
        Hospital h = hospital();
        h.hire("hr", "OFFICE", "HR_OFFICER");
        h.hire("nurse", "WARD", "NURSE");
        assertStatus(h.get("nurse", R + "/jobs"), 403);
        long job = ok(h.post("hr", R + "/jobs", advert(h, 5))).asLong();
        String slug = ok(h.get("hr", R + "/jobs/" + job)).path("slug").asText();
        assertStatus(visit("/jobs/" + slug), 404); // A draft is not public.
        ok(h.post("hr", R + "/jobs/" + job + "/status", m("status", "OPEN")));
        JsonNode page = ok(visit("/jobs/" + slug));
        assertThat(page.path("job").path("title").asText()).isEqualTo("Intensive care nurse");
        assertThat(page.toString()).doesNotContain("\"id\"").doesNotContain("tenant").doesNotContain("applications").doesNotContain("renal unit");
        assertThat(ok(visit("/careers/" + page.path("careersSlug").asText())).path("jobs")).hasSize(1);

        assertThat(apply(slug, "a@example.com", word(GOOD), "consent", "false").code()).isEqualTo("CONSENT");
        assertThat(apply(slug, "a@example.com", "just text".getBytes()).code()).isEqualTo("UNSUPPORTED_FILE");
        assertThat(apply(slug, "a@example.com", word(GOOD), "website", "spam").status()).isEqualTo(400);
        JsonNode thanks = ok(apply(slug, "amina.bello@example.com", word(GOOD)));
        assertThat(thanks.size()).isEqualTo(3);
        assertThat(apply(slug, "Amina.Bello@example.com", word(GOOD)).code()).isEqualTo("ALREADY_APPLIED");
        ok(apply(slug, "ben@example.com", pdf("BEN EZE", "Registered nurse with 2 years of experience in a renal unit, and a love of careful, friendly, patient work with families on busy wards.")));
        ok(apply(slug, "scan@example.com", pdf(" ")));

        JsonNode list = ok(h.get("hr", R + "/applications?jobId=" + job));
        assertThat(list).hasSize(3);
        // Every required item (3 x 3) and six overlapping years counted once (3), without the helpful one (1): 12 of 13.
        assertThat(list.path(0).path("matchPercent").asInt()).isEqualTo(92);
        assertThat(list.path(0).path("cvYears").asDouble()).isEqualTo(5.9);
        // Licence 3, dialysis 1, two of five years 1.2: 5.2 of 13.
        assertThat(list.path(1).path("matchPercent").asInt()).isEqualTo(40);
        assertThat(list.path(1).path("missingRequired").asInt()).isEqualTo(3);
        assertThat(list.path(2).path("matchPercent").isNull()).isTrue();
        assertThat(list.path(2).path("readable").asBoolean()).isFalse();
        long amina = list.path(0).path("id").asLong(), ben = list.path(1).path("id").asLong();
        assertThat(ok(h.get("hr", R + "/applications/" + amina)).path("matchDetail").path("items").path(2).path("where").asText()).contains("intensive care");

        // The advert changes, and everybody is measured against it again.
        Map<String, Object> less = advert(h, 0);
        ok(h.put("hr", R + "/jobs/" + job, less));
        assertThat(ok(h.get("hr", R + "/applications?jobId=" + job)).path(1).path("matchPercent").asInt()).isEqualTo(40);
        assertThat(ok(h.get("hr", R + "/applications?jobId=" + job)).path(0).path("matchPercent").asInt()).isEqualTo(90);

        // A CV handed in at the desk: who it is comes from the CV.
        var up = MockMvcRequestBuilders.multipart("/api/hospital" + R + "/jobs/" + job + "/cvs");
        up.header("Authorization", "Bearer " + h.t("hr"));
        long desk = ok(send(up, word("CHIDI O'DEMO-OKAFOR", "chidi@example.com", "+234 803 555 1234", "I have worked as a hospital porter and would like to train, and I am ready to learn from everybody on the ward."))).path("id").asLong();
        JsonNode c = ok(h.get("hr", R + "/applications/" + desk));
        assertThat(c.path("fullName").asText()).isEqualTo("Chidi O'Demo-Okafor");
        assertThat(c.path("phone").asText()).isEqualTo("+234 803 555 1234");

        assertThat(h.post("hr", R + "/applications/" + amina + "/stage", m("stage", "INTERVIEW")).code()).isEqualTo("INTERVIEW_TIME");
        ok(h.post("hr", R + "/applications/" + amina + "/stage", m("stage", "INTERVIEW", "interviewAt", java.time.Instant.now().plusSeconds(90_000).toString(), "interviewPlace", "Office 2", "tell", true, "message", "Please come.")));
        assertThat(h.post("hr", R + "/applications/" + ben + "/erase", m()).code()).isEqualTo("STILL_OPEN");
        ok(h.post("hr", R + "/applications/" + ben + "/stage", m("stage", "REJECTED", "note", "No intensive care work")));
        ok(h.post("hr", R + "/applications/" + ben + "/erase", m()));
        assertThat(ok(h.get("hr", R + "/applications/" + ben)).toString()).doesNotContain("ben@example.com").doesNotContain("renal unit with");
        assertStatus(h.get("hr", R + "/applications/" + ben + "/cv"), 404);
        long person = ok(h.post("hr", R + "/applications/" + amina + "/hire", m("fullName", "Amina Bello", "jobTitle", "ICU nurse", "branchId", h.branch, "employmentType", "FULL_TIME", "startsOn", TODAY.toString()))).asLong();
        assertThat(ok(h.get("hr", "/staff/" + person)).path("email").asText()).isEqualTo("amina.bello@example.com");
        assertThat(h.post("hr", R + "/applications/" + amina + "/stage", m("stage", "REJECTED")).code()).isEqualTo("ALREADY_HIRED");

        // Another hospital sees none of it, and a closed advert is gone from the public page.
        Hospital other = hospital();
        assertStatus(other.get("owner", R + "/applications/" + amina), 404);
        assertStatus(other.get("owner", R + "/jobs/" + job), 404);
        assertThat(ok(other.get("owner", R + "/applications"))).isEmpty();
        ok(h.post("hr", R + "/jobs/" + job + "/status", m("status", "CLOSED")));
        assertStatus(visit("/jobs/" + slug), 404);
        assertStatus(apply(slug, "late@example.com", word(GOOD)), 404);
    }

    @Test
    void a_stay_is_charged_by_the_day_and_a_consultation_once() throws Exception {
        Hospital h = hospital();
        h.hire("desk", "OFFICE", "FRONT_DESK");
        h.hire("doctor", "WARD", "DOCTOR");
        h.hire("cashier", "OFFICE", "ACCOUNTS_OFFICER");
        long ward = ok(h.post("owner", "/clinical/wards", m("name", "Ward A", "kind", "WARD", "departmentId", h.department.get("WARD"), "warehouseId", h.store, "beds", List.of("A1")))).asLong();
        long p = h.made(h.post("desk", "/patients", m("fullName", "Ada Stay", "sex", "FEMALE", "dateOfBirth", "1990-01-01", "phone", "08035550000", "allergies", "")));
        long visit = h.made(h.post("desk", "/clinical/visits", m("patientId", p, "complaint", "Fever", "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + visit + "/start", m()));
        h.made(h.post("doctor", "/clinical/admissions", m("patientId", p, "wardId", ward, "reason", "Observation", "source", "REFERRED", "referredFrom", "Hope Clinic", "clinicianId", h.employee.get("doctor"))));
        // Nothing is due until the hospital has a price for it.
        assertThat(ok(h.get("cashier", "/bills/unbilled?patientId=" + p))).isEmpty();
        ok(h.post("owner", "/bills/prices", m("kind", "CONSULTATION", "name", "Consultation", "price", 5000)));
        ok(h.post("owner", "/bills/prices", m("kind", "BED", "name", "Private room", "price", 50000)));
        ok(h.post("owner", "/bills/prices", m("kind", "BED", "name", "Ward A, one day", "price", 12000)));
        // Days turn at midnight in Nigeria, which the database keeps as 23:00 the evening before.
        for (String[] x : new String[][] {{"2026-03-01 23:30", "2026-03-04 10:00", "2", "2026-03-04"}, {"2026-03-01 12:00", "2026-03-04 23:30", "4", "2026-03-05"}, {"2026-03-01 23:30", "2026-03-02 22:30", "1", "2026-03-02"}}) {
            jdbc.update("UPDATE admissions SET admitted_at = CAST(:a AS timestamp), discharged_at = CAST(:b AS timestamp) WHERE tenant_id = :t", Map.of("a", x[0], "b", x[1], "t", h.id));
            JsonNode on = ok(h.get("cashier", "/bills/unbilled?patientId=" + p + "&from=" + x[3] + "&to=" + x[3]));
            assertThat(on).as(x[0] + " to " + x[1]).hasSize(1);
            assertThat(on.path(0).path("quantity").asText()).as(x[0] + " to " + x[1]).isEqualTo(x[2]);
        }
        jdbc.update("UPDATE admissions SET admitted_at = (SELECT created_at FROM encounters WHERE id = :v), discharged_at = NULL WHERE tenant_id = :t", Map.of("v", visit, "t", h.id));
        jdbc.update("UPDATE admissions SET admitted_at = admitted_at - INTERVAL '3 days' WHERE tenant_id = :t", Map.of("t", h.id));
        JsonNode due = ok(h.get("cashier", "/bills/unbilled?patientId=" + p));
        assertThat(due).hasSize(2);
        JsonNode stay = due.path(0).path("sourceType").asText().equals("STAY") ? due.path(0) : due.path(1), seen = stay == due.path(0) ? due.path(1) : due.path(0);
        assertThat(stay.path("quantity").asInt()).isEqualTo(3);
        assertThat(stay.path("price").asInt()).isEqualTo(12000);
        assertThat(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(m("sourceType", "STAY", "sourceId", stay.path("sourceId").asLong(), "quantity", 2)))).code()).isEqualTo("QUANTITY");
        List<Map<String, Object>> lines = List.of(m("sourceType", "STAY", "sourceId", stay.path("sourceId").asLong(), "serviceId", stay.path("serviceId").asLong(), "quantity", 3), m("sourceType", "VISIT", "sourceId", seen.path("sourceId").asLong(), "serviceId", seen.path("serviceId").asLong(), "quantity", 1));
        long bill = h.made(h.post("cashier", "/bills", m("patientId", p, "lines", lines)));
        assertThat(ok(h.get("cashier", "/bills/" + bill)).path("total").asInt()).isEqualTo(41000);
        assertThat(ok(h.get("cashier", "/bills/unbilled?patientId=" + p))).isEmpty();
        assertThat(h.post("cashier", "/bills", m("patientId", p, "lines", List.of(lines.get(1)))).code()).isEqualTo("ALREADY_BILLED");
        // Two more days on the ward: only those are due.
        jdbc.update("UPDATE admissions SET admitted_at = admitted_at - INTERVAL '2 days' WHERE tenant_id = :t", Map.of("t", h.id));
        JsonNode more = ok(h.get("cashier", "/bills/unbilled?patientId=" + p));
        assertThat(more).hasSize(1);
        assertThat(more.path(0).path("quantity").asInt()).isEqualTo(2);
        // Paid for at the desk before the doctor sees them: it is not asked for again.
        long q = h.made(h.post("desk", "/patients", m("fullName", "Ben Early", "sex", "MALE", "dateOfBirth", "1991-01-01", "phone", "08035550001", "allergies", "")));
        h.made(h.post("cashier", "/bills", m("patientId", q, "lines", List.of(m("serviceId", seen.path("serviceId").asLong(), "quantity", 1)))));
        long second = h.made(h.post("desk", "/clinical/visits", m("patientId", q, "complaint", "Cough", "sendTo", "DOCTOR")));
        ok(h.post("doctor", "/clinical/visits/" + second + "/start", m()));
        assertThat(ok(h.get("cashier", "/bills/unbilled?patientId=" + q))).isEmpty();
    }
}
