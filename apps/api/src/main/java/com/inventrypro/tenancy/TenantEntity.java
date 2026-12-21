package com.inventrypro.tenancy;

import com.inventrypro.common.Clock;
import com.inventrypro.security.Principals;
import jakarta.persistence.Column;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.TenantId;

import java.time.Instant;

/** Base for mutable, tenant-owned master data. */
@MappedSuperclass
@Getter
@Setter
public abstract class TenantEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @TenantId
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private Long tenantId;

    @Column(updatable = false)
    private Long createdBy;

    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;

    @PrePersist
    void onCreate() {
        createdAt = updatedAt = Clock.now();
        if (createdBy == null) createdBy = Principals.userIdOrNull();
    }

    @PreUpdate
    void onUpdate() {
        updatedAt = Clock.now();
    }
}
