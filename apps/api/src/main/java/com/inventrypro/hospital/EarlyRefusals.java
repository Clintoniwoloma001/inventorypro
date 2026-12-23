package com.inventrypro.hospital;

import static com.inventrypro.common.SqlRows.map;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.Row;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Keeps a note of every attempt to give a drug before its refill date, even though the attempt itself is refused. */
@Component
@RequiredArgsConstructor
class EarlyRefusals {
    private final AuditService audit;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(Row patient, List<Map<String, Object>> lines, String actor) {
        for (Map<String, Object> l : lines) {
            audit.record("EARLY_REFILL_REFUSED", "PATIENT", patient.lng("id"), actor + " tried to give " + l.get("name") + " to " + patient.str("fullName") + " (" + patient.str("patientNo") + ") before " + l.get("nextRefillDate")
                    + " without a reason", null, map("line", l));
        }
    }
}
