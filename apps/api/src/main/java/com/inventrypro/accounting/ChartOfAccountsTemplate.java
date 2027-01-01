package com.inventrypro.accounting;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.inventrypro.accounting.SystemAccount.*;

/** Default chart of accounts for a trading business. */
@Component
@RequiredArgsConstructor
public class ChartOfAccountsTemplate {
    private final AccountRepository accounts;

    private record Def(String code, String name, String type, String normal, String parent, SystemAccount key, String cashFlow, boolean postable) {}

    private static Def head(String code, String name, String type, String parent) {
        return new Def(code, name, type, debitNormal(type) ? "DEBIT" : "CREDIT", parent, null, "OPERATING", false);
    }

    private static Def acc(String code, String name, String type, String parent, SystemAccount key) {
        return new Def(code, name, type, debitNormal(type) ? "DEBIT" : "CREDIT", parent, key, "OPERATING", true);
    }

    private static Def full(String code, String name, String type, String normal, String parent, SystemAccount key, String cashFlow) {
        return new Def(code, name, type, normal, parent, key, cashFlow, true);
    }

    static boolean debitNormal(String type) {
        return List.of("ASSET", "COGS", "EXPENSE").contains(type);
    }

    private static final List<Def> TEMPLATE = List.of(
            head("1000", "Assets", "ASSET", null),
            new Def("1100", "Cash and Bank", "ASSET", "DEBIT", "1000", null, "CASH", false),
            acc("1200", "Accounts Receivable", "ASSET", "1000", ACCOUNTS_RECEIVABLE),
            acc("1300", "Inventory", "ASSET", "1000", INVENTORY),
            acc("1310", "Inventory in Transit", "ASSET", "1000", INVENTORY_IN_TRANSIT),
            acc("1400", "Input VAT Recoverable", "ASSET", "1000", INPUT_VAT),
            acc("1410", "Withholding Tax Receivable", "ASSET", "1000", WHT_RECEIVABLE),
            acc("1500", "Prepayments", "ASSET", "1000", null),
            full("1600", "Property and Equipment", "ASSET", "DEBIT", "1000", null, "INVESTING"),
            full("1690", "Accumulated Depreciation", "ASSET", "CREDIT", "1000", null, "OPERATING"),
            acc("1900", "Inter-branch Control", "ASSET", "1000", INTERBRANCH),

            head("2000", "Liabilities", "LIABILITY", null),
            acc("2100", "Accounts Payable", "LIABILITY", "2000", ACCOUNTS_PAYABLE),
            acc("2110", "Goods Received Not Invoiced", "LIABILITY", "2000", GRNI),
            acc("2200", "Output VAT", "LIABILITY", "2000", OUTPUT_VAT),
            acc("2210", "VAT Payable to Tax Authority", "LIABILITY", "2000", VAT_PAYABLE),
            acc("2220", "Withholding Tax Payable", "LIABILITY", "2000", WHT_PAYABLE),
            acc("2300", "Accrued Expenses", "LIABILITY", "2000", null),
            acc("2400", "PAYE and Payroll Deductions", "LIABILITY", "2000", null),
            full("2500", "Loans Payable", "LIABILITY", "CREDIT", "2000", null, "FINANCING"),

            head("3000", "Equity", "EQUITY", null),
            full("3100", "Owner's Capital", "EQUITY", "CREDIT", "3000", OWNER_CAPITAL, "FINANCING"),
            full("3200", "Owner's Drawings", "EQUITY", "DEBIT", "3000", OWNER_DRAWINGS, "FINANCING"),
            full("3300", "Retained Earnings", "EQUITY", "CREDIT", "3000", RETAINED_EARNINGS, "FINANCING"),
            full("3900", "Opening Balance Equity", "EQUITY", "CREDIT", "3000", OPENING_EQUITY, "FINANCING"),

            head("4000", "Revenue", "REVENUE", null),
            acc("4100", "Sales Revenue", "REVENUE", "4000", SALES_REVENUE),
            full("4200", "Sales Returns and Allowances", "REVENUE", "DEBIT", "4000", SALES_RETURNS, "OPERATING"),
            full("4300", "Sales Discounts", "REVENUE", "DEBIT", "4000", SALES_DISCOUNTS, "OPERATING"),
            acc("4900", "Other Income", "REVENUE", "4000", null),

            head("5000", "Cost of Sales", "COGS", null),
            acc("5100", "Cost of Goods Sold", "COGS", "5000", COGS),
            acc("5200", "Purchase Price Variance", "COGS", "5000", PURCHASE_VARIANCE),
            acc("5300", "Stock Losses and Damage", "COGS", "5000", STOCK_LOSS),
            full("5310", "Stock Count Gains", "COGS", "CREDIT", "5000", STOCK_GAIN, "OPERATING"),

            head("6000", "Operating Expenses", "EXPENSE", null),
            acc("6100", "Rent", "EXPENSE", "6000", null),
            acc("6110", "Salaries and Wages", "EXPENSE", "6000", null),
            acc("6120", "Transport and Delivery", "EXPENSE", "6000", null),
            acc("6130", "Electricity and Fuel", "EXPENSE", "6000", null),
            acc("6140", "Internet and Telephone", "EXPENSE", "6000", null),
            acc("6150", "Repairs and Maintenance", "EXPENSE", "6000", null),
            acc("6160", "Marketing", "EXPENSE", "6000", null),
            acc("6170", "Bank Charges", "EXPENSE", "6000", BANK_CHARGES),
            acc("6180", "Professional Fees", "EXPENSE", "6000", null),
            acc("6190", "Office Supplies", "EXPENSE", "6000", null),
            acc("6200", "Insurance", "EXPENSE", "6000", null),
            acc("6210", "Taxes and Levies", "EXPENSE", "6000", TAX_EXPENSE),
            acc("6220", "Depreciation", "EXPENSE", "6000", null),
            acc("6230", "Stock Used Internally", "EXPENSE", "6000", INTERNAL_USE),
            acc("6240", "Bad Debts", "EXPENSE", "6000", null),
            acc("6290", "Miscellaneous Expenses", "EXPENSE", "6000", null));

