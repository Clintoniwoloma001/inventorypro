package com.inventrypro.platform;

import com.fasterxml.jackson.databind.JsonNode;
import com.inventrypro.support.IntegrationTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** A super administrator chooses who owns a business; a business always keeps at least one owner. */
class OwnerAssignmentTest extends IntegrationTest {

    @Test
    void aSuperAdministratorMakesAStaffMemberAnOwnerAndABusinessAlwaysKeepsOne() throws Exception {
        Business b = register("BUSINESS");
        Business other = register("BUSINESS");
        long branch = get("/api/auth/me", b.token()).body().path("branches").get(0).path("id").asLong();
        long cashierRole = 0;
        for (JsonNode r : get("/api/roles", b.token()).body().path("roles")) if ("CASHIER".equals(r.path("code").asText())) cashierRole = r.path("id").asLong();
        String email = "staff-" + UUID.randomUUID().toString().substring(0, 6) + "@example.test";
        Res added = post("/api/users", b.token(), Map.of("fullName", "Chidi Staff", "email", email, "roleIds", List.of(cashierRole), "allBranches", false,
                "branchIds", List.of(branch), "temporaryPassword", "Temporary-Pass-2026!"));
        assertStatus(added, 200);
        long staffId = added.body().path("id").asLong();
        long ownerId = jdbc.queryForObject("SELECT id FROM users WHERE tenant_id = :t AND is_owner", Map.of("t", b.tenantId()), Long.class);

        // The admin sees the business's people and their roles.
        Res people = get("/api/platform/tenants/" + b.tenantId() + "/users", admin());
        assertStatus(people, 200);
        assertThat(people.body().size()).isEqualTo(2);
        assertThat(people.body().toString()).contains("Chidi Staff", "Cashier");

        // The staff member becomes an owner: every branch, the owner role and the warehouse.
        assertStatus(post("/api/platform/tenants/" + b.tenantId() + "/users/" + staffId + "/owner", admin(), Map.of("owner", true, "reason", "Co-owner joined")), 200);
        String first = post("/api/auth/login", null, Map.of("email", email, "password", "Temporary-Pass-2026!")).body().path("accessToken").asText();
        assertStatus(post("/api/auth/password/change", first, Map.of("currentPassword", "Temporary-Pass-2026!", "newPassword", "Staff-Own-Pass-2026!")), 200);
        String staff = post("/api/auth/login", null, Map.of("email", email, "password", "Staff-Own-Pass-2026!")).body().path("accessToken").asText();
        JsonNode me = get("/api/auth/me", staff).body();
        assertThat(me.path("user").path("owner").asBoolean()).isTrue();
        assertThat(me.path("permissions").toString()).contains("warehouse.manage");
        assertThat(get("/api/users", staff).status()).isEqualTo(200);

        // The original owner can be removed now that there is another; the last owner cannot.
        assertStatus(post("/api/platform/tenants/" + b.tenantId() + "/users/" + ownerId + "/owner", admin(), Map.of("owner", false, "reason", "Handed over")), 200);
        assertThat(jdbc.queryForObject("SELECT is_owner FROM users WHERE id = :u", Map.of("u", ownerId), Boolean.class)).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM user_roles WHERE user_id = :u", Map.of("u", ownerId), Long.class)).isPositive();
        Res last = post("/api/platform/tenants/" + b.tenantId() + "/users/" + staffId + "/owner", admin(), Map.of("owner", false, "reason", "Oops"));
        assertThat(last.code()).isEqualTo("LAST_OWNER");
        // Handing back: the staff member returns to the one branch they had before.
        assertStatus(post("/api/platform/tenants/" + b.tenantId() + "/users/" + ownerId + "/owner", admin(), Map.of("owner", true, "reason", "Back again")), 200);
        assertStatus(post("/api/platform/tenants/" + b.tenantId() + "/users/" + staffId + "/owner", admin(), Map.of("owner", false, "reason", "Co-owner left")), 200);
        assertThat(jdbc.queryForObject("SELECT all_branches FROM users WHERE id = :u", Map.of("u", staffId), Boolean.class)).isFalse();
        assertThat(get("/api/auth/me", staff).body().path("permissions").toString()).doesNotContain("warehouse.manage");

        // A user of another business cannot be reached through this business, and the change is audited on both sides.
        long outsider = jdbc.queryForObject("SELECT id FROM users WHERE tenant_id = :t AND is_owner", Map.of("t", other.tenantId()), Long.class);
        assertThat(post("/api/platform/tenants/" + b.tenantId() + "/users/" + outsider + "/owner", admin(), Map.of("owner", true, "reason", "Wrong")).status()).isEqualTo(404);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM platform_audit_logs WHERE tenant_id = :t AND action IN ('TENANT_OWNER_ADDED','TENANT_OWNER_REMOVED')",
                Map.of("t", b.tenantId()), Long.class)).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_logs WHERE tenant_id = :t AND action IN ('OWNER_ADDED','OWNER_REMOVED')",
                Map.of("t", b.tenantId()), Long.class)).isEqualTo(4);
        // A business user cannot use the platform endpoints.
        assertThat(get("/api/platform/tenants/" + b.tenantId() + "/users", staff).status()).isIn(401, 403);
    }
}
