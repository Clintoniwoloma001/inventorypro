package com.inventrypro.whatsapp;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import com.inventrypro.tenancy.TenantContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Birthday wishes and seasonal greetings. Times are in Lagos (UTC+1). */
class GreetingTest extends IntegrationTest {
    @Autowired GreetingService greetings;

    private long customer(Business b, String name, String phone, int month, int day, boolean optOut) throws Exception {
        Res r = post("/api/customers", b.token(), Map.of("name", name, "phone", phone, "birthMonth", month, "birthDay", day, "greetingsOptOut", optOut));
        assertStatus(r, 200);
        return r.body().path("id").asLong();
    }

    private static Map<String, Object> item(String kind, String message, String date) {
        Map<String, Object> m = new HashMap<>(Map.of("kind", kind, "message", message, "enabled", true, "name", "Shop day"));
        m.put("onDate", date);
        return m;
    }

    private void turnOn(Business b, Map<String, Object>... items) throws Exception {
        assertStatus(put("/api/whatsapp/greetings", b.token(), Map.of("sendHour", 7, "items", List.of(items))), 200);
    }

    private List<String> sentAt(Business b, String utc) throws Exception {
        int before = bodies(b).size();
        TenantContext.runAs(b.tenantId(), () -> greetings.sendDue(Instant.parse(utc)));
        List<String> all = bodies(b);
        return all.subList(before, all.size());
    }

    private List<String> bodies(Business b) {
        return new ArrayList<>(jdbc.queryForList("SELECT body FROM whatsapp_messages WHERE tenant_id = :t ORDER BY id", Map.of("t", b.tenantId()), String.class));
    }

    @Test
    void everythingIsOffUntilSomebodyTurnsItOn() throws Exception {
        Business b = register("BUSINESS");
        customer(b, "Ada Obi", "08031234567", 12, 25, false);
        JsonNode v = get("/api/whatsapp/greetings", b.token()).body();
        assertThat(v.path("items").size()).isEqualTo(9);
        v.path("items").forEach(i -> assertThat(i.path("enabled").asBoolean()).isFalse());
        assertThat(sentAt(b, "2027-12-25T08:00:00Z")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void birthdaysGoOnceOnTheDayToThosePeopleOnly() throws Exception {
        Business b = register("BUSINESS");
        customer(b, "Ada Obi", "08031234567", 3, 9, false);
        customer(b, "Bayo Ade", "08050001111", 3, 10, false);
        customer(b, "Chi Quiet", "08050002222", 3, 9, true);
        customer(b, "Leap Year", "08050003333", 2, 29, false);
        turnOn(b, item("BIRTHDAY", "Happy birthday {first_name}!", null));
        assertThat(sentAt(b, "2027-03-09T05:30:00Z")).as("06:30, before the hour").isEmpty();
        assertThat(sentAt(b, "2027-03-09T20:30:00Z")).as("21:30, too late at night").isEmpty();
        assertThat(sentAt(b, "2027-03-09T06:05:00Z")).containsExactly("Happy birthday Ada!");
        assertThat(sentAt(b, "2027-03-09T06:10:00Z")).as("not twice").isEmpty();
        assertThat(sentAt(b, "2027-02-28T08:00:00Z")).containsExactly("Happy birthday Leap!");
        assertThat(sentAt(b, "2028-02-28T08:00:00Z")).isEmpty();
        assertThat(sentAt(b, "2028-02-29T08:00:00Z")).containsExactly("Happy birthday Leap!");
        // Without a gateway it waits for a person, who is told.
        assertThat(get("/api/whatsapp/campaigns", b.token()).body().path("items").get(0).path("status").asText()).isEqualTo("SENDING");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE tenant_id = :t AND title LIKE 'Birthday wishes%ready to send'", Map.of("t", b.tenantId()), Long.class)).isEqualTo(3);
    }

    @Test
    @SuppressWarnings("unchecked")
    void newMonthGivesWayToASpecialDayAndChristmasIsSent() throws Exception {
        Business b = register("BUSINESS");
        customer(b, "Ada Obi", "08031234567", 0, 0, false);
        customer(b, "Chi Quiet", "08050002222", 0, 0, true);
        turnOn(b, item("NEW_MONTH", "Happy new month of {month}, {name}", null), item("NEW_YEAR", "Happy New Year {name}", null), item("CHRISTMAS", "Merry Christmas {name}", null), item("CUSTOM", "We are 5 today", "2027-06-12"));
        assertThat(sentAt(b, "2027-01-01T08:00:00Z")).containsExactly("Happy New Year Ada Obi");
        assertThat(sentAt(b, "2027-02-01T08:00:00Z")).containsExactly("Happy new month of February, Ada Obi");
        assertThat(sentAt(b, "2027-06-12T08:00:00Z")).containsExactly("We are 5 today");
        assertThat(sentAt(b, "2028-06-12T08:00:00Z")).isEmpty();
        assertThat(sentAt(b, "2027-12-25T08:00:00Z")).containsExactly("Merry Christmas Ada Obi");
        assertThat(sentAt(b, "2027-12-26T08:00:00Z")).isEmpty();
    }

    @Test
    @SuppressWarnings("unchecked")
    void badInputIsRefusedAndAnOlderScreenKeepsTheBirthday() throws Exception {
        Business b = register("BUSINESS");
        assertThat(post("/api/customers", b.token(), Map.of("name", "X", "birthMonth", 4, "birthDay", 31)).code()).isEqualTo("BIRTHDAY");
        assertThat(put("/api/whatsapp/greetings", b.token(), Map.of("sendHour", 7, "items", List.of(item("EID_FITR", "Eid Mubarak", null)))).code()).isEqualTo("DATE");
        long id = customer(b, "Ada Obi", "08031234567", 3, 9, true);
        Res r = put("/api/customers/" + id, b.token(), Map.of("name", "Ada Obi", "phone", "08031234567"));
        assertThat(r.body().path("birthMonth").asInt()).isEqualTo(3);
        assertThat(r.body().path("greetingsOptOut").asBoolean()).isTrue();
        assertThat(put("/api/customers/" + id, b.token(), Map.of("name", "Ada Obi", "birthMonth", 0, "birthDay", 0)).body().path("birthMonth").isNull()).isTrue();
    }

    @Test
    void easterIsWorkedOut() {
        assertThat(Greeting.easter(2026)).isEqualTo(LocalDate.of(2026, 4, 5));
        assertThat(Greeting.easter(2027)).isEqualTo(LocalDate.of(2027, 3, 28));
        assertThat(Greeting.easter(2028)).isEqualTo(LocalDate.of(2028, 4, 16));
        assertThat(Greeting.EASTER.next(LocalDate.of(2027, 3, 29), null)).isEqualTo(LocalDate.of(2028, 4, 16));
    }
}
