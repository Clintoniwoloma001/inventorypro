package com.inventrypro.hospital;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ApprovalTest extends HospitalTest {
    private Hospital staffed() throws Exception {
        Hospital h = hospital();
        h.hire("nurse", "WARD", "HOSPITAL_EMPLOYEE");
        h.hire("head", "WARD", "DEPARTMENT_HEAD");
        h.hire("buyer", "OFFICE", "PROCUREMENT_OFFICER");
        h.hire("admin", "OFFICE", "HOSPITAL_ADMINISTRATOR");
        for (String d : List.of("WARD", "OFFICE", "PHARM")) h.head(d, "head");
        return h;
    }

    private Map<String, Object> stage(String name, String type, Long role, Integer above, Integer upTo, String onReject) {
        Map<String, Object> s = new LinkedHashMap<>(Map.of("name", name, "assigneeType", type, "mandatory", true, "approvalsRequired", 1, "onReject", onReject, "allowDelegation", true, "active", true));
        s.put("roleId", role);
        s.put("aboveAmount", above);
        s.put("upToAmount", upTo);
        return s;
    }

    private List<Map<String, Object>> chain(Hospital h) {
        List<Map<String, Object>> s = new ArrayList<>();
        s.add(stage("Head", "DEPARTMENT_HEAD", null, null, null, "RETURN"));
        s.add(stage("Procurement", "ROLE", h.role.get("PROCUREMENT_OFFICER"), null, null, "PREVIOUS_STAGE"));
        s.add(stage("Administrator", "ROLE", h.role.get("HOSPITAL_ADMINISTRATOR"), 100000, null, "REJECT"));
        return s;
    }

    private long workflow(Hospital h, List<Map<String, Object>> stages) throws Exception {
        long w = h.made(h.post("owner", "/workflows", Map.of("name", "Buying " + stages.size(), "documentType", "REQUISITION", "categories", List.of())));
        h.made(h.put("owner", "/workflows/" + w + "/draft", Map.of("distinctApprovers", true, "stages", stages)));
        h.made(h.post("owner", "/workflows/" + w + "/activate", null));
        return w;
    }

    private long requisition(Hospital h, String who, long item, int quantity, int price) throws Exception {
        return h.made(h.post(who, "/requisitions", Map.of("title", "Supplies", "category", "ROUTINE", "warehouseId", h.store, "reason", "Running low", "departmentId", h.department.get("WARD"),
                "lines", List.of(Map.of("productId", item, "quantity", quantity, "estimatedPrice", price)))));
    }

    private long approval(Hospital h, long requisition) {
        return jdbc.queryForObject("SELECT id FROM approval_requests WHERE tenant_id = :t AND document_type = 'REQUISITION' AND document_id = :d", Map.of("t", h.id, "d", requisition), Long.class);
    }

    private Res act(Hospital h, String who, long approval, String action, String comment) throws Exception {
        Map<String, Object> b = new LinkedHashMap<>(Map.of("action", action));
        b.put("comment", comment);
        return h.post(who, "/approvals/" + approval + "/actions", b);
    }

    private String status(long requisition) {
        return jdbc.queryForObject("SELECT status FROM purchase_requisitions WHERE id = :id", Map.of("id", requisition), String.class);
    }

    @Test
    void amountsRouteExactlyAtTheBoundaryAndGapsCannotBeActivated() throws Exception {
        Hospital h = staffed();
        long gap = h.made(h.post("owner", "/workflows", Map.of("name", "Gap", "documentType", "REQUISITION", "categories", List.of())));
        h.made(h.put("owner", "/workflows/" + gap + "/draft", Map.of("distinctApprovers", true, "stages", List.of(stage("Small", "ROLE", h.role.get("PROCUREMENT_OFFICER"), null, 100, "REJECT"),
                stage("Large", "ROLE", h.role.get("HOSPITAL_ADMINISTRATOR"), 200, null, "REJECT")))));
        Res refused = h.post("owner", "/workflows/" + gap + "/activate", null);
        assertThat(refused.code()).isEqualTo("WORKFLOW_INCOMPLETE");

        workflow(h, chain(h));
        long version = jdbc.queryForObject("SELECT id FROM approval_workflow_versions WHERE tenant_id = :t AND status = 'ACTIVE'", Map.of("t", h.id), Long.class);
        assertThat(h.get("owner", "/workflows/versions/" + version + "/simulate?amount=100000&category=ROUTINE").body().path("route")).hasSize(2);
        assertThat(h.get("owner", "/workflows/versions/" + version + "/simulate?amount=100000.01&category=ROUTINE").body().path("route")).hasSize(3);
        // A second workflow for the same requests cannot also be active.
        long twin = h.made(h.post("owner", "/workflows", Map.of("name", "Twin", "documentType", "REQUISITION", "categories", List.of())));
        h.made(h.put("owner", "/workflows/" + twin + "/draft", Map.of("distinctApprovers", true, "stages", chain(h))));
        assertThat(h.post("owner", "/workflows/" + twin + "/activate", null).code()).isEqualTo("WORKFLOW_OVERLAP");
        // Employees cannot open or change workflows.
        assertStatus(h.get("nurse", "/workflows"), 403);
        assertStatus(h.post("head", "/workflows/" + twin + "/activate", null), 403);
    }

    @Test
    void theChainIsFollowedStageByStageAndEndsInOneOrder() throws Exception {
        Hospital h = staffed();
        workflow(h, chain(h));
        long item = h.item("Gauze", "MEDICAL_CONSUMABLES", false, 100);
        long r = requisition(h, "nurse", item, 200, 1000);
        long line = h.get("nurse", "/requisitions/" + r).body().path("lines").get(0).path("id").asLong();
        long s1 = supplier(h, "Supplier A"), s2 = supplier(h, "Supplier B");
        long q1 = quote(h, r, line, s1, 900), q2 = quote(h, r, line, s2, 950);
        assertThat(h.post("buyer", "/requisitions/" + r + "/choose", Map.of("quotationId", q2)).code()).isEqualTo("QUOTATION_REASON");
        h.made(h.post("buyer", "/requisitions/" + r + "/choose", Map.of("quotationId", q1)));
        // Nothing can be ordered by going round the chain.
        assertThat(h.post("buyer", "/requisitions/" + r + "/order", Map.of()).code()).isEqualTo("NOT_APPROVED");
        assertThat(postOnce("/api/purchases/orders", h.owner, Map.of("supplierId", s1, "warehouseId", h.store, "approve", true, "lines", List.of(Map.of("productId", item, "quantity", 1, "unitPrice", 1)))).code()).isEqualTo("APPROVAL_CHAIN_REQUIRED");

        h.made(h.post("nurse", "/requisitions/" + r + "/submit", null));
        long a = approval(h, r);
        assertThat(act(h, "nurse", a, "APPROVE", null).code()).isEqualTo("OWN_REQUEST");
        assertThat(act(h, "admin", a, "APPROVE", null).code()).isEqualTo("NOT_YOUR_STAGE");
        assertThat(act(h, "buyer", a, "APPROVE", null).code()).isEqualTo("NOT_YOUR_STAGE");
        assertThat(act(h, "owner", a, "SKIP", "Hurry").status()).isEqualTo(403);
        assertThat(h.get("head", "/approvals/inbox").body()).hasSize(1);
        assertThat(h.get("buyer", "/approvals/inbox").body()).isEmpty();
        h.made(act(h, "head", a, "APPROVE", "Needed"));
        assertThat(act(h, "buyer", a, "SKIP", "Hurry").code()).isEqualTo("MANDATORY_STAGE");
        h.made(act(h, "buyer", a, "APPROVE", null));
        assertThat(status(r)).isEqualTo("SUBMITTED");
        h.made(act(h, "admin", a, "APPROVE", null));
        assertThat(status(r)).isEqualTo("ORDERED");
        Map<String, Object> po = jdbc.queryForMap("SELECT status, net_total FROM purchase_orders WHERE requisition_id = :r", Map.of("r", r));
        assertThat(po.get("status")).isEqualTo("APPROVED");
        assertThat((java.math.BigDecimal) po.get("net_total")).isEqualByComparingTo("180000");
        assertThat(h.post("buyer", "/requisitions/" + r + "/order", Map.of()).code()).isEqualTo("ALREADY_ORDERED");
        assertThat(act(h, "admin", a, "APPROVE", null).code()).isEqualTo("NOT_PENDING");
        JsonNode history = h.get("nurse", "/approvals/" + a).body().path("history");
        assertThat(history).hasSize(5);
        assertThat(history.get(1).path("userName").asText()).isEqualTo("Staff head");
        assertThat(history.get(1).path("comment").asText()).isEqualTo("Needed");
    }

    @Test
    void aNewVersionLeavesRequestsUnderWayAloneUntilTheyAreMoved() throws Exception {
        Hospital h = staffed();
        long w = workflow(h, chain(h));
        long item = h.item("Gauze", "MEDICAL_CONSUMABLES", false, 100);
        long r = requisition(h, "nurse", item, 1, 5000);
        h.made(h.post("nurse", "/requisitions/" + r + "/submit", null));
        long a = approval(h, r);
        long before = jdbc.queryForObject("SELECT version_id FROM approval_requests WHERE id = :a", Map.of("a", a), Long.class);
        h.made(h.post("owner", "/workflows/" + w + "/draft", null));
        h.made(h.put("owner", "/workflows/" + w + "/draft", Map.of("distinctApprovers", true, "stages", List.of(stage("Only the administrator", "ROLE", h.role.get("HOSPITAL_ADMINISTRATOR"), null, null, "REJECT")))));
        h.made(h.post("owner", "/workflows/" + w + "/activate", null));
        assertThat(jdbc.queryForObject("SELECT version_id FROM approval_requests WHERE id = :a", Map.of("a", a), Long.class)).isEqualTo(before);
        assertThat(act(h, "admin", a, "APPROVE", null).code()).isEqualTo("NOT_YOUR_STAGE");
        h.made(act(h, "head", a, "APPROVE", null));
        assertStatus(h.post("buyer", "/approvals/" + a + "/migrate", Map.of("reason", "New rules")), 403);
        h.made(h.post("owner", "/approvals/" + a + "/migrate", Map.of("reason", "New rules")));
        h.made(act(h, "admin", a, "APPROVE", null));
        assertThat(status(r)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM approval_actions WHERE request_id = :a AND action = 'MIGRATED'", Map.of("a", a), Long.class)).isEqualTo(1);
    }

    @Test
    void returnsPreviousStageDelegationQuestionsAndEscalation() throws Exception {
        Hospital h = staffed();
        List<Map<String, Object>> stages = chain(h);
        stages.get(0).put("escalateAfterHours", 1);
        stages.get(0).put("escalateRoleId", h.role.get("HOSPITAL_ADMINISTRATOR"));
        workflow(h, stages);
        long item = h.item("Gauze", "MEDICAL_CONSUMABLES", false, 100);
        long r = requisition(h, "nurse", item, 1, 5000);
        h.made(h.post("nurse", "/requisitions/" + r + "/submit", null));
        long a = approval(h, r);
        assertThat(act(h, "head", a, "RETURN", null).code()).isEqualTo("COMMENT_REQUIRED");
        h.made(act(h, "head", a, "REQUEST_INFO", "How many beds?"));
        h.made(h.post("nurse", "/approvals/" + a + "/answer", Map.of("text", "Twelve")));
        h.made(act(h, "head", a, "RETURN", "Use the ward form"));
        assertThat(status(r)).isEqualTo("RETURNED");
        h.made(h.post("nurse", "/requisitions/" + r + "/submit", null));
        h.made(act(h, "head", a, "APPROVE", null));
        // Procurement sends it back one stage; the head decides again, then hands procurement's own stage is delegated.
        h.made(act(h, "buyer", a, "REJECT", "Check the size"));
        h.made(act(h, "head", a, "APPROVE", "Checked"));
        assertThat(h.post("admin", "/approvals/" + a + "/delegate", Map.of("toUserId", h.user.get("admin"), "reason", "I will do it")).code()).isEqualTo("DELEGATE_SELF");
        assertThat(h.post("buyer", "/approvals/" + a + "/delegate", Map.of("toUserId", h.user.get("nurse"), "reason", "On leave")).code()).isEqualTo("OWN_REQUEST");
        h.made(h.post("buyer", "/approvals/" + a + "/delegate", Map.of("toUserId", h.user.get("admin"), "reason", "On leave")));
        h.made(act(h, "admin", a, "APPROVE", null));
        assertThat(status(r)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT on_behalf_of_name FROM approval_actions WHERE request_id = :a AND user_id = :u AND action = 'APPROVED'", Map.of("a", a, "u", h.user.get("admin")), String.class)).isEqualTo("Staff buyer");
        // Waiting too long brings in the administrator.
        long late = requisition(h, "nurse", item, 1, 100);
        h.made(h.post("nurse", "/requisitions/" + late + "/submit", null));
        long b = approval(h, late);
        jdbc.update("UPDATE approval_request_stages SET due_at = LOCALTIMESTAMP - INTERVAL '1 day' WHERE request_id = :b AND status = 'ACTIVE'", Map.of("b", b));
        assertThat(com.inventrypro.tenancy.TenantContext.callAs(h.id, engine::escalateDue)).isEqualTo(1);
        h.made(act(h, "admin", b, "APPROVE", null));
    }

    @org.springframework.beans.factory.annotation.Autowired ApprovalService engine;

    @Test
    void theHeadCannotApproveTheirOwnRequestAndPricesCannotBeHidden() throws Exception {
        Hospital h = staffed();
        workflow(h, chain(h));
        long item = h.item("Gauze", "MEDICAL_CONSUMABLES", false, 100);
        long own = requisition(h, "head", item, 1, 5000);
        assertThat(h.post("head", "/requisitions/" + own + "/submit", null).code()).isEqualTo("NO_APPROVER");
        long free = requisition(h, "nurse", item, 1, 0);
        assertThat(h.post("nurse", "/requisitions/" + free + "/submit", null).code()).isEqualTo("PRICE_REQUIRED");
        // A dearer supplier cannot be chosen after a smaller amount was approved.
        long r = requisition(h, "nurse", item, 1, 5000);
        long line = h.get("nurse", "/requisitions/" + r).body().path("lines").get(0).path("id").asLong();
        h.made(h.post("nurse", "/requisitions/" + r + "/submit", null));
        long a = approval(h, r);
        h.made(act(h, "head", a, "APPROVE", null));
        h.made(act(h, "buyer", a, "APPROVE", null));
        long dear = quote(h, r, line, supplier(h, "Dear Ltd"), 5001);
        assertThat(h.post("buyer", "/requisitions/" + r + "/choose", Map.of("quotationId", dear)).code()).isEqualTo("ABOVE_APPROVED");
        // One department does not see another's requisitions.
        h.hire("clerk", "PHARM", "HOSPITAL_EMPLOYEE");
        assertStatus(h.get("clerk", "/requisitions/" + r), 404);
        assertThat(h.get("clerk", "/requisitions").body().path("total").asInt()).isZero();
        assertStatus(h.get("clerk", "/approvals/" + a), 404);
    }

    @Test
    void moneyIsPaidOnlyAfterItsChainAndNeverByTheRequester() throws Exception {
        Hospital h = staffed();
        h.hire("cash", "OFFICE", "ACCOUNTS_OFFICER");
        h.made(h.post("owner", "/workflows/starter?type=EXPENSE", null));
        long w = jdbc.queryForObject("SELECT id FROM approval_workflows WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        Res activated = h.post("owner", "/workflows/" + w + "/activate", null);
        assertStatus(activated, 200);
        long account = h.get("nurse", "/expenses/categories").body().get(0).path("id").asLong();
        long money = jdbc.queryForObject("SELECT id FROM money_accounts WHERE tenant_id = :t AND kind = 'CASH'", Map.of("t", h.id), Long.class);
        long e = h.made(h.post("nurse", "/expenses", Map.of("kind", "PETTY_CASH", "expenseAccountId", account, "description", "Taxi", "amount", 5000)));
        assertThat(h.post("cash", "/expenses/" + e + "/pay", Map.of("moneyAccountId", money)).code()).isEqualTo("NOT_APPROVED");
        long a = jdbc.queryForObject("SELECT id FROM approval_requests WHERE tenant_id = :t", Map.of("t", h.id), Long.class);
        h.made(act(h, "head", a, "APPROVE", null));
        h.made(act(h, "cash", a, "APPROVE", null));
        assertStatus(h.post("nurse", "/expenses/" + e + "/pay", Map.of("moneyAccountId", money)), 403);
        h.made(h.post("cash", "/expenses/" + e + "/pay", Map.of("moneyAccountId", money)));
        assertThat(h.post("cash", "/expenses/" + e + "/pay", Map.of("moneyAccountId", money)).status()).isEqualTo(422);
    }

    private long supplier(Hospital h, String name) throws Exception {
        return h.made(post("/api/suppliers", h.owner, Map.of("name", name, "status", "ACTIVE")));
    }

    private long quote(Hospital h, long r, long line, long supplier, int price) throws Exception {
        return h.made(h.post("buyer", "/requisitions/" + r + "/quotations", Map.of("supplierId", supplier, "quotedOn", TODAY.toString(), "lines", List.of(Map.of("requisitionLineId", line, "unitPrice", price)))));
    }
}
