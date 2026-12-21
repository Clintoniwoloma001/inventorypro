package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

@Entity
@Table(name = "roles")
@Getter
@Setter
public class Role extends TenantEntity {
    private String code;
    private String name;
    private String description;
    @Column(name = "is_system")
    private boolean systemRole;
}
