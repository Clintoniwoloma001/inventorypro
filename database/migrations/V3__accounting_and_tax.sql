-- InventryPro — V3: double-entry accounting engine and tax management.

CREATE TABLE accounts (
  id                  BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id           BIGINT       NOT NULL,
  code                VARCHAR(20)  NOT NULL,
  name                VARCHAR(120) NOT NULL,
  type                VARCHAR(20)  NOT NULL,
  normal_balance      VARCHAR(6)   NOT NULL,
  parent_id           BIGINT       NULL,
  is_postable         BOOLEAN      NOT NULL DEFAULT TRUE,
  is_active           BOOLEAN      NOT NULL DEFAULT TRUE,
  system_key          VARCHAR(40)  NULL,
  cash_flow_category  VARCHAR(20)  NOT NULL DEFAULT 'OPERATING',
  description         VARCHAR(255) NULL,
  created_by          BIGINT       NULL,
  created_at          DATETIME(6)  NOT NULL,
  updated_at          DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_accounts_tenant (tenant_id, id),
  UNIQUE KEY uk_accounts_code (tenant_id, code),
  UNIQUE KEY uk_accounts_system (tenant_id, system_key),
  CONSTRAINT fk_accounts_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_accounts_parent FOREIGN KEY (tenant_id, parent_id) REFERENCES accounts (tenant_id, id),
  CONSTRAINT ck_accounts_type CHECK (type IN ('ASSET','LIABILITY','EQUITY','REVENUE','COGS','EXPENSE')),
  CONSTRAINT ck_accounts_normal CHECK (normal_balance IN ('DEBIT','CREDIT')),
  CONSTRAINT ck_accounts_cashflow CHECK (cash_flow_category IN ('CASH','OPERATING','INVESTING','FINANCING'))
) ENGINE=InnoDB;

CREATE TABLE accounting_periods (
  id            BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id     BIGINT      NOT NULL,
  period_start  DATE        NOT NULL,
  period_end    DATE        NOT NULL,
  fiscal_year   INT         NOT NULL,
  status        VARCHAR(20) NOT NULL DEFAULT 'OPEN',
  closed_by     BIGINT      NULL,
  closed_at     DATETIME(6) NULL,
  created_by    BIGINT      NULL,
  created_at    DATETIME(6) NOT NULL,
  updated_at    DATETIME(6) NOT NULL,
  UNIQUE KEY uk_periods_tenant (tenant_id, id),
  UNIQUE KEY uk_periods_start (tenant_id, period_start),
  CONSTRAINT fk_periods_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT ck_periods_dates CHECK (period_end > period_start),
  CONSTRAINT ck_periods_status CHECK (status IN ('OPEN','CLOSED','YEAR_CLOSED'))
) ENGINE=InnoDB;

-- A journal entry only ever exists in its posted form. (source_type, source_id, source_event) is
-- unique, so the same business event can never be posted twice, even under retries or races.
CREATE TABLE journal_entries (
  id              BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT        NOT NULL,
  entry_no        VARCHAR(30)   NOT NULL,
  entry_date      DATE          NOT NULL,
  period_id       BIGINT        NOT NULL,
  entry_type      VARCHAR(20)   NOT NULL,
  source_type     VARCHAR(30)   NOT NULL,
  source_id       BIGINT        NOT NULL,
  source_event    VARCHAR(30)   NOT NULL,
  source_number   VARCHAR(40)   NULL,
  memo            VARCHAR(500)  NOT NULL,
  currency        VARCHAR(3)    NOT NULL,
  total_debit     DECIMAL(19,2) NOT NULL,
  total_credit    DECIMAL(19,2) NOT NULL,
  reversal_of_id  BIGINT        NULL,
  posted_by       BIGINT        NULL,
  posted_at       DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_journals_tenant (tenant_id, id),
  UNIQUE KEY uk_journals_no (tenant_id, entry_no),
  UNIQUE KEY uk_journals_source (tenant_id, source_type, source_id, source_event),
  UNIQUE KEY uk_journals_reversal (tenant_id, reversal_of_id),
  KEY ix_journals_date (tenant_id, entry_date, id),
  CONSTRAINT fk_journals_period FOREIGN KEY (tenant_id, period_id) REFERENCES accounting_periods (tenant_id, id),
  CONSTRAINT fk_journals_reversal FOREIGN KEY (tenant_id, reversal_of_id) REFERENCES journal_entries (tenant_id, id),
  CONSTRAINT fk_journals_user FOREIGN KEY (tenant_id, posted_by) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_journals_balanced CHECK (total_debit = total_credit AND total_debit > 0),
  CONSTRAINT ck_journals_type CHECK (entry_type IN ('STANDARD','OPENING','ADJUSTING','REVERSAL','CLOSING'))
) ENGINE=InnoDB;

