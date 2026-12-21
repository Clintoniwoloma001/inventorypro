-- InventryPro — V1: platform identity, tenancy, users, access control and shared infrastructure.
--
-- Tenancy rules used by every migration in this directory:
--   * every business-owned table carries tenant_id NOT NULL;
--   * every such table exposes UNIQUE (tenant_id, id) so that children can reference
--     (tenant_id, parent_id). MySQL therefore rejects any row that points across tenants;
--   * money is DECIMAL(19,2), quantities DECIMAL(19,4), unit costs DECIMAL(19,6). Never FLOAT/DOUBLE;
--   * timestamps are DATETIME(6) in UTC.

CREATE TABLE platform_sequences (
  name        VARCHAR(50) NOT NULL PRIMARY KEY,
  next_value  BIGINT      NOT NULL
) ENGINE=InnoDB;
INSERT INTO platform_sequences (name, next_value) VALUES ('TENANT', 1001), ('SUBSCRIPTION_INVOICE', 1);

CREATE TABLE tenants (
  id                 BIGINT       NOT NULL PRIMARY KEY,
  name               VARCHAR(160) NOT NULL,
  status             VARCHAR(20)  NOT NULL,
  status_reason      VARCHAR(255) NULL,
  onboarding_status  VARCHAR(20)  NOT NULL DEFAULT 'IN_PROGRESS',
  created_via        VARCHAR(20)  NOT NULL DEFAULT 'SELF_SERVICE',
  created_at         DATETIME(6)  NOT NULL,
  updated_at         DATETIME(6)  NOT NULL,
  suspended_at       DATETIME(6)  NULL,
  KEY ix_tenants_status (status),
  KEY ix_tenants_created (created_at),
  CONSTRAINT ck_tenants_status CHECK (status IN ('ACTIVE','SUSPENDED','CLOSED'))
) ENGINE=InnoDB;

