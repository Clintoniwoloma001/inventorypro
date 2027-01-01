package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.billing.Feature;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocRef;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.security.Can;
import com.inventrypro.security.RequiresFeature;
import com.inventrypro.security.TenantUser;
import com.inventrypro.tenancy.Idempotency;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Stores, patients, dispensing, requisitions, approvals, expense requests and reports. */
@RestController
@RequestMapping("/api/hospital")
@RequiredArgsConstructor
public class OperationsController {
    private final StoreService stores;
    private final PatientService patients;
    private final RestockService restocks;
    private final DispensingService dispensing;
    private final RequisitionService requisitions;
    private final ExpenseRequestService expenses;
    private final ApprovalService approvals;
    private final WorkflowService workflows;
    private final ReportService reports;
    private final Idempotency idempotency;
    private final TenantDb db;
    private final AuditService audit;

    record Id(long id) {}

    record Reason(@NotBlank @Size(min = 3, max = 500) String reason) {}

    record SupplyType(@NotNull String supplyType) {}

    record Categories(@NotNull @Size(max = 10) List<String> categories) {}

    record Act(@NotBlank @Pattern(regexp = "APPROVE|REJECT|RETURN|REQUEST_INFO|ESCALATE|SKIP") String action, @Size(max = 1000) String comment) {}

    record Delegate(@NotNull Long toUserId, @NotBlank @Size(max = 500) String reason) {}

    record Answer(@NotBlank @Size(max = 1000) String text) {}

    record Choice(@NotNull Long quotationId, @Size(max = 500) String reason) {}

    record Order(LocalDate expectedDate) {}

    // ------------------------------------------------------------------ stores

    @GetMapping("/stock/options")
    @Can({"inventory.view", "products.view", "requisitions.create", "hospital.dispensing.create", "hospital.stock.issue"})
    Map<String, Object> stockOptions() {
        return stores.options();
    }

    /** Also what requisitions and dispensing search, so anybody who can do either can look items up. */
    @GetMapping("/stock")
    @Can({"inventory.view", "requisitions.create", "hospital.dispensing.create", "hospital.stock.issue"})
    PageResult stock(@RequestParam(required = false) String q, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Long categoryId, @RequestParam(required = false) String supplyType,
                     @RequestParam(required = false) String filter, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return stores.stock(q, warehouseId, categoryId, supplyType, filter, page, size);
    }

    @GetMapping("/stock/batches")
    @Can({"inventory.view", "hospital.dispensing.create", "hospital.stock.issue"})
    List<Row> batches(@RequestParam(required = false) Long productId, @RequestParam(required = false) Long warehouseId, @RequestParam(required = false) Integer withinDays) {
        return stores.batches(productId, warehouseId, withinDays);
    }

    @PostMapping("/stock/items")
    @Can("products.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    Row addItem(@Valid @RequestBody StoreService.ItemForm f) {
        return stores.saveItem(null, f);
    }

    @PutMapping("/stock/items/{id}")
    @Can("products.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    Row editItem(@PathVariable long id, @Valid @RequestBody StoreService.ItemForm f) {
        return stores.saveItem(id, f);
    }

    @PutMapping("/stock/categories/{id}/supply-type")
    @Can("products.manage")
    void supplyType(@PathVariable long id, @Valid @RequestBody SupplyType t) {
        stores.setSupplyType(id, t.supplyType());
    }

    @PostMapping("/stock/stores")
    @Can({"hospital.stock.manage", "clinical.settings"})
    @RequiresFeature(Feature.HOSPITAL_STORES)
    long addStore(@Valid @RequestBody StoreService.StoreForm f) {
        return stores.saveStore(null, f);
    }

    @PutMapping("/stock/stores/{id}")
    @Can({"hospital.stock.manage", "clinical.settings"})
    @RequiresFeature(Feature.HOSPITAL_STORES)
    long editStore(@PathVariable long id, @Valid @RequestBody StoreService.StoreForm f) {
        return stores.saveStore(id, f);
    }

    @PostMapping("/stock/batches/expiry")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    void setExpiry(@Valid @RequestBody StoreService.ExpiryForm f) {
        stores.setExpiry(f);
    }

