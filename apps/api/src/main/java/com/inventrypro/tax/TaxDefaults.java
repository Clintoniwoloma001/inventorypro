package com.inventrypro.tax;

import com.inventrypro.common.Clock;
import com.inventrypro.tenancy.TenantDb;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;

import static com.inventrypro.common.SqlRows.map;

/**
 * Starting tax configuration for a new business. These are ordinary, editable rows: a change in the law is handled by
 * adding a rate with a new effective date. Another country is supported by adding a branch here or by entering codes by hand.
 */
@Component
@RequiredArgsConstructor
public class TaxDefaults {
    private static final String VERIFY = " Confirm the treatment with your tax adviser.";
    private final TenantDb db;

    public void install(String country) {
        code(country, "EXEMPT", "VAT exempt", "VAT", "EXEMPT", false, "Goods and services on which no VAT applies." + VERIFY, null, null);
        code(country, "ZERO", "Zero-rated", "VAT", "ZERO_RATED", false, "Taxable at 0%, for example qualifying exports." + VERIFY, null, null);
        if ("NG".equals(country)) {
            code(country, "VAT", "VAT (standard rate)", "VAT", "STANDARD", true, "Nigerian standard VAT rate." + VERIFY, "7.5", LocalDate.of(2020, 2, 1));
            code(country, "WHT-GOODS", "Withholding tax on goods", "WHT", "STANDARD", false, "Deducted when paying for supplies of goods." + VERIFY, "2", LocalDate.of(2025, 1, 1));
            code(country, "WHT-SERV", "Withholding tax on services", "WHT", "STANDARD", false, "Deducted when paying for professional and technical services." + VERIFY, "5", LocalDate.of(2025, 1, 1));
        }
    }

    private void code(String country, String code, String name, String kind, String treatment, boolean isDefault, String description, String rate, LocalDate from) {
        long id = db.insertDoc("tax_codes", map("code", code, "name", name, "kind", kind, "treatment", treatment, "country", country, "is_default", isDefault, "description", description));
        if (rate != null) {
            db.insert("tax_rates", map("tax_code_id", id, "rate_percent", new BigDecimal(rate), "effective_from", from, "created_at", Clock.now(), "updated_at", Clock.now()));
        }
    }
}
