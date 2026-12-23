package com.inventrypro.org;

import com.inventrypro.billing.Product;

/** What one product adds to a new workspace, on top of what every tenant gets. Runs inside the provisioning transaction. */
public interface ProductSetup {
    Product product();

    void install(ProvisioningService.Provisioned workspace, long headOfficeId);
}
