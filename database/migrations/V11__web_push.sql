-- Web Push: notifications ring on people's devices (phones, desktops, installed app) even when InventryPro is closed.

-- One row per browser or installed app that has allowed notifications. The endpoint is a capability URL issued by the
-- browser's push service; it is unique across the platform, so a shared device moves to whoever signs in on it last.
CREATE TABLE push_subscriptions (
  id               BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
  tenant_id        BIGINT        NOT NULL,
  user_id          BIGINT        NOT NULL,
  endpoint         VARCHAR(1024) NOT NULL,
  endpoint_hash    CHAR(64)      NOT NULL,
  p256dh           VARCHAR(128)  NOT NULL,
  auth_secret      VARCHAR(64)   NOT NULL,
  device_label     VARCHAR(120)  NULL,
  created_at       DATETIME(6)   NOT NULL,
  last_success_at  DATETIME(6)   NULL,
  failure_count    INT           NOT NULL DEFAULT 0,
  last_error       VARCHAR(255)  NULL,
  UNIQUE KEY uk_push_endpoint (endpoint_hash),
  KEY ix_push_user (tenant_id, user_id),
  CONSTRAINT fk_push_user FOREIGN KEY (tenant_id, user_id) REFERENCES users (tenant_id, id) ON DELETE CASCADE
) ENGINE=InnoDB;

-- The platform's VAPID key pair, created on first use. The private key is sealed with APP_ENCRYPTION_KEY.
CREATE TABLE web_push_keys (
  id                  TINYINT      NOT NULL PRIMARY KEY,
  public_key          VARCHAR(120) NOT NULL,
  private_key_sealed  VARCHAR(400) NOT NULL,
  created_at          DATETIME(6)  NOT NULL
) ENGINE=InnoDB;

-- Notifications are their own push outbox: push_due_at is when the next ring is due. Critical and warning
-- notifications ring again until someone acknowledges them (marks them read).
ALTER TABLE notifications
  ADD COLUMN push_due_at DATETIME(6) NULL,
  ADD COLUMN push_count  INT         NOT NULL DEFAULT 0,
  ADD KEY ix_notifications_push_due (push_due_at);

-- NULL means "same as in_app".
ALTER TABLE notification_preferences ADD COLUMN push BOOLEAN NULL;
