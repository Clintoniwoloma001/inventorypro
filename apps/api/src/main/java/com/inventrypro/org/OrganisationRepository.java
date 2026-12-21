package com.inventrypro.org;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Optional;

public interface OrganisationRepository extends JpaRepository<Organisation, Long> {
    /** One per tenant; the tenant predicate is added by Hibernate. */
    @Query("select o from Organisation o")
    Optional<Organisation> current();
}
