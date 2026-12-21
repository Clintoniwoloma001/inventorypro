-- InventryPro — V2: plans, entitlements, subscriptions, billing and payment gateway records.

CREATE TABLE subscription_plans (
  id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  code           VARCHAR(40)   NOT NULL,
  name           VARCHAR(80)   NOT NULL,
  description    VARCHAR(500)  NULL,
  monthly_price  DECIMAL(19,2) NOT NULL,
  annual_price   DECIMAL(19,2) NOT NULL,
  currency       VARCHAR(3)    NOT NULL DEFAULT 'NGN',
  trial_days     INT           NOT NULL DEFAULT 0,
  is_public      BOOLEAN       NOT NULL DEFAULT TRUE,
  status         VARCHAR(20)   NOT NULL DEFAULT 'ACTIVE',
  sort_order     INT           NOT NULL DEFAULT 0,
  created_at     DATETIME(6)   NOT NULL,
  updated_at     DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_plans_code (code),
  CONSTRAINT ck_plans_prices CHECK (monthly_price >= 0 AND annual_price >= 0),
  CONSTRAINT ck_plans_trial CHECK (trial_days BETWEEN 0 AND 365),
  CONSTRAINT ck_plans_status CHECK (status IN ('ACTIVE','ARCHIVED'))
) ENGINE=InnoDB;

-- limit_value: NULL for feature flags, -1 for unlimited.
CREATE TABLE plan_entitlements (
  plan_id          BIGINT      NOT NULL,
  entitlement_key  VARCHAR(50) NOT NULL,
  enabled          BOOLEAN     NOT NULL DEFAULT TRUE,
  limit_value      BIGINT      NULL,
  PRIMARY KEY (plan_id, entitlement_key),
  CONSTRAINT fk_entitlements_plan FOREIGN KEY (plan_id) REFERENCES subscription_plans (id) ON DELETE CASCADE,
  CONSTRAINT ck_entitlements_limit CHECK (limit_value IS NULL OR limit_value >= -1)
) ENGINE=InnoDB;

CREATE TABLE subscriptions (
  id                    BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id             BIGINT        NOT NULL,
  plan_id               BIGINT        NOT NULL,
  billing_cycle         VARCHAR(10)   NOT NULL,
  status                VARCHAR(20)   NOT NULL,
  price_amount          DECIMAL(19,2) NOT NULL,
  currency              VARCHAR(3)    NOT NULL,
  trial_ends_at         DATETIME(6)   NULL,
  current_period_start  DATETIME(6)   NULL,
  current_period_end    DATETIME(6)   NULL,
  grace_ends_at         DATETIME(6)   NULL,
  activated_at          DATETIME(6)   NULL,
  auto_renew            BOOLEAN       NOT NULL DEFAULT TRUE,
  cancel_at_period_end  BOOLEAN       NOT NULL DEFAULT FALSE,
  cancelled_at          DATETIME(6)   NULL,
  pending_plan_id       BIGINT        NULL,
  pending_cycle         VARCHAR(10)   NULL,
  card_authorization    VARCHAR(500)  NULL,
  card_last4            VARCHAR(4)    NULL,
  card_brand            VARCHAR(30)   NULL,
  last_renewal_try_at   DATETIME(6)   NULL,
  created_at            DATETIME(6)   NOT NULL,
  updated_at            DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_subscriptions_tenant (tenant_id),
  UNIQUE KEY uk_subscriptions_tenant_id (tenant_id, id),
  KEY ix_subscriptions_status (status, current_period_end),
  CONSTRAINT fk_subscriptions_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_subscriptions_plan FOREIGN KEY (plan_id) REFERENCES subscription_plans (id),
  CONSTRAINT fk_subscriptions_pending FOREIGN KEY (pending_plan_id) REFERENCES subscription_plans (id),
  CONSTRAINT ck_subscriptions_cycle CHECK (billing_cycle IN ('MONTHLY','ANNUAL')),
  CONSTRAINT ck_subscriptions_status CHECK (status IN ('TRIALING','PENDING_PAYMENT','ACTIVE','PAST_DUE','EXPIRED','CANCELLED'))
) ENGINE=InnoDB;

