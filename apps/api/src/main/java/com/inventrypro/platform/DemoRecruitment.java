package com.inventrypro.platform;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.common.Clock;
import com.inventrypro.hospital.recruitment.RecruitmentService;
import com.inventrypro.hospital.recruitment.RecruitmentService.JobForm;
import com.inventrypro.hospital.recruitment.RecruitmentService.StageForm;
import com.inventrypro.hospital.recruitment.RecruitmentService.Want;
import com.inventrypro.security.AuthPrincipal;
import com.inventrypro.tenancy.TenantContext;
import com.inventrypro.tenancy.TenantDb;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Jobs and applicants in the demo hospital. The people are invented; their CVs are read and compared by the same code as real ones. */
@Service
@RequiredArgsConstructor
class DemoRecruitment {
    private final TenantDb db;
    private final ActingFor acting;
    private final TransactionTemplate tx;
    private final RecruitmentService recruitment;

    boolean exists() {
        return db.count("SELECT COUNT(*) FROM job_openings WHERE tenant_id = :tenantId", map()) > 0;
    }

    void fill(long tenant) {
        TenantContext.runAs(tenant, () -> tx.executeWithoutResult(s -> {
            AuthPrincipal owner = acting.principal(tenant, db.require("Owner", "SELECT id FROM users WHERE tenant_id = :tenantId AND is_owner ORDER BY id LIMIT 1", map()).lng("id"));
            long branch = db.require("Main store", "SELECT branch_id FROM warehouses WHERE tenant_id = :tenantId AND is_default ORDER BY id LIMIT 1", map()).lng("branchId");
            acting.user(owner, () -> {
                jobs(branch);
                return null;
            });
        }));
    }

    private void jobs(long branch) {
        LocalDate today = LocalDate.now(ZoneId.of("Africa/Lagos"));
        long[] id = new long[2];
        Clock.earlier(Clock.now().minus(Duration.ofDays(6)), () -> {
            id[0] = recruitment.save(null, new JobForm("Registered nurse", department("NURSING"), branch, "FULL_TIME", 2, null, "₦220,000 a month", "Care for adult patients on our medical ward, by day and by night.",
                    "Give medicines and record each dose\nCheck vital signs and act on changes\nHand over at the end of every shift", "Uniform and meals on duty\nLeave allowance", 3, List.of(new Want("Registered nurse", "LICENCE", true, "RN, NMCN, Nursing and Midwifery Council"),
                    new Want("Ward nursing", "SKILL", true, "medical ward, patient care"), new Want("BNSc", "QUALIFICATION", false, null), new Want("Basic life support", "SKILL", false, "BLS, CPR")), today.plusDays(21)));
            id[1] = recruitment.save(null, new JobForm("Pharmacist", department("PHARM"), branch, "FULL_TIME", 1, null, null, "Run the day shift in our pharmacy.", "Check prescriptions\nDispense and explain medicines\nCount stock every evening", null, 2,
                    List.of(new Want("BPharm", "QUALIFICATION", true, "PharmD"), new Want("Licensed pharmacist", "LICENCE", true, "PCN, Pharmacy Council"), new Want("Stock control", "SKILL", false, "inventory")), today.plusDays(14)));
            for (long j : id) recruitment.status(j, "OPEN");
        });
        long best = cv(4, id[0], "Yetunde Demo-Cole", "yetunde.cole", "Registered nurse with the Nursing and Midwifery Council of Nigeria. BLS certificate, 2025.", "Staff Nurse, medical ward, Demo General Hospital, Jan 2020 - Dec 2025", "BNSc, Demo University, 2014 - 2019");
        cv(3, id[0], "Musa Demo-Garba", "musa.garba", "Registered nurse (RN). I enjoy patient care and teaching families.", "Nurse, Demo Clinic, March 2024 - Dec 2025", "Diploma in Nursing, 2020 - 2023");
        cv(2, id[0], "Grace Demo-Effiong", "grace.effiong", "A kind and tidy care assistant who would like to work in a hospital.", "Care assistant, Demo Home for the Elderly, 2021 - 2025", "Secondary school certificate, 2014 - 2020");
        cv(1, id[1], "Ifeanyi Demo-Umeh", "ifeanyi.umeh", "Licensed pharmacist (PCN). Responsible for stock control in a busy community pharmacy.", "Pharmacist, Demo Pharmacy, Feb 2022 - Dec 2025", "BPharm, Demo University, 2016 - 2021");
        recruitment.move(best, new StageForm("SHORTLISTED", "Strong ward experience", null, null, false, null));
        recruitment.move(best, new StageForm("INTERVIEW", null, today.plusDays(3).atTime(10, 0).atZone(ZoneId.of("Africa/Lagos")).toInstant(), "Administration office", false, null));
    }

    private Long department(String code) {
        return db.list("SELECT id FROM departments WHERE tenant_id = :tenantId AND code = :c", map("c", code)).stream().findFirst().map(r -> r.lng("id")).orElse(null);
    }

    private long cv(int daysAgo, long job, String name, String mail, String about, String work, String school) {
        byte[] file;
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (String l : List.of(name.toUpperCase(java.util.Locale.ROOT), mail + "@demo-applicant.example", "Invented for the demo hospital", about, "WORK EXPERIENCE", work, "EDUCATION", school)) d.createParagraph().createRun().setText(l);
            d.write(out);
            file = out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        long[] id = new long[1];
        Clock.earlier(Clock.now().minus(Duration.ofDays(daysAgo)), () -> id[0] = recruitment.upload(job, mail + ".docx", file).lng("id"));
        return id[0];
    }
}
