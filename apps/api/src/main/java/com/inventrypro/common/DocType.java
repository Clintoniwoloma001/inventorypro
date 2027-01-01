package com.inventrypro.common;

/** Numbered documents and their prefixes. Numbers are sequential per tenant and never reused. */
public enum DocType {
    INVOICE("INV"), RECEIPT("RCT"), QUOTATION("QUO"), SALES_RETURN("SRN"), PAYMENT("PAY"), NOTE("CDN"),
    REQUISITION("REQ"), PURCHASE_ORDER("PO"), GOODS_RECEIPT("GRN"), SUPPLIER_BILL("BILL"), PURCHASE_RETURN("PRN"),
    ADJUSTMENT("ADJ"), TRANSFER("TRF"), STOCKTAKE("STK"), IMPORT("IMP"), JOURNAL("JE"), EXPENSE("EXP"),
    MONEY("TXN"), RECONCILIATION("REC"), TAX_RETURN("TAX"), CUSTOMER("CUS"), SUPPLIER("SUP"), EMPLOYEE("EMP"), PRODUCT("SKU"), ONLINE_ORDER("ORD"),
    LEAVE("LV"), PATIENT("PT"), DISPENSING("DSP"), EXPENSE_REQUEST("EXR"),
    ENCOUNTER("ENC"), ADMISSION("ADM"), PROCEDURE("PRC"), CLINICAL_ORDER("CO"), SPECIMEN("SPM"), STOCK_USAGE("USE"), MEDICINE_LOSS("MRW"), HANDOVER("HND"), DAY_REPORT("EOD"), VARIANCE("VAR"),
    PATIENT_BILL("PB"), PATIENT_RECEIPT("PR"),
    PAYROLL("PAYR"), STAFF_LOAN("LOAN"), ASSET("AST"), BLOOD_REQUEST("BLD"), HMO_CLAIM("CLM");

    public final String prefix;

    DocType(String prefix) {
        this.prefix = prefix;
    }
}
