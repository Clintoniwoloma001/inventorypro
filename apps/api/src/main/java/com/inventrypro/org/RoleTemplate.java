package com.inventrypro.org;

import com.inventrypro.billing.Product;
import java.util.List;

/** Roles created for every new business. Owners can edit copies; the owner role itself always holds every permission. */
public enum RoleTemplate {
    BUSINESS_OWNER("Business Owner", "Full control of the business account.", List.of("*")),
    BUSINESS_ADMINISTRATOR("Business Administrator", "Runs daily operations, users and settings.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "products.manage", "inventory.view",
            "inventory.movements", "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve",
            "inventory.import", "inventory.import_approve", "sales.create", "sales.view_own", "sales.view_all", "sales.credit",
            "sales.discount_override", "sales.price_override", "sales.negotiate", "sales.backdate", "sales.cancel", "quotations.manage", "returns.create",
            "returns.approve", "customers.view", "customers.manage", "customers.credit_manage", "customers.balances", "receipts.create",
            "suppliers.view", "suppliers.manage", "requisitions.create", "requisitions.approve", "purchases.view", "purchases.create",
            "purchases.approve", "purchases.receive", "purchases.invoice", "purchases.return", "supplier_payments.create",
            "accounting.view", "tax.view", "banking.view", "expenses.view", "expenses.create", "reports.sales", "reports.inventory",
            "reports.procurement", "reports.accounting", "org.manage", "branches.manage", "users.manage", "audit.view", "support.manage", "whatsapp.send", "whatsapp.bulk")),
    STORE_MANAGER("Store Manager", "Runs a branch: sales, stock, ordering and the activity of the staff in the branches they are given.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve", "sales.create", "sales.view_own",
            "sales.view_all", "sales.credit", "sales.discount_override", "sales.negotiate", "sales.cancel", "quotations.manage", "returns.create", "returns.approve",
            "customers.view", "customers.manage", "customers.balances", "receipts.create", "suppliers.view", "requisitions.create",
            "requisitions.approve", "purchases.view", "purchases.create", "purchases.receive", "expenses.view", "expenses.create",
            "reports.sales", "reports.inventory", "reports.procurement", "audit.view", "whatsapp.send", "whatsapp.bulk")),
    INVENTORY_MANAGER("Inventory Manager", "Looks after products, prices, stock counts, transfers and re-ordering.", List.of(
            "dashboard.view", "products.view", "products.view_cost", "products.manage", "inventory.view", "inventory.movements",
            "inventory.adjust", "inventory.transfer", "inventory.stocktake", "inventory.stocktake_approve", "inventory.import",
            "inventory.import_approve", "suppliers.view", "requisitions.create", "requisitions.approve", "purchases.view", "purchases.create",
            "purchases.receive", "reports.inventory", "reports.procurement")),
    ACCOUNTANT("Accountant", "Keeps the books, tax and bank reconciliations.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "sales.view_all", "customers.view", "customers.balances", "receipts.create", "suppliers.view", "purchases.view",
            "purchases.invoice", "supplier_payments.create", "accounting.view", "accounting.accounts", "accounting.journal",
            "accounting.reverse", "accounting.periods", "accounting.opening", "notes.create", "tax.view", "tax.manage", "banking.view",
            "banking.manage", "banking.reconcile", "expenses.view", "expenses.create", "reports.sales", "reports.inventory",
            "reports.procurement", "reports.accounting", "audit.view")),
    SALES_REPRESENTATIVE("Sales Representative", "Sells, quotes and registers customers.", List.of(
            "dashboard.view", "products.view", "inventory.view", "sales.create", "sales.view_own", "sales.negotiate", "quotations.manage",
            "returns.create", "customers.view", "customers.manage", "whatsapp.send")),
    CASHIER("Cashier", "Takes payment at the counter.", List.of(
            "dashboard.view", "products.view", "inventory.view", "sales.create", "sales.view_own", "sales.negotiate", "returns.create",
            "customers.view", "receipts.create", "whatsapp.send")),
    STOREKEEPER("Storekeeper", "Receives, moves and counts stock.", List.of(
            "products.view", "inventory.view", "inventory.movements", "inventory.transfer", "inventory.stocktake", "inventory.import",
            "purchases.view", "purchases.receive", "requisitions.create", "reports.inventory")),
    PURCHASING_OFFICER("Purchasing Officer", "Orders from suppliers.", List.of(
            "products.view", "products.view_cost", "inventory.view", "suppliers.view", "suppliers.manage", "requisitions.create",
            "purchases.view", "purchases.create", "purchases.receive", "purchases.invoice", "purchases.return", "reports.procurement",
            "reports.inventory")),
    AUDITOR("Auditor", "Read-only access to records, reports and the audit trail.", List.of(
            "dashboard.view", "dashboard.financial", "products.view", "products.view_cost", "inventory.view", "inventory.movements",
            "sales.view_all", "customers.view", "customers.balances", "suppliers.view", "purchases.view", "accounting.view", "tax.view",
            "banking.view", "expenses.view", "reports.sales", "reports.inventory", "reports.procurement", "reports.accounting", "audit.view")),

    // ------------------------------------------------------------------ Hospital OS
    HOSPITAL_OWNER("Hospital Owner", "Full control of the hospital's account.", List.of("*")),
    HOSPITAL_ADMINISTRATOR("Hospital Administrator", "Runs the hospital's daily operations, staff, access and settings.", with(Hospital.STAFF, List.of(
            "dashboard.view", "dashboard.financial", "hospital.staff.view", "hospital.staff.manage", "hospital.attendance.view", "hospital.attendance.approve",
            "hospital.attendance.manage", "hospital.shifts.manage", "hospital.leave.approve", "hospital.leave.manage", "hospital.patients.view",
            "hospital.patients.manage", "hospital.dispensing.view", "hospital.stock.issue", "hospital.stock.manage", "hospital.quotations.manage",
            "hospital.procurement.view_all", "hospital.workflows.manage", "hospital.reports.view", "products.view", "products.view_cost", "products.manage",
            "inventory.view", "inventory.movements", "suppliers.view", "suppliers.manage", "purchases.view", "purchases.create", "purchases.receive",
            "purchases.invoice", "expenses.view", "org.manage", "branches.manage", "users.manage", "audit.view", "support.manage",
            "clinical.queue", "clinical.settings", "clinical.access_review", "clinical.analytics", "appointments.view", "appointments.manage", "appointments.exceptions", "appointments.settings", "accountability.report", "accountability.review", "accountability.override", "accountability.settings", "hospital.stock.use",
            "patient_billing.view", "patient_billing.create", "patient_billing.payments", "patient_billing.adjust", "patient_billing.prices", "patients.import",
            "clinical.assign", "patients.send", "management.view", "payroll.manage", "payroll.approve", "loans.manage", "assets.view", "assets.manage", "library.manage", "tasks.manage", "blood.view", "blood.manage", "immunisation.give", "immunisation.manage", "kitchen.view", "kitchen.order", "kitchen.manage", "hmo.view", "hmo.manage", "recruitment.manage"))),
    DEPARTMENT_HEAD("Department Head", "Leads a department: its staff, roster, leave, requests and approvals.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.staff.view", "hospital.attendance.view", "hospital.attendance.approve", "hospital.shifts.manage", "hospital.leave.approve",
            "products.view", "inventory.view", "purchases.view",
            "accountability.report", "accountability.review", "accountability.override", "hospital.stock.use",
            "tasks.manage", "assets.view"))),
    HR_OFFICER("HR Officer", "Keeps staff records, rosters, attendance and leave.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.staff.view", "hospital.staff.manage", "hospital.attendance.view", "hospital.attendance.approve", "hospital.attendance.manage",
            "hospital.shifts.manage", "hospital.leave.approve", "hospital.leave.manage", "hospital.reports.view",
            "payroll.manage", "loans.manage", "library.manage", "tasks.manage", "recruitment.manage"))),
    PHARMACIST("Pharmacist", "Dispenses drugs and consumables to patients.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "hospital.patients.manage", "hospital.dispensing.view", "hospital.dispensing.create", "hospital.dispensing.early",
            "products.view", "inventory.view", "inventory.movements",
            "clinical.returns", "accountability.report", "hospital.stock.use",
            "patient_billing.view", "patient_billing.create", "patient_billing.payments"))),
    HOSPITAL_STOREKEEPER("Storekeeper", "Receives, issues, moves and counts stock.", with(Hospital.STAFF, List.of(
            "dashboard.view", "products.view", "products.view_cost", "products.manage", "inventory.view", "inventory.movements", "hospital.stock.issue", "hospital.stock.manage",
            "hospital.dispensing.view", "suppliers.view", "purchases.view", "purchases.receive",
            "accountability.report", "hospital.stock.use",
            "assets.view"))),
    PROCUREMENT_OFFICER("Procurement Officer", "Collects quotations and manages orders and suppliers.", with(Hospital.STAFF, List.of(
            "dashboard.view", "products.view", "products.view_cost", "inventory.view", "suppliers.view", "suppliers.manage", "hospital.quotations.manage",
            "hospital.procurement.view_all", "purchases.view", "purchases.create", "purchases.receive", "purchases.invoice", "purchases.return", "hospital.reports.view"))),
    ACCOUNTS_OFFICER("Accounts Officer", "Pays approved expenses and suppliers and keeps the financial records.", with(Hospital.STAFF, List.of(
            "dashboard.view", "dashboard.financial", "suppliers.view", "purchases.view", "purchases.invoice", "supplier_payments.create", "expenses.view",
            "expenses.create", "hospital.expenses.pay", "banking.view", "banking.manage", "banking.reconcile", "accounting.view", "accounting.accounts", "accounting.journal", "accounting.reverse",
            "accounting.periods", "accounting.opening", "reports.accounting", "hospital.reports.view",
            "patient_billing.view", "patient_billing.create", "patient_billing.payments", "patient_billing.adjust", "patient_billing.prices",
            "payroll.manage", "loans.manage", "assets.view", "assets.manage", "hmo.view", "hmo.manage", "patients.send"))),
    HOSPITAL_EMPLOYEE("Employee", "Clocks in and out, sees their roster and requests leave.", Hospital.STAFF),
    HOSPITAL_AUDITOR("Auditor", "Read-only access to records, dispensing, reports and the audit trail.", with(Hospital.STAFF, List.of(
            "dashboard.view", "dashboard.financial", "hospital.staff.view", "hospital.attendance.view", "hospital.patients.view", "hospital.dispensing.view",
            "hospital.procurement.view_all", "hospital.reports.view", "products.view", "products.view_cost", "inventory.view", "inventory.movements", "suppliers.view",
            "purchases.view", "expenses.view", "audit.view",
            "clinical.analytics", "patient_billing.view", "accounting.view", "reports.accounting", "banking.view",
            "management.view", "assets.view", "hmo.view"))),
    DOCTOR("Doctor", "Consults, prescribes, orders tests and discharges patients.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "hospital.patients.manage", "clinical.queue", "clinical.chart", "clinical.consult", "clinical.prescribe", "clinical.theatre", "clinical.reports", "appointments.view", "appointments.manage", "appointments.exceptions", "products.view", "hospital.stock.use",
            "blood.view", "kitchen.order", "kitchen.view", "immunisation.give", "maternity.care", "fertility.care"))),
    NURSE("Nurse", "Cares for patients on the ward: observations, medicines, notes and handover.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "clinical.queue", "clinical.chart", "clinical.nursing", "clinical.theatre", "appointments.view", "products.view", "inventory.view", "hospital.stock.use", "accountability.report",
            "blood.view", "kitchen.order", "kitchen.view", "immunisation.give", "maternity.care", "fertility.care"))),
    LAB_SCIENTIST("Laboratory Scientist", "Receives specimens and enters results.", with(Hospital.STAFF, List.of(
            "dashboard.view", "lab.work", "products.view", "inventory.view", "hospital.stock.use", "accountability.report"))),
    LAB_SUPERVISOR("Laboratory Supervisor", "Verifies and releases results and runs the laboratory.", with(Hospital.STAFF, List.of(
            "dashboard.view", "lab.work", "lab.verify", "products.view", "inventory.view", "hospital.stock.use", "accountability.report", "accountability.review",
            "blood.view", "blood.manage"))),
    IMAGING_OFFICER("Imaging and Services Officer", "Carries out and reports on imaging and other ordered services.", with(Hospital.STAFF, List.of(
            "dashboard.view", "clinical.reports", "products.view", "hospital.stock.use"))),
    FRONT_DESK("Front Desk and Records", "Registers patients, books appointments and runs the queue.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "hospital.patients.manage", "clinical.queue", "appointments.view", "appointments.manage",
            "patient_billing.view", "patient_billing.create", "patient_billing.payments",
            "clinical.assign", "patients.send", "hmo.view"))),
    HOSPITAL_CASHIER("Cashier and Billing", "Bills patients, receives payments and prints receipts.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "patient_billing.view", "patient_billing.create", "patient_billing.payments",
            "patients.send", "hmo.view"))),
    KITCHEN_STAFF("Kitchen", "Prepares and serves patients' meals.", with(Hospital.STAFF, List.of(
            "dashboard.view", "kitchen.view", "kitchen.manage", "products.view", "inventory.view", "hospital.stock.use"))),
    BLOOD_BANK_OFFICER("Blood Bank Officer", "Receives, tests, cross-matches and issues blood.", with(Hospital.STAFF, List.of(
            "dashboard.view", "blood.view", "blood.manage", "products.view", "inventory.view", "hospital.stock.use"))),
    HMO_OFFICER("HMO Officer", "Keeps HMO tariffs and cover, and sends and settles claims.", with(Hospital.STAFF, List.of(
            "dashboard.view", "hospital.patients.view", "hmo.view", "hmo.manage", "patient_billing.view", "patient_billing.create", "patient_billing.payments"))),
    MIDWIFE("Midwife", "Looks after mothers and babies through pregnancy, labour and after the birth.", NURSE.permissions),
    EMBRYOLOGIST("Embryologist", "Works in the fertility laboratory with eggs, sperm, embryos and the frozen store.", with(Hospital.STAFF, List.of(
            "dashboard.view", "fertility.lab", "products.view", "inventory.view", "hospital.stock.use", "accountability.report")));

    /** What every member of a hospital's staff can do for themselves. */
    private static final class Hospital {
        static final List<String> STAFF = List.of("hospital.attendance.self", "hospital.leave.self", "requisitions.create", "hospital.expenses.request");
    }

    private static List<String> with(List<String> base, List<String> more) {
        return java.util.stream.Stream.concat(base.stream(), more.stream()).toList();
    }

    public final String label;
    public final String description;
    public final List<String> permissions;

    RoleTemplate(String label, String description, List<String> permissions) {
        this.label = label;
        this.description = description;
        this.permissions = permissions;
    }

    /** Both products call their owner role by the same code, so every rule that protects it covers both. */
    public String code() {
        return this == HOSPITAL_OWNER ? BUSINESS_OWNER.name() : name();
    }

    public Product product() {
        return ordinal() < HOSPITAL_OWNER.ordinal() ? Product.BUSINESS : Product.HOSPITAL;
    }

    public static RoleTemplate owner(Product p) {
        return p == Product.HOSPITAL ? HOSPITAL_OWNER : BUSINESS_OWNER;
    }
}
