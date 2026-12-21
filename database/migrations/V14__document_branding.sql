-- InventryPro — V14: each business's letterhead and print settings (paper sizes, margins, what each document shows).
-- A business without a row uses the defaults in DocumentSettingsService: A4 invoices and reports, 80 mm receipts, no
-- letterhead. Nothing existing is changed: rows are created the first time a business saves its settings.
CREATE TABLE document_settings (
  tenant_id             BIGINT       NOT NULL PRIMARY KEY,
  letterhead_file_id    BIGINT       NULL,
  letterhead_width_px   INT          NULL,
  letterhead_height_px  INT          NULL,
  -- Master switch, which documents carry it, every page or the first only, business details beside it.
  letterhead            JSON         NOT NULL,
  -- SAME: one paper size for invoices and receipts (shared_paper). SEPARATE: each has its own.
  paper_mode            VARCHAR(10)  NOT NULL DEFAULT 'SEPARATE',
  shared_paper          JSON         NOT NULL,
  -- Paper, orientation, margins and display options for invoices, receipts, and reports and other documents.
  invoice               JSON         NOT NULL,
  receipt               JSON         NOT NULL,
  documents             JSON         NOT NULL,
  created_at            DATETIME(6)  NOT NULL,
  updated_at            DATETIME(6)  NOT NULL,
  updated_by            BIGINT       NULL,
  CONSTRAINT fk_docset_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_docset_letterhead FOREIGN KEY (tenant_id, letterhead_file_id) REFERENCES stored_files (tenant_id, id),
  CONSTRAINT fk_docset_user FOREIGN KEY (tenant_id, updated_by) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_docset_mode CHECK (paper_mode IN ('SAME', 'SEPARATE'))
) ENGINE=InnoDB;

-- Files are looked up by business and purpose (for example the letterheads a business has uploaded).
ALTER TABLE stored_files ADD KEY ix_files_category (tenant_id, category, deleted_at);
