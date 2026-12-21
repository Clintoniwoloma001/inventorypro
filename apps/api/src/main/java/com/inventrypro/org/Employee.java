package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.LocalDate;

@Entity
@Table(name = "employees")
@Getter
@Setter
public class Employee extends TenantEntity {
    private String employeeNo;
    private String fullName;
    private String jobTitle;
    private String phone;
    private String email;
    private Long branchId;
    private Long userId;
    private LocalDate hiredOn;
    private String status = "ACTIVE";
}