CREATE TABLE stored_files (
  id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id      BIGINT       NOT NULL,
  category       VARCHAR(30)  NOT NULL,
  storage_key    VARCHAR(255) NOT NULL,
  original_name  VARCHAR(255) NOT NULL,
  content_type   VARCHAR(100) NOT NULL,
  size_bytes     BIGINT       NOT NULL,
  sha256         VARCHAR(64)  NOT NULL,
  entity_type    VARCHAR(40)  NULL,
  entity_id      BIGINT       NULL,
  created_by     BIGINT       NULL,
  created_at     DATETIME(6)  NOT NULL,
  updated_at     DATETIME(6)  NOT NULL,
  deleted_at     DATETIME(6)  NULL,
  UNIQUE KEY uk_files_tenant (tenant_id, id),
  UNIQUE KEY uk_files_key (storage_key),
  KEY ix_files_entity (tenant_id, entity_type, entity_id),
  CONSTRAINT fk_files_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE organisations (
  id                          BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id                   BIGINT        NOT NULL,
  name                        VARCHAR(160)  NOT NULL,
  legal_name                  VARCHAR(200)  NULL,
  business_type               VARCHAR(40)   NOT NULL,
  industry                    VARCHAR(80)   NULL,
  email                       VARCHAR(190)  NOT NULL,
  phone                       VARCHAR(40)   NOT NULL,
  address_line                VARCHAR(255)  NOT NULL,
  city                        VARCHAR(80)   NULL,
  state                       VARCHAR(80)   NULL,
  country                     VARCHAR(2)    NOT NULL,
  currency                    VARCHAR(3)    NOT NULL,
  timezone                    VARCHAR(50)   NOT NULL DEFAULT 'Africa/Lagos',
  registration_number         VARCHAR(60)   NULL,
  tax_identification_number   VARCHAR(60)   NULL,
  vat_registered              BOOLEAN       NOT NULL DEFAULT FALSE,
  vat_registration_number     VARCHAR(60)   NULL,
  vat_effective_from          DATE          NULL,
  prices_include_tax          BOOLEAN       NOT NULL DEFAULT FALSE,
  input_tax_recoverable       BOOLEAN       NOT NULL DEFAULT TRUE,
  valuation_method            VARCHAR(30)   NOT NULL DEFAULT 'WEIGHTED_AVERAGE',
  requisitions_enabled        BOOLEAN       NOT NULL DEFAULT FALSE,
  max_discount_percent        DECIMAL(5,2)  NOT NULL DEFAULT 5.00,
  default_credit_days         INT           NOT NULL DEFAULT 30,
  fiscal_year_start_month     INT           NOT NULL DEFAULT 1,
  logo_file_id                BIGINT        NULL,
  invoice_terms               VARCHAR(1000) NULL,
  receipt_footer              VARCHAR(300)  NULL,
  bank_details                VARCHAR(500)  NULL,
  created_by                  BIGINT        NULL,
  created_at                  DATETIME(6)   NOT NULL,
  updated_at                  DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_org_tenant (tenant_id),
  CONSTRAINT fk_org_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_org_logo FOREIGN KEY (tenant_id, logo_file_id) REFERENCES stored_files (tenant_id, id),
  CONSTRAINT ck_org_valuation CHECK (valuation_method IN ('WEIGHTED_AVERAGE')),
  CONSTRAINT ck_org_fiscal CHECK (fiscal_year_start_month BETWEEN 1 AND 12),
  CONSTRAINT ck_org_discount CHECK (max_discount_percent BETWEEN 0 AND 100)
) ENGINE=InnoDB;

CREATE TABLE branches (
  id              BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id       BIGINT       NOT NULL,
  code            VARCHAR(20)  NOT NULL,
  name            VARCHAR(120) NOT NULL,
  address_line    VARCHAR(255) NULL,
  city            VARCHAR(80)  NULL,
  state           VARCHAR(80)  NULL,
  phone           VARCHAR(40)  NULL,
  email           VARCHAR(190) NULL,
  is_head_office  BOOLEAN      NOT NULL DEFAULT FALSE,
  status          VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by      BIGINT       NULL,
  created_at      DATETIME(6)  NOT NULL,
  updated_at      DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_branches_tenant (tenant_id, id),
  UNIQUE KEY uk_branches_code (tenant_id, code),
  CONSTRAINT fk_branches_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT ck_branches_status CHECK (status IN ('ACTIVE','RESERVED','INACTIVE'))
) ENGINE=InnoDB;

CREATE TABLE warehouses (
  id          BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id   BIGINT       NOT NULL,
  branch_id   BIGINT       NOT NULL,
  code        VARCHAR(20)  NOT NULL,
  name        VARCHAR(120) NOT NULL,
  is_default  BOOLEAN      NOT NULL DEFAULT FALSE,
  status      VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by  BIGINT       NULL,
  created_at  DATETIME(6)  NOT NULL,
  updated_at  DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_warehouses_tenant (tenant_id, id),
  UNIQUE KEY uk_warehouses_code (tenant_id, code),
  CONSTRAINT fk_warehouses_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_warehouses_status CHECK (status IN ('ACTIVE','INACTIVE'))
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- users & access control

CREATE TABLE permissions (
  code         VARCHAR(60)  NOT NULL PRIMARY KEY,
  module       VARCHAR(40)  NOT NULL,
  description  VARCHAR(200) NOT NULL,
  sort_order   INT          NOT NULL DEFAULT 0
) ENGINE=InnoDB;

CREATE TABLE roles (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  code         VARCHAR(50)  NOT NULL,
  name         VARCHAR(100) NOT NULL,
  description  VARCHAR(255) NULL,
  is_system    BOOLEAN      NOT NULL DEFAULT FALSE,
  created_by   BIGINT       NULL,
  created_at   DATETIME(6)  NOT NULL,
  updated_at   DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_roles_tenant (tenant_id, id),
  UNIQUE KEY uk_roles_code (tenant_id, code),
  CONSTRAINT fk_roles_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE role_permissions (
  tenant_id        BIGINT      NOT NULL,
  role_id          BIGINT      NOT NULL,
  permission_code  VARCHAR(60) NOT NULL,
  PRIMARY KEY (tenant_id, role_id, permission_code),
  CONSTRAINT fk_role_perm_role FOREIGN KEY (tenant_id, role_id) REFERENCES roles (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_role_perm_perm FOREIGN KEY (permission_code) REFERENCES permissions (code)
) ENGINE=InnoDB;

CREATE TABLE users (
  id                    BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id             BIGINT       NOT NULL,
  email                 VARCHAR(190) NOT NULL,
  password_hash         VARCHAR(100) NULL,
  full_name             VARCHAR(120) NOT NULL,
  phone                 VARCHAR(40)  NULL,
  status                VARCHAR(20)  NOT NULL,
  is_owner              BOOLEAN      NOT NULL DEFAULT FALSE,
  all_branches          BOOLEAN      NOT NULL DEFAULT FALSE,
  default_branch_id     BIGINT       NULL,
  must_change_password  BOOLEAN      NOT NULL DEFAULT FALSE,
  email_verified_at     DATETIME(6)  NULL,
  failed_attempts       INT          NOT NULL DEFAULT 0,
  locked_until          DATETIME(6)  NULL,
  last_login_at         DATETIME(6)  NULL,
  password_changed_at   DATETIME(6)  NULL,
  created_by            BIGINT       NULL,
  created_at            DATETIME(6)  NOT NULL,
  updated_at            DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_users_email (email),
  UNIQUE KEY uk_users_tenant (tenant_id, id),
  CONSTRAINT fk_users_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_users_branch FOREIGN KEY (tenant_id, default_branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT ck_users_status CHECK (status IN ('ACTIVE','INVITED','DISABLED'))
) ENGINE=InnoDB;

CREATE TABLE user_roles (
  tenant_id  BIGINT NOT NULL,
  user_id    BIGINT NOT NULL,
  role_id    BIGINT NOT NULL,
  PRIMARY KEY (tenant_id, user_id, role_id),
  CONSTRAINT fk_user_roles_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_user_roles_role FOREIGN KEY (tenant_id, role_id) REFERENCES roles (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE user_branches (
  tenant_id  BIGINT NOT NULL,
  user_id    BIGINT NOT NULL,
  branch_id  BIGINT NOT NULL,
  PRIMARY KEY (tenant_id, user_id, branch_id),
  CONSTRAINT fk_user_branches_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE,
  CONSTRAINT fk_user_branches_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id)
) ENGINE=InnoDB;

CREATE TABLE employees (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  employee_no  VARCHAR(30)  NOT NULL,
  full_name    VARCHAR(120) NOT NULL,
  job_title    VARCHAR(100) NULL,
  phone        VARCHAR(40)  NULL,
  email        VARCHAR(190) NULL,
  branch_id    BIGINT       NULL,
  user_id      BIGINT       NULL,
  hired_on     DATE         NULL,
  status       VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  created_by   BIGINT       NULL,
  created_at   DATETIME(6)  NOT NULL,
  updated_at   DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_employees_tenant (tenant_id, id),
  UNIQUE KEY uk_employees_no (tenant_id, employee_no),
  CONSTRAINT fk_employees_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_employees_branch FOREIGN KEY (tenant_id, branch_id) REFERENCES branches (tenant_id, id),
  CONSTRAINT fk_employees_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- platform administration

CREATE TABLE platform_admins (
  id                    BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  email                 VARCHAR(190) NOT NULL,
  password_hash         VARCHAR(100) NOT NULL,
  full_name             VARCHAR(120) NOT NULL,
  role                  VARCHAR(20)  NOT NULL,
  status                VARCHAR(20)  NOT NULL DEFAULT 'ACTIVE',
  must_change_password  BOOLEAN      NOT NULL DEFAULT TRUE,
  failed_attempts       INT          NOT NULL DEFAULT 0,
  locked_until          DATETIME(6)  NULL,
  last_login_at         DATETIME(6)  NULL,
  created_at            DATETIME(6)  NOT NULL,
  updated_at            DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_platform_admins_email (email),
  CONSTRAINT ck_platform_admin_role CHECK (role IN ('SUPER_ADMIN','BILLING','SUPPORT')),
  CONSTRAINT ck_platform_admin_status CHECK (status IN ('ACTIVE','DISABLED'))
) ENGINE=InnoDB;

CREATE TABLE platform_settings (
  setting_key    VARCHAR(80)   NOT NULL PRIMARY KEY,
  setting_value  VARCHAR(2000) NOT NULL,
  description    VARCHAR(255)  NOT NULL,
  updated_by     BIGINT        NULL,
  updated_at     DATETIME(6)   NOT NULL
) ENGINE=InnoDB;

CREATE TABLE platform_audit_logs (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  admin_id     BIGINT       NULL,
  actor_name   VARCHAR(120) NOT NULL,
  action       VARCHAR(80)  NOT NULL,
  tenant_id    BIGINT       NULL,
  entity_type  VARCHAR(40)  NULL,
  entity_id    VARCHAR(40)  NULL,
  summary      VARCHAR(500) NOT NULL,
  details      JSON         NULL,
  ip_address   VARCHAR(60)  NULL,
  created_at   DATETIME(6)  NOT NULL,
  KEY ix_platform_audit_created (created_at),
  KEY ix_platform_audit_tenant (tenant_id, created_at),
  CONSTRAINT fk_platform_audit_admin FOREIGN KEY (admin_id) REFERENCES platform_admins (id)
) ENGINE=InnoDB;

CREATE TABLE platform_announcements (
  id          BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  title       VARCHAR(160)  NOT NULL,
  body        VARCHAR(2000) NOT NULL,
  severity    VARCHAR(20)   NOT NULL DEFAULT 'INFO',
  tenant_id   BIGINT        NULL,
  starts_at   DATETIME(6)   NOT NULL,
  ends_at     DATETIME(6)   NULL,
  created_by  BIGINT        NULL,
  created_at  DATETIME(6)   NOT NULL,
  KEY ix_announcements_window (starts_at, ends_at),
  CONSTRAINT fk_announcements_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_announcements_admin FOREIGN KEY (created_by) REFERENCES platform_admins (id)
) ENGINE=InnoDB;

CREATE TABLE support_requests (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  created_by   BIGINT       NOT NULL,
  subject      VARCHAR(200) NOT NULL,
  category     VARCHAR(40)  NOT NULL,
  priority     VARCHAR(20)  NOT NULL DEFAULT 'NORMAL',
  status       VARCHAR(20)  NOT NULL DEFAULT 'OPEN',
  created_at   DATETIME(6)  NOT NULL,
  updated_at   DATETIME(6)  NOT NULL,
  UNIQUE KEY uk_support_tenant (tenant_id, id),
  KEY ix_support_status (status, updated_at),
  CONSTRAINT fk_support_user FOREIGN KEY (tenant_id, created_by) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_support_status CHECK (status IN ('OPEN','IN_PROGRESS','WAITING_ON_CUSTOMER','RESOLVED','CLOSED'))
) ENGINE=InnoDB;

CREATE TABLE support_messages (
  id                  BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id           BIGINT        NOT NULL,
  support_request_id  BIGINT        NOT NULL,
  author_type         VARCHAR(20)   NOT NULL,
  author_name         VARCHAR(120)  NOT NULL,
  body                VARCHAR(4000) NOT NULL,
  created_at          DATETIME(6)   NOT NULL,
  CONSTRAINT fk_support_msg FOREIGN KEY (tenant_id, support_request_id) REFERENCES support_requests (tenant_id, id)
) ENGINE=InnoDB;

-- Time-boxed, tenant-approved, read-only access for platform staff.
CREATE TABLE support_access_grants (
  id                BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id         BIGINT       NOT NULL,
  admin_id          BIGINT       NOT NULL,
  reason            VARCHAR(500) NOT NULL,
  status            VARCHAR(20)  NOT NULL,
  duration_minutes  INT          NOT NULL,
  requested_at      DATETIME(6)  NOT NULL,
  decided_by        BIGINT       NULL,
  decided_at        DATETIME(6)  NULL,
  expires_at        DATETIME(6)  NULL,
  UNIQUE KEY uk_support_grants_tenant (tenant_id, id),
  KEY ix_support_grants_status (status),
  CONSTRAINT fk_support_grants_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id),
  CONSTRAINT fk_support_grants_admin FOREIGN KEY (admin_id) REFERENCES platform_admins (id),
  CONSTRAINT fk_support_grants_decider FOREIGN KEY (tenant_id, decided_by) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_support_grants_status CHECK (status IN ('REQUESTED','APPROVED','DENIED','REVOKED')),
  CONSTRAINT ck_support_grants_minutes CHECK (duration_minutes BETWEEN 15 AND 480)
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- sessions & tokens

CREATE TABLE auth_sessions (
  id                     VARCHAR(36)  NOT NULL PRIMARY KEY,
  principal_type         VARCHAR(20)  NOT NULL,
  tenant_id              BIGINT       NULL,
  user_id                BIGINT       NULL,
  admin_id               BIGINT       NULL,
  support_grant_id       BIGINT       NULL,
  refresh_hash           VARCHAR(64)  NULL,
  previous_refresh_hash  VARCHAR(64)  NULL,
  rotated_at             DATETIME(6)  NULL,
  ip_address             VARCHAR(60)  NULL,
  user_agent             VARCHAR(255) NULL,
  created_at             DATETIME(6)  NOT NULL,
  last_used_at           DATETIME(6)  NOT NULL,
  expires_at             DATETIME(6)  NOT NULL,
  revoked_at             DATETIME(6)  NULL,
  revoked_reason         VARCHAR(60)  NULL,
  UNIQUE KEY uk_sessions_refresh (refresh_hash),
  KEY ix_sessions_prev (previous_refresh_hash),
  KEY ix_sessions_user (tenant_id, user_id),
  KEY ix_sessions_expiry (expires_at),
  CONSTRAINT fk_sessions_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id),
  CONSTRAINT fk_sessions_admin FOREIGN KEY (admin_id) REFERENCES platform_admins (id),
  CONSTRAINT fk_sessions_grant FOREIGN KEY (tenant_id, support_grant_id) REFERENCES support_access_grants (tenant_id, id),
  CONSTRAINT ck_sessions_type CHECK (principal_type IN ('USER','PLATFORM_ADMIN','SUPPORT'))
) ENGINE=InnoDB;

CREATE TABLE auth_tokens (
  id          BIGINT      NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id   BIGINT      NOT NULL,
  user_id     BIGINT      NOT NULL,
  purpose     VARCHAR(20) NOT NULL,
  token_hash  VARCHAR(64) NOT NULL,
  expires_at  DATETIME(6) NOT NULL,
  used_at     DATETIME(6) NULL,
  created_at  DATETIME(6) NOT NULL,
  UNIQUE KEY uk_auth_tokens_hash (token_hash),
  CONSTRAINT fk_auth_tokens_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id),
  CONSTRAINT ck_auth_tokens_purpose CHECK (purpose IN ('PASSWORD_RESET','EMAIL_VERIFY','INVITE'))
) ENGINE=InnoDB;

-- ---------------------------------------------------------------- shared tenant infrastructure

CREATE TABLE audit_logs (
  id           BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id    BIGINT       NOT NULL,
  branch_id    BIGINT       NULL,
  user_id      BIGINT       NULL,
  actor_type   VARCHAR(20)  NOT NULL,
  actor_name   VARCHAR(120) NOT NULL,
  action       VARCHAR(80)  NOT NULL,
  entity_type  VARCHAR(40)  NOT NULL,
  entity_id    VARCHAR(40)  NULL,
  summary      VARCHAR(500) NOT NULL,
  details      JSON         NULL,
  ip_address   VARCHAR(60)  NULL,
  user_agent   VARCHAR(255) NULL,
  created_at   DATETIME(6)  NOT NULL,
  KEY ix_audit_tenant_created (tenant_id, created_at),
  KEY ix_audit_entity (tenant_id, entity_type, entity_id),
  CONSTRAINT fk_audit_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE document_sequences (
  tenant_id   BIGINT      NOT NULL,
  doc_type    VARCHAR(30) NOT NULL,
  prefix      VARCHAR(10) NOT NULL,
  next_value  BIGINT      NOT NULL,
  PRIMARY KEY (tenant_id, doc_type),
  CONSTRAINT fk_doc_seq_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE idempotency_keys (
  tenant_id      BIGINT       NOT NULL,
  operation      VARCHAR(60)  NOT NULL,
  idem_key       VARCHAR(100) NOT NULL,
  request_hash   VARCHAR(64)  NOT NULL,
  response_body  MEDIUMTEXT   NULL,
  created_at     DATETIME(6)  NOT NULL,
  PRIMARY KEY (tenant_id, operation, idem_key),
  KEY ix_idem_created (created_at),
  CONSTRAINT fk_idem_tenant FOREIGN KEY (tenant_id) REFERENCES tenants (id)
) ENGINE=InnoDB;

CREATE TABLE notifications (
  id          BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id   BIGINT        NOT NULL,
  user_id     BIGINT        NOT NULL,
  event_type  VARCHAR(40)   NOT NULL,
  severity    VARCHAR(20)   NOT NULL DEFAULT 'INFO',
  title       VARCHAR(200)  NOT NULL,
  body        VARCHAR(1000) NOT NULL,
  link        VARCHAR(255)  NULL,
  dedupe_key  VARCHAR(120)  NULL,
  read_at     DATETIME(6)   NULL,
  created_at  DATETIME(6)   NOT NULL,
  UNIQUE KEY uk_notifications_dedupe (tenant_id, user_id, dedupe_key),
  KEY ix_notifications_user (tenant_id, user_id, created_at),
  CONSTRAINT fk_notifications_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE notification_preferences (
  tenant_id   BIGINT      NOT NULL,
  user_id     BIGINT      NOT NULL,
  event_type  VARCHAR(40) NOT NULL,
  in_app      BOOLEAN     NOT NULL,
  email       BOOLEAN     NOT NULL,
  PRIMARY KEY (tenant_id, user_id, event_type),
  CONSTRAINT fk_notif_pref_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE
) ENGINE=InnoDB;

CREATE TABLE email_outbox (
  id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT        NULL,
  to_address       VARCHAR(190)  NOT NULL,
  subject          VARCHAR(255)  NOT NULL,
  html_body        MEDIUMTEXT    NOT NULL,
  status           VARCHAR(20)   NOT NULL DEFAULT 'PENDING',
  attempts         INT           NOT NULL DEFAULT 0,
  next_attempt_at  DATETIME(6)   NOT NULL,
  last_error       VARCHAR(500)  NULL,
  created_at       DATETIME(6)   NOT NULL,
  sent_at          DATETIME(6)   NULL,
  KEY ix_outbox_due (status, next_attempt_at),
  CONSTRAINT ck_outbox_status CHECK (status IN ('PENDING','SENT','FAILED'))
) ENGINE=InnoDB;
