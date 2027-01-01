package com.inventrypro.hospital.transfer;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.ApiException;
import com.inventrypro.common.Row;
import com.inventrypro.hospital.StaffService;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

/**
 * A list of staff from a file onto the staff register. Each person is added on their own, so one bad row never holds up the
 * others, and somebody already on the register is left exactly as they are: the same list can be sent again after a dropped connection.
 */
@Service
@RequiredArgsConstructor
public class StaffImportService {
    private final StaffService staff;
    private final Validator validator;

    public record Person(String employeeNo, String fullName, String jobTitle, String department, String site, String employmentType, LocalDate hiredOn, String phone, String email,
                         String gender, LocalDate dateOfBirth, String addressLine, String licenceNo, String emergencyName, String emergencyPhone, String emergencyRelationship) {}

    /** With {@code checkOnly} nothing is saved. Rows that name no site go to {@code branchId}. */
    public record Sheet(@NotNull Long branchId, boolean addDepartments, boolean checkOnly, @NotEmpty @Size(max = 2000) List<@NotNull Person> people) {}

    private record Known(Long id, String no, String name, String email, String phone, LocalDate born, boolean listed) {}

    private static final Map<String, String> LABELS = Map.ofEntries(Map.entry("fullName", "Name"), Map.entry("employeeNo", "Staff number"), Map.entry("jobTitle", "Job title"), Map.entry("phone", "Phone"), Map.entry("email", "Email"),
            Map.entry("dateOfBirth", "Date of birth"), Map.entry("addressLine", "Address"), Map.entry("licenceNo", "Professional licence"), Map.entry("emergencyName", "Emergency contact"), Map.entry("emergencyPhone", "Emergency contact's phone"), Map.entry("emergencyRelationship", "Relationship"));

    public Map<String, Object> bring(Sheet s) {
        if (!s.checkOnly() && s.people().size() > 50) throw ApiException.badRequest("TOO_MANY", "Send at most 50 people at a time.");
        List<Known> here = new ArrayList<>(staff.register().stream().map(r -> new Known(r.lng("id"), r.str("employeeNo"), r.str("fullName"), r.str("email"), r.str("phone"), r.date("dateOfBirth"), false)).toList());
        Map<String, Long> departments = new HashMap<>(), sites = new HashMap<>();
        Set<String> codes = new HashSet<>(), missing = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        for (Row d : staff.departments()) {
            departments.put(key(d.str("code")), d.lng("id"));
            codes.add(d.str("code"));
        }
        for (Row d : staff.departments()) departments.put(key(d.str("name")), d.lng("id"));
        for (Row b : staff.sites()) sites.put(key(b.str("name")), b.lng("id"));

        List<Map<String, Object>> out = new ArrayList<>();
        for (Person p : s.people()) {
            try {
                out.add(one(p, s, here, departments, codes, sites, missing));
            } catch (ApiException e) {
                out.add(map("state", "PROBLEM", "why", e.getMessage()));
            }
        }
        return map("people", out, "missingDepartments", missing);
    }

