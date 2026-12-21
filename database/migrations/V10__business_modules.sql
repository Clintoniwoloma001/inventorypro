-- InventryPro — V10: support for the business screens (catalogue, stock, sales, purchasing, accounting).

-- Opening stock is entered through the stock adjustment document, credited to Opening Balance Equity.
ALTER TABLE stock_adjustments DROP CHECK ck_adjustments_reason;
ALTER TABLE stock_adjustments ADD CONSTRAINT ck_adjustments_reason
  CHECK (reason IN ('DAMAGE','LOSS','THEFT','FOUND','CORRECTION','INTERNAL_USE','EXPIRED','OPENING'));

-- The supplier a product is normally re-ordered from. Re-order suggestions fall back to the last purchase order.
ALTER TABLE products ADD COLUMN preferred_supplier_id BIGINT NULL AFTER tax_code_id;
ALTER TABLE products ADD CONSTRAINT fk_products_supplier FOREIGN KEY (tenant_id, preferred_supplier_id) REFERENCES suppliers (tenant_id, id);

-- Header for journals keyed in by hand. Its id is the journal's source id, so a retry can never post twice.
CREATE TABLE manual_journals (
  id          BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id   BIGINT        NOT NULL,
  memo        VARCHAR(500)  NOT NULL,
  created_by  BIGINT        NULL,
  created_at  DATETIME(6)   NOT NULL,
  updated_at  DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_manual_journals_tenant (tenant_id, id),
  CONSTRAINT fk_manual_journals_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE INDEX ix_sales_status ON sales (tenant_id, status, sale_date);
CREATE INDEX ix_po_expected ON purchase_orders (tenant_id, status, expected_date);
