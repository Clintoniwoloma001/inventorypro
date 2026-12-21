package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "branches")
@Getter
@Setter
public class Branch extends TenantEntity {
    private String code;
    private String name;
    private String addressLine;
    private String city;
    private String state;
    private String phone;
    private String email;
    @Column(name = "is_head_office")
    private boolean headOffice;
    /** ACTIVE, RESERVED (planned location, cannot trade yet) or INACTIVE. */
    private String status = "ACTIVE";
}
