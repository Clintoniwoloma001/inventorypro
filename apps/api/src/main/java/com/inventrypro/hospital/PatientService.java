package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.DocType;
import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.tenancy.Numbers;
import com.inventrypro.tenancy.TenantDb;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PastOrPresent;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The patient register: the hospital's own patient ID and name, which every drug given is linked to. */
@Service
@RequiredArgsConstructor
public class PatientService {
    private final TenantDb db;
    private final Numbers numbers;
    private final AuditService audit;

    /** {@code confirmNew} is set after the person has seen that somebody very similar is already registered. */
    public record PatientForm(@Size(max = 40) @Pattern(regexp = "[A-Za-z0-9 ./_-]*", message = "Use letters, digits and - / . _ only") String patientNo,
                              @NotBlank @Size(max = 160) String fullName, @Pattern(regexp = "FEMALE|MALE|OTHER") String sex, @PastOrPresent LocalDate dateOfBirth,
                              @Size(max = 40) String phone, @Size(max = 255) String addressLine, @Size(max = 160) String nextOfKin, @Size(max = 40) String nextOfKinPhone,
                              @Size(max = 500) String allergies, @Pattern(regexp = "ACTIVE|INACTIVE") String status, boolean confirmNew) {}

    @Transactional(readOnly = true)
    public PageResult list(String q, int page, int size) {
        String like = q == null || q.isBlank() ? null : "%" + q.trim() + "%";
        return db.page("""
                p.id, p.patient_no, p.full_name, p.sex, p.date_of_birth, p.phone, p.allergies, p.status,
                (SELECT MAX(d.dispensed_on) FROM dispensings d WHERE d.tenant_id = p.tenant_id AND d.patient_id = p.id AND d.kind = 'PATIENT') AS last_dispensed_on""", """
                \nFROM patients p WHERE p.tenant_id = :tenantId
                 AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR p.phone ILIKE :like)""", "p.full_name, p.id", map("like", like), page, size);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        return db.require("Patient", """
                SELECT id, patient_no, full_name, sex, date_of_birth, phone, address_line, next_of_kin, next_of_kin_phone, allergies, status, created_at
                  FROM patients WHERE tenant_id = :tenantId AND id = :id""", map("id", id));
    }

    @Transactional
    public Row save(Long id, PatientForm f) {
        String name = f.fullName().trim().replaceAll("\\s+", " ");
        if (id == null && !f.confirmNew()) {
            // A second record for the same person would let the same drug be collected twice without any warning.
            List<Row> alike = db.list("""
                    SELECT id, patient_no, full_name, phone, date_of_birth FROM patients WHERE tenant_id = :tenantId AND (
                           (lower(full_name) = lower(:n) AND (CAST(:dob AS date) IS NULL OR date_of_birth IS NULL OR date_of_birth = :dob))
                        OR (CAST(:ph AS text) IS NOT NULL AND regexp_replace(phone, '[^0-9]', '', 'g') = :ph)) LIMIT 5""",
                    map("n", name, "dob", f.dateOfBirth(), "ph", digits(f.phone())));
            if (!alike.isEmpty()) {
                throw new ApiException(org.springframework.http.HttpStatus.CONFLICT, "POSSIBLE_DUPLICATE", "Somebody with the same name or phone number is already registered. Use that record if it is the same person.",
                        Map.of("matches", alike));
            }
        }
        Map<String, Object> c = map("full_name", name, "sex", f.sex(), "date_of_birth", f.dateOfBirth(), "phone", f.phone(), "address_line", f.addressLine(), "next_of_kin", f.nextOfKin(),
                "next_of_kin_phone", f.nextOfKinPhone(), "allergies", f.allergies(), "status", f.status() == null ? "ACTIVE" : f.status());
        String no = f.patientNo() == null || f.patientNo().isBlank() ? null : f.patientNo().trim();
        Row before = id == null ? null : get(id);
        try {
            if (id == null) {
                c.put("patient_no", no == null ? numbers.next(DocType.PATIENT) : no);
                id = db.insertDoc("patients", c);
            } else {
                c.put("patient_no", no == null ? before.str("patientNo") : no);
                StringBuilder set = new StringBuilder();
                c.keySet().forEach(k -> set.append(k).append(" = :").append(k).append(", "));
                c.put("id", id);
                c.put("now", Clock.now());
                db.update("UPDATE patients SET " + set + "updated_at = :now WHERE tenant_id = :tenantId AND id = :id", c);
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("PATIENT_ID_IN_USE", "Another patient already has the ID " + no + ".");
        }
        audit.record(before == null ? "PATIENT_REGISTERED" : "PATIENT_UPDATED", "PATIENT", id, (before == null ? "Registered patient " : "Updated patient ") + name + " (" + c.get("patient_no") + ")"
                + (f.confirmNew() && before == null ? ", confirmed as a different person from a similar record" : ""), null, before == null ? null : map("before", before));
        return get(id);
    }

    /** The digits of a phone number long enough to tell people apart, or null. */
    private static String digits(String phone) {
        String d = phone == null ? "" : phone.replaceAll("[^0-9]", "");
        return d.length() < 7 ? null : d;
    }
}