    @PostMapping("/stock/items/{id}/cost")
    @Can("products.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    void setCost(@PathVariable long id, @Valid @RequestBody StoreService.CostForm f) {
        stores.setCost(id, f);
    }

    @PostMapping("/stock/opening")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    DocRef opening(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody StoreService.OpeningForm f) {
        return idempotency.run("H_OPENING", key, f, DocRef.class, () -> stores.opening(f));
    }

    @GetMapping("/stock/restock")
    @Can({"inventory.view", "hospital.stock.manage"})
    List<Row> restockNeeded(@RequestParam(required = false) Long warehouseId) {
        return restocks.needed(warehouseId);
    }

    @PostMapping("/stock/restock")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    Map<String, Object> restock(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody RestockService.Form f) {
        return idempotency.run("H_RESTOCK", key, f, Map.class, () -> restocks.receive(f));
    }

    @PostMapping("/stock/adjustments")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    DocRef adjust(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody StoreService.AdjustForm f) {
        return idempotency.run("H_ADJUST", key, f, DocRef.class, () -> stores.adjust(f));
    }

    @PostMapping("/stock/counts")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    Map<String, Object> count(@Valid @RequestBody StoreService.CountForm f) {
        return stores.count(f);
    }

    @PostMapping("/stock/transfers")
    @Can("hospital.stock.manage")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    DocRef transfer(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody StoreService.TransferForm f) {
        return idempotency.run("H_TRANSFER", key, f, DocRef.class, () -> stores.transfer(f));
    }

    // ------------------------------------------------------------------ patients and dispensing

    @GetMapping("/patients")
    @Can({"hospital.patients.view", "hospital.dispensing.create"})
    PageResult patients(@ModelAttribute PatientService.Find f, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return patients.list(f, page, size);
    }

    @GetMapping("/patients/{id}")
    @Can({"hospital.patients.view", "hospital.dispensing.create"})
    Row patient(@PathVariable long id) {
        return patients.view(id).with("current", dispensing.current(id));
    }

    @PostMapping("/patients")
    @Can("hospital.patients.manage")
    @RequiresFeature(Feature.HOSPITAL_DISPENSING)
    Row addPatient(@Valid @RequestBody PatientService.PatientForm f) {
        return patients.save(null, f);
    }

    @PutMapping("/patients/{id}")
    @Can("hospital.patients.manage")
    Row editPatient(@PathVariable long id, @Valid @RequestBody PatientService.PatientForm f) {
        return patients.save(id, f);
    }

    @GetMapping("/refills")
    @Can("hospital.dispensing.view")
    List<Row> refills(@RequestParam(defaultValue = "7") int days) {
        return dispensing.refillsDue(days);
    }

    @GetMapping("/dispensing")
    @Can("hospital.dispensing.view")
    PageResult dispensing(@RequestParam(required = false) String q, @RequestParam(required = false) String kind, @RequestParam(required = false) Long patientId, @RequestParam(required = false) Long productId,
                          @RequestParam(required = false) Long givenBy, @RequestParam(defaultValue = "false") boolean early, @RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                          @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return dispensing.list(q, kind, patientId, productId, givenBy, early, from, to, page, size);
    }

    @GetMapping("/dispensing/{id}")
    @Can("hospital.dispensing.view")
    Row dispensed(@PathVariable long id) {
        return dispensing.get(id);
    }

    @PostMapping("/dispensing/patient")
    @Can("hospital.dispensing.create")
    @RequiresFeature(Feature.HOSPITAL_DISPENSING)
    DocRef toPatient(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody DispensingService.PatientForm f) {
        return idempotency.run("DISPENSE", key, f, DocRef.class, () -> dispensing.toPatient(f));
    }

    @PostMapping("/dispensing/department")
    @Can("hospital.stock.issue")
    @RequiresFeature(Feature.HOSPITAL_STORES)
    DocRef toDepartment(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody DispensingService.DepartmentForm f) {
        return idempotency.run("ISSUE", key, f, DocRef.class, () -> dispensing.toDepartment(f));
    }

