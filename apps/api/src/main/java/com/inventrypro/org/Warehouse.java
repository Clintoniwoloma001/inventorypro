package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "warehouses")
@Getter
@Setter
public class Warehouse extends TenantEntity {
    private Long branchId;
    private String code;
    private String name;
    @Column(name = "is_default")
    private boolean defaultWarehouse;
    private String status = "ACTIVE";
    /** SHOP (sells) or WAREHOUSE (the owner's stock for the shops). */
    private String kind = "SHOP";
}
