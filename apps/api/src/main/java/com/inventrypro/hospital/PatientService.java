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
import com.inventrypro.hospital.clinical.Clinic;
import jakarta.validation.constraints.Email;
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
    private final Staff staff;
    private final Clinic clinic;

    /** {@code confirmNew} is set after the person has seen that somebody very similar is already registered. */
    public record PatientForm(@Size(max = 40) @Pattern(regexp = "[A-Za-z0-9 ./_-]*", message = "Use letters, digits and - / . _ only") String patientNo,
                              @NotBlank @Size(max = 160) String fullName, @Pattern(regexp = "FEMALE|MALE|OTHER") String sex, @PastOrPresent LocalDate dateOfBirth,
                              @Size(max = 40) String phone, @Size(max = 255) String addressLine, @Size(max = 160) String nextOfKin, @Size(max = 40) String nextOfKinPhone,
                              @Size(max = 500) String allergies, @Pattern(regexp = "ACTIVE|INACTIVE|DECEASED") String status, boolean confirmNew,
                              @Email @Size(max = 190) String email, @Size(max = 80) String state, @Size(max = 80) String country, @Size(max = 160) String emergencyName, @Size(max = 40) String emergencyPhone, @Size(max = 60) String emergencyRelationship,
                              @Size(max = 60) String nextOfKinRelationship, @Pattern(regexp = "(A|B|AB|O)[+-]") String bloodGroup, @Size(max = 160) String insuranceProvider, @Size(max = 80) String insuranceNo, @Pattern(regexp = "PHONE|SMS|WHATSAPP|EMAIL") String preferredContact) {
        public PatientForm(String patientNo, String fullName, String sex, LocalDate dateOfBirth, String phone, String addressLine, String nextOfKin, String nextOfKinPhone, String allergies, String status, boolean confirmNew) {
            this(patientNo, fullName, sex, dateOfBirth, phone, addressLine, nextOfKin, nextOfKinPhone, allergies, status, confirmNew, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    /** Where the patient is now, and how they came: the filters of the directory. */
    public record Find(String q, String category, Long departmentId, LocalDate from, LocalDate to, String status, String appointment, Boolean mine) {}

    @Transactional(readOnly = true)
    public PageResult list(Find f, int page, int size) {
        String like = f.q() == null || f.q().isBlank() ? null : "%" + f.q().trim() + "%";
        return db.page("""
                p.id, p.patient_no, p.full_name, p.sex, p.date_of_birth, p.phone, p.allergies, p.status, p.registered_on, p.merged_into_id,
                (SELECT MAX(d.dispensed_on) FROM dispensings d WHERE d.tenant_id = p.tenant_id AND d.patient_id = p.id AND d.kind = 'PATIENT') AS last_dispensed_on,
                (SELECT MAX(e.arrived_at) FROM encounters e WHERE e.tenant_id = p.tenant_id AND e.patient_id = p.id AND e.status <> 'CANCELLED') AS last_visit_at,
                (SELECT MIN(a.starts_at) FROM appointments a WHERE a.tenant_id = p.tenant_id AND a.patient_id = p.id AND a.status IN ('PENDING','CONFIRMED') AND a.appointment_date >= :today) AS next_appointment_at,
                (SELECT STRING_AGG(e.full_name, ', ' ORDER BY e.full_name) FROM patient_assignments x JOIN employees e ON e.tenant_id = x.tenant_id AND e.id = x.employee_id WHERE x.tenant_id = p.tenant_id AND x.patient_id = p.id AND x.ended_at IS NULL) AS given_to,""" + Clinic.NOW_COLUMNS,
                "FROM patients p" + Clinic.NOW + """
                 \nWHERE p.tenant_id = :tenantId AND (CAST(:like AS text) IS NULL OR p.full_name ILIKE :like OR p.patient_no ILIKE :like OR p.phone ILIKE :like
                        OR EXISTS (SELECT 1 FROM patient_identifiers i WHERE i.tenant_id = p.tenant_id AND i.patient_id = p.id AND lower(i.value) = lower(:exact)))
                   AND (CAST(:status AS text) IS NULL OR p.status = :status) AND (CAST(:from AS date) IS NULL OR p.registered_on >= :from) AND (CAST(:to AS date) IS NULL OR p.registered_on <= :to)
                   AND (CAST(:dep AS bigint) IS NULL OR enc.department_id = :dep OR wd.department_id = :dep)
                   AND (CAST(:appt AS text) IS NULL OR EXISTS (SELECT 1 FROM appointments a WHERE a.tenant_id = p.tenant_id AND a.patient_id = p.id AND a.status = :appt))
                   AND (CAST(:cat AS text) IS NULL OR (:cat = 'REFERRED' AND COALESCE(adm.referred_from, enc.referred_from) IS NOT NULL) OR (:cat = 'HERE' AND (adm.id IS NOT NULL OR enc.id IS NOT NULL)) OR """ + Clinic.CATEGORY + " = :cat)" + scope(f),
                "p.full_name, p.id", clinic.reader(map("digits", digits(f.q()), "like", like, "exact", f.q() == null ? "" : f.q().trim(), "status", blank(f.status()), "from", f.from(), "to", f.to(), "dep", f.departmentId(), "appt", blank(f.appointment()), "cat", blank(f.category()), "today", staff.today())), page, size);
    }

    /**
     * Doctors and nurses see their own patients. Somebody else's is found only by the whole number or phone, as when the patient is
     * standing there, and its chart still opens only for an assigned or emergency reason.
     */
    private String scope(Find f) {
        String own = "";
        if (Boolean.TRUE.equals(f.mine())) own = " AND " + Clinic.BASIS + " IN ('ASSIGNED','THEIR_PATIENT','APPOINTMENT','REGISTERED','WARD','THEATRE')";
        else if (clinic.limited()) own = " AND (" + Clinic.BASIS + " IS NOT NULL OR lower(p.patient_no) = lower(:exact) OR (CAST(:digits AS text) IS NOT NULL AND regexp_replace(p.phone, '[^0-9]', '', 'g') = :digits))";
        return own;
    }

    private void open(long id) {
        if (clinic.limited() && clinic.basis(id) == null) clinic.chart(id);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    @Transactional
    public Row view(long id) {
        open(id);
        return get(id);
    }

    @Transactional(readOnly = true)
    public Row get(long id) {
        return db.require("Patient", """
                SELECT id, patient_no, full_name, sex, date_of_birth, phone, email, address_line, state, country, next_of_kin, next_of_kin_phone, next_of_kin_relationship, emergency_name, emergency_phone, emergency_relationship,
                       blood_group, insurance_provider, insurance_no, preferred_contact, allergies, status, merged_into_id, registered_on, created_at
                  FROM patients WHERE tenant_id = :tenantId AND id = :id""", map("id", id));
    }

    @Transactional
    public Row save(Long id, PatientForm f) {
        if (id != null) open(id);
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
        c.putAll(map("email", blank(f.email()), "state", blank(f.state()), "country", blank(f.country()), "emergency_name", blank(f.emergencyName()), "emergency_phone", blank(f.emergencyPhone()), "emergency_relationship", blank(f.emergencyRelationship()), "next_of_kin_relationship", blank(f.nextOfKinRelationship()),
                "blood_group", blank(f.bloodGroup()), "insurance_provider", blank(f.insuranceProvider()), "insurance_no", blank(f.insuranceNo()), "preferred_contact", blank(f.preferredContact())));
        String no = f.patientNo() == null || f.patientNo().isBlank() ? null : f.patientNo().trim();
        Row before = id == null ? null : get(id);
        if (before != null && "DUPLICATE".equals(before.str("status"))) throw ApiException.rule("DUPLICATE_RECORD", "This record was marked as a duplicate. Change the patient's main record.");
        try {
            if (id == null) {
                c.put("registered_on", staff.today());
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