    @PostMapping("/dispensing/{id}/returns")
    @Can({"hospital.dispensing.create", "hospital.stock.issue"})
    DocRef giveBack(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody DispensingService.ReturnForm f) {
        return idempotency.run("DISPENSE_RETURN", key, Map.of("id", id, "form", f), DocRef.class, () -> dispensing.giveBack(id, f));
    }

    // ------------------------------------------------------------------ suppliers

    @GetMapping("/suppliers/{id}")
    @Can("suppliers.view")
    Map<String, Object> supplier(@PathVariable long id) {
        Row s = db.require("Supplier", "SELECT supplied_categories FROM suppliers WHERE tenant_id = :tenantId AND id = :id", map("id", id));
        return map("categories", s.str("suppliedCategories") == null ? List.of() : List.of(s.str("suppliedCategories").split(",")),
                "quotations", db.list("""
                        SELECT q.id, q.quoted_on, q.reference, q.total, q.requisition_id, r.requisition_no, r.title, (r.quotation_id = q.id) AS chosen FROM supplier_quotations q
                          JOIN purchase_requisitions r ON r.tenant_id = q.tenant_id AND r.id = q.requisition_id WHERE q.tenant_id = :tenantId AND q.supplier_id = :id ORDER BY q.id DESC LIMIT 50""", map("id", id)),
                "orders", db.list("SELECT id, order_no, order_date, status, total FROM purchase_orders WHERE tenant_id = :tenantId AND supplier_id = :id ORDER BY id DESC LIMIT 50", map("id", id)),
                "invoices", db.list("""
                        SELECT b.id, b.bill_no, b.supplier_invoice_no, b.invoice_date, b.due_date, b.total, i.open_amount FROM supplier_invoices b
                          LEFT JOIN open_items i ON i.tenant_id = b.tenant_id AND i.party_type = 'SUPPLIER' AND i.doc_number = b.bill_no WHERE b.tenant_id = :tenantId AND b.supplier_id = :id ORDER BY b.id DESC LIMIT 50""", map("id", id)));
    }

    @PutMapping("/suppliers/{id}/categories")
    @Can("suppliers.manage")
    @Transactional
    public void supplierCategories(@PathVariable long id, @Valid @RequestBody Categories c) {
        for (String x : c.categories()) if (!HospitalSetup.SUPPLY_TYPES.contains(x)) throw ApiException.badRequest("SUPPLY_TYPE", "Choose categories from the list.");
        db.updateOne("UPDATE suppliers SET supplied_categories = :c, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("c", c.categories().isEmpty() ? null : String.join(",", new java.util.TreeSet<>(c.categories())), "now", Clock.now(), "id", id),
                "NOT_FOUND", "Supplier was not found.");
        audit.record("SUPPLIER_UPDATED", "SUPPLIER", id, "Set what the supplier can supply: " + String.join(", ", c.categories()));
    }

    /** Active suppliers by name, for choosing one in a quotation. */
    @GetMapping("/suppliers")
    @Can({"suppliers.view", "hospital.quotations.manage", "products.manage"})
    List<Row> supplierNames() {
        return db.list("SELECT id, name, supplied_categories FROM suppliers WHERE tenant_id = :tenantId AND status = 'ACTIVE' ORDER BY name");
    }

    // ------------------------------------------------------------------ requisitions

    @GetMapping("/requisitions")
    @Can({"requisitions.create", "hospital.procurement.view_all"})
    PageResult requisitions(@RequestParam(required = false) String q, @RequestParam(required = false) String status, @RequestParam(required = false) String category, @RequestParam(required = false) Long departmentId,
                            @RequestParam(defaultValue = "false") boolean mine, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return requisitions.list(q, status, category, departmentId, mine, page, size);
    }

    @GetMapping("/requisitions/{id}")
    @TenantUser
    Row requisition(@PathVariable long id) {
        return requisitions.get(id);
    }

    @PostMapping("/requisitions")
    @Can("requisitions.create")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    DocRef addRequisition(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody RequisitionService.Form f) {
        return idempotency.run("REQUISITION", key, f, DocRef.class, () -> requisitions.save(null, f));
    }