CREATE TABLE subscription_events (
  id               BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT       NOT NULL,
  subscription_id  BIGINT       NOT NULL,
  event_type       VARCHAR(40)  NOT NULL,
  from_status      VARCHAR(20)  NULL,
  to_status        VARCHAR(20)  NULL,
  mrr_delta        DECIMAL(19,2) NOT NULL DEFAULT 0,
  details          VARCHAR(500) NULL,
  actor            VARCHAR(120) NOT NULL,
  created_at       DATETIME(6)  NOT NULL,
  KEY ix_sub_events_tenant (tenant_id, created_at),
  KEY ix_sub_events_type (event_type, created_at),
  CONSTRAINT fk_sub_events_sub FOREIGN KEY (tenant_id, subscription_id) REFERENCES subscriptions (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE subscription_invoices (
  id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT        NOT NULL,
  subscription_id  BIGINT        NOT NULL,
  invoice_no       VARCHAR(30)   NOT NULL,
  purpose          VARCHAR(20)   NOT NULL,
  plan_id          BIGINT        NOT NULL,
  billing_cycle    VARCHAR(10)   NOT NULL,
  subtotal         DECIMAL(19,2) NOT NULL,
  credit_amount    DECIMAL(19,2) NOT NULL DEFAULT 0,
  total            DECIMAL(19,2) NOT NULL,
  currency         VARCHAR(3)    NOT NULL,
  status           VARCHAR(20)   NOT NULL,
  period_start     DATETIME(6)   NOT NULL,
  period_end       DATETIME(6)   NOT NULL,
  issued_at        DATETIME(6)   NOT NULL,
  due_at           DATETIME(6)   NOT NULL,
  paid_at          DATETIME(6)   NULL,
  UNIQUE KEY uk_sub_invoices_no (invoice_no),
  UNIQUE KEY uk_sub_invoices_tenant (tenant_id, id),
  KEY ix_sub_invoices_status (status, due_at),
  CONSTRAINT fk_sub_invoices_sub FOREIGN KEY (tenant_id, subscription_id) REFERENCES subscriptions (tenant_id, id),
  CONSTRAINT fk_sub_invoices_plan FOREIGN KEY (plan_id) REFERENCES subscription_plans (id),
  CONSTRAINT ck_sub_invoices_amounts CHECK (total >= 0 AND total = subtotal - credit_amount),
  CONSTRAINT ck_sub_invoices_status CHECK (status IN ('OPEN','PAID','VOID')),
  CONSTRAINT ck_sub_invoices_purpose CHECK (purpose IN ('NEW','RENEWAL','UPGRADE','REACTIVATION'))
) ENGINE=InnoDB;

CREATE TABLE payment_transactions (
  id                      BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id               BIGINT        NOT NULL,
  invoice_id              BIGINT        NOT NULL,
  provider                VARCHAR(20)   NOT NULL,
  reference               VARCHAR(80)   NOT NULL,
  amount                  DECIMAL(19,2) NOT NULL,
  currency                VARCHAR(3)    NOT NULL,
  status                  VARCHAR(20)   NOT NULL,
  initiated_by            VARCHAR(20)   NOT NULL DEFAULT 'CUSTOMER',
  authorization_url       VARCHAR(500)  NULL,
  gateway_transaction_id  VARCHAR(80)   NULL,
  channel                 VARCHAR(40)   NULL,
  failure_reason          VARCHAR(500)  NULL,
  verified_at             DATETIME(6)   NULL,
  created_at              DATETIME(6)   NOT NULL,
  updated_at              DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_payment_tx_reference (reference),
  UNIQUE KEY uk_payment_tx_gateway (provider, gateway_transaction_id),
  KEY ix_payment_tx_status (status, created_at),
  CONSTRAINT fk_payment_tx_invoice FOREIGN KEY (tenant_id, invoice_id) REFERENCES subscription_invoices (tenant_id, id),
  CONSTRAINT ck_payment_tx_status CHECK (status IN ('INITIATED','SUCCESS','FAILED','ABANDONED','MISMATCH'))
) ENGINE=InnoDB;

-- event_key is derived from the signed payload, so a replayed webhook collides here and is ignored.
CREATE TABLE payment_webhook_events (
  id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  provider      VARCHAR(20)  NOT NULL,
  event_key     VARCHAR(120) NOT NULL,
  event_type    VARCHAR(60)  NOT NULL,
  reference     VARCHAR(80)  NULL,
  payload       MEDIUMTEXT   NOT NULL,
  status        VARCHAR(20)  NOT NULL,
  error         VARCHAR(500) NULL,
  received_at   DATETIME(6)  NOT NULL,
  processed_at  DATETIME(6)  NULL,
  UNIQUE KEY uk_webhook_event (provider, event_key),
  KEY ix_webhook_status (status, received_at),
  CONSTRAINT ck_webhook_status CHECK (status IN ('RECEIVED','PROCESSED','IGNORED','FAILED'))
) ENGINE=InnoDB;