CREATE TABLE journal_lines (
  id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  journal_entry_id  BIGINT        NOT NULL,
  line_no           INT           NOT NULL,
  account_id        BIGINT        NOT NULL,
  branch_id         BIGINT        NOT NULL,
  debit             DECIMAL(19,2) NOT NULL DEFAULT 0,
  credit            DECIMAL(19,2) NOT NULL DEFAULT 0,
  description       VARCHAR(255)  NULL,
  party_type        VARCHAR(10)   NULL,
  party_id          BIGINT        NULL,
  UNIQUE KEY uk_jlines_tenant (tenant_id, id),
  UNIQUE KEY uk_jlines_no (tenant_id, journal_entry_id, line_no),
  KEY ix_jlines_account (tenant_id, account_id, journal_entry_id),
  KEY ix_jlines_party (tenant_id, party_type, party_id),
  CONSTRAINT fk_jlines_entry FOREIGN KEY (tenant_id, journal_entry_id) REFERENCES journal_entries (tenant_id, id),
  CONSTRAINT fk_jlines_account FOREIGN KEY (tenant_id, account_id) REFERENCES accounts (tenant_id, id),
  CONSTRAINT fk_jlines_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_jlines_amounts CHECK (debit >= 0 AND credit >= 0 AND ((debit = 0) <> (credit = 0)))
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- tax

CREATE TABLE tax_codes (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  code         VARCHAR(20)  NOT NULL,
  name         VARCHAR(100) NOT NULL,
  kind         VARCHAR(10)  NOT NULL,
  treatment    VARCHAR(20)  NOT NULL,
  country      VARCHAR(2)   NOT NULL,
  is_default   BOOLEAN      NOT NULL DEFAULT FALSE,
  is_active    BOOLEAN      NOT NULL DEFAULT TRUE,
  description  VARCHAR(500) NULL,
  created_by   BIGINT       NULL,
  created_at   DATETIME(6)  NOT NULL,
  updated_at   DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_tax_codes_tenant (tenant_id, id),
  UNIQUE KEY uk_tax_codes_code (tenant_id, code),
  CONSTRAINT fk_tax_codes_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT ck_tax_codes_kind CHECK (kind IN ('VAT','WHT')),
  CONSTRAINT ck_tax_codes_treatment CHECK (treatment IN ('STANDARD','ZERO_RATED','EXEMPT'))
) ENGINE=InnoDB;

-- Rates are effective-dated. A legislative change is a new row, never an edit of history.
CREATE TABLE tax_rates (
  id              BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT       NOT NULL,
  tax_code_id     BIGINT       NOT NULL,
  rate_percent    DECIMAL(7,4) NOT NULL,
  effective_from  DATE         NOT NULL,
  effective_to    DATE         NULL,
  created_by      BIGINT       NULL,
  created_at      DATETIME(6)  NOT NULL,
  updated_at      DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_tax_rates_tenant (tenant_id, id),
  UNIQUE KEY uk_tax_rates_from (tenant_id, tax_code_id, effective_from),
  CONSTRAINT fk_tax_rates_code FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes (tenant_id, id),
  CONSTRAINT ck_tax_rates_percent CHECK (rate_percent BETWEEN 0 AND 100),
  CONSTRAINT ck_tax_rates_dates CHECK (effective_to IS NULL OR effective_to >= effective_from)
) ENGINE=InnoDB;

-- Tax sub-ledger. Signed amounts: reversals and credit notes are negative rows.
CREATE TABLE tax_transactions (
  id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  branch_id         BIGINT        NOT NULL,
  direction         VARCHAR(20)   NOT NULL,
  tax_code_id       BIGINT        NULL,
  treatment         VARCHAR(20)   NOT NULL,
  rate_percent      DECIMAL(7,4)  NOT NULL,
  taxable_amount    DECIMAL(19,2) NOT NULL,
  tax_amount        DECIMAL(19,2) NOT NULL,
  is_recoverable    BOOLEAN       NOT NULL DEFAULT TRUE,
  transaction_date  DATE          NOT NULL,
  source_type       VARCHAR(30)   NOT NULL,
  source_id         BIGINT        NOT NULL,
  source_number     VARCHAR(40)   NULL,
  party_type        VARCHAR(10)   NULL,
  party_id          BIGINT        NULL,
  journal_entry_id  BIGINT        NULL,
  created_at        DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_tax_tx_tenant (tenant_id, id),
  KEY ix_tax_tx_date (tenant_id, direction, transaction_date),
  KEY ix_tax_tx_source (tenant_id, source_type, source_id),
  CONSTRAINT fk_tax_tx_code FOREIGN KEY (tenant_id, tax_code_id) REFERENCES tax_codes (tenant_id, id),
  CONSTRAINT fk_tax_tx_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_tax_tx_journal FOREIGN KEY (tenant_id, journal_entry_id) REFERENCES journal_entries (tenant_id, id),
  CONSTRAINT ck_tax_tx_direction CHECK (direction IN ('OUTPUT','INPUT','WHT_RECEIVABLE','WHT_PAYABLE'))
) ENGINE=InnoDB;

CREATE TABLE tax_returns (
  id                BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id         BIGINT        NOT NULL,
  return_no         VARCHAR(30)   NOT NULL,
  kind              VARCHAR(10)   NOT NULL DEFAULT 'VAT',
  period_start      DATE          NOT NULL,
  period_end        DATE          NOT NULL,
  output_tax        DECIMAL(19,2) NOT NULL,
  input_tax         DECIMAL(19,2) NOT NULL,
  net_tax           DECIMAL(19,2) NOT NULL,
  status            VARCHAR(20)   NOT NULL,
  filing_reference  VARCHAR(100)  NULL,
  filed_on          DATE          NULL,
  notes             VARCHAR(1000) NULL,
  journal_entry_id  BIGINT        NULL,
  created_by        BIGINT        NULL,
  created_at        DATETIME(6)   NOT NULL,
  updated_at        DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_tax_returns_tenant (tenant_id, id),
  UNIQUE KEY uk_tax_returns_period (tenant_id, kind, period_start),
  CONSTRAINT fk_tax_returns_journal FOREIGN KEY (tenant_id, journal_entry_id) REFERENCES journal_entries (tenant_id, id),
  CONSTRAINT ck_tax_returns_status CHECK (status IN ('PREPARED','FILED_EXTERNALLY'))
) ENGINE=InnoDB;