    @PutMapping("/requisitions/{id}")
    @Can("requisitions.create")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    DocRef editRequisition(@PathVariable long id, @Valid @RequestBody RequisitionService.Form f) {
        return requisitions.save(id, f);
    }

    @PostMapping("/requisitions/{id}/submit")
    @Can("requisitions.create")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    Id submit(@PathVariable long id) {
        requisitions.submit(id);
        return new Id(id);
    }

    @PostMapping("/requisitions/{id}/cancel")
    @Can({"requisitions.create", "hospital.quotations.manage"})
    Id cancelRequisition(@PathVariable long id, @Valid @RequestBody Reason r) {
        requisitions.cancel(id, r.reason());
        return new Id(id);
    }

    @PostMapping("/requisitions/{id}/quotations")
    @Can("hospital.quotations.manage")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    Id quote(@PathVariable long id, @Valid @RequestBody RequisitionService.QuoteForm f) {
        return new Id(requisitions.quote(id, f));
    }

    @PostMapping("/requisitions/{id}/choose")
    @Can("hospital.quotations.manage")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    Id choose(@PathVariable long id, @Valid @RequestBody Choice c) {
        requisitions.choose(id, c.quotationId(), c.reason());
        return new Id(id);
    }

    @PostMapping("/requisitions/{id}/order")
    @Can("purchases.create")
    @RequiresFeature(Feature.HOSPITAL_PROCUREMENT)
    DocRef order(@PathVariable long id, @Valid @RequestBody Order o) {
        return requisitions.placeOrder(id, o.expectedDate());
    }

    // ------------------------------------------------------------------ approvals: the engine decides who may act

    @GetMapping("/approvals/inbox")
    @TenantUser
    List<Row> inbox() {
        return approvals.inbox();
    }

    @GetMapping("/approvals")
    @TenantUser
    PageResult approvals(@RequestParam(required = false) String status, @RequestParam(required = false) String type, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return approvals.list(status, type, page, size);
    }

    @GetMapping("/approvals/{id}")
    @TenantUser
    Map<String, Object> approval(@PathVariable long id) {
        return approvals.view(id);
    }

    @GetMapping("/approvals/colleagues")
    @TenantUser
    List<Row> colleagues() {
        return approvals.colleagues();
    }

    @PostMapping("/approvals/{id}/actions")
    @TenantUser
    Id act(@PathVariable long id, @Valid @RequestBody Act a) {
        approvals.act(id, a.action(), a.comment());
        return new Id(id);
    }

    @PostMapping("/approvals/{id}/delegate")
    @TenantUser
    Id delegate(@PathVariable long id, @Valid @RequestBody Delegate d) {
        approvals.delegate(id, d.toUserId(), d.reason());
        return new Id(id);
    }

    @PostMapping("/approvals/{id}/answer")
    @TenantUser
    Id answer(@PathVariable long id, @Valid @RequestBody Answer a) {
        approvals.answer(id, a.text());
        return new Id(id);
    }

    @PostMapping("/approvals/{id}/migrate")
    @Can("hospital.workflows.manage")
    Id migrate(@PathVariable long id, @Valid @RequestBody Reason r) {
        approvals.migrate(id, r.reason());
        return new Id(id);
    }

    // ------------------------------------------------------------------ approval workflows

    @GetMapping("/workflows")
    @Can("hospital.workflows.manage")
    Map<String, Object> workflows() {
        return workflows.dashboard();
    }

    @PostMapping("/workflows")
    @Can("hospital.workflows.manage")
    Id addWorkflow(@Valid @RequestBody WorkflowService.WorkflowForm f) {
        return new Id(workflows.create(f));
    }

    @PostMapping("/workflows/starter")
    @Can("hospital.workflows.manage")
    Id starter(@RequestParam @Pattern(regexp = "REQUISITION|EXPENSE") String type) {
        return new Id(workflows.starter(type));
    }

    @PutMapping("/workflows/{id}")
    @Can("hospital.workflows.manage")
    Id editWorkflow(@PathVariable long id, @Valid @RequestBody WorkflowService.WorkflowForm f) {
        workflows.edit(id, f);
        return new Id(id);
    }

