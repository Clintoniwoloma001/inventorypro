-- InventryPro — V5: cash and bank accounts, money movements and reconciliation.
-- The cashbook is a view over journal_lines for each account's GL account, so it cannot drift from the ledger.

CREATE TABLE money_accounts (
  id              BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT       NOT NULL,
  branch_id       BIGINT       NOT NULL,
  kind            VARCHAR(20)  NOT NULL,
  name            VARCHAR(120) NOT NULL,
  bank_name       VARCHAR(120) NULL,
  account_number  VARCHAR(40)  NULL,
  gl_account_id   BIGINT       NOT NULL,
  is_default      BOOLEAN      NOT NULL DEFAULT FALSE,
  status          VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by      BIGINT       NULL,
  created_at      DATETIME(6)  NOT NULL,
  updated_at      DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_money_accounts_tenant (tenant_id, id),
  UNIQUE KEY uk_money_accounts_gl (tenant_id, gl_account_id),
  UNIQUE KEY uk_money_accounts_name (tenant_id, name),
  CONSTRAINT fk_money_accounts_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_money_accounts_gl FOREIGN KEY (tenant_id, gl_account_id) REFERENCES accounts (tenant_id, id),
  CONSTRAINT ck_money_accounts_kind CHECK (kind IN ('CASH','BANK','CARD_TERMINAL')),
  CONSTRAINT ck_money_accounts_status CHECK (status IN ('ACTIVE','INACTIVE'))
) ENGINE=InnoDB;

CREATE TABLE money_transactions (
  id                  BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id           BIGINT        NOT NULL,
  transaction_no      VARCHAR(30)   NOT NULL,
  kind                VARCHAR(20)   NOT NULL,
  branch_id           BIGINT        NOT NULL,
  from_account_id     BIGINT        NULL,
  to_account_id       BIGINT        NULL,
  counter_account_id  BIGINT        NULL,
  amount              DECIMAL(19,2) NOT NULL,
  transaction_date    DATE          NOT NULL,
  reference           VARCHAR(100)  NULL,
  memo                VARCHAR(500)  NOT NULL,
  status              VARCHAR(20)   NOT NULL DEFAULT 'POSTED',
  created_by          BIGINT        NULL,
  created_at          DATETIME(6)   NOT NULL,
  updated_at          DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_money_tx_tenant (tenant_id, id),
  UNIQUE KEY uk_money_tx_no (tenant_id, transaction_no),
  CONSTRAINT fk_money_tx_from FOREIGN KEY (tenant_id, from_account_id) REFERENCES money_accounts (tenant_id, id),
  CONSTRAINT fk_money_tx_to FOREIGN KEY (tenant_id, to_account_id) REFERENCES money_accounts (tenant_id, id),
  CONSTRAINT fk_money_tx_counter FOREIGN KEY (tenant_id, counter_account_id) REFERENCES accounts (tenant_id, id),
  CONSTRAINT fk_money_tx_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_money_tx_amount CHECK (amount > 0),
  CONSTRAINT ck_money_tx_shape CHECK (
    (kind = 'DEPOSIT'    AND to_account_id IS NOT NULL AND from_account_id IS NULL AND counter_account_id IS NOT NULL) OR
    (kind = 'WITHDRAWAL' AND from_account_id IS NOT NULL AND to_account_id IS NULL AND counter_account_id IS NOT NULL) OR
    (kind = 'TRANSFER'   AND from_account_id IS NOT NULL AND to_account_id IS NOT NULL AND counter_account_id IS NULL)),
  CONSTRAINT ck_money_tx_status CHECK (status IN ('POSTED','REVERSED'))
) ENGINE=InnoDB;

CREATE TABLE bank_reconciliations (
  id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id          BIGINT        NOT NULL,
  reconciliation_no  VARCHAR(30)   NOT NULL,
  money_account_id   BIGINT        NOT NULL,
  statement_date     DATE          NOT NULL,
  opening_balance    DECIMAL(19,2) NOT NULL,
  statement_balance  DECIMAL(19,2) NOT NULL,
  status             VARCHAR(20)   NOT NULL,
  completed_by       BIGINT        NULL,
  completed_at       DATETIME(6)   NULL,
  created_by         BIGINT        NULL,
  created_at         DATETIME(6)   NOT NULL,
  updated_at         DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_recon_tenant (tenant_id, id),
  UNIQUE KEY uk_recon_no (tenant_id, reconciliation_no),
  KEY ix_recon_account (tenant_id, money_account_id, statement_date),
  CONSTRAINT fk_recon_account FOREIGN KEY (tenant_id, money_account_id) REFERENCES money_accounts (tenant_id, id),
  CONSTRAINT ck_recon_status CHECK (status IN ('DRAFT','COMPLETED'))
) ENGINE=InnoDB;

-- A ledger line can be cleared by at most one reconciliation.
CREATE TABLE reconciliation_items (
  tenant_id          BIGINT      NOT NULL,
  reconciliation_id  BIGINT      NOT NULL,
  journal_line_id    BIGINT      NOT NULL,
  created_at         DATETIME(6) NOT NULL,
  PRIMARY KEY (tenant_id, journal_line_id),
  KEY ix_recon_items (tenant_id, reconciliation_id),
  CONSTRAINT fk_recon_items_recon FOREIGN KEY (tenant_id, reconciliation_id) REFERENCES bank_reconciliations (tenant_id, id),
  CONSTRAINT fk_recon_items_line FOREIGN KEY (tenant_id, journal_line_id) REFERENCES journal_lines (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE bank_statement_lines (
  id                 BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id          BIGINT        NOT NULL,
  reconciliation_id  BIGINT        NOT NULL,
  line_date          DATE          NOT NULL,
  description        VARCHAR(255)  NOT NULL,
  reference          VARCHAR(100)  NULL,
  amount             DECIMAL(19,2) NOT NULL,
  journal_line_id    BIGINT        NULL,
  created_at         DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_stmt_lines_tenant (tenant_id, id),
  UNIQUE KEY uk_stmt_lines_match (tenant_id, journal_line_id),
  CONSTRAINT fk_stmt_lines_recon FOREIGN KEY (tenant_id, reconciliation_id) REFERENCES bank_reconciliations (tenant_id, id),
  CONSTRAINT fk_stmt_lines_line FOREIGN KEY (tenant_id, journal_line_id) REFERENCES journal_lines (tenant_id, id)
) ENGINE=InnoDB;
