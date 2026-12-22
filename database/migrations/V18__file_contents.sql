-- InventryPro — V18: the bytes of uploaded files, when STORAGE_PROVIDER=database.
-- Hosts such as Vercel lose their disk on every restart; letterheads and payment receipts must outlive that.

CREATE TABLE stored_file_contents (
  storage_key  VARCHAR(255) NOT NULL PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  content      BYTEA        NOT NULL,
  CONSTRAINT fk_file_contents_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id) DEFERRABLE INITIALLY IMMEDIATE
);
CREATE INDEX ix_file_contents_tenant ON stored_file_contents (tenant_id);