    @PostMapping("/workflows/{id}/draft")
    @Can("hospital.workflows.manage")
    Id draft(@PathVariable long id) {
        return new Id(workflows.draft(id));
    }

    @PutMapping("/workflows/{id}/draft")
    @Can("hospital.workflows.manage")
    Id saveDraft(@PathVariable long id, @Valid @RequestBody WorkflowService.DraftForm f) {
        workflows.saveDraft(id, f);
        return new Id(id);
    }

    @PostMapping("/workflows/{id}/activate")
    @Can("hospital.workflows.manage")
    Id activate(@PathVariable long id) {
        workflows.activate(id);
        return new Id(id);
    }

    @PostMapping("/workflows/{id}/deactivate")
    @Can("hospital.workflows.manage")
    Id deactivate(@PathVariable long id) {
        workflows.deactivate(id);
        return new Id(id);
    }

    @GetMapping("/workflows/versions/{id}/check")
    @Can("hospital.workflows.manage")
    Map<String, Object> check(@PathVariable long id) {
        return workflows.check(id);
    }

    @GetMapping("/workflows/versions/{id}/simulate")
    @Can("hospital.workflows.manage")
    Map<String, Object> simulate(@PathVariable long id, @RequestParam BigDecimal amount, @RequestParam(required = false) String category) {
        return workflows.simulate(id, amount, category);
    }

    // ------------------------------------------------------------------ expense requests

    @GetMapping("/expenses/categories")
    @TenantUser
    List<Row> expenseCategories() {
        return expenses.accounts();
    }

    @GetMapping("/expenses")
    @TenantUser
    PageResult expenses(@RequestParam(required = false) String status, @RequestParam(required = false) String kind, @RequestParam(required = false) Long departmentId, @RequestParam(defaultValue = "false") boolean mine,
                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "30") int size) {
        return expenses.list(status, kind, departmentId, mine, page, size);
    }

    @GetMapping("/expenses/{id}")
    @TenantUser
    Row expense(@PathVariable long id) {
        return expenses.get(id);
    }

    @PostMapping("/expenses")
    @Can("hospital.expenses.request")
    @RequiresFeature(Feature.HOSPITAL_EXPENSES)
    DocRef requestExpense(@RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ExpenseRequestService.Form f) {
        return idempotency.run("EXPENSE_REQUEST", key, f, DocRef.class, () -> expenses.submit(null, f));
    }

    @PutMapping("/expenses/{id}")
    @Can("hospital.expenses.request")
    @RequiresFeature(Feature.HOSPITAL_EXPENSES)
    DocRef resubmitExpense(@PathVariable long id, @Valid @RequestBody ExpenseRequestService.Form f) {
        return expenses.submit(id, f);
    }

    @PostMapping("/expenses/{id}/cancel")
    @Can("hospital.expenses.request")
    Id cancelExpense(@PathVariable long id, @Valid @RequestBody Reason r) {
        expenses.cancel(id, r.reason());
        return new Id(id);
    }

    @PostMapping("/expenses/{id}/pay")
    @Can("hospital.expenses.pay")
    DocRef payExpense(@PathVariable long id, @RequestHeader(value = "Idempotency-Key", required = false) String key, @Valid @RequestBody ExpenseRequestService.PayForm f) {
        return idempotency.run("EXPENSE_PAY", key, Map.of("id", id, "form", f), DocRef.class, () -> expenses.pay(id, f));
    }

    // ------------------------------------------------------------------ reports

    @GetMapping("/reports")
    @TenantUser
    List<Map<String, Object>> reports() {
        return reports.available();
    }

    @GetMapping("/reports/{key}")
    @TenantUser
    @RequiresFeature(Feature.HOSPITAL_REPORTS)
    ReportService.Report report(@PathVariable String key, ReportService.Filter f) {
        return reports.run(key, f);
    }

    /** Exports stay available on every plan and after a subscription ends: they are the hospital's own records. */
    @GetMapping("/reports/{key}/export")
    @TenantUser
    ResponseEntity<byte[]> export(@PathVariable String key, @RequestParam String format, ReportService.Filter f) {
        ReportService.File x = reports.export(key, f, format);
        return HospitalController.file(x.bytes(), x.name(), x.contentType());
    }
}
