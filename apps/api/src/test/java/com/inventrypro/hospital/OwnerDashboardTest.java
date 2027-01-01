package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The owner's figures against the demo hospital's own records: cards, charts, splits and lists must all tell the same story. */
class OwnerDashboardTest extends HospitalTest {
    private static BigDecimal sum(JsonNode rows, String k) {
        BigDecimal t = BigDecimal.ZERO;
        for (JsonNode r : rows) if (r.path(k).isNumber()) t = t.add(r.path(k).decimalValue());
        return t;
    }

    @Test
    void every_measure_agrees_with_itself_under_every_filter() throws Exception {
        String password = "Show-Room-Secret-2027!";
        Res made = post("/api/platform/demo-hospital", admin(), Map.of("password", password));
        assertStatus(made, 200);
        long id = made.body().path("tenant").path("id").asLong();
        String owner = login("owner@demo-hospital.example", password), nurse = login("nurse@demo-hospital.example", password);
        assertStatus(get("/api/hospital/management/overview", nurse), 403);
        JsonNode o = get("/api/hospital/management/options", owner).body();
        String dates = "from=" + TODAY.minusDays(29) + "&to=" + TODAY;
        long patient = jdbc.queryForObject("SELECT patient_id FROM patient_bills WHERE tenant_id = :t ORDER BY id LIMIT 1", Map.of("t", id), Long.class);
        long doctor = jdbc.queryForObject("SELECT clinician_id FROM encounters WHERE tenant_id = :t AND clinician_id IS NOT NULL GROUP BY 1 ORDER BY COUNT(*) DESC LIMIT 1", Map.of("t", id), Long.class);
        for (String more : List.of("", "&branchId=" + o.path("branches").path(0).path("id").asLong(), "&departmentId=" + o.path("departments").path(0).path("id").asLong(), "&doctorId=" + doctor, "&patientId=" + patient, "&caseType=EMERGENCY")) {
            Res r = get("/api/hospital/management/overview?" + dates + more, owner);
            assertStatus(r, 200);
            assertThat(r.body().path("cards").size()).isEqualTo(22);
            for (JsonNode c : r.body().path("cards")) {
                String k = c.path("key").asText() + more;
                Res x = get("/api/hospital/management/measures/" + c.path("key").asText() + "?" + dates + more, owner);
                assertThat(x.status()).as(k).isEqualTo(200);
                assertThat(x.body().path("value")).as(k).isEqualTo(c.path("value"));
                boolean average = List.of("MINUTES", "DAYS").contains(c.path("unit").asText()) || c.path("key").asText().matches("turnaround|hours|dispensed");
                if (average || !c.path("value").isNumber()) continue;
                assertThat(sum(x.body().path("series"), "value")).as(k + " over time").isEqualByComparingTo(c.path("value").decimalValue());
                for (JsonNode s : x.body().path("splits")) if (s.path("rows").size() < 15) assertThat(sum(s.path("rows"), "value").subtract(c.path("value").decimalValue()).abs()).as(k + " by " + s.path("name").asText()).isLessThan(new BigDecimal("0.10"));
                if (c.path("unit").asText().equals("COUNT")) assertThat(x.body().path("total").decimalValue()).as(k + " listed").isEqualByComparingTo(c.path("value").decimalValue());
                JsonNode first = x.body().path("splits").path(0);
                if (first.path("rows").size() > 0) {
                    JsonNode one = first.path("rows").path(0);
                    Res n = mvc(k, c.path("key").asText(), dates + more, first.path("name").asText(), one.path("name").asText(), owner);
                    assertThat(n.body().path("total").asLong()).as(k + " narrowed").isEqualTo(one.path("records").asLong());
                }
            }
        }
        JsonNode all = get("/api/hospital/management/overview?" + dates, owner).body();
        for (JsonNode c : all.path("cards")) if (List.of("visits", "billed", "received", "tests", "admissions", "income", "costs", "stockUsed").contains(c.path("key").asText())) assertThat(c.path("value").decimalValue()).as(c.path("key").asText()).isPositive();
        // Checked against the tables directly.
        BigDecimal billed = jdbc.queryForObject("SELECT SUM(total) FROM patient_bills WHERE tenant_id = :t AND status <> 'CANCELLED' AND billed_on BETWEEN :a AND :b", Map.of("t", id, "a", TODAY.minusDays(29), "b", TODAY), BigDecimal.class);
        for (JsonNode c : all.path("cards")) if (c.path("key").asText().equals("billed")) assertThat(c.path("value").decimalValue()).isEqualByComparingTo(billed);
        assertStatus(call("DELETE", "/api/platform/demo-hospital", admin(), null), 200);
    }

    private Res mvc(String what, String key, String query, String by, String only, String token) throws Exception {
        var b = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/hospital/management/measures/" + key + "?" + query).param("by", by).param("only", only).header("Authorization", "Bearer " + token);
        var r = mvc.perform(b).andReturn();
        assertThat(r.getResponse().getStatus()).as(what).isEqualTo(200);
        return new Res(200, json.readTree(r.getResponse().getContentAsString()), r);
    }
}
