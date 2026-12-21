package com.inventrypro.org;

import com.inventrypro.tenancy.TenantEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

@Entity
@Table(name = "users")
@Getter
@Setter
public class User extends TenantEntity {
    private String email;
    private String passwordHash;
    private String fullName;
    private String phone;
    private String status;
    @Column(name = "is_owner")
    private boolean owner;
    private boolean allBranches;
    private Long defaultBranchId;
    private boolean mustChangePassword;
    private Instant emailVerifiedAt;
    private int failedAttempts;
    private Instant lockedUntil;
    private Instant lastLoginAt;
    private Instant passwordChangedAt;
}
