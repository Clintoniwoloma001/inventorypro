package com.inventrypro.sales;

import com.inventrypro.common.PageResult;
import com.inventrypro.common.Row;
import com.inventrypro.org.OrgSettings;
import com.inventrypro.security.Can;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/** Tills (open, blind count, close), plus the till-side events the owner watches: removals before payment and reprints. */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class TillController {
    private final TillService tills;
    private final OrgSettings settings;

    public record OpenTill(@NotNull Long branchId, @DecimalMin("0") BigDecimal openingFloat) {}
    public record CloseTill(@NotNull @DecimalMin("0") BigDecimal countedCash, @Size(max = 500) String notes) {}
    public record Voided(@NotNull Long warehouseId, boolean cleared, @NotEmpty @Size(max = 200) @Valid List<TillService.VoidLine> lines) {}
    public record Printed(@NotNull @Pattern(regexp = "RECEIPT|INVOICE") String kind) {}

    @GetMapping("/tills/current")
    @Can("sales.create")
    Row current(@RequestParam(required = false) Long branchId) {
        return tills.current(branchId == null ? settings.defaultBranchId() : branchId);
    }

    @PostMapping("/tills")
    @Can("sales.create")
    Map<String, Long> open(@Valid @RequestBody OpenTill f) {
        return Map.of("id", tills.open(f.branchId(), f.openingFloat()));
    }

    @PostMapping("/tills/{id}/close")
    @Can({"sales.create", "sales.view_all"})
    Row close(@PathVariable long id, @Valid @RequestBody CloseTill f) {
        return tills.close(id, f.countedCash(), f.notes());
    }

    @GetMapping("/tills")
    @Can({"sales.create", "sales.view_all", "reports.sales"})
    PageResult list(@RequestParam(required = false) LocalDate from, @RequestParam(required = false) LocalDate to,
                    @RequestParam(required = false) Long branchId, @RequestParam(required = false) Long userId,
                    @RequestParam(required = false) String status, @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        LocalDate end = to == null ? settings.today() : to;
        return tills.list(from == null ? end.minusDays(30) : from, end, branchId, userId, status, page, size);
    }

    @PostMapping("/sales/voids")
    @Can("sales.create")
    void voided(@Valid @RequestBody Voided f) {
        tills.voided(f.warehouseId(), f.cleared(), f.lines());
    }

    @PostMapping("/sales/{id}/printed")
    @Can({"sales.view_all", "sales.view_own", "sales.create"})
    void printed(@PathVariable long id, @Valid @RequestBody Printed f) {
        tills.printed(id, f.kind());
    }
}