    /** What a hospital's payroll, staff loans and asset register post to. Business OS keeps the chart it always had. */
    private static final Map<String, SystemAccount> HOSPITAL_KEYS = Map.of("1600", FIXED_ASSETS, "1690", ACCUMULATED_DEPRECIATION, "2400", PAYROLL_DEDUCTIONS, "6110", SALARIES, "6220", DEPRECIATION);
    private static final List<Def> HOSPITAL = List.of(
            acc("1250", "Staff Loans", "ASSET", "1000", STAFF_LOANS),
            acc("2410", "Salaries Payable", "LIABILITY", "2000", SALARIES_PAYABLE),
            acc("2420", "Pension Payable", "LIABILITY", "2000", PENSION_PAYABLE),
            full("4910", "Gain or Loss on Disposed Assets", "REVENUE", "CREDIT", "4000", ASSET_DISPOSALS, "INVESTING"),
            acc("6115", "Employer Pension", "EXPENSE", "6000", EMPLOYER_PENSION));

    public void install(boolean hospital) {
        Map<String, Long> ids = new HashMap<>();
        List<Def> all = new java.util.ArrayList<>(TEMPLATE);
        if (hospital) all.addAll(HOSPITAL);
        for (Def d : all) {
            SystemAccount key = d.key == null && hospital ? HOSPITAL_KEYS.get(d.code) : d.key;
            Account a = new Account();
            a.setCode(d.code);
            a.setName(d.name);
            a.setType(d.type);
            a.setNormalBalance(d.normal);
            a.setParentId(d.parent == null ? null : ids.get(d.parent));
            a.setSystemKey(key == null ? null : key.name());
            a.setCashFlowCategory(d.cashFlow);
            a.setPostable(d.postable);
            ids.put(d.code, accounts.save(a).getId());
        }
    }
}
