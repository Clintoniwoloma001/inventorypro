package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "organisations")
@Getter
@Setter
public class Organisation extends TenantEntity {
    private String name;
    private String legalName;
    private String businessType;
    private String industry;
    private String email;
    private String phone;
    private String addressLine;
    private String city;
    private String state;
    private String country;
    private String currency;
    private String timezone = "Africa/Lagos";
    private String registrationNumber;
    private String taxIdentificationNumber;
    private boolean vatRegistered;
    private String vatRegistrationNumber;
    private LocalDate vatEffectiveFrom;
    private boolean pricesIncludeTax;
    private boolean inputTaxRecoverable = true;
    private String valuationMethod = "WEIGHTED_AVERAGE";
    private boolean requisitionsEnabled;
    private BigDecimal maxDiscountPercent = new BigDecimal("5.00");
    private int defaultCreditDays = 30;
    private int fiscalYearStartMonth = 1;
    private Long logoFileId;
    private String invoiceTerms;
    private String receiptFooter;
    private String bankDetails;

    public boolean vatRegisteredOn(LocalDate date) {
        return vatRegistered && (vatEffectiveFrom == null || !date.isBefore(vatEffectiveFrom));
    }
}
