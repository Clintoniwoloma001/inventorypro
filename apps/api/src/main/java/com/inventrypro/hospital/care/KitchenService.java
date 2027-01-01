package com.inventrypro.hospital.care;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.Staff;
import com.inventrypro.hospital.clinical.Clinic;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** What each admitted patient may eat, ordered by the people caring for them, and what the kitchen served. The kitchen sees no diagnosis. */
@Service
@RequiredArgsConstructor
public class KitchenService {
    private final TenantDb db;
    private final Clinic clinic;
    private final Staff staff;
    private final AuditService audit;

    public record DietForm(@NotNull Long patientId, @NotBlank @Size(max = 120) String diet, @Size(max = 500) String instructions, boolean nilByMouth) {}

    public record DishForm(@NotBlank @Size(max = 160) String name, @NotNull @Pattern(regexp = "BREAKFAST|LUNCH|DINNER|SNACK") String meal, @Size(max = 300) String diets, @Size(max = 500) String contents, @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record MealForm(@NotEmpty @Size(max = 300) List<@NotNull Long> admissionIds, @NotNull LocalDate on, @NotNull @Pattern(regexp = "BREAKFAST|LUNCH|DINNER|SNACK") String meal, Long menuId, @Size(max = 160) String dish) {}

    public record ServedForm(@NotEmpty @Size(max = 300) List<@NotNull Long> mealIds, @NotNull @Pattern(regexp = "SERVED|REFUSED|NOT_GIVEN") String status, @Size(max = 300) String note) {}

    @Transactional(readOnly = true)
    public List<Row> tray(LocalDate on, String meal) {
        return db.list("""
                \nSELECT a.id AS admission_id, a.patient_id, p.full_name AS patient_name, p.patient_no, w.name AS ward_name, b.label AS bed_label, d.diet, d.instructions, COALESCE(d.nil_by_mouth, FALSE) AS nil_by_mouth, d.ordered_by_name, d.created_at AS ordered_at,
                       COALESCE((SELECT STRING_AGG(x.substance, ', ' ORDER BY x.substance) FROM patient_allergies x WHERE x.tenant_id = a.tenant_id AND x.patient_id = a.patient_id AND x.status = 'ACTIVE'), NULLIF(p.allergies, '')) AS allergies, m.id AS meal_id, m.dish, m.status AS meal_status, m.note, m.by_name
                  FROM admissions a JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id JOIN wards w ON w.tenant_id = a.tenant_id AND w.id = a.ward_id LEFT JOIN beds b ON b.tenant_id = a.tenant_id AND b.id = a.bed_id
                  LEFT JOIN diet_orders d ON d.tenant_id = a.tenant_id AND d.admission_id = a.id AND d.ended_at IS NULL LEFT JOIN patient_meals m ON m.tenant_id = a.tenant_id AND m.admission_id = a.id AND m.meal_on = :on AND m.meal = :meal
                 WHERE a.tenant_id = :tenantId AND a.status = 'ADMITTED'""" + com.inventrypro.common.BranchScope.clause("a.branch_id") + " ORDER BY w.name, b.label NULLS LAST, p.full_name", com.inventrypro.common.BranchScope.params(map("on", on == null ? staff.today() : on, "meal", meal)));
    }

    private Row admission(long patientId) {
        return db.require("Admission", "SELECT id, branch_id FROM admissions WHERE tenant_id = :tenantId AND patient_id = :p AND status = 'ADMITTED' FOR UPDATE", map("p", patientId));
    }

    /** Replaces the diet in force; the earlier one is kept. A meal already planned for a patient who must not eat is taken off. */
    @Transactional
    public long diet(DietForm f) {
        clinic.chart(f.patientId());
        Row a = admission(f.patientId());
        db.update("UPDATE diet_orders SET ended_at = :now, ended_by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND admission_id = :a AND ended_at IS NULL", map("now", Clock.now(), "by", staff.actor(), "a", a.lng("id")));
        long id = db.insertDoc("diet_orders", map("patient_id", f.patientId(), "admission_id", a.lng("id"), "diet", f.diet().trim(), "instructions", Clinic.text(f.instructions()), "nil_by_mouth", f.nilByMouth(), "ordered_by_name", staff.actor()));
        if (f.nilByMouth()) db.update("UPDATE patient_meals SET status = 'NOT_GIVEN', note = 'Nothing by mouth', by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND admission_id = :a AND status = 'PLANNED'", map("by", staff.actor(), "now", Clock.now(), "a", a.lng("id")));
        audit.record("DIET_ORDERED", "PATIENT", f.patientId(), staff.actor() + " ordered a diet: " + f.diet().trim() + (f.nilByMouth() ? " (nothing by mouth)" : ""));
        return id;
    }

    @Transactional
    public Map<String, Object> diets(long patientId) {
        clinic.chart(patientId);
        return map("orders", db.list("SELECT * FROM diet_orders WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY id DESC LIMIT 50", map("p", patientId)), "meals", db.list("SELECT * FROM patient_meals WHERE tenant_id = :tenantId AND patient_id = :p ORDER BY meal_on DESC, id DESC LIMIT 60", map("p", patientId)));
    }

    @Transactional(readOnly = true)
    public List<Row> menu(boolean all) {
        return db.list("SELECT * FROM kitchen_menu WHERE tenant_id = :tenantId" + (all ? "" : " AND status = 'ACTIVE'") + " ORDER BY CASE meal WHEN 'BREAKFAST' THEN 0 WHEN 'LUNCH' THEN 1 WHEN 'DINNER' THEN 2 ELSE 3 END, name");
    }

    @Transactional
    public long dish(Long id, DishForm f) {
        Map<String, Object> c = map("name", f.name().trim(), "meal", f.meal(), "diets", Clinic.text(f.diets()), "contents", Clinic.text(f.contents()), "status", f.status() == null ? "ACTIVE" : f.status());
        if (id == null) return db.insertDoc("kitchen_menu", c);
        c.put("id", id);
        c.put("now", Clock.now());
        db.updateOne("UPDATE kitchen_menu SET name = :name, meal = :meal, diets = :diets, contents = :contents, status = :status, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c, "NOT_FOUND", "That dish was not found.");
        return id;
    }

    /** One dish for one or many patients. Anyone who must not eat is refused by name. */
    @Transactional
    public int plan(MealForm f) {
        if (f.on().isBefore(staff.today())) throw ApiException.rule("DATE", "Meals are planned for today or later.");
        String dish = f.menuId() == null ? Clinic.text(f.dish()) : db.require("Dish", "SELECT name FROM kitchen_menu WHERE tenant_id = :tenantId AND id = :id", map("id", f.menuId())).str("name");
        if (dish == null) throw ApiException.rule("DISH", "Choose a dish.");
        List<Long> ids = f.admissionIds().stream().distinct().sorted().toList();
        List<Row> who = db.list("SELECT a.id, a.patient_id, p.full_name, COALESCE(d.nil_by_mouth, FALSE) AS nil_by_mouth FROM admissions a JOIN patients p ON p.tenant_id = a.tenant_id AND p.id = a.patient_id LEFT JOIN diet_orders d ON d.tenant_id = a.tenant_id AND d.admission_id = a.id AND d.ended_at IS NULL WHERE a.tenant_id = :tenantId AND a.id IN (:ids) AND a.status = 'ADMITTED' ORDER BY a.id FOR UPDATE OF a", map("ids", ids));
        if (who.size() != ids.size()) throw ApiException.rule("NOT_ADMITTED", "Somebody on this list has left the ward. Reload and try again.");
        List<String> none = who.stream().filter(w -> w.bool("nilByMouth")).map(w -> w.str("fullName")).toList();
        if (!none.isEmpty()) throw ApiException.rule("NIL_BY_MOUTH", "Nothing by mouth: " + String.join(", ", none) + ".");
        for (Row w : who) {
            int n = db.update("INSERT INTO patient_meals (tenant_id, admission_id, patient_id, meal_on, meal, menu_id, dish, status, by_name, created_by, created_at, updated_at) VALUES (:tenantId, :a, :p, :on, :meal, :menu, :dish, 'PLANNED', :by, :u, :now, :now)"
                            + " ON CONFLICT (tenant_id, admission_id, meal_on, meal) DO UPDATE SET menu_id = EXCLUDED.menu_id, dish = EXCLUDED.dish, by_name = EXCLUDED.by_name, updated_at = EXCLUDED.updated_at WHERE patient_meals.status = 'PLANNED'",
                    map("a", w.lng("id"), "p", w.lng("patientId"), "on", f.on(), "meal", f.meal(), "menu", f.menuId(), "dish", dish, "by", staff.actor(), "u", Principals.userIdOrNull(), "now", Clock.now()));
            if (n == 0) throw ApiException.conflict("ALREADY_SERVED", w.str("fullName") + "'s meal was already served.");
        }
        return who.size();
    }

    @Transactional
    public void served(ServedForm f) {
        if (!"SERVED".equals(f.status()) && Clinic.text(f.note()) == null) throw ApiException.rule("REASON_REQUIRED", "Say why it was not eaten or given.");
        for (Long id : f.mealIds().stream().distinct().sorted().toList()) {
            Row m = db.require("Meal", "SELECT m.*, EXISTS (SELECT 1 FROM diet_orders d WHERE d.tenant_id = m.tenant_id AND d.admission_id = m.admission_id AND d.ended_at IS NULL AND d.nil_by_mouth) AS nil FROM patient_meals m WHERE m.tenant_id = :tenantId AND m.id = :id FOR UPDATE", map("id", id));
            if (!"PLANNED".equals(m.str("status"))) throw ApiException.conflict("ALREADY_SERVED", "One of these meals was already recorded.");
            if ("SERVED".equals(f.status()) && m.bool("nil")) throw ApiException.rule("NIL_BY_MOUTH", "This patient must have nothing by mouth.");
            db.update("UPDATE patient_meals SET status = :s, note = :n, by_name = :by, updated_at = :now WHERE tenant_id = :tenantId AND id = :id", map("s", f.status(), "n", Clinic.text(f.note()), "by", staff.actor(), "now", Clock.now(), "id", id));
        }
    }
}
