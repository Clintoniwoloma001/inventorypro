-- InventryPro — V9: payment gateway credentials managed from the platform admin panel, and lifetime plans.

-- ---------------------------------------------------------------- payment gateway credentials
-- Secret keys are stored sealed with AES-256-GCM using APP_ENCRYPTION_KEY; they are never returned by the API.
-- Each mode keeps its own keys so an administrator can test with Paystack test keys and switch to live without retyping.
CREATE TABLE payment_gateway_settings (
  provider            VARCHAR(20)  NOT NULL PRIMARY KEY,
  enabled             BOOLEAN      NOT NULL DEFAULT FALSE,
  mode                VARCHAR(10)  NOT NULL DEFAULT 'TEST',
  test_public_key     VARCHAR(200) NULL,
  test_secret_key     VARCHAR(500) NULL,
  live_public_key     VARCHAR(200) NULL,
  live_secret_key     VARCHAR(500) NULL,
  last_checked_at     DATETIME(6)  NULL,
  last_check_mode     VARCHAR(10)  NULL,
  last_check_ok       BOOLEAN      NULL,
  last_check_message  VARCHAR(300) NULL,
  updated_by          BIGINT       NULL,
  updated_at          DATETIME(6)  NOT NULL,
  CONSTRAINT ck_gateway_mode CHECK (mode IN ('TEST','LIVE')),
  CONSTRAINT fk_gateway_admin FOREIGN KEY (updated_by) REFERENCES platform_admins (id)
) ENGINE=InnoDB;

INSERT INTO payment_gateway_settings (provider, enabled, mode, updated_at) VALUES ('PAYSTACK', FALSE, 'TEST', UTC_TIMESTAMP(6));

-- A payment must be verified with the key of the mode it was started in, even if the mode changes meanwhile.
ALTER TABLE payment_transactions ADD COLUMN test_mode BOOLEAN NOT NULL DEFAULT FALSE AFTER provider;

-- A saved card belongs to one provider account (for example Paystack test mode) and is unusable with any other.
ALTER TABLE subscriptions ADD COLUMN card_account VARCHAR(30) NULL AFTER card_brand;

-- ---------------------------------------------------------------- lifetime plans
-- A lifetime plan is granted by a platform administrator. It never bills, never expires and is never offered for sale.
ALTER TABLE subscription_plans ADD COLUMN billing_type VARCHAR(20) NOT NULL DEFAULT 'RECURRING' AFTER description;
ALTER TABLE subscription_plans ADD CONSTRAINT ck_plans_billing_type CHECK (billing_type IN ('RECURRING','LIFETIME'));
ALTER TABLE subscription_plans ADD CONSTRAINT ck_plans_lifetime_free
  CHECK (billing_type = 'RECURRING' OR (monthly_price = 0 AND annual_price = 0 AND trial_days = 0 AND is_public = FALSE));

ALTER TABLE subscriptions DROP CHECK ck_subscriptions_cycle;
ALTER TABLE subscriptions ADD CONSTRAINT ck_subscriptions_cycle CHECK (billing_cycle IN ('MONTHLY','ANNUAL','LIFETIME'));
ALTER TABLE subscriptions ADD CONSTRAINT ck_subscriptions_lifetime
  CHECK (billing_cycle <> 'LIFETIME' OR (status = 'ACTIVE' AND current_period_end IS NULL AND price_amount = 0 AND pending_plan_id IS NULL));

INSERT INTO subscription_plans (code, name, description, billing_type, monthly_price, annual_price, currency, trial_days, is_public, status, sort_order, created_at, updated_at)
VALUES ('LIFETIME', 'Lifetime', 'Granted by InventryPro. No subscription payment is ever due.', 'LIFETIME', 0, 0, 'NGN', 0, FALSE, 'ACTIVE', 40, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6));

-- Starts with the same allowances as Business; platform administrators can change them under Plans.
INSERT INTO plan_entitlements (plan_id, entitlement_key, enabled, limit_value)
SELECT p.id, e.k, e.enabled, e.lim
  FROM subscription_plans p
  JOIN (
    SELECT 'MAX_BRANCHES' AS k, TRUE AS enabled, 10 AS lim
    UNION ALL SELECT 'MAX_USERS',         TRUE, 15
    UNION ALL SELECT 'ACCOUNTING',        TRUE, NULL
    UNION ALL SELECT 'ADVANCED_REPORTS',  TRUE, NULL
    UNION ALL SELECT 'ADVANCED_CONTROLS', TRUE, NULL
  ) e
 WHERE p.code = 'LIFETIME';
