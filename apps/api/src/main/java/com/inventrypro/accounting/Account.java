package com.inventrypro.accounting;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "accounts")
@Getter
@Setter
public class Account extends TenantEntity {
    private String code;
    private String name;
    private String type;
    private String normalBalance;
    private Long parentId;
    @Column(name = "is_postable")
    private boolean postable = true;
    @Column(name = "is_active")
    private boolean active = true;
    private String systemKey;
    private String cashFlowCategory = "OPERATING";
    private String description;
}
