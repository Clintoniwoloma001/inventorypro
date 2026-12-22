package com.inventrypro.accounting;

import com.inventrypro.audit.AuditService;
import com.inventrypro.common.ApiException;
import com.inventrypro.common.Clock;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Principals;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static com.inventrypro.common.SqlRows.map;

/** Monthly accounting periods, created on demand. A closed period accepts no postings of any kind. */
@Service
@RequiredArgsConstructor
public class PeriodService {
    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM yyyy");
    private final TenantDb db;
    private final OrgSettings settings;
    private final AuditService audit;

    /** The financial year is named after the calendar year in which it ends. */
    public static int fiscalYear(LocalDate date, int startMonth) {
        return startMonth == 1 || date.getMonthValue() < startMonth ? date.getYear() : date.getYear() + 1;
    }

    /** Takes a shared lock so that a period cannot be closed while a posting into it is in flight. */
    public Row requireOpen(LocalDate date) {
        LocalDate start = date.withDayOfMonth(1);
        LocalDate end = start.plusMonths(1).minusDays(1);
        if (db.count("SELECT COUNT(*) FROM accounting_periods WHERE tenant_id = :tenantId AND period_start = :s", map("s", start)) == 0) {
            if (db.count("SELECT COUNT(*) FROM accounting_periods WHERE tenant_id = :tenantId AND period_start > :s AND status <> 'OPEN'", map("s", start)) > 0) {
                throw closed(start);
            }
            db.update("""
                    INSERT INTO accounting_periods (tenant_id, period_start, period_end, fiscal_year, status, created_at, updated_at)
                    VALUES (:tenantId, :s, :e, :fy, 'OPEN', :now, :now) ON CONFLICT DO NOTHING""",
                    map("s", start, "e", end, "fy", fiscalYear(date, settings.current().getFiscalYearStartMonth()), "now", Clock.now()));
        }
        Row p = db.require("Accounting period", "SELECT * FROM accounting_periods WHERE tenant_id = :tenantId AND period_start = :s FOR SHARE", map("s", start));
        if (!"OPEN".equals(p.str("status"))) throw closed(start);
        return p;
    }

    private static ApiException closed(LocalDate month) {
        return ApiException.rule("PERIOD_CLOSED", "The books for " + MONTH.format(month) + " are closed. Use a date in an open period.");
    }

    @Transactional(readOnly = true)
    public List<Row> list() {
        return db.list("""
                SELECT p.id, p.period_start, p.period_end, p.fiscal_year, p.status, p.closed_at, u.full_name AS closed_by_name,
                       (SELECT COUNT(*) FROM journal_entries j WHERE j.tenant_id = p.tenant_id AND j.period_id = p.id) AS journals
                  FROM accounting_periods p LEFT JOIN users u ON u.tenant_id = p.tenant_id AND u.id = p.closed_by
                 WHERE p.tenant_id = :tenantId ORDER BY p.period_start DESC""");
    }

    @Transactional
    public void close(long id) {
        Row p = lock(id);
        if (!"OPEN".equals(p.str("status"))) throw ApiException.conflict("PERIOD_CLOSED", "That period is already closed.");
        if (!p.date("periodEnd").isBefore(settings.today())) throw ApiException.rule("PERIOD_RUNNING", "A period can be closed only after its last day.");
        if (db.count("SELECT COUNT(*) FROM accounting_periods WHERE tenant_id = :tenantId AND period_start < :s AND status = 'OPEN'", map("s", p.date("periodStart"))) > 0) {
            throw ApiException.rule("EARLIER_PERIOD_OPEN", "Close earlier periods first.");
        }
        db.update("UPDATE accounting_periods SET status = 'CLOSED', closed_by = :u, closed_at = :now, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("u", Principals.userIdOrNull(), "now", Clock.now(), "id", id));
        audit.record("PERIOD_CLOSED", "PERIOD", id, "Closed the books for " + MONTH.format(p.date("periodStart")));
    }

    @Transactional
    public void reopen(long id, String reason) {
        Row p = lock(id);
        if ("YEAR_CLOSED".equals(p.str("status"))) throw ApiException.rule("YEAR_CLOSED", "That financial year is closed. Post an adjustment in the current year instead.");
        if (!"CLOSED".equals(p.str("status"))) throw ApiException.conflict("PERIOD_OPEN", "That period is already open.");
        if (db.count("SELECT COUNT(*) FROM accounting_periods WHERE tenant_id = :tenantId AND period_start > :s AND status <> 'OPEN'", map("s", p.date("periodStart"))) > 0) {
            throw ApiException.rule("LATER_PERIOD_CLOSED", "Reopen later periods first.");
        }
        db.update("UPDATE accounting_periods SET status = 'OPEN', closed_by = NULL, closed_at = NULL, updated_at = :now WHERE tenant_id = :tenantId AND id = :id",
                map("now", Clock.now(), "id", id));
        audit.record("PERIOD_REOPENED", "PERIOD", id, "Reopened " + MONTH.format(p.date("periodStart")) + ": " + reason, null, Map.of("reason", reason));
    }

    private Row lock(long id) {
        return db.require("Accounting period", "SELECT * FROM accounting_periods WHERE tenant_id = :tenantId AND id = :id FOR UPDATE", map("id", id));
    }
}
