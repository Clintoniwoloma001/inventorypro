-- Bills, stock items and files brought in from the system a hospital used before. Each says where it came from and what it was called there,
-- so that reports can tell them apart and the same thing is never brought in twice.

ALTER TABLE patient_bills ADD COLUMN imported_from VARCHAR(80) NULL, ADD COLUMN imported_ref VARCHAR(120) NULL;
ALTER TABLE patient_bills ADD CONSTRAINT ck_patient_bills_imported CHECK ((imported_from IS NULL) = (imported_ref IS NULL));
CREATE UNIQUE INDEX uk_patient_bills_imported ON patient_bills (tenant_id, imported_from, imported_ref) WHERE imported_ref IS NOT NULL;

ALTER TABLE products ADD COLUMN imported_from VARCHAR(80) NULL;

ALTER TABLE hospital_documents ADD COLUMN imported_from VARCHAR(80) NULL, ADD COLUMN imported_ref VARCHAR(120) NULL;
ALTER TABLE hospital_documents ADD CONSTRAINT ck_hospital_documents_imported CHECK ((imported_from IS NULL) = (imported_ref IS NULL));
CREATE UNIQUE INDEX uk_hospital_documents_imported ON hospital_documents (tenant_id, imported_from, imported_ref) WHERE imported_ref IS NOT NULL;