    private Map<String, Object> one(Person p, Sheet s, List<Known> here, Map<String, Long> departments, Set<String> codes, Map<String, Long> sites, Set<String> missing) {
        Long site = blank(p.site()) ? s.branchId() : sites.get(key(p.site()));
        if (site == null) return map("state", "PROBLEM", "why", "There is no site called " + p.site().trim() + ".");
        Long department = blank(p.department()) ? null : departments.get(key(p.department()));
        var form = new StaffService.EmployeeForm(text(p.fullName()), text(p.employeeNo()), text(p.jobTitle()), department, null, site, null, text(p.employmentType()), p.hiredOn(), text(p.phone()), text(p.email()),
                text(p.gender()), p.dateOfBirth(), text(p.addressLine()), text(p.licenceNo()), text(p.emergencyName()), text(p.emergencyPhone()), text(p.emergencyRelationship()));
        List<String> wrong = validator.validate(form).stream().map(StaffImportService::say).sorted().toList();
        if (!wrong.isEmpty()) return map("state", "PROBLEM", "why", String.join(". ", wrong));

        for (Known k : here) {
            String clash = clash(form, k);
            if (clash != null) return map("state", "PROBLEM", "why", clash);
            if (same(form, k)) return k.listed() ? map("state", "PROBLEM", "why", "The same person is in the list twice.") : map("state", "KNOWN", "id", k.id(), "no", k.no());
        }
        boolean unknownDepartment = !blank(p.department()) && department == null;
        if (unknownDepartment) missing.add(p.department().trim());
        Long id = null;
        if (!s.checkOnly()) {
            if (unknownDepartment && s.addDepartments()) {
                String name = p.department().trim();
                if (name.length() > 120) return map("state", "PROBLEM", "why", "The department's name is too long");
                String code = code(name, codes);
                department = staff.saveDepartment(null, new StaffService.DepartmentForm(code, name, null, "ACTIVE"));
                departments.put(key(name), department);
                codes.add(code);
            }
            id = staff.create(new StaffService.EmployeeForm(form.fullName(), form.employeeNo(), form.jobTitle(), department, null, site, null, form.employmentType(), form.hiredOn(), form.phone(), form.email(), form.gender(), form.dateOfBirth(),
                    form.addressLine(), form.licenceNo(), form.emergencyName(), form.emergencyPhone(), form.emergencyRelationship()), null);
        }
        here.add(new Known(id, form.employeeNo(), form.fullName(), form.email(), form.phone(), form.dateOfBirth(), true));
        return map("state", s.checkOnly() ? "NEW" : "ADDED", "id", id);
    }

    /** One number or one address for two people with nothing in common in their names. */
    private static String clash(StaffService.EmployeeForm f, Known k) {
        if (names(f.fullName()).stream().anyMatch(names(k.name())::contains)) return null;
        if (f.employeeNo() != null && f.employeeNo().equalsIgnoreCase(k.no())) return "Staff number " + k.no() + " already belongs to " + k.name() + ".";
        if (f.email() != null && f.email().equalsIgnoreCase(k.email())) return k.name() + " already uses " + k.email() + ". Each person needs their own address.";
        return null;
    }

    /** The same number or address; or the same names, in any order, with nothing that says they are two people. */
    private static boolean same(StaffService.EmployeeForm f, Known k) {
        if (f.employeeNo() != null && f.employeeNo().equalsIgnoreCase(k.no()) || f.email() != null && f.email().equalsIgnoreCase(k.email())) return true;
        return names(f.fullName()).equals(names(k.name())) && f.employeeNo() == null && !differ(digits(f.phone()), digits(k.phone())) && !differ(f.dateOfBirth(), k.born()) && !differ(f.email(), k.email());
    }

    private static boolean differ(Object a, Object b) {
        return a != null && b != null && !a.equals(b);
    }

    private static Set<String> names(String name) {
        return new HashSet<>(Arrays.asList(name.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} -]", " ").replaceAll("\\b(dr|mr|mrs|miss|ms|prof|nurse|pharm)\\b", " ").trim().split("[\\s-]+")));
    }

    /** The last ten digits, so that 0803 and +234 803 are one number. */
    private static String digits(String phone) {
        String d = phone == null ? "" : phone.replaceAll("\\D", "");
        return d.isEmpty() ? null : d.substring(Math.max(0, d.length() - 10));
    }

    private static String code(String name, Set<String> taken) {
        String base = name.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", "");
        base = base.length() < 2 ? "DEP" : base.substring(0, Math.min(base.length(), 12));
        String code = base;
        for (int i = 2; taken.contains(code); i++) code = base + i;
        return code;
    }

    private static String say(ConstraintViolation<?> v) {
        String field = v.getPropertyPath().toString(), label = LABELS.getOrDefault(field, field);
        Object max = v.getConstraintDescriptor().getAttributes().get("max");
        if (v.getInvalidValue() == null) return label + " is missing";
        return label + switch (v.getConstraintDescriptor().getAnnotation().annotationType().getSimpleName()) {
            case "Size" -> " is longer than " + max + " characters";
            case "Email" -> " is not a valid address";
            case "Past" -> " is not in the past";
            default -> " could not be read";
        };
    }

    private static String key(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]", "");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String text(String s) {
        return blank(s) ? null : s.trim();
    }
}
